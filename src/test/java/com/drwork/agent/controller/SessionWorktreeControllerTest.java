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

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * worktree-finish 会话端点：开关 503、归属 404、守卫接线与 cleanup 缺省参数。
 * <p>
 * 非 worktree 的 404 由 Service 判定（见 WorkspaceWorktreeFinishService 测试），控制器这里不重复造 mock 异常。
 */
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
    void 详情端点先验开关再用鉴权用户查详情() {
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
    void 清理端点缺省命令时force为false且透传鉴权用户() {
        when(finishService.cleanup(eq("s1"), anyBoolean(), eq("u1")))
                .thenReturn(new WorktreeDtos.CleanupResult(true, null, "cleaned"));

        StepVerifier.create(controller.cleanup("s1", null))
                .assertNext(r -> assertEquals("cleaned", r.getData().status()))
                .verifyComplete();
        verify(finishService).cleanup("s1", false, "u1");
    }
}
