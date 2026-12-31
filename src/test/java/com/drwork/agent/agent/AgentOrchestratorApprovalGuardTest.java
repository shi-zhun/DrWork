package com.drwork.agent.agent;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.workspace.ExecApprovalRequestService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 审批门入口：有挂起命令时，连新一轮模型调用都不能开始。 */
class AgentOrchestratorApprovalGuardTest {

    private static ExecApprovalRequestService.PendingView pendingView() {
        return new ExecApprovalRequestService.PendingView(
                1L, "call_1", "python scripts/gen_ppt.py", "D:/proj/demo", "hash", 60, "now");
    }

    @Test
    @DisplayName("会话有待确认命令: 新消息/续跑入口直接 409，不进入模型调用")
    void pendingBlocksChat() {
        ExecApprovalRequestService approvals = mock(ExecApprovalRequestService.class);
        when(approvals.pending("s1")).thenReturn(
                new ExecApprovalRequestService.PendingList("resume", List.of(pendingView())));

        BusinessException e = assertThrows(BusinessException.class,
                () -> AgentOrchestrator.ensureNoPendingApproval(approvals, "s1"));

        assertEquals(409, e.getCode());
        assertEquals("当前会话还有待确认的命令，请先允许或拒绝后再继续", e.getMessage());
    }

    @Test
    @DisplayName("待确认列表为空: 正常放行")
    void emptyPendingAllowsChat() {
        ExecApprovalRequestService approvals = mock(ExecApprovalRequestService.class);
        when(approvals.pending("s1")).thenReturn(
                new ExecApprovalRequestService.PendingList("resume", List.of()));

        assertDoesNotThrow(() -> AgentOrchestrator.ensureNoPendingApproval(approvals, "s1"));
    }

    @Test
    @DisplayName("无会话/无审批服务: 兼容旧调用方，不额外查库")
    void nullInputsAreNoop() {
        ExecApprovalRequestService approvals = mock(ExecApprovalRequestService.class);

        assertDoesNotThrow(() -> AgentOrchestrator.ensureNoPendingApproval(approvals, null));
        assertDoesNotThrow(() -> AgentOrchestrator.ensureNoPendingApproval(approvals, "  "));
        assertDoesNotThrow(() -> AgentOrchestrator.ensureNoPendingApproval(null, "s1"));
        verify(approvals, never()).pending(org.mockito.ArgumentMatchers.anyString());
    }
}
