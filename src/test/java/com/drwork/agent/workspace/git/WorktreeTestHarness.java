package com.drwork.agent.workspace.git;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.entity.SessionWorktreeEntity;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.SessionRepository;
import com.drwork.agent.repository.SessionWorktreeRepository;
import com.drwork.agent.repository.WorkspaceRepository;
import com.drwork.agent.workspace.GitConfig;
import com.drwork.agent.workspace.WorkspaceAccess;
import com.drwork.agent.workspace.WorkspacePathResolver;
import com.drwork.agent.workspace.WorkspaceProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.drwork.agent.workspace.git.GitTestSupport.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** worktree-finish 测试夹具：真实 git 仓库/worktree + mock 仓储与审计 + 真实服务。 */
final class WorktreeTestHarness {

    final GitConfig cfg = new GitConfig();
    final GitProcessRunner runner = new GitProcessRunner();
    final WorkspaceGitLocks locks = new WorkspaceGitLocks();
    final AuditService audit = mock(AuditService.class);
    final WorkspaceRepository workspaceRepo = mock(WorkspaceRepository.class);
    final SessionWorktreeRepository wtRepo = mock(SessionWorktreeRepository.class);
    final SessionRepository sessionRepo = mock(SessionRepository.class);
    final WorkspacePathResolver resolver = new WorkspacePathResolver(new WorkspaceProperties());
    final WorkspaceWorktreeInspectService inspect;
    final WorkspaceWorktreeFinishService finish;

    final Map<String, WorkspaceEntity> workspaces = new HashMap<>();
    final Map<String, SessionWorktreeEntity> rowsBySession = new HashMap<>();
    final List<SessionWorktreeEntity> rows = new ArrayList<>();

    WorktreeTestHarness() {
        cfg.setEnabled(true);
        cfg.setStatusTimeoutSeconds(10);
        cfg.setCheckoutTimeoutSeconds(30);
        cfg.setWorktreeTimeoutSeconds(120);
        cfg.setMaxStatusFiles(200);
        inspect = new WorkspaceWorktreeInspectService(cfg, runner, workspaceRepo, wtRepo, resolver);
        finish = new WorkspaceWorktreeFinishService(cfg, runner, locks, wtRepo, sessionRepo, audit, inspect);
        when(workspaceRepo.findById(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(workspaces.get(inv.getArgument(0))));
        when(wtRepo.findBySessionId(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(rowsBySession.get(inv.getArgument(0))));
        when(wtRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(wtRepo.findByParentWorkspaceIdAndStatusNot(anyString(), anyString()))
                .thenAnswer(inv -> rows.stream()
                        .filter(r -> inv.getArgument(0).equals(r.getParentWorkspaceId())
                                && !inv.getArgument(1).equals(statusOf(r)))
                        .toList());
    }

    static String statusOf(SessionWorktreeEntity row) {
        return row.getStatus() == null || row.getStatus().isBlank()
                ? SessionWorktreeEntity.STATUS_ACTIVE : row.getStatus();
    }

    /** 基础仓库：a.txt / d.txt / .gitignore(ignored.log) 各一次提交 */
    static Path newBaseRepo(Path temp) throws IOException {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "line1\nline2\n", "init");
        commit(repo, "d.txt", "bye\n", "d");
        commit(repo, ".gitignore", "ignored.log\n", "ignore");
        return repo;
    }

    static final class Fixture {
        Path repo;
        Path wt;
        WorkspaceEntity parent;
        WorkspaceEntity internal;
        SessionWorktreeEntity row;
    }

    Fixture parent(Path repo, String parentId) {
        WorkspaceEntity p = workspaces.get(parentId);
        if (p == null) {
            p = new WorkspaceEntity();
            p.setId(parentId);
            p.setUserId("u1");
            p.setName("demo");
            p.setRootPath(repo.toAbsolutePath().normalize().toString());
            p.setAccessLevel(WorkspaceAccess.WRITE);
            p.setExecEnabled(true);
            p.setExecRequireApproval(false);
            workspaces.put(parentId, p);
        }
        Fixture f = new Fixture();
        f.repo = repo;
        f.parent = p;
        return f;
    }

    Fixture addWorktree(Path repo, String parentId, String sessionId, String baseBranch, String suffix) throws Exception {
        Fixture f = parent(repo, parentId);
        Path wt = repo.getParent().resolve("wt_" + sessionId + "_" + suffix);
        String branch = "drwork/" + WorkspaceWorktreeService.sanitizeBranchPart(baseBranch) + "-" + suffix;
        git(repo, "worktree", "add", "-b", branch, wt.toString(), baseBranch);
        String baseCommit = git(repo, "rev-parse", "refs/heads/" + baseBranch).trim();
        WorkspaceEntity internal = new WorkspaceEntity();
        internal.setId("ws_wt_" + sessionId + "_" + suffix);
        internal.setParentWorkspaceId(parentId);
        internal.setUserId("u1");
        internal.setName("demo · " + branch);
        internal.setRootPath(wt.toRealPath().toString());
        internal.setAccessLevel(WorkspaceAccess.WRITE);
        internal.setExecEnabled(true);
        internal.setExecRequireApproval(false);
        workspaces.put(internal.getId(), internal);

        SessionWorktreeEntity row = new SessionWorktreeEntity();
        row.setId("wt_" + sessionId + "_" + suffix);
        row.setSessionId(sessionId);
        row.setParentWorkspaceId(parentId);
        row.setWorktreeWorkspaceId(internal.getId());
        row.setPath(wt.toRealPath().toString());
        row.setBranch(branch);
        row.setBaseType("local");
        row.setBaseBranch(baseBranch);
        row.setBaseCommit(baseCommit);
        row.setStatus(SessionWorktreeEntity.STATUS_ACTIVE);
        row.setCreatedAt(LocalDateTime.now());
        row.setUpdatedAt(LocalDateTime.now());
        rowsBySession.put(sessionId, row);
        rows.add(row);

        f.wt = wt;
        f.internal = internal;
        f.row = row;
        return f;
    }

    void removeFromIndex(String sessionId) {
        SessionWorktreeEntity row = rowsBySession.remove(sessionId);
        if (row != null) rows.remove(row);
    }
}
