package com.drwork.agent.workspace.git;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.workspace.git.WorktreeDtos.ChangeItem;
import com.drwork.agent.workspace.git.WorktreeDtos.ChangesView;
import com.drwork.agent.workspace.git.WorktreeDtos.DetailView;
import com.drwork.agent.workspace.git.WorktreeDtos.DiffView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

import static com.drwork.agent.workspace.git.GitTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** worktree-finish 只读部分：详情、改动清单、diff 与路径/二进制/超大处理。 */
class WorkspaceWorktreeInspectTest {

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
    void 详情与改动清单包含已提交未提交未跟踪() throws Exception {
        // 任务分支提交一个 c.txt
        commit(f.wt, "c.txt", "c1\nc2\n", "add c");
        // 未提交：改 a.txt、删 d.txt；未跟踪 b.txt；被忽略的 ignored.log 不应出现
        Files.writeString(f.wt.resolve("a.txt"), "line1\nLINE2\n");
        Files.delete(f.wt.resolve("d.txt"));
        Files.writeString(f.wt.resolve("b.txt"), "x\ny\n");
        Files.writeString(f.wt.resolve("ignored.log"), "ignored");

        DetailView d = h.inspect.detail("sess_1", "u1");
        assertEquals("active", d.status());
        assertEquals(f.row.getBranch(), d.branch());
        assertEquals("main", d.baseBranch());
        assertTrue(d.dirty());
        assertEquals(2, d.unstaged());
        assertEquals(1, d.untracked());
        assertEquals(0, d.staged());
        assertEquals(1, d.commitCount());
        assertEquals(4, d.changedFiles());
        assertFalse(d.changedFilesTruncated());
        assertFalse(d.cleanable());
        assertEquals("有未提交改动", d.skipReason());
        assertFalse(d.canMerge());
        assertTrue(d.mergeBlockReason().contains("未提交"));

        ChangesView c = h.inspect.changes("sess_1");
        assertEquals(4, c.fileCount());
        assertFalse(c.truncated());
        Map<String, ChangeItem> byPath = c.files().stream().collect(Collectors.toMap(ChangeItem::path, x -> x));
        assertEquals("modified", byPath.get("a.txt").changeType());
        assertEquals("added", byPath.get("c.txt").changeType());
        assertEquals("deleted", byPath.get("d.txt").changeType());
        assertEquals("added", byPath.get("b.txt").changeType());
        assertTrue(byPath.get("b.txt").untracked());
        assertEquals(2, byPath.get("b.txt").added());
        assertEquals(2, byPath.get("c.txt").added());
        assertEquals(1, byPath.get("d.txt").removed());
        assertFalse(byPath.containsKey("ignored.log"));
    }

    @Test
    void 改动清单按上限截断() throws Exception {
        h.cfg.setMaxStatusFiles(1);
        Files.writeString(f.wt.resolve("a.txt"), "changed\n");
        Files.writeString(f.wt.resolve("b.txt"), "b\n");
        ChangesView c = h.inspect.changes("sess_1");
        assertEquals(2, c.fileCount());
        assertTrue(c.truncated());
        assertEquals(1, c.files().size());
    }

    @Test
    void diff返回行级差异并支持未跟踪与已删除文件() throws Exception {
        Files.writeString(f.wt.resolve("a.txt"), "line1\nLINE2\nline3\n");
        DiffView modified = h.inspect.diff("sess_1", "a.txt");
        assertEquals("a.txt", modified.path());
        assertFalse(modified.binary());
        assertFalse(modified.lines().isEmpty());
        assertTrue(modified.added() >= 1 && modified.removed() >= 1);

        Files.writeString(f.wt.resolve("new.txt"), "hello\nworld\n");
        DiffView added = h.inspect.diff("sess_1", "new.txt");
        assertEquals(2, added.added());
        assertEquals(0, added.removed());

        Files.delete(f.wt.resolve("d.txt"));
        DiffView deleted = h.inspect.diff("sess_1", "d.txt");
        assertEquals(0, deleted.added());
        assertEquals(1, deleted.removed());
    }

    @Test
    void diff拒绝越界与git内部路径() {
        assertEquals(403, assertThrows(BusinessException.class,
                () -> h.inspect.diff("sess_1", "../x.txt")).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> h.inspect.diff("sess_1", "/abs.txt")).getCode());
        BusinessException git = assertThrows(BusinessException.class,
                () -> h.inspect.diff("sess_1", ".git/config"));
        assertEquals(403, git.getCode());
        assertEquals(400, assertThrows(BusinessException.class,
                () -> h.inspect.diff("sess_1", "  ")).getCode());
    }

    @Test
    void diff二进制与超大文件不伪造内容() throws Exception {
        Files.write(f.wt.resolve("bin.dat"), new byte[]{1, 2, 0, 3, 4});
        DiffView bin = h.inspect.diff("sess_1", "bin.dat");
        assertTrue(bin.binary());
        assertTrue(bin.lines().isEmpty());
        assertNotNull(bin.note());

        Files.writeString(f.wt.resolve("big.txt"), "a".repeat(2 * 1024 * 1024 + 10));
        DiffView big = h.inspect.diff("sess_1", "big.txt");
        assertTrue(big.truncated());
        assertTrue(big.lines().isEmpty());
        assertNotNull(big.note());
    }

    @Test
    void 非Worktree会话与cleaned状态的读取边界() {
        BusinessException notWt = assertThrows(BusinessException.class,
                () -> h.inspect.detail("nope", "u1"));
        assertEquals(404, notWt.getCode());
        assertEquals("该会话不是 Worktree 任务", notWt.getMessage());

        f.row.setStatus("cleaned");
        DetailView d = h.inspect.detail("sess_1", "u1");
        assertEquals("cleaned", d.status());
        assertFalse(d.dirty());
        assertEquals(0, d.changedFiles());
        assertFalse(d.cleanable());
        assertEquals("Worktree 已清理", d.skipReason());
        assertFalse(d.canMerge());
        assertEquals(409, assertThrows(BusinessException.class, () -> h.inspect.changes("sess_1")).getCode());
        assertEquals(409, assertThrows(BusinessException.class, () -> h.inspect.diff("sess_1", "a.txt")).getCode());
    }

    @Test
    void 合并前置条件在详情中可见() throws Exception {
        // 干净 worktree + 父空间在 main 且干净 → 可合并
        DetailView ok = h.inspect.detail("sess_1", "u1");
        assertTrue(ok.canMerge(), ok.mergeBlockReason());
        assertNull(ok.mergeBlockReason());

        // 父空间有未提交改动 → 不可合并
        Files.writeString(f.repo.resolve("dirty.txt"), "x");
        DetailView dirtyParent = h.inspect.detail("sess_1", "u1");
        assertFalse(dirtyParent.canMerge());
        assertTrue(dirtyParent.mergeBlockReason().contains("空间有未提交改动"));
        Files.delete(f.repo.resolve("dirty.txt"));

        // 父空间不在基础分支 → 不可合并
        git(f.repo, "checkout", "-b", "other");
        DetailView otherBranch = h.inspect.detail("sess_1", "u1");
        assertFalse(otherBranch.canMerge());
        assertTrue(otherBranch.mergeBlockReason().contains("切换到基础分支"));
    }
}
