package com.drwork.agent.controller;

import com.drwork.agent.auth.SecurityContext;
import com.drwork.agent.common.Result;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.ModelCompareItem;
import com.drwork.agent.service.ModelCompareService;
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

import java.time.Duration;
import java.util.List;

/**
 * 双模型并排对比：并行调用两个模型，各返回答案、耗时与 token。
 */
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
@Tag(name = "对话", description = "双模型并排对比")
public class ModelCompareController {

    private static final int TIMEOUT_SECONDS = 120;

    private final ModelCompareService compareService;

    @Operation(summary = "双模型对比",
            description = "body: {message, modelA, modelB}。同一问题并行问两个模型，单边失败只在 error 中体现")
    @PostMapping("/compare")
    public Mono<Result<List<ModelCompareItem>>> compare(@RequestBody(required = false) CompareRequest body,
                                                        ServerWebExchange exchange) {
        if (body == null || body.message() == null || body.message().isBlank()) {
            throw new BusinessException(400, "message 不能为空");
        }
        if (body.modelA() == null || body.modelA().isBlank() || body.modelB() == null || body.modelB().isBlank()) {
            throw new BusinessException(400, "请选择两个模型");
        }
        if (body.modelA().equals(body.modelB())) {
            throw new BusinessException(400, "请选择两个不同的模型");
        }
        String userId = SecurityContext.getUserId(exchange);
        Mono<ModelCompareItem> a = runOne(userId, body.modelA(), body.message());
        Mono<ModelCompareItem> b = runOne(userId, body.modelB(), body.message());
        return Mono.zip(a, b).map(t -> Result.success(List.of(t.getT1(), t.getT2())));
    }

    private Mono<ModelCompareItem> runOne(String userId, String modelKey, String message) {
        // 超时只放弃等待，不中断阻塞线程里的模型调用（与追问建议同一口径）
        return Mono.<ModelCompareItem>create(sink -> Schedulers.boundedElastic().schedule(() -> {
                    try {
                        sink.success(compareService.compare(userId, modelKey, message));
                    } catch (Throwable error) {
                        sink.error(error);
                    }
                }))
                .timeout(Duration.ofSeconds(TIMEOUT_SECONDS))
                .onErrorResume(e -> Mono.just(new ModelCompareItem(modelKey, null, 0, null, null,
                        "超过 " + TIMEOUT_SECONDS + " 秒未返回，已放弃等待")));
    }

    public record CompareRequest(String message, String modelA, String modelB) {
    }
}
