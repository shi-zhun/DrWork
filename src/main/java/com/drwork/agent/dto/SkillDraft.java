package com.drwork.agent.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 从会话提炼出的技能草稿（不落盘，由用户确认后走 POST /api/skills 保存）。
 */
@Schema(description = "技能草稿")
public record SkillDraft(
        @Schema(description = "kebab-case 技能标识") String name,
        @Schema(description = "展示名") String displayName,
        @Schema(description = "简介（模型据此判断何时加载）") String description,
        @Schema(description = "SKILL.md 正文") String instructions,
        @Schema(description = "标签") List<String> tags) {
}
