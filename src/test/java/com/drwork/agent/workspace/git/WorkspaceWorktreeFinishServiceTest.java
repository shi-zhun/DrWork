package com.drwork.agent.workspace.git;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.workspace.git.WorktreeDtos.CommitCommand;
import com.drwork.agent.workspace.git.WorktreeDtos.DetailView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.drwork.agent.workspace.git.GitTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** worktree-finish 写：提交与合并回基础分支（含前置条件与冲突自动中止）。 */
class WorkspaceWorktreeFinishServiceTest {

    @TempDir
    Path temp;

    private WorktreeTestHarness h;
    private WorktreeTestHarness.Fixture f;

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(available(), "本机未安装 git，跳过 Worktree 收尾测试");
        h = new WorktreeTestHarness();
        Path repo = WorktreeTestHarness.newBaseRepo(temp);
        f = h.addWorktree(repo, "ws_parent", "sess_1", "main", "abcd1234");
    }

    @Test
    void 提交全量与指定文件并校验参数() throws Exception {
        Files.writeString(f.wt.resolve("a.txt"), "changed\n");
        Files.writeString(f.wt.resolve("b.txt"), "new\n");
        DetailView d = h.finish.commit("sess_1", new CommitCommand("wip", null), "u1");
        assertFalse(d.dirty());
        assertEquals(1, d.commitCount());
        assertFalse(d.cleanable());
        assertEquals("任务分支有未推送的提交", d.skipReason());
        assertEquals("wip", git(f.wt, "log", "-1", "--pretty=%s").trim());

        Files.writeString(f.wt.resolve("a.txt"), "again\n");
        Files.writeString(f.wt.resolve("b.txt"), "new2\n");
        DetailView partial = h.finish.commit("sess_1",
                new CommitCommand("only a", List.of("a.txt")), "u1");
        assertEquals(2, partial.commitCount());
        assertTrue(partial.dirty());
        String files = git(f.wt, "show", "--name-only", "--pretty=format:", "HEAD");
        assertTrue(files.contains("a.txt"));
        assertFalse(files.contains("b.txt"));
        assertEquals("new2", Files.readString(f.wt.resolve("b.txt")).trim());

        assertEquals(400, assertThrows(BusinessException.class,
                () -> h.finish.commit("sess_1", new CommitCommand("  ", null), "u1")).getCode());
        for (List<String> bad : List.of(List.of("../x"), List.of(".git/config"), List.of("/abs"),
                List.of("C:/abs"), List.of("a/../b"))) {
            assertEquals(400, assertThrows(BusinessException.class,
                    () -> h.finish.commit("sess_1", new CommitCommand("m", bad), "u1")).getCode());
        }

        // 提交剩余改动后，再提交应报"没有可提交的改动"且保持工作区干净
        h.finish.commit("sess_1", new CommitCommand("rest", null), "u1");
        BusinessException nothing = assertThrows(BusinessException.class,
                () -> h.finish.commit("sess_1", new CommitCommand("x", null), "u1"));
        assertEquals(400, nothing.getCode());
        assertTrue(nothing.getMessage().contains("没有可提交的改动"));
        assertTrue(git(f.wt, "status", "--porcelain").trim().isEmpty());

        verify(h.audit, atLeastOnce()).record(eq("workspace_worktree_commit"), eq("workspace"),
                eq("ws_parent"), any(), eq("u1"));
    }

    @Test
    void 合并成功后父空间基础分支前进并置为merged() throws Exception {
        commit(f.wt, "a.txt", "merged-change\n", "task change");
        DetailView d = h.finish.merge("sess_1", "u1");
        assertEquals("merged", d.status());
        assertNotNull(d.mergedAt());
        assertFalse(d.canMerge());
        assertTrue(d.mergeBlockReason().contains("已合并"));
        assertTrue(git(f.repo, "log", "-1", "--pretty=%s", "main").startsWith("merge:"));
        assertTrue(git(f.repo, "show", "main:a.txt").contains("merged-change"));
        assertEquals("merged", h.rowsBySession.get("sess_1").getStatus());
        verify(h.audit).record(eq("workspace_worktree_merge"), eq("workspace"), eq("ws_parent"), any(), eq("u1"));

        assertEquals(409, assertThrows(BusinessException.class,
                () -> h.finish.merge("sess_1", "u1")).getCode());
    }

    @Test
    void 合并前置条件不满足时409且不改仓库() throws Exception {
        Files.writeString(f.wt.resolve("a.txt"), "dirty\n");
        BusinessException dirtyWt = assertThrows(BusinessException.class,
                () -> h.finish.merge("sess_1", "u1"));
        assertEquals(409, dirtyWt.getCode());
        assertTrue(dirtyWt.getMessage().contains("Worktree 有未提交的改动"));
        Files.writeString(f.wt.resolve("a.txt"), "line1\nline2\n");

        Files.writeString(f.repo.resolve("dirty.txt"), "x");
        BusinessException dirtyParent = assertThrows(BusinessException.class,
                () -> h.finish.merge("sess_1", "u1"));
        assertEquals(409, dirtyParent.getCode());
        assertTrue(dirtyParent.getMessage().contains("空间有未提交改动"));
        Files.delete(f.repo.resolve("dirty.txt"));

        git(f.repo, "checkout", "-b", "other");
        BusinessException otherBranch = assertThrows(BusinessException.class,
                () -> h.finish.merge("sess_1", "u1"));
        assertEquals(409, otherBranch.getCode());
        assertTrue(otherBranch.getMessage().contains("切换到基础分支"));
        git(f.repo, "checkout", "main");

        String originalBase = f.row.getBaseBranch();
        f.row.setBaseBranch("develop");
        BusinessException noBase = assertThrows(BusinessException.class,
                () -> h.finish.merge("sess_1", "u1"));
        assertEquals(409, noBase.getCode());
        assertTrue(noBase.getMessage().contains("本地不存在基础分支"));
        f.row.setBaseBranch(originalBase);

        assertEquals("active", h.rowsBySession.get("sess_1").getStatus());
        assertNotEquals(0, run(f.repo, "rev-parse", "--verify", "--quiet", "MERGE_HEAD").code());
    }

    @Test
    void 合并冲突自动中止并恢复父空间() throws Exception {
        commit(f.wt, "a.txt", "line1\ntask\n", "task change");
        Files.writeString(f.repo.resolve("a.txt"), "line1\nmain-change\n");
        git(f.repo, "add", "a.txt");
        git(f.repo, "commit", "-m", "main change");
        String parentHead = git(f.repo, "rev-parse", "HEAD").trim();

        BusinessException e = assertThrows(BusinessException.class,
                () -> h.finish.merge("sess_1", "u1"));
        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("冲突"), e.getMessage());
        assertTrue(e.getMessage().contains("a.txt"), e.getMessage());
        assertEquals("main", branch(f.repo));
        assertEquals(parentHead, git(f.repo, "rev-parse", "HEAD").trim());
        assertTrue(git(f.repo, "status", "--porcelain").trim().isEmpty());
        assertNotEquals(0, run(f.repo, "rev-parse", "--verify", "--quiet", "MERGE_HEAD").code());
        assertEquals("line1\ntask\n", Files.readString(f.wt.resolve("a.txt")).replace("\r\n", "\n"));
        assertEquals("active", h.rowsBySession.get("sess_1").getStatus());
        verify(h.audit, never()).record(eq("workspace_worktree_merge"), any(), any(), any(), any());
    }
}
