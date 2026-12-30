package com.drwork.agent.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 双模型对比中单边的结果；error 非空表示这一边失败，另一边仍可正常展示。
 */
@Schema(description = "单个模型的对比结果")
public record ModelCompareItem(
        String model,
        String content,
        long latencyMs,
        Integer promptTokens,
        Integer completionTokens,
        String error) {
}
