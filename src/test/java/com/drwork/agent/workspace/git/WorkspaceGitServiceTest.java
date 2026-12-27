package com.drwork.agent.workspace.git;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.workspace.GitConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.drwork.agent.workspace.git.GitTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** git-branch 服务：仓库识别、状态解析、分支列表、安全切换（基础路径）。 */
class WorkspaceGitServiceTest {

    @TempDir
    Path temp;

    private GitConfig cfg;
    private AuditService audit;
    private WorkspaceGitService service;

    @BeforeEach
    void setUp() {
        assumeTrue(available(), "本机未安装 git，跳过 Git 分支测试");
        cfg = new GitConfig();
        cfg.setEnabled(true);
        cfg.setStatusTimeoutSeconds(10);
        cfg.setCheckoutTimeoutSeconds(20);
        cfg.setFetchTimeoutSeconds(5);
        audit = mock(AuditService.class);
        service = new WorkspaceGitService(cfg, new GitProcessRunner(), audit, new WorkspaceGitLocks());
    }

    @Test
    void 开关关闭返回503() throws Exception {
        Path repo = newRepo(temp);
        cfg.setEnabled(false);
        BusinessException e = assertThrows(BusinessException.class, () -> service.status(workspace(repo)));
        assertEquals(503, e.getCode());
        assertTrue(e.getMessage().contains("agent.workspace.git.enabled"));
    }

    @Test
    void 非Git目录返回gitRepoFalse且分支操作400() throws Exception {
        Path dir = Files.createTempDirectory(temp, "plain");
        WorkspaceEntity ws = workspace(dir);
        GitDtos.StatusView s = service.status(ws);
        assertFalse(s.gitRepo());
        assertNull(s.branch());
        assertTrue(s.clean());
        assertTrue(s.changes().isEmpty());

        BusinessException b = assertThrows(BusinessException.class, () -> service.branches(ws, false));
        assertEquals(400, b.getCode());
        BusinessException c = assertThrows(BusinessException.class,
                () -> service.checkout(ws, local("main", null, null, null), "u1"));
        assertEquals(400, c.getCode());
    }

