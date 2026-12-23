package com.drwork.agent.agent.session;

import com.drwork.agent.tool.result.ToolOutputBoundary;
import com.drwork.agent.workspace.WorkspaceJournal;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把隐藏的 tool 消息里的结果回填到 assistant.toolCalls 的调用项上。
 * <p>
 * <b>为什么需要</b>: 历史消息给前端的 {@code toolInvocations} 来自 {@code assistant.tool_calls},
 * 那里只有 {@code id/name/arguments}(模型发起的入参)。工具真正返回了什么只存在随后的
 * {@code role=tool} 消息里, 而那条消息对用户隐藏 {@code MessageVisibility} —— 之前只从中提取了
 * {@code opId}, 于是刷新后展开工具步骤只剩入参、看不到结果。这里把结果(去边界标记、截断)一并挂回去,
 * 让流式态与历史态看到的是同一份事实。
 * <p>
 * 截断上限故意大于 {@code ToolResultCompressor} 的默认 6000 字符: 正常情况下不截,
 * 只防配置把单条结果放得过大时撑爆历史消息响应体。
 */
final class ToolInvocationEnricher {

    /** 单条工具结果随历史下发的上限(字符); 前端原始结果面板还有更小的展示截断 */
    static final int RESULT_MAX_CHARS = 8000;

    /** 会带 [workspace-op:xxx] 标记的工具: 只认这三个, 读到文件正文里的标记不算 */
    private static final Set<String> OP_TOOLS =
            Set.of("workspace_edit", "workspace_write", "workspace_delete");

    private ToolInvocationEnricher() {
    }

    /**
     * @param invocations 累积的调用项(可变 Map, 来自 tool_calls 的副本)
     * @param toolCallId  tool 消息配对的调用 id
     * @param rawResult   tool 消息正文(可能带外部数据边界标记)
     */
    static void attach(List<Map<String, Object>> invocations, String toolCallId, String rawResult) {
        if (invocations == null || invocations.isEmpty()
                || toolCallId == null || rawResult == null) {
            return;
        }
        Map<String, Object> target = null;
        for (Map<String, Object> inv : invocations) {
            if (toolCallId.equals(String.valueOf(inv.get("id")))) {
                target = inv;
                break;
            }
        }
        if (target == null) return;

        // 1) 结果正文: 去掉喂模型用的"外部数据"边界标记, 再按上限截断
        target.put("result", clip(ToolOutputBoundary.unwrap(rawResult)));

        // 2) opId: 只认真正写/删工作区文件的工具, 读取结果即便正文里恰好出现 [workspace-op:xxx] 也不出撤销按钮
        String opId = WorkspaceJournal.extractOpId(rawResult);
        Object name = target.get("name");
        if (opId != null && name != null && OP_TOOLS.contains(String.valueOf(name))) {
            target.put("opId", opId);
        }
    }

    private static String clip(String text) {
        if (text == null) return "";
        if (text.length() <= RESULT_MAX_CHARS) return text;
        return text.substring(0, RESULT_MAX_CHARS) + "\n…(结果过长，已截断)";
    }
}
