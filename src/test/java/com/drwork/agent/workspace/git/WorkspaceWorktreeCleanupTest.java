package com.drwork.agent.workspace.git;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.SessionEntity;
import com.drwork.agent.entity.SessionWorktreeEntity;
import com.drwork.agent.workspace.git.WorktreeDtos.BatchCleanupResult;
import com.drwork.agent.workspace.git.WorktreeDtos.CandidatesView;
import com.drwork.agent.workspace.git.WorktreeDtos.CleanupCandidate;
import com.drwork.agent.workspace.git.WorktreeDtos.CleanupResult;
import com.drwork.agent.workspace.git.WorktreeDtos.DetailView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.drwork.agent.workspace.git.GitTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** worktree-finish 清理：安全判定、强制清理、已推送/已合并可清理、候选过滤与批量清理。 */
class WorkspaceWorktreeCleanupTest {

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
    void 未提交默认拦截_强制清理后保留会话与元数据() throws Exception {
        Files.writeString(f.wt.resolve("a.txt"), "dirty\n");
        BusinessException blocked = assertThrows(BusinessException.class,
                () -> h.finish.cleanup("sess_1", false, "u1"));
        assertEquals(409, blocked.getCode());
        assertTrue(blocked.getMessage().contains("有未提交改动"), blocked.getMessage());
        assertTrue(Files.exists(f.wt));
        assertEquals("active", f.row.getStatus());

        CleanupResult r = h.finish.cleanup("sess_1", true, "u1");
        assertTrue(r.cleaned());
        assertEquals("cleaned", r.status());
        assertFalse(Files.exists(f.wt));
        assertTrue(git(f.repo, "branch", "--list", "drwork/*").trim().isEmpty());
        assertEquals("cleaned", f.row.getStatus());
        assertNotNull(f.row.getCleanedAt());
        // 清理保留会话/内部空间/元数据
        assertTrue(h.workspaces.containsKey(f.internal.getId()));

        DetailView d = h.finish.detail("sess_1", "u1");
        assertEquals("cleaned", d.status());
        assertFalse(d.cleanable());
        assertEquals(409, assertThrows(BusinessException.class, () -> h.finish.changes("sess_1")).getCode());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> h.finish.diff("sess_1", "a.txt")).getCode());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> h.finish.commit("sess_1", new WorktreeDtos.CommitCommand("x", null), "u1")).getCode());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> h.finish.merge("sess_1", "u1")).getCode());

        CleanupResult again = h.finish.cleanup("sess_1", false, "u1");
        assertTrue(again.cleaned());
        verify(h.audit, atLeastOnce()).record(eq("workspace_worktree_cleanup"), eq("workspace"),
                eq("ws_parent"), any(), eq("u1"));
    }

    @Test
    void 未推送提交默认拦截_推送后可清理() throws Exception {
        commit(f.wt, "a.txt", "x\n", "task");
        BusinessException unpushed = assertThrows(BusinessException.class,
                () -> h.finish.cleanup("sess_1", false, "u1"));
        assertEquals(409, unpushed.getCode());
        assertTrue(unpushed.getMessage().contains("未推送的提交"), unpushed.getMessage());

        Path bare = newBareRemote(temp);
        git(f.repo, "remote", "add", "origin", bare.toString());
        git(f.repo, "push", "origin", "main");
        git(f.wt, "push", "-u", "origin", f.row.getBranch());
        CleanupResult r = h.finish.cleanup("sess_1", false, "u1");
        assertTrue(r.cleaned());
        assertFalse(Files.exists(f.wt));
        assertTrue(git(f.repo, "branch", "--list", "drwork/*").trim().isEmpty());
        assertEquals("cleaned", f.row.getStatus());
    }

    @Test
    void 已合并任务可直接清理() throws Exception {
        commit(f.wt, "a.txt", "merged\n", "task");
        h.finish.merge("sess_1", "u1");
        assertEquals("merged", f.row.getStatus());
        CleanupResult r = h.finish.cleanup("sess_1", false, "u1");
        assertTrue(r.cleaned());
        assertFalse(Files.exists(f.wt));
        assertEquals("cleaned", f.row.getStatus());
    }

    @Test
    void 候选列表按天数过滤并带跳过原因与标题() throws Exception {
        // 追加测试会话：sess_2 脏且 10 天前创建；sess_3 有未推送提交；sess_other 属于别的空间；sess_done 已清理
        WorktreeTestHarness.Fixture f2 = h.addWorktree(f.repo, "ws_parent", "sess_2", "main", "dddd2222");
        Files.writeString(f2.wt.resolve("a.txt"), "dirty\n");
        f2.row.setCreatedAt(LocalDateTime.now().minusDays(10));
        WorktreeTestHarness.Fixture f3 = h.addWorktree(f.repo, "ws_parent", "sess_3", "main", "eeee3333");
        commit(f3.wt, "a.txt", "x\n", "task");
        h.addWorktree(f.repo, "ws_other", "sess_other", "main", "ffff4444");
        SessionWorktreeEntity done = new SessionWorktreeEntity();
        done.setId("wt_done");
        done.setSessionId("sess_done");
        done.setParentWorkspaceId("ws_parent");
        done.setWorktreeWorkspaceId("ws_wt_done");
        done.setPath(temp.resolve("gone").toString());
        done.setBranch("drwork/main-00000000");
        done.setBaseType("local");
        done.setBaseBranch("main");
        done.setBaseCommit("abc");
        done.setStatus(SessionWorktreeEntity.STATUS_CLEANED);
        done.setCreatedAt(LocalDateTime.now());
        h.rowsBySession.put("sess_done", done);
        h.rows.add(done);

        when(h.sessionRepo.findAllById(anyList())).thenReturn(List.of(
                session("sess_1", "任务一"), session("sess_2", "任务二"), session("sess_3", "任务三")));

        CandidatesView all = h.finish.candidates("ws_parent", null);
        assertEquals(3, all.total());
        assertEquals("sess_2", all.items().get(0).sessionId(), "按 createdAt 升序");
        Map<String, CleanupCandidate> byId = all.items().stream()
                .collect(Collectors.toMap(CleanupCandidate::sessionId, x -> x));
        assertTrue(byId.get("sess_1").cleanable());
        assertNull(byId.get("sess_1").skipReason());
        assertEquals("任务一", byId.get("sess_1").title());
        assertFalse(byId.get("sess_2").cleanable());
        assertTrue(byId.get("sess_2").dirty());
        assertEquals("有未提交改动", byId.get("sess_2").skipReason());
        assertEquals("任务分支有未推送的提交", byId.get("sess_3").skipReason());
        assertFalse(byId.containsKey("sess_done"));
        assertFalse(byId.containsKey("sess_other"));

        // days=7 表示只清理创建时间超过 7 天的任务：10 天前的 sess_2 入选，新建的 sess_1/sess_3 不入选
        CandidatesView old = h.finish.candidates("ws_parent", 7);
        assertEquals(1, old.total());
        assertEquals("sess_2", old.items().get(0).sessionId());
        assertEquals(400, assertThrows(BusinessException.class,
                () -> h.finish.candidates("ws_parent", 0)).getCode());
    }

    @Test
    void 批量清理只清安全项并汇总跳过原因() throws Exception {
        WorktreeTestHarness.Fixture f2 = h.addWorktree(f.repo, "ws_parent", "sess_2", "main", "dddd2222");
        Files.writeString(f2.wt.resolve("a.txt"), "dirty\n");
        h.addWorktree(f.repo, "ws_other", "sess_other", "main", "ffff4444");
        SessionWorktreeEntity done = new SessionWorktreeEntity();
        done.setId("wt_done");
        done.setSessionId("sess_done");
        done.setParentWorkspaceId("ws_parent");
        done.setWorktreeWorkspaceId("ws_wt_done");
        done.setPath(temp.resolve("gone").toString());
        done.setBranch("drwork/main-00000000");
        done.setBaseType("local");
        done.setBaseBranch("main");
        done.setBaseCommit("abc");
        done.setStatus(SessionWorktreeEntity.STATUS_CLEANED);
        done.setCreatedAt(LocalDateTime.now());
        h.rowsBySession.put("sess_done", done);
        h.rows.add(done);

        BatchCleanupResult res = h.finish.batchCleanup("ws_parent",
                List.of("sess_1", "sess_2", "sess_other", "sess_done", "unknown"), "u1");
        assertEquals(1, res.cleaned());
        Map<String, String> reasons = res.items().stream()
                .collect(Collectors.toMap(WorktreeDtos.CleanupItem::sessionId,
                        i -> i.cleaned() ? "OK" : i.skippedReason()));
        assertEquals("OK", reasons.get("sess_1"));
        assertEquals("有未提交改动", reasons.get("sess_2"));
        assertEquals("不属于该空间", reasons.get("sess_other"));
        assertEquals("Worktree 已清理", reasons.get("sess_done"));
        assertEquals("不属于该空间", reasons.get("unknown"));
        assertFalse(Files.exists(f.wt));
        assertTrue(Files.exists(f2.wt));
        assertEquals("cleaned", f.row.getStatus());
        assertEquals("active", f2.row.getStatus());
        verify(h.audit, times(1)).record(eq("workspace_worktree_cleanup"), eq("workspace"),
                eq("ws_parent"), any(), eq("u1"));

        assertEquals(400, assertThrows(BusinessException.class,
                () -> h.finish.batchCleanup("ws_parent", List.of(), "u1")).getCode());
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 201; i++) tooMany.add("s" + i);
        assertEquals(400, assertThrows(BusinessException.class,
                () -> h.finish.batchCleanup("ws_parent", tooMany, "u1")).getCode());
    }

    private static SessionEntity session(String id, String title) {
        SessionEntity s = new SessionEntity();
        s.setId(id);
        s.setTitle(title);
        return s;
    }
}
