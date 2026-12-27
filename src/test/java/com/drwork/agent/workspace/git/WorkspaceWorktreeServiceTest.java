package com.drwork.agent.workspace.git;

import com.drwork.agent.agent.session.SessionManager;
import com.drwork.agent.agent.session.SessionMode;
import com.drwork.agent.audit.AuditService;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SessionDTO;
import com.drwork.agent.entity.SessionWorktreeEntity;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.SessionWorktreeRepository;
import com.drwork.agent.repository.WorkspaceRepository;
import com.drwork.agent.workspace.GitConfig;
import com.drwork.agent.workspace.WorkspaceAccess;
import com.drwork.agent.workspace.WorkspaceProperties;
import com.drwork.agent.workspace.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Stream;

import static com.drwork.agent.workspace.git.GitTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** worktree-task：创建、基础分支、隔离、回滚、命名/参数校验与内部空间锁定/同步。 */
class WorkspaceWorktreeServiceTest {

    @TempDir
    Path temp;

    private GitConfig cfg;
    private WorkspaceProperties props;
    private AuditService audit;
    private WorkspaceRepository workspaceRepo;
    private SessionWorktreeRepository worktreeRepo;
    private SessionManager sessionManager;
    private WorkspaceGitLocks locks;
    private WorkspaceWorktreeService service;

    @BeforeEach
    void setUp() {
        assumeTrue(available(), "本机未安装 git，跳过 Worktree 测试");
        cfg = new GitConfig();
        cfg.setEnabled(true);
        cfg.setStatusTimeoutSeconds(10);
        cfg.setCheckoutTimeoutSeconds(20);
        props = new WorkspaceProperties();
        props.setEnabled(true);
        props.setDataDir(temp.resolve("data").toString());
        audit = mock(AuditService.class);
        workspaceRepo = mock(WorkspaceRepository.class);
        worktreeRepo = mock(SessionWorktreeRepository.class);
        sessionManager = mock(SessionManager.class);
        locks = new WorkspaceGitLocks();
        service = newService(new GitProcessRunner());
        when(sessionManager.createSession(anyString(), any(), anyString(), anyString(), any(), any()))
                .thenAnswer(inv -> {
                    SessionDTO dto = new SessionDTO();
                    dto.setId("sess_1");
                    dto.setTitle(inv.getArgument(0));
                    return dto;
                });
    }

    private WorkspaceWorktreeService newService(GitProcessRunner runner) {
        return new WorkspaceWorktreeService(cfg, runner, locks, props, workspaceRepo, worktreeRepo,
                sessionManager, audit);
    }

    private WorkspaceEntity parent(Path repo) {
        WorkspaceEntity p = new WorkspaceEntity();
        p.setId("ws_parent");
        p.setUserId("u1");
        p.setName("demo");
        p.setRootPath(repo.toAbsolutePath().normalize().toString());
        p.setAccessLevel(WorkspaceAccess.WRITE);
        p.setExecEnabled(true);
        p.setExecRequireApproval(false);
        return p;
    }

    private WorkspaceEntity internalCaptor() {
        ArgumentCaptor<WorkspaceEntity> cap = ArgumentCaptor.forClass(WorkspaceEntity.class);
        verify(workspaceRepo).save(cap.capture());
        return cap.getValue();
    }

    private SessionWorktreeEntity rowCaptor() {
        ArgumentCaptor<SessionWorktreeEntity> cap = ArgumentCaptor.forClass(SessionWorktreeEntity.class);
        verify(worktreeRepo).save(cap.capture());
        return cap.getValue();
    }

