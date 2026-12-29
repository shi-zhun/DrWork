package com.drwork.agent.agent.subagent;

import com.drwork.agent.dto.ChatChunk;
import com.drwork.agent.dto.ChatResponse;

import java.util.ArrayList;
import java.util.List;

/** 子智能体一轮模型输出的采集结果（文本 / 思考 / 工具调用 / usage / 错误）。 */
final class SubagentTurn {

    final StringBuilder text = new StringBuilder();
    final StringBuilder reasoning = new StringBuilder();
    final List<ChatChunk> toolCalls = new ArrayList<>();
    ChatResponse.TokenUsage usage;
    String error;

    void collect(ChatChunk chunk) {
        String type = chunk.getType();
        if ("chunk".equals(type)) {
            if (chunk.getContent() != null) text.append(chunk.getContent());
            if (chunk.getReasoningContent() != null) reasoning.append(chunk.getReasoningContent());
            return;
        }
        if ("usage".equals(type) && chunk.getTokenUsage() != null) {
            usage = chunk.getTokenUsage();
            return;
        }
        if ("tool_call".equals(type)) {
            toolCalls.add(chunk);
            return;
        }
        if ("error".equals(type) && chunk.getMessage() != null) {
            error = chunk.getMessage();
        }
    }
}
