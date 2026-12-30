package com.drwork.agent.controller;

import com.drwork.agent.agent.memory.longterm.LongTermMemoryService;
import com.drwork.agent.agent.prompt.BackgroundContextBudget;
import com.drwork.agent.auth.SecurityContext;
import com.drwork.agent.common.Result;
import com.drwork.agent.dto.MemoryPreview;
import com.drwork.agent.entity.MemoryEntity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 本轮长期记忆注入预览：输入框上方「记忆 N」清单的数据源。
 * <p>只读预览，不写 hit_count；真正发送时命中统计仍由编排层在注入后记录。
 * 归属按当前登录用户收口：recall 只查该 userId 名下的记忆，agentId 只用于收窄作用域。
 */
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
@Tag(name = "对话", description = "长期记忆注入预览")
public class MemoryPreviewController {

    private final LongTermMemoryService memoryService;
    private final BackgroundContextBudget backgroundContextBudget;

    @Operation(summary = "长期记忆注入预览",
            description = "按当前提问与专家召回长期记忆，返回本轮将注入的条目与条数（已扣除 excludeMemoryIds 与字符预算）")
    @PostMapping("/memory-preview")
    public Mono<Result<MemoryPreview>> preview(@RequestBody(required = false) PreviewRequest body,
                                               ServerWebExchange exchange) {
        String userId = SecurityContext.getUserId(exchange);
        if (userId == null) {
            return Mono.just(Result.success(new MemoryPreview(List.of(), 0, 0)));
        }
        PreviewRequest req = body == null ? new PreviewRequest("", "", "", List.of()) : body;
        return Mono.fromCallable(() -> Result.success(build(userId, req)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private MemoryPreview build(String userId, PreviewRequest req) {
        List<MemoryEntity> recalled = memoryService.recall(userId, req.agentId(), req.query());
        if (recalled.isEmpty()) return new MemoryPreview(List.of(), 0, 0);
        Set<String> excluded = req.excludeMemoryIds() == null
                ? Set.of() : new HashSet<>(req.excludeMemoryIds());
        List<MemoryEntity> remaining = new ArrayList<>();
        for (MemoryEntity m : recalled) {
            if (!excluded.contains(m.getId())) remaining.add(m);
        }
        List<MemoryEntity> kept = memoryService.keptWithinBudget(remaining, backgroundContextBudget.memoryMaxChars());
        Set<String> keptIds = new HashSet<>();
        for (MemoryEntity m : kept) keptIds.add(m.getId());
        List<MemoryPreview.Item> items = new ArrayList<>();
        for (MemoryEntity m : recalled) {
            items.add(new MemoryPreview.Item(m.getId(), m.getContent(), m.getTopic(), m.getType(), m.getScope(),
                    m.isPinned(), m.getImportance() == null ? null : m.getImportance().doubleValue(),
                    keptIds.contains(m.getId()), excluded.contains(m.getId())));
        }
        return new MemoryPreview(items, kept.size(), recalled.size());
    }

    public record PreviewRequest(String sessionId, String agentId, String query, List<String> excludeMemoryIds) {
    }
}
