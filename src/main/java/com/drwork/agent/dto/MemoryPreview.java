package com.drwork.agent.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * 本轮长期记忆注入预览（对话输入框上方的「记忆」清单）。
 * <p>items 是召回候选全集：injected=true 表示真会被注入（已扣除本轮排除项与字符预算），
 * excluded=true 表示被用户在本轮临时排除；其余为超出预算被挤掉的条目。
 */
@Schema(description = "长期记忆注入预览")
public record MemoryPreview(
        @Schema(description = "召回候选（含注入/排除/超预算标记）") List<Item> items,
        @Schema(description = "实际会注入的条数") int injectedCount,
        @Schema(description = "召回候选总条数") int recalledCount) {

    @Schema(description = "一条记忆的召回预览")
    public record Item(
            String id,
            String content,
            String topic,
            String type,
            String scope,
            boolean pinned,
            Double importance,
            boolean injected,
            boolean excluded) {
    }
}
