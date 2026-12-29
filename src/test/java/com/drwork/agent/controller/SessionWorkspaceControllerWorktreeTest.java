package com.drwork.agent.controller;

import com.drwork.agent.agent.AgentOrchestrator;
import com.drwork.agent.agent.session.SessionManager;
import com.drwork.agent.auth.ownership.AuthContext;
import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.common.util.SseKeepAlive;
import com.drwork.agent.entity.SessionEntity;
import com.drwork.agent.repository.SessionRepository;
import com.drwork.agent.workspace.ArtifactRegistryService;
import com.drwork.agent.workspace.ExecApprovalRequestService;
import com.drwork.agent.workspace.ExecOutputService;
import com.drwork.agent.workspace.FileVersionService;
import com.drwork.agent.workspace.SessionRewindService;
import com.drwork.agent.workspace.WorkspaceArtifactService;
import com.drwork.agent.workspace.WorkspaceChangeService;
import com.drwork.agent.workspace.WorkspacePathResolver;
import com.drwork.agent.workspace.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** V4.2: Worktree 任务会话的空间创建后锁定，绑定/解绑一律 409。 */
class SessionWorkspaceControllerWorktreeTest {

    private SessionRepository sessionRepository;
    private SessionManager sessionManager;
    private SessionWorkspaceController controller;

    @BeforeEach
    void setUp() {
        sessionRepository = mock(SessionRepository.class);
        sessionManager = mock(SessionManager.class);
        OwnershipGuard guard = mock(OwnershipGuard.class);
        when(guard.currentContext()).thenReturn(Mono.just(new AuthContext("u1", false, true)));
        SessionEntity s = new SessionEntity();
        s.setId("s1");
        s.setUserId("u1");
        s.setMode("agent");
        s.setWorkspaceId("ws_wt_1");
        when(sessionRepository.findById("s1")).thenReturn(Optional.of(s));
        when(sessionManager.isWorktreeSession("s1")).thenReturn(true);

        controller = new SessionWorkspaceController(
                sessionRepository,
                sessionManager,
                mock(WorkspaceService.class),
                mock(SessionRewindService.class),
                mock(WorkspaceChangeService.class),
                mock(FileVersionService.class),
                mock(WorkspacePathResolver.class),
                mock(WorkspaceArtifactService.class),
                mock(ArtifactRegistryService.class),
                mock(ExecOutputService.class),
                mock(ExecApprovalRequestService.class),
                mock(AgentOrchestrator.class),
                mock(com.drwork.agent.agent.subagent.SubagentRunService.class),
                guard,
                mock(SseKeepAlive.class));
    }

    @Test
    void worktree会话禁止改绑空间() {
        StepVerifier.create(controller.bind("s1", Map.of("workspaceId", "ws_parent")))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 409)
                .verify();
        verify(sessionManager, never()).bindWorkspace(anyString(), anyString());
    }

    @Test
    void worktree会话禁止解绑空间() {
        StepVerifier.create(controller.unbind("s1"))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 409)
                .verify();
        verify(sessionManager, never()).bindWorkspace(anyString(), any());
    }
}
