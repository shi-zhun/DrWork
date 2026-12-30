package com.drwork.agent.controller;

import com.drwork.agent.auth.SecurityContext;
import com.drwork.agent.common.Result;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.config.WorkflowDistillProperties;
import com.drwork.agent.dto.WorkflowDraft;
import com.drwork.agent.skill.SessionWorkflowDistillService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 会话沉淀为工作流草稿（只出草稿，用户确认专家与步骤后由 POST /api/workflows 保存）。
 */
@RestController
@RequestMapping("/api/sessions")
@RequiredArgsConstructor
@Tag(name = "会话管理", description = "会话沉淀为工作流草稿")
public class SessionWorkflowDraftController {

    private final SessionWorkflowDistillService service;
    private final WorkflowDistillProperties properties;

    @Operation(summary = "将会话沉淀为工作流草稿",
            description = "用一次模型调用把会话提炼成顺序工作流草稿; 只返回草稿不落盘")
    @ApiResponse(responseCode = "200", description = "工作流草稿")
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireRead(#id, 'SESSION', principal)")
    @PostMapping("/{id}/workflow-draft")
    public Mono<Result<WorkflowDraft>> workflowDraft(@PathVariable String id, ServerWebExchange exchange) {
        String userId = SecurityContext.getUserId(exchange);
        return Mono.<WorkflowDraft>create(sink -> Schedulers.boundedElastic().schedule(() -> {
                    try {
                        sink.success(service.distill(userId, id));
                    } catch (Throwable error) {
                        sink.error(error);
                    }
                }))
                .timeout(java.time.Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds())))
                .onErrorMap(java.util.concurrent.TimeoutException.class,
                        error -> new BusinessException(504, "工作流草稿生成超时，请稍后重试", "WORKFLOW_DISTILL_TIMEOUT"))
                .map(Result::success);
    }
}
