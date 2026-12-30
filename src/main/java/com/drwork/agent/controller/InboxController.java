package com.drwork.agent.controller;

import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.Result;
import com.drwork.agent.dto.InboxDtos;
import com.drwork.agent.service.InboxService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 「待我处理」收件箱: 跨会话聚合挂起的命令审批与待确认计划。
 */
@RestController
@RequestMapping("/api/inbox")
@RequiredArgsConstructor
@Tag(name = "收件箱", description = "跨会话聚合需要用户拍板的事项")
public class InboxController {

    private final InboxService inboxService;
    private final OwnershipGuard ownershipGuard;

    @Operation(summary = "待我处理列表",
            description = "返回当前用户可访问会话中的待确认命令与待确认计划, 按进入待处理时间倒序")
    @ApiResponse(responseCode = "200", description = "待处理摘要")
    @GetMapping
    public Mono<Result<InboxDtos.Summary>> list() {
        return ownershipGuard.currentContext()
                // JPA 查询与列表组装是阻塞调用, 不能留在事件循环线程
                .flatMap(ctx -> Mono.fromCallable(() -> Result.success(inboxService.list(ctx.userId(), ctx.admin())))
                        .subscribeOn(Schedulers.boundedElastic()));
    }
}
