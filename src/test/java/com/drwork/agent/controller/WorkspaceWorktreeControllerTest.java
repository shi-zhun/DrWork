package com.drwork.agent.controller;

import com.drwork.agent.auth.ownership.AuthContext;
import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SessionDTO;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.workspace.WorkspaceService;
import com.drwork.agent.workspace.git.WorkspaceWorktreeService;
import com.drwork.agent.workspace.git.WorktreeDtos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** worktree-task 控制器：开关 503、归属 404、参数透传与 Result 包装。 */
class WorkspaceWorktreeControllerTest {

    private WorkspaceWorktreeService worktreeService;
    private com.drwork.agent.workspace.git.WorkspaceWorktreeFinishService finishService;
    private WorkspaceService workspaceService;
    private OwnershipGuard guard;
    private WorkspaceWorktreeController controller;
    private WorkspaceEntity ws;

    @BeforeEach
    void setUp() {
        worktreeService = mock(WorkspaceWorktreeService.class);
        finishService = mock(com.drwork.agent.workspace.git.WorkspaceWorktreeFinishService.class);
        workspaceService = mock(WorkspaceService.class);
        guard = mock(OwnershipGuard.class);
        when(guard.currentContext()).thenReturn(Mono.just(new AuthContext("u1", false, true)));
        ws = new WorkspaceEntity();
        ws.setId("ws_1");
        ws.setUserId("u1");
        ws.setRootPath("/tmp/ws");
        when(workspaceService.requireOwned(eq("ws_1"), anyString(), anyBoolean())).thenReturn(ws);
        controller = new WorkspaceWorktreeController(worktreeService, finishService, workspaceService, guard);
    }

    @Test
    void 创建端点透传请求并包装Result() {
        WorktreeDtos.CreateWorktreeCommand cmd = new WorktreeDtos.CreateWorktreeCommand(
                "local", "main", null, null, null);
        SessionDTO dto = new SessionDTO();
        dto.setId("sess_1");
        dto.setWorkspaceId("ws_wt_1");
        dto.setWorktree(new WorktreeDtos.WorktreeView("wt_1", "ws_1", "ws_wt_1", "drwork/main-abcd1234",
                "local", null, "main", "abc", "/data/worktrees/ws_1/wt_1", LocalDateTime.now(),
                "active", null, null));
        when(worktreeService.create(ws, cmd, "u1")).thenReturn(dto);

        StepVerifier.create(controller.create("ws_1", cmd))
                .assertNext(r -> {
                    assertEquals(200, r.getCode());
                    assertEquals("sess_1", r.getData().getId());
                    assertNotNull(r.getData().getWorktree());
                    assertEquals("drwork/main-abcd1234", r.getData().getWorktree().branch());
                })
                .verifyComplete();
        verify(worktreeService).requireEnabled();
        verify(workspaceService).requireOwned("ws_1", "u1", false);
        verify(worktreeService).create(ws, cmd, "u1");
    }

    @Test
    void 开关关闭返回503且不查归属() {
        doThrow(new BusinessException(503, "分支开发模式未启用(agent.workspace.git.enabled=false)"))
                .when(worktreeService).requireEnabled();

        StepVerifier.create(controller.create("ws_1", new WorktreeDtos.CreateWorktreeCommand("local", "main", null, null, null)))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 503)
                .verify();
        verify(workspaceService, never()).requireOwned(anyString(), anyString(), anyBoolean());
        verify(worktreeService, never()).create(any(), any(), any());
    }

    @Test
    void 越权或不存在返回404() {
        when(workspaceService.requireOwned(eq("ws_1"), anyString(), anyBoolean()))
                .thenThrow(new BusinessException(404, "工作区不存在: ws_1"));

        StepVerifier.create(controller.create("ws_1", new WorktreeDtos.CreateWorktreeCommand("local", "main", null, null, null)))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 404)
                .verify();
        verify(worktreeService, never()).create(any(), any(), any());
    }

    @Test
    void 清理候选端点透传days并校验归属() {
        WorktreeDtos.CandidatesView view = new WorktreeDtos.CandidatesView(java.util.List.of(), 0);
        when(finishService.candidates("ws_1", 7)).thenReturn(view);

        StepVerifier.create(controller.cleanupCandidates("ws_1", 7))
                .assertNext(r -> assertEquals(0, r.getData().total()))
                .verifyComplete();
        verify(finishService).requireEnabled();
        verify(workspaceService).requireOwned("ws_1", "u1", false);
        verify(finishService).candidates("ws_1", 7);
    }

    @Test
    void 清理候选开关关闭返回503() {
        doThrow(new BusinessException(503, "分支开发模式未启用(agent.workspace.git.enabled=false)"))
                .when(finishService).requireEnabled();
        StepVerifier.create(controller.cleanupCandidates("ws_1", null))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 503)
                .verify();
        verify(workspaceService, never()).requireOwned(anyString(), anyString(), anyBoolean());
    }

    @Test
    void 批量清理端点透传sessionIds并返回汇总() {
        WorktreeDtos.BatchCleanupResult res = new WorktreeDtos.BatchCleanupResult(1,
                java.util.List.of(new WorktreeDtos.CleanupItem("s1", true, null)));
        when(finishService.batchCleanup("ws_1", java.util.List.of("s1", "s2"), "u1")).thenReturn(res);

        StepVerifier.create(controller.cleanup("ws_1",
                        new WorktreeDtos.CleanupBatchCommand(java.util.List.of("s1", "s2"))))
                .assertNext(r -> {
                    assertEquals(1, r.getData().cleaned());
                    assertEquals("s1", r.getData().items().get(0).sessionId());
                })
                .verifyComplete();
        verify(finishService).requireEnabled();
        verify(workspaceService).requireOwned("ws_1", "u1", false);
        verify(finishService).batchCleanup("ws_1", java.util.List.of("s1", "s2"), "u1");
    }
}
