package com.drwork.agent.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 从会话提炼出的工作流草稿（不落盘，由用户确认专家并保存后走 POST /api/workflows）。
 * <p>步骤的 input 已由后端补好变量占位（首步 ${user_message}，后续 ${prev.output}），
 * 因此不依赖模型正确书写变量名。
 */
@Schema(description = "工作流草稿")
public record WorkflowDraft(
        @Schema(description = "工作流名称") String name,
        @Schema(description = "描述") String description,
        @Schema(description = "编排模式（固定 sequential）") String mode,
        @Schema(description = "步骤草稿") List<Step> steps) {

    @Schema(description = "步骤草稿")
    public record Step(
            @Schema(description = "步骤名（工作流内唯一，用作变量名）") String name,
            @Schema(description = "输入模板（已含变量占位）") String input) {
    }
}