    @Test
    void 非Git目录可初始化仓库并指定初始分支() throws Exception {
        Path dir = Files.createTempDirectory(temp, "plain");
        Files.writeString(dir.resolve("keep.txt"), "untouched");
        WorkspaceEntity ws = workspace(dir);

        GitDtos.InitResult r = service.initRepository(ws, "master", "u1");
        assertEquals("master", r.branch());
        assertTrue(Files.exists(dir.resolve(".git")));
        assertEquals("untouched", Files.readString(dir.resolve("keep.txt")), "初始化不应改动工作区文件");
        GitDtos.StatusView s = service.status(ws);
        assertTrue(s.gitRepo());
        assertEquals("master", s.branch());
        assertNull(s.head());
        verify(audit).record(eq("workspace_git_init"), eq("workspace"), anyString(), any(), eq("u1"));

        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.initRepository(ws, "main", "u1")).getCode());
        Path dir2 = Files.createTempDirectory(temp, "plain2");
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.initRepository(workspace(dir2), "bad name", "u1")).getCode());
        // 缺省初始分支 main；初始化后可直接创建并切换新分支
        GitDtos.InitResult def = service.initRepository(workspace(dir2), null, "u1");
        assertEquals("main", def.branch());
        GitDtos.CreateBranchResult b = service.createBranch(workspace(dir2), "feature/x", "u1");
        assertEquals("feature/x", b.branch());
        assertEquals("main", b.previousBranch());
        assertEquals("feature/x", service.status(workspace(dir2)).branch());
    }

    @Test
    void 空仓库状态不炸() throws Exception {
        Path repo = newRepo(temp);
        GitDtos.StatusView s = service.status(workspace(repo));
        assertTrue(s.gitRepo());
        assertEquals("main", s.branch());
        assertFalse(s.detached());
        assertNull(s.head());
        assertTrue(s.clean());
        GitDtos.BranchesView b = service.branches(workspace(repo), false);
        assertEquals("main", b.current());
        assertFalse(b.detached());
        assertTrue(b.local().contains("main"), "空仓库也应列出当前未出生分支: " + b.local());
    }

    @Test
    void 工作树git文件也能识别() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        Path wt = Files.createTempDirectory(temp, "wt");
        git(repo, "worktree", "add", "-b", "wt-branch", wt.toString());
        GitDtos.StatusView s = service.status(workspace(wt));
        assertTrue(s.gitRepo());
        assertEquals("wt-branch", s.branch());
        assertFalse(s.detached());
    }

    @Test
    void 状态计数与变更列表() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        commit(repo, ".gitignore", "ignored.log\n.env.local\n", "ignore");
        Files.writeString(repo.resolve("a.txt"), "two");
        Files.writeString(repo.resolve("b.txt"), "new");
        git(repo, "add", "b.txt");
        Files.writeString(repo.resolve("untracked.txt"), "u");
        Files.writeString(repo.resolve("ignored.log"), "x");

        GitDtos.StatusView s = service.status(workspace(repo));
        assertTrue(s.gitRepo());
        assertEquals("main", s.branch());
        assertFalse(s.clean());
        assertEquals(1, s.staged());
        assertEquals(1, s.unstaged());
        assertEquals(1, s.untracked());
        assertEquals(0, s.conflicted());
        assertFalse(s.changesTruncated());
        Map<String, GitDtos.ChangeView> byPath = s.changes().stream()
                .collect(java.util.stream.Collectors.toMap(GitDtos.ChangeView::path, c -> c));
        assertEquals(3, byPath.size());
        assertEquals(" ", byPath.get("a.txt").indexStatus());
        assertEquals("M", byPath.get("a.txt").workTreeStatus());
        assertEquals("A", byPath.get("b.txt").indexStatus());
        assertEquals("?", byPath.get("untracked.txt").indexStatus());
        assertFalse(byPath.containsKey("ignored.log"), "忽略文件不应出现在变更列表");
    }

    @Test
    void 重命名条目只占一条变更() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        git(repo, "mv", "a.txt", "b.txt");
        GitDtos.StatusView s = service.status(workspace(repo));
        assertEquals(1, s.changes().size());
        assertEquals("b.txt", s.changes().get(0).path());
        assertEquals("R", s.changes().get(0).indexStatus());
    }

    @Test
    void 变更列表超过上限截断() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        for (int i = 0; i < 3; i++) Files.writeString(repo.resolve("u" + i + ".txt"), "x");
        cfg.setMaxStatusFiles(1);
        GitDtos.StatusView s = service.status(workspace(repo));
        assertEquals(1, s.changes().size());
        assertTrue(s.changesTruncated());
        assertEquals(3, s.untracked());
    }

    @Test
    void detached状态() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        git(repo, "checkout", "--detach", "HEAD");
        GitDtos.StatusView s = service.status(workspace(repo));
        assertTrue(s.detached());
        assertNull(s.branch());
        assertNotNull(s.head());
    }

    @Test
    void ahead与behind解析() throws Exception {
        Path bare = newBareRemote(temp);
        Path repo = cloneFrom(temp, bare);
        commit(repo, "a.txt", "one", "init");
        git(repo, "push", "-u", "origin", "main");
        Path other = cloneFrom(temp, bare);
        config(other);
        commit(other, "b.txt", "b", "remote");
        git(other, "push", "origin", "main");
        commit(repo, "c.txt", "c", "local");
        git(repo, "fetch", "origin");

        GitDtos.StatusView s = service.status(workspace(repo));
        assertEquals("main", s.branch());
        assertEquals(1, s.ahead());
        assertEquals(1, s.behind());
    }

    @Test
    void 分支列表本地远程与排除符号引用() throws Exception {
        Path bare = newBareRemote(temp);
        Path repo = cloneFrom(temp, bare);
        commit(repo, "a.txt", "one", "init");
        git(repo, "push", "-u", "origin", "main");
        Path other = cloneFrom(temp, bare);
        config(other);
        git(other, "checkout", "-b", "develop");
        commit(other, "d.txt", "d", "dev");
        git(other, "push", "origin", "develop");
        git(repo, "branch", "feature/x");
        git(repo, "fetch", "origin");

        GitDtos.BranchesView b = service.branches(workspace(repo), false);
        assertEquals("main", b.current());
        assertFalse(b.detached());
        assertTrue(b.local().containsAll(List.of("main", "feature/x")));
        assertTrue(b.remote().stream().anyMatch(r -> r.fullName().equals("origin/develop")
                && r.remote().equals("origin") && r.name().equals("develop")));
        assertTrue(b.remote().stream().noneMatch(r -> r.fullName().endsWith("/HEAD")));
        assertFalse(b.truncated());
    }

    @Test
    void 刷新远端失败时降级且错误脱敏() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        git(repo, "remote", "add", "origin", "https://user:secret@127.0.0.1:1/repo.git");
        cfg.setFetchTimeoutSeconds(3);
        GitDtos.BranchesView b = service.branches(workspace(repo), true);
        assertFalse(b.fetched());
        assertNotNull(b.fetchError());
        assertFalse(b.fetchError().contains("secret"), "错误信息不得泄露凭据: " + b.fetchError());
        assertTrue(b.local().contains("main"));
    }

    @Test
    void 刷新成功标记fetched() throws Exception {
        Path bare = newBareRemote(temp);
        Path repo = cloneFrom(temp, bare);
        commit(repo, "a.txt", "one", "init");
        git(repo, "push", "-u", "origin", "main");
        GitDtos.BranchesView b = service.branches(workspace(repo), true);
        assertTrue(b.fetched());
        assertNull(b.fetchError());
    }

    @Test
    void 干净切换分支并写审计() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        git(repo, "branch", "feature");
        GitDtos.CheckoutResult r = service.checkout(workspace(repo),
                local("feature", null, null, null), "u1");
        assertEquals("feature", r.branch());
        assertEquals("main", r.previousBranch());
        assertEquals("NONE", r.strategy());
        assertFalse(r.committed());
        assertFalse(r.stashed());
        assertEquals("feature", branch(repo));
        verify(audit).record(eq("workspace_git_checkout"), eq("workspace"), anyString(), any(), eq("u1"));

        // 目标已是当前分支：no-op 成功
        GitDtos.CheckoutResult again = service.checkout(workspace(repo),
                local("feature", null, null, null), "u1");
        assertEquals("NONE", again.strategy());
        assertEquals("feature", again.previousBranch());
    }

    @Test
    void 新建分支基于当前HEAD并保留未提交改动() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        Files.writeString(repo.resolve("a.txt"), "dirty");
        WorkspaceEntity ws = workspace(repo);

        GitDtos.CreateBranchResult r = service.createBranch(ws, "feature/new-branch", "u1");
        assertEquals("feature/new-branch", r.branch());
        assertEquals("main", r.previousBranch());
        assertEquals("feature/new-branch", branch(repo));
        assertEquals("dirty", Files.readString(repo.resolve("a.txt")));
        verify(audit).record(eq("workspace_git_branch_create"), eq("workspace"), anyString(), any(), eq("u1"));

        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.createBranch(ws, "feature/new-branch", "u1")).getCode());
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.createBranch(ws, " ", "u1")).getCode());
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.createBranch(ws, "-bad", "u1")).getCode());
        // 当前未出生分支同名也视为已存在
        GitDtos.CreateBranchResult r2 = service.createBranch(ws, "feature/two", "u1");
        assertEquals("feature/two", r2.branch());
        assertEquals("feature/new-branch", r2.previousBranch());
    }

    @Test
    void 脏工作区无策略返回409且不改动() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        git(repo, "branch", "feature");
        Files.writeString(repo.resolve("a.txt"), "dirty");
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.checkout(workspace(repo), local("feature", null, null, null), "u1"));
        assertEquals(409, e.getCode());
        assertEquals("main", branch(repo));
        assertEquals("dirty", Files.readString(repo.resolve("a.txt")));
    }

    @Test
    void COMMIT策略提交全部改动后切换() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        git(repo, "branch", "feature");
        Files.writeString(repo.resolve("a.txt"), "two");
        Files.writeString(repo.resolve("new.txt"), "n");

        GitDtos.CheckoutResult r = service.checkout(workspace(repo),
                local("feature", "COMMIT", "wip", null), "u1");
        assertEquals("feature", r.branch());
        assertTrue(r.committed());
        assertEquals("COMMIT", r.strategy());
        assertEquals("feature", branch(repo));
        assertEquals("wip", git(repo, "log", "-1", "--pretty=%s", "main").trim());
        String files = git(repo, "show", "--name-only", "--pretty=format:", "main");
        assertTrue(files.contains("a.txt") && files.contains("new.txt"), files);

        // 切回 main 后改动内容还在
        service.checkout(workspace(repo), local("main", null, null, null), "u1");
        assertEquals("two", Files.readString(repo.resolve("a.txt")));
        assertEquals("n", Files.readString(repo.resolve("new.txt")));
    }

    @Test
    void COMMIT策略只提交勾选文件() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "A1", "init");
        commit(repo, "b.txt", "B1", "b");
        git(repo, "branch", "feature");
        Files.writeString(repo.resolve("a.txt"), "A2");
        Files.writeString(repo.resolve("b.txt"), "B2");

        GitDtos.CheckoutResult r = service.checkout(workspace(repo),
                local("feature", "COMMIT", "only a", List.of("a.txt")), "u1");
        assertTrue(r.committed());
        assertEquals("only a", git(repo, "log", "-1", "--pretty=%s", "main").trim());
        String files = git(repo, "show", "--name-only", "--pretty=format:", "main");
        assertTrue(files.contains("a.txt"));
        assertFalse(files.contains("b.txt"));
        // main 上只有 a.txt 被提交；b.txt 的改动留在工作区（随切换带到 feature）
        assertEquals("A2", git(repo, "show", "main:a.txt").replace("\r\n", "\n").trim());
        assertEquals("B1", git(repo, "show", "main:b.txt").replace("\r\n", "\n").trim());
        assertEquals("B2", Files.readString(repo.resolve("b.txt")).trim());
    }

    @Test
    void COMMIT参数校验与无可提交恢复暂存区() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "A1", "init");
        commit(repo, "b.txt", "B1", "b");
        git(repo, "branch", "feature");
        Files.writeString(repo.resolve("a.txt"), "A2");
        WorkspaceEntity ws = workspace(repo);

        BusinessException blank = assertThrows(BusinessException.class,
                () -> service.checkout(ws, local("feature", "COMMIT", "  ", null), "u1"));
        assertEquals(400, blank.getCode());
        for (List<String> bad : List.of(List.of("../x"), List.of(".git/config"), List.of("/abs"),
                List.of("C:/abs"), List.of("a/../b"))) {
            BusinessException e = assertThrows(BusinessException.class,
                    () -> service.checkout(ws, local("feature", "COMMIT", "m", bad), "u1"));
            assertEquals(400, e.getCode());
        }
        // 勾选了没有改动的文件：不能提交，且原来未暂存的修改仍是未暂存（index 被还原）
        BusinessException nothing = assertThrows(BusinessException.class,
                () -> service.checkout(ws, local("feature", "COMMIT", "m", List.of("b.txt")), "u1"));
        assertEquals(400, nothing.getCode());
        assertTrue(nothing.getMessage().contains("没有可提交的改动"));
        String porcelain = git(repo, "status", "--porcelain");
        assertTrue(porcelain.contains(" M a.txt"), porcelain);
        assertEquals("main", branch(repo));
    }

    @Test
    void STASH策略暂存改动后切换() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        git(repo, "branch", "feature");
        Files.writeString(repo.resolve("a.txt"), "two");
        Files.writeString(repo.resolve("u.txt"), "u");

        GitDtos.CheckoutResult r = service.checkout(workspace(repo),
                local("feature", "STASH", null, null), "u1");
        assertEquals("STASH", r.strategy());
        assertTrue(r.stashed());
        assertEquals("feature", branch(repo));
        assertFalse(git(repo, "stash", "list").trim().isEmpty());

        service.checkout(workspace(repo), local("main", null, null, null), "u1");
        git(repo, "stash", "pop");
        assertEquals("two", Files.readString(repo.resolve("a.txt")));
        assertEquals("u", Files.readString(repo.resolve("u.txt")));
    }

    @Test
    void DISCARD策略丢弃改动但保留忽略文件() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        commit(repo, ".gitignore", ".env.local\n", "ignore");
        git(repo, "branch", "feature");
        Files.writeString(repo.resolve("a.txt"), "two");
        Files.writeString(repo.resolve("u.txt"), "u");
        Files.writeString(repo.resolve(".env.local"), "secret");

        GitDtos.CheckoutResult r = service.checkout(workspace(repo),
                local("feature", "DISCARD", null, null), "u1");
        assertEquals("DISCARD", r.strategy());
        assertFalse(r.stashed());
        assertEquals("feature", branch(repo));
        assertTrue(git(repo, "stash", "list").trim().isEmpty(), "内部 stash 成功后应被清理");
        assertTrue(Files.exists(repo.resolve(".env.local")));

        service.checkout(workspace(repo), local("main", null, null, null), "u1");
        assertEquals("one", Files.readString(repo.resolve("a.txt")));
        assertFalse(Files.exists(repo.resolve("u.txt")));
        assertEquals("secret", Files.readString(repo.resolve(".env.local")));
    }

    @Test
    void 远程分支自动建同名跟踪分支() throws Exception {
        Path bare = newBareRemote(temp);
        Path repo = cloneFrom(temp, bare);
        commit(repo, "a.txt", "one", "init");
        git(repo, "push", "-u", "origin", "main");
        git(repo, "checkout", "-b", "develop");
        commit(repo, "d.txt", "d", "dev");
        git(repo, "push", "-u", "origin", "develop");
        git(repo, "checkout", "main");
        git(repo, "branch", "-D", "develop");

        GitDtos.CheckoutResult r = service.checkout(workspace(repo),
                remote("develop", "origin", null, null), "u1");
        assertEquals("develop", r.branch());
        assertEquals("main", r.previousBranch());
        assertEquals("develop", branch(repo));
        assertEquals("origin/develop", git(repo, "rev-parse", "--abbrev-ref", "develop@{upstream}").trim());
    }

    @Test
    void 远程同名冲突409与指定localName() throws Exception {
        Path bare = newBareRemote(temp);
        Path repo = cloneFrom(temp, bare);
        commit(repo, "a.txt", "one", "init");
        git(repo, "push", "-u", "origin", "main");
        git(repo, "checkout", "-b", "develop");
        commit(repo, "d.txt", "d", "dev");
        git(repo, "push", "-u", "origin", "develop");
        git(repo, "checkout", "main");
        git(repo, "branch", "-D", "develop");
        git(repo, "branch", "develop", "main"); // 本地已有同名分支

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.checkout(workspace(repo), remote("develop", "origin", null, null), "u1"));
        assertEquals(409, e.getCode());
        assertEquals("main", branch(repo));

        GitDtos.CheckoutResult r = service.checkout(workspace(repo),
                remote("develop", "origin", "develop-2", null), "u1");
        assertEquals("develop-2", r.branch());
        assertEquals("develop-2", branch(repo));
        assertEquals("origin/develop", git(repo, "rev-parse", "--abbrev-ref", "develop-2@{upstream}").trim());
    }

    @Test
    void 非法参数返回400() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        WorkspaceEntity ws = workspace(repo);
        BusinessException t = assertThrows(BusinessException.class,
                () -> service.checkout(ws, new GitDtos.CheckoutCommand("other", "main", null, null, null, null, null), "u1"));
        assertEquals(400, t.getCode());
        BusinessException blank = assertThrows(BusinessException.class,
                () -> service.checkout(ws, local(" ", null, null, null), "u1"));
        assertEquals(400, blank.getCode());
        BusinessException nope = assertThrows(BusinessException.class,
                () -> service.checkout(ws, local("nope", null, null, null), "u1"));
        assertEquals(400, nope.getCode());
        BusinessException bad = assertThrows(BusinessException.class,
                () -> service.checkout(ws, local("-bad", null, null, null), "u1"));
        assertEquals(400, bad.getCode());
        BusinessException noRemote = assertThrows(BusinessException.class,
                () -> service.checkout(ws, new GitDtos.CheckoutCommand("remote", "main", null, null, null, null, null), "u1"));
        assertEquals(400, noRemote.getCode());
    }

    @Test
    void 并发切换按空间串行完成() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        git(repo, "branch", "feature");
        WorkspaceEntity ws = workspace(repo);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> f1 = pool.submit(() -> service.checkout(ws, local("feature", null, null, null), "u1"));
            Future<?> f2 = pool.submit(() -> service.checkout(ws, local("main", null, null, null), "u1"));
            f1.get(20, TimeUnit.SECONDS);
            f2.get(20, TimeUnit.SECONDS);
            String cur = branch(repo);
            assertTrue(cur.equals("feature") || cur.equals("main"), cur);
        } finally {
            pool.shutdownNow();
        }
    }
}