    @Test
    void 创建成功_基于基础分支且不带入源空间未提交改动() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "main-one", "init");
        git(repo, "checkout", "-b", "feature/v4.2.0");
        commit(repo, "a.txt", "feature-one", "feature");
        git(repo, "checkout", "main");
        // 源空间未提交改动（跟踪文件 + 未跟踪文件）：不应进入 worktree，也不应被改动
        Files.writeString(repo.resolve("a.txt"), "dirty-main");
        Files.writeString(repo.resolve("u.txt"), "untracked");

        SessionDTO dto = service.create(parent(repo),
                new WorktreeDtos.CreateWorktreeCommand("local", "feature/v4.2.0", null, null, null), "u1");

        assertEquals("sess_1", dto.getId());
        assertNotNull(dto.getWorktree());
        WorktreeDtos.WorktreeView v = dto.getWorktree();
        assertEquals("ws_parent", v.parentWorkspaceId());
        assertEquals(dto.getWorkspaceId(), v.workspaceId());
        assertTrue(v.branch().matches("drwork/feature-v4\\.2\\.0-[0-9a-f]{8}"), v.branch());
        assertEquals("local", v.baseType());
        assertNull(v.baseRemote());
        assertEquals("feature/v4.2.0", v.baseBranch());
        String expectedCommit = git(repo, "rev-parse", "refs/heads/feature/v4.2.0").trim();
        assertEquals(expectedCommit, v.baseCommit());

        Path wt = Path.of(v.path());
        assertTrue(Files.isDirectory(wt));
        assertTrue(Files.isRegularFile(wt.resolve(".git")), "worktree 里的 .git 应为文件");
        assertEquals("feature-one", Files.readString(wt.resolve("a.txt")).trim());
        assertFalse(Files.exists(wt.resolve("u.txt")), "源空间未跟踪文件不应带入 worktree");
        assertEquals(v.branch(), branch(wt));
        assertEquals(expectedCommit, git(wt, "rev-parse", "HEAD").trim());

        // 源空间保持原分支与未提交改动
        assertEquals("main", branch(repo));
        assertEquals("dirty-main", Files.readString(repo.resolve("a.txt")));
        assertTrue(Files.exists(repo.resolve("u.txt")));

        // 内部空间继承父空间档位/命令开关并指向 worktree 根
        WorkspaceEntity internal = internalCaptor();
        assertEquals("ws_parent", internal.getParentWorkspaceId());
        assertEquals("u1", internal.getUserId());
        assertEquals(WorkspaceAccess.WRITE, internal.getAccessLevel());
        assertTrue(internal.getExecEnabled());
        assertFalse(internal.getExecRequireApproval());
        assertTrue(internal.getName().contains(v.branch()));
        assertEquals(wt.toRealPath().toString(), internal.getRootPath());
        assertTrue(internal.getId().startsWith("ws_wt_"));

        SessionWorktreeEntity row = rowCaptor();
        assertEquals("sess_1", row.getSessionId());
        assertEquals("ws_parent", row.getParentWorkspaceId());
        assertEquals(internal.getId(), row.getWorktreeWorkspaceId());
        assertEquals(v.branch(), row.getBranch());

        verify(sessionManager).createSession(eq("新工作"), any(), eq("u1"),
                eq("user"), any(), eq(SessionMode.AGENT));
        verify(sessionManager).bindWorkspace("sess_1", internal.getId());
        verify(audit).record(eq("workspace_worktree_create"), eq("workspace"), eq("ws_parent"), any(), eq("u1"));
    }

    @Test
    void 远程基础分支与自定义标题模型() throws Exception {
        Path bare = newBareRemote(temp);
        Path repo = cloneFrom(temp, bare);
        commit(repo, "a.txt", "one", "init");
        git(repo, "push", "-u", "origin", "main");
        Path other = cloneFrom(temp, bare);
        git(other, "checkout", "-b", "develop");
        commit(other, "d.txt", "d", "dev");
        git(other, "push", "origin", "develop");
        git(repo, "fetch", "origin");

        String expected = git(repo, "rev-parse", "refs/remotes/origin/develop").trim();
        SessionDTO dto = service.create(parent(repo),
                new WorktreeDtos.CreateWorktreeCommand("remote", "develop", "origin", "我的任务", "m1"), "u1");

        WorktreeDtos.WorktreeView v = dto.getWorktree();
        assertEquals("remote", v.baseType());
        assertEquals("origin", v.baseRemote());
        assertEquals("develop", v.baseBranch());
        assertEquals(expected, v.baseCommit());
        assertTrue(v.branch().matches("drwork/develop-[0-9a-f]{8}"), v.branch());
        verify(sessionManager).createSession(eq("我的任务"), eq("m1"), eq("u1"),
                eq("user"), any(), eq(SessionMode.AGENT));
        Path wt = Path.of(v.path());
        assertEquals("d", Files.readString(wt.resolve("d.txt")).trim());
    }

    @Test
    void 空仓库无法创建Worktree() throws Exception {
        Path repo = newRepo(temp);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.create(parent(repo), new WorktreeDtos.CreateWorktreeCommand("local", "main", null, null, null), "u1"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("还没有提交"), e.getMessage());
        verifyNoInteractions(workspaceRepo, worktreeRepo, sessionManager);
    }

    @Test
    void 非Git空间与基础分支不存在返回400() throws Exception {
        Path plain = Files.createTempDirectory(temp, "plain");
        BusinessException notRepo = assertThrows(BusinessException.class,
                () -> service.create(parent(plain), new WorktreeDtos.CreateWorktreeCommand("local", "main", null, null, null), "u1"));
        assertEquals(400, notRepo.getCode());
        assertEquals("该空间不是 Git 仓库", notRepo.getMessage());

        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        BusinessException noBranch = assertThrows(BusinessException.class,
                () -> service.create(parent(repo), new WorktreeDtos.CreateWorktreeCommand("local", "nope", null, null, null), "u1"));
        assertEquals(400, noBranch.getCode());
        assertTrue(noBranch.getMessage().contains("基础分支不存在"));

        BusinessException noRemote = assertThrows(BusinessException.class,
                () -> service.create(parent(repo), new WorktreeDtos.CreateWorktreeCommand("remote", "main", "origin", null, null), "u1"));
        assertEquals(400, noRemote.getCode());
    }

    @Test
    void 非法参数与开关关闭() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        WorkspaceEntity p = parent(repo);
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.create(p, new WorktreeDtos.CreateWorktreeCommand("other", "main", null, null, null), "u1")).getCode());
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.create(p, new WorktreeDtos.CreateWorktreeCommand("local", " ", null, null, null), "u1")).getCode());
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.create(p, new WorktreeDtos.CreateWorktreeCommand("local", "-bad", null, null, null), "u1")).getCode());
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.create(p, new WorktreeDtos.CreateWorktreeCommand("local", "a b", null, null, null), "u1")).getCode());
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.create(p, new WorktreeDtos.CreateWorktreeCommand("remote", "main", null, null, null), "u1")).getCode());
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.create(p, new WorktreeDtos.CreateWorktreeCommand("remote", "main", "a/b", null, null), "u1")).getCode());

        cfg.setEnabled(false);
        BusinessException off = assertThrows(BusinessException.class,
                () -> service.create(p, new WorktreeDtos.CreateWorktreeCommand("local", "main", null, null, null), "u1"));
        assertEquals(503, off.getCode());
    }

    @Test
    void 落库失败回滚清理git与已落库资源() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        doThrow(new RuntimeException("boom")).when(worktreeRepo).save(any());

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.create(parent(repo), new WorktreeDtos.CreateWorktreeCommand("local", "main", null, null, null), "u1"));
        assertEquals(500, e.getCode());
        assertTrue(e.getMessage().contains("已回滚"), e.getMessage());

        // 会话、内部空间被清理
        verify(sessionManager).deleteSession("sess_1");
        verify(workspaceRepo).deleteById(argThat(id -> id != null && id.startsWith("ws_wt_")));
        // git worktree 与任务分支无残留
        String list = git(repo, "worktree", "list");
        assertEquals(1, list.lines().count(), list);
        String branches = git(repo, "branch", "--list", "drwork/*");
        assertTrue(branches.trim().isEmpty(), branches);
        assertNoWorktreeDirs();
    }

    @Test
    void 内部空间落库失败回滚不创建会话() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        when(workspaceRepo.save(any())).thenThrow(new RuntimeException("db down"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.create(parent(repo), new WorktreeDtos.CreateWorktreeCommand("local", "main", null, null, null), "u1"));
        assertEquals(500, e.getCode());
        verify(sessionManager, never()).createSession(any(), any(), any(), any(), any(), any());
        verify(workspaceRepo, never()).deleteById(anyString());
        assertEquals(1, git(repo, "worktree", "list").lines().count());
        assertTrue(git(repo, "branch", "--list", "drwork/*").trim().isEmpty());
        assertNoWorktreeDirs();
    }

    @Test
    void git超时回滚清理已创建的worktree与分支() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        // 模拟：git worktree add 实际成功（worktree/分支/目录已产生），但上层判定超时
        GitProcessRunner timeoutAfterRun = new GitProcessRunner() {
            @Override
            public GitProcessRunner.Result run(Path cwd, List<String> args, int timeoutSeconds) {
                GitProcessRunner.Result r = super.run(cwd, args, timeoutSeconds);
                if (args.contains("worktree") && args.contains("add")) {
                    return new GitProcessRunner.Result(-1, r.output(), true);
                }
                return r;
            }
        };
        WorkspaceWorktreeService svc = newService(timeoutAfterRun);
        BusinessException e = assertThrows(BusinessException.class,
                () -> svc.create(parent(repo), new WorktreeDtos.CreateWorktreeCommand("local", "main", null, null, null), "u1"));
        assertEquals(500, e.getCode());
        assertTrue(e.getMessage().contains("超时"));
        verifyNoInteractions(workspaceRepo, sessionManager);
        verify(worktreeRepo, never()).save(any());
        assertEquals(1, git(repo, "worktree", "list").lines().count(), git(repo, "worktree", "list"));
        assertTrue(git(repo, "branch", "--list", "drwork/*").trim().isEmpty());
        assertNoWorktreeDirs();
    }

    private void assertNoWorktreeDirs() throws IOException {
        Path base = Paths.get(props.getDataDir(), "worktrees", "ws_parent");
        if (!Files.exists(base)) return;
        try (Stream<Path> list = Files.list(base)) {
            assertEquals(0, list.count(), "不应残留 worktree 目录: " + base);
        }
    }

    @Test
    void 内部空间禁止切换分支() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        WorkspaceGitService gitService = new WorkspaceGitService(cfg, new GitProcessRunner(), audit, locks);
        WorkspaceEntity internal = parent(repo);
        internal.setId("ws_wt_1");
        internal.setParentWorkspaceId("ws_parent");
        BusinessException e = assertThrows(BusinessException.class,
                () -> gitService.checkout(internal, GitTestSupport.local("main", null, null, null), "u1"));
        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("不可切换"));
    }

    @Test
    void 父空间更新同步子空间能力且列表过滤内部空间() {
        WorkspaceRepository repo = mock(WorkspaceRepository.class);
        WorkspaceService wsService = new WorkspaceService(repo, props, cfg);
        WorkspaceEntity parent = parent(temp);
        WorkspaceEntity child = new WorkspaceEntity();
        child.setId("ws_wt_1");
        child.setParentWorkspaceId("ws_parent");
        child.setAccessLevel(WorkspaceAccess.WRITE);
        child.setExecEnabled(true);
        child.setExecRequireApproval(false);
        when(repo.findById("ws_parent")).thenReturn(java.util.Optional.of(parent));
        when(repo.findByParentWorkspaceId("ws_parent")).thenReturn(List.of(child));

        WorkspaceEntity realParent = parent;
        parent.setParentWorkspaceId(null);
        wsService.update("ws_parent", true, null, "READ", false, true);

        assertEquals(WorkspaceAccess.READ, child.getAccessLevel());
        assertFalse(child.getExecEnabled());
        assertTrue(child.getExecRequireApproval());
        verify(repo).saveAll(List.of(child));

        when(repo.findByUserIdAndParentWorkspaceIdIsNullOrderByUpdatedAtDesc("u1")).thenReturn(List.of(realParent));
        when(repo.findByParentWorkspaceIdIsNullOrderByUpdatedAtDesc()).thenReturn(List.of(realParent));
        assertEquals(1, wsService.list("u1", false).size());
        assertEquals(1, wsService.list("u1", true).size());
        verify(repo, never()).findByUserIdOrderByUpdatedAtDesc(anyString());
        verify(repo, never()).findAllByOrderByUpdatedAtDesc();
    }

    @Test
    void 未清理任务达到上限时创建返回409并给清理错误码() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        cfg.setWorktreeMaxPerWorkspace(2);
        when(worktreeRepo.countByParentWorkspaceIdAndStatusNot("ws_parent", "cleaned")).thenReturn(2L);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.create(parent(repo), new WorktreeDtos.CreateWorktreeCommand("local", "main", null, null, null), "u1"));
        assertEquals(409, e.getCode());
        assertEquals("WORKTREE_LIMIT", e.getErrorCode());
        assertTrue(e.getMessage().contains("请先清理"));
        verifyNoInteractions(sessionManager);
        verify(workspaceRepo, never()).save(any());
        assertEquals(1, git(repo, "worktree", "list").lines().count());
        assertTrue(git(repo, "branch", "--list", "drwork/*").trim().isEmpty());
    }

    @Test
    void 未达到上限时正常创建() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        cfg.setWorktreeMaxPerWorkspace(2);
        when(worktreeRepo.countByParentWorkspaceIdAndStatusNot("ws_parent", "cleaned")).thenReturn(1L);
        SessionDTO dto = service.create(parent(repo),
                new WorktreeDtos.CreateWorktreeCommand("local", "main", null, null, null), "u1");
        assertEquals("active", dto.getWorktree().status());
        assertNull(dto.getWorktree().mergedAt());
        assertNull(dto.getWorktree().cleanedAt());
    }

    @Test
    void 分支名清理规则() {
        assertEquals("feature-v4.2.0", WorkspaceWorktreeService.sanitizeBranchPart("feature/v4.2.0"));
        assertEquals("a-b-c", WorkspaceWorktreeService.sanitizeBranchPart(" a / b\\c "));
        assertEquals("base", WorkspaceWorktreeService.sanitizeBranchPart("///"));
        assertEquals("base", WorkspaceWorktreeService.sanitizeBranchPart(null));
    }
}
