package com.drwork.agent.controller;

import com.drwork.agent.auth.ownership.AuthContext;
import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.SessionEntity;
import com.drwork.agent.repository.SessionRepository;
import com.drwork.agent.workspace.git.WorkspaceWorktreeFinishService;
import com.drwork.agent.workspace.git.WorktreeDtos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** worktree-finish 会话端点：开关 503、归属 404、非 worktree 404、参数透传。 */
class SessionWorktreeControllerTest {

    private SessionRepository sessionRepository;
    private WorkspaceWorktreeFinishService finishService;
    private OwnershipGuard guard;
    private SessionWorktreeController controller;

    @BeforeEach
    void setUp() {
        sessionRepository = mock(SessionRepository.class);
        finishService = mock(WorkspaceWorktreeFinishService.class);
        guard = mock(OwnershipGuard.class);
        when(guard.currentContext()).thenReturn(Mono.just(new AuthContext("u1", false, true)));
        SessionEntity s = new SessionEntity();
        s.setId("s1");
        s.setUserId("u1");
        s.setMode("agent");
        when(sessionRepository.findById("s1")).thenReturn(Optional.of(s));
        controller = new SessionWorktreeController(sessionRepository, finishService, guard);
    }

    private WorktreeDtos.DetailView detail() {
        return new WorktreeDtos.DetailView("s1", "active", "drwork/main-abcd1234", "local", null,
                "main", "abc", "/data/wt", null, null, false, 0, 0, 0, 0, 0, 0, false,
                true, null, true, null);
    }

    @Test
    void 详情端点透传并包装Result() {
        when(finishService.detail("s1", "u1")).thenReturn(detail());
        StepVerifier.create(controller.detail("s1"))
                .assertNext(r -> {
                    assertEquals(200, r.getCode());
                    assertEquals("drwork/main-abcd1234", r.getData().branch());
                })
                .verifyComplete();
        verify(finishService).requireEnabled();
        verify(finishService).detail("s1", "u1");
    }

    @Test
    void 开关关闭返回503且不查会话() {
        doThrow(new BusinessException(503, "分支开发模式未启用(agent.workspace.git.enabled=false)"))
                .when(finishService).requireEnabled();
        StepVerifier.create(controller.detail("s1"))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 503)
                .verify();
        verify(sessionRepository, never()).findById(anyString());
    }

    @Test
    void 越权会话返回404() {
        SessionEntity other = new SessionEntity();
        other.setId("s1");
        other.setUserId("u2");
        when(sessionRepository.findById("s1")).thenReturn(Optional.of(other));
        StepVerifier.create(controller.changes("s1"))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 404)
                .verify();
        verify(finishService, never()).changes(anyString());
    }

    @Test
    void 非Worktree会话由服务返回404() {
        when(finishService.detail("s1", "u1"))
                .thenThrow(new BusinessException(404, "该会话不是 Worktree 任务"));
        StepVerifier.create(controller.detail("s1"))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 404)
                .verify();
    }

    @Test
    void 改动与diff端点透传() {
        when(finishService.changes("s1")).thenReturn(new WorktreeDtos.ChangesView(0, false, List.of()));
        when(finishService.diff("s1", "a.txt")).thenReturn(new WorktreeDtos.DiffView(
                "a.txt", List.of(), 1, 0, false, false, false, null));
        StepVerifier.create(controller.changes("s1"))
                .assertNext(r -> assertEquals(0, r.getData().fileCount()))
                .verifyComplete();
        StepVerifier.create(controller.diff("s1", "a.txt"))
                .assertNext(r -> assertEquals("a.txt", r.getData().path()))
                .verifyComplete();
        verify(finishService).diff("s1", "a.txt");
    }

    @Test
    void 写端点透传请求体与当前用户ID() {
        when(finishService.commit(eq("s1"), any(), eq("u1"))).thenReturn(detail());
        when(finishService.merge("s1", "u1")).thenReturn(detail());
        when(finishService.cleanup(eq("s1"), anyBoolean(), eq("u1")))
                .thenReturn(new WorktreeDtos.CleanupResult(true, null, "cleaned"));

        WorktreeDtos.CommitCommand cmd = new WorktreeDtos.CommitCommand("wip", List.of("a.txt"));
        StepVerifier.create(controller.commit("s1", cmd))
                .assertNext(r -> assertEquals("active", r.getData().status()))
                .verifyComplete();
        StepVerifier.create(controller.merge("s1"))
                .assertNext(r -> assertEquals("active", r.getData().status()))
                .verifyComplete();
        StepVerifier.create(controller.cleanup("s1", new WorktreeDtos.CleanupCommand(true)))
                .assertNext(r -> assertEquals("cleaned", r.getData().status()))
                .verifyComplete();
        StepVerifier.create(controller.cleanup("s1", null))
                .assertNext(r -> assertNull(r.getData().skippedReason()))
                .verifyComplete();

        verify(finishService).commit("s1", cmd, "u1");
        verify(finishService).merge("s1", "u1");
        verify(finishService).cleanup("s1", true, "u1");
        verify(finishService).cleanup("s1", false, "u1");
    }
}
