package com.drwork.agent.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 子智能体（task）执行记录与子对话转录（V4.1 多 Agent 展示）。
 *
 * <p><b>为什么单独成表而不是写 messages</b>：子任务的中间往返不能进入父会话历史（上下文隔离），
 * 但用户要能点开子对话只读查看；放进 messages 表会被 sessionId 混进父会话回放、
 * seq 排序、摘要压缩与撤回逻辑。单独按 runId 存 JSON 转录，父会话只留一条 tool 结果报告。
 *
 * <p><b>为什么不存文件而存 transcript_json</b>：每次子任务最多几百轮、
 * 单条结果已按 tool-result-max-chars 截断，JSON 转录足以按对话样式回放与审计；
 * 文件仍在工作区原位，这里只存消息文本与工具往返。
 */
@Data
@Entity
@Schema(description = "子智能体执行记录")
@Table(name = "subagent_runs", indexes = {
        @Index(name = "idx_subagent_run_session_time", columnList = "parentSessionId,createdAt")
})
public class SubagentRunEntity {

    /** runId：sub_ + 8hex（只用于展示与接口定位，不是会话 ID） */
    @Id
    @Column(length = 64)
    private String id;

    /** 所属父会话 ID（归属/列表/清理都按它） */
    @Column(nullable = false, length = 64)
    private String parentSessionId;

    /** 父回合里对应的 task tool_call_id（前端用来把实时项与持久化项对齐） */
    @Column(length = 128)
    private String taskCallId;

    /** 子任务短标题（界面展示） */
    @Column(length = 512)
    private String description;

    /** 交给子任务的完整任务说明 */
    @Column(columnDefinition = "text")
    private String prompt;

    /** done / failed / cancelled */
    @Column(nullable = false, length = 16)
    private String status;

    /** 实际使用的模型逻辑主键 */
    @Column(length = 128)
    private String model;

    private int rounds;

    private int toolCalls;

    private long tokens;

    /** 子对话消息转录 JSON（user/assistant/tool；不含 system 契约） */
    @Column(columnDefinition = "text")
    private String transcriptJson;

    /** 回传给父模型的结案报告原文（只读子对话页展示） */
    @Column(columnDefinition = "text")
    private String reportText;

    private LocalDateTime createdAt;

    private LocalDateTime finishedAt;
}
