package com.drwork.agent.controller;

import com.drwork.agent.agent.AgentOrchestrator;
import com.drwork.agent.agent.session.SessionManager;
import com.drwork.agent.auth.ownership.AuthContext;
import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.util.SseKeepAlive;
import com.drwork.agent.dto.ChatChunk;
import com.drwork.agent.entity.SessionEntity;
import com.drwork.agent.repository.SessionRepository;
import com.drwork.agent.workspace.ExecApprovalRequestService;
import com.drwork.agent.workspace.ExecOutputService;
import com.drwork.agent.workspace.FileVersionService;
import com.drwork.agent.workspace.SessionRewindService;
import com.drwork.agent.workspace.WorkspaceArtifactService;
import com.drwork.agent.workspace.WorkspaceChangeService;
import com.drwork.agent.workspace.WorkspacePathResolver;
import com.drwork.agent.workspace.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * resume 形态审批：拒绝即停止；还有未确认命令时允许也只执行本条，不续跑模型。
 * <p>这是「审批未批准或拒绝不能往下执行」的后端闸门测试。
 */
class SessionWorkspaceApprovalResumeTest {

    private static final String SID = "s1";
    private final ExecApprovalRequestService approvals = mock(ExecApprovalRequestService.class);
    private final AgentOrchestrator orchestrator = mock(AgentOrchestrator.class);
    private final SessionRepository sessionRepository = mock(SessionRepository.class);
    private SessionWorkspaceController controller;

    private static ExecApprovalRequestService.PendingView pendingView() {
        return new ExecApprovalRequestService.PendingView(
                2L, "call_2", "npm test", "D:/proj/demo", "hash2", 60, "now");
    }

    @BeforeEach
    void setUp() {
        OwnershipGuard guard = mock(OwnershipGuard.class);
        when(guard.currentContext()).thenReturn(Mono.just(new AuthContext("u1", false, true)));
        SessionEntity session = new SessionEntity();
        session.setId(SID);
        session.setUserId("u1");
        when(sessionRepository.findById(SID)).thenReturn(Optional.of(session));

        controller = new SessionWorkspaceController(
                sessionRepository,
                mock(SessionManager.class),
                mock(WorkspaceService.class),
                mock(SessionRewindService.class),
                mock(WorkspaceChangeService.class),
                mock(FileVersionService.class),
                mock(WorkspacePathResolver.class),
                mock(WorkspaceArtifactService.class),
                mock(com.drwork.agent.workspace.ArtifactRegistryService.class),
                mock(ExecOutputService.class),
                approvals,
                orchestrator,
                mock(com.drwork.agent.agent.subagent.SubagentRunService.class),
                guard,
                new SseKeepAlive(0));
    }

    private List<ChatChunk> resume(String decision) {
        return controller.resumeExecApproval(SID, 1L, Map.of("decision", decision))
                .map(ServerSentEvent::data)
                .collectList()
                .block();
    }

    @Test
    @DisplayName("拒绝: 只补拒绝结果并结束本轮，不调用模型续跑")
    void denyStopsTurn() {
        when(approvals.decide(eq(SID), eq(1L), eq("deny"), eq("u1"), eq(false)))
                .thenReturn(new ExecApprovalRequestService.Resumed("call_1", "用户拒绝执行", false));

        List<ChatChunk> chunks = resume("deny");

        assertTrue(chunks.stream().anyMatch(c -> "status".equals(c.getType())
                && c.getMessage() != null && c.getMessage().contains("本轮已停止")));
        assertEquals("done", chunks.get(chunks.size() - 1).getType());
        verify(orchestrator, never()).resumeChat(anyString(), anyString());
    }

    @Test
    @DisplayName("允许但还有其它待确认命令: 执行本条、不续跑模型，卡片继续等其余命令")
    void allowWithRemainingPendingDoesNotResume() {
        when(approvals.decide(eq(SID), eq(1L), eq("allow"), eq("u1"), eq(false)))
                .thenReturn(new ExecApprovalRequestService.Resumed("call_1", "命令执行成功", true));
        when(approvals.pending(SID)).thenReturn(
                new ExecApprovalRequestService.PendingList("resume", List.of(pendingView())));

        List<ChatChunk> chunks = resume("allow");

        assertTrue(chunks.stream().anyMatch(c -> "status".equals(c.getType())
                && c.getMessage() != null && c.getMessage().contains("还有待确认命令")));
        assertEquals("done", chunks.get(chunks.size() - 1).getType());
        verify(orchestrator, never()).resumeChat(anyString(), anyString());
    }

    @Test
    @DisplayName("允许且是最后一条待确认命令: 才进入模型续跑")
    void allowLastPendingResumes() {
        when(approvals.decide(eq(SID), eq(1L), eq("allow"), eq("u1"), eq(false)))
                .thenReturn(new ExecApprovalRequestService.Resumed("call_1", "命令执行成功", true));
        when(approvals.pending(SID)).thenReturn(
                new ExecApprovalRequestService.PendingList("resume", List.of()));
        when(orchestrator.resumeChat(SID, "u1")).thenReturn(Flux.just(
                ChatChunk.chunk("继续执行下一步"),
                ChatChunk.done(0, 0, 0, 0)));

        List<ChatChunk> chunks = resume("allow");

        verify(orchestrator).resumeChat(SID, "u1");
        assertTrue(chunks.stream().anyMatch(c -> "chunk".equals(c.getType())
                && c.getContent() != null && c.getContent().contains("继续执行下一步")));
    }
}
