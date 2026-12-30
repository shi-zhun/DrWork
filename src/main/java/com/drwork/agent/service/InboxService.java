package com.drwork.agent.service;

import com.drwork.agent.agent.session.PlanState;
import com.drwork.agent.agent.session.SessionManager;
import com.drwork.agent.agent.session.SessionMode;
import com.drwork.agent.agent.session.SessionSource;
import com.drwork.agent.dto.InboxDtos;
import com.drwork.agent.dto.SessionDTO;
import com.drwork.agent.entity.ExecApprovalRequestEntity;
import com.drwork.agent.repository.ExecApprovalRequestRepository;
import com.drwork.agent.workspace.ExecApprovalRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 「待我处理」收件箱: 聚合所有会话里等用户拍板的事项。
 *
 * <p><b>归属怎么保证</b>: 先拿当前用户可访问的全部会话作为白名单, 再过滤审批行。
 * 审批表本身没有 userId, 直接按状态全表返回会把别人的命令原文带给前端 ——
 * 因此「可访问会话」这一步不是优化, 是权限边界。
 *
 * <p><b>为什么复用 sessionManager.listSessions</b>: 它已经按 userId/admin 收口,
 * 且覆盖对话与会话两种用途与全部来源; 新增一条"全量会话 id"的查询等于把归属口径再写一遍。
 */
@Service
@RequiredArgsConstructor
public class InboxService {

    private final SessionManager sessionManager;
    private final ExecApprovalRequestService execApprovalService;
    private final ExecApprovalRequestRepository approvalRepository;

    public InboxDtos.Summary list(String userId, boolean admin) {
        List<SessionDTO> sessions = sessionManager.listSessions(
                userId, admin, SessionSource.parseFilter("all"), SessionMode.allCodes());
        Map<String, SessionDTO> sessionById = new HashMap<>();
        List<InboxDtos.Item> items = new ArrayList<>();
        for (SessionDTO session : sessions) {
            sessionById.put(session.getId(), session);
            if (PlanState.ofStored(session.getPlanState()).planning()) {
                items.add(new InboxDtos.Item("plan_confirmation", "plan:" + session.getId(),
                        session.getId(), session.getMode(),
                        session.getTitle() == null ? "未命名会话" : session.getTitle(),
                        "计划已生成，等你确认后再执行", session.getUpdatedAt()));
            }
        }
        if (execApprovalService.mode().isResume()) {
            for (ExecApprovalRequestEntity row : approvalRepository
                    .findByStatusOrderByCreatedAtDesc(ExecApprovalRequestService.STATUS_PENDING)) {
                SessionDTO session = sessionById.get(row.getSessionId());
                if (session == null) continue;
                items.add(new InboxDtos.Item("exec_approval", "exec:" + row.getId(),
                        row.getSessionId(), session.getMode(), row.getCommand(),
                        session.getTitle() == null ? "未命名会话" : session.getTitle(),
                        row.getCreatedAt()));
            }
        }
        items.sort(Comparator.comparing(InboxDtos.Item::createdAt,
                Comparator.nullsLast(Comparator.reverseOrder())));
        return new InboxDtos.Summary(items.size(), items);
    }
}
