package com.drwork.agent.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 「待我处理」收件箱聚合视图。
 *
 * <p>收件箱只收「需要用户拍板才能继续」的事项: 挂起的命令审批与待确认的计划。
 * 失败任务、未读回答这类只是提醒、不能在这里直接推进的不放进来 ——
 * 否则收件箱会变成第二个通知中心, 清空动作也就失去意义。
 */
public final class InboxDtos {

    private InboxDtos() {
    }

    @Schema(description = "一条待处理事项")
    public record Item(
            @Schema(description = "类型: exec_approval 待确认命令 / plan_confirmation 待确认计划") String type,
            @Schema(description = "事项 ID(命令审批为 exec:<id>, 计划为 plan:<sessionId>)") String id,
            @Schema(description = "所属会话 ID") String sessionId,
            @Schema(description = "会话用途: chat / agent") String sessionMode,
            @Schema(description = "主要展示文本: 命令原文或会话标题") String title,
            @Schema(description = "次要展示文本: 会话标题或提示语") String subtitle,
            @Schema(description = "进入待处理的时间") LocalDateTime createdAt) {
    }

    @Schema(description = "收件箱摘要")
    public record Summary(
            @Schema(description = "待处理总数") int count,
            @Schema(description = "按时间倒序") List<Item> items) {
    }
}
