package com.drwork.agent.agent.session;

import com.drwork.agent.tool.result.ToolOutputBoundary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 历史工具调用项的结果/opId 回填。
 * <p>
 * 这一步决定"刷新后展开工具步骤能不能看到结果"以及"撤销按钮会不会串到别的调用上",
 * 都是肉眼在接口 JSON 里看不到负面的静默失败。
 */
class ToolInvocationEnricherTest {

    private static Map<String, Object> invocation(String id, String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("arguments", "{}");
        return m;
    }

    @Test
    @DisplayName("按 tool_call_id 回填结果, 只改动配对的那一项")
    void attachesResultByCallId() {
        List<Map<String, Object>> invs = new ArrayList<>(List.of(
                invocation("a", "web_search"), invocation("b", "web_search")));

        ToolInvocationEnricher.attach(invs, "b", "第二条结果");

        assertNull(invs.get(0).get("result"));
        assertEquals("第二条结果", invs.get(1).get("result"));
    }

    @Test
    @DisplayName("回填前去掉喂模型用的外部数据边界标记, 不把随机 nonce 带给用户")
    void unwrapsBoundaryMarker() {
        List<Map<String, Object>> invs = new ArrayList<>(List.of(invocation("a", "workspace_read")));
        String wrapped = ToolOutputBoundary.wrap("workspace_read", "[workspace_read] a.txt  (第 1-3 行 / 共 10 行)\n内容");

        ToolInvocationEnricher.attach(invs, "a", wrapped);

        String result = String.valueOf(invs.get(0).get("result"));
        assertTrue(result.startsWith("[workspace_read] a.txt"));
        assertFalse(result.contains(ToolOutputBoundary.NOTICE_PREFIX));
        assertFalse(result.contains("<<<TOOL-DATA-"));
    }

    @Test
    @DisplayName("只给 workspace_ 写/删工具回填 opId; 读取工具即使内容里出现标记也不生成撤销")
    void opIdOnlyForWorkspaceTools() {
        String withMarker = "[workspace_read] a.txt\n正文\n[workspace-op:op_1]";
        List<Map<String, Object>> readInvs = new ArrayList<>(List.of(invocation("a", "workspace_read")));
        ToolInvocationEnricher.attach(readInvs, "a", withMarker);
        assertEquals("", String.valueOf(readInvs.get(0).getOrDefault("opId", "")));

        List<Map<String, Object>> editInvs = new ArrayList<>(List.of(invocation("b", "workspace_edit")));
        ToolInvocationEnricher.attach(editInvs, "b", "[workspace_edit] a.txt 已修改\n[workspace-op:op_2]");
        assertEquals("op_2", editInvs.get(0).get("opId"));
    }

    @Test
    @DisplayName("超长结果按上限截断并标注, 避免历史消息响应体被单条结果撑爆")
    void capsHugeResult() {
        List<Map<String, Object>> invs = new ArrayList<>(List.of(invocation("a", "workspace_read")));
        String huge = "x".repeat(ToolInvocationEnricher.RESULT_MAX_CHARS + 500);

        ToolInvocationEnricher.attach(invs, "a", huge);

        String result = String.valueOf(invs.get(0).get("result"));
        assertTrue(result.startsWith("x".repeat(100)));
        assertTrue(result.contains("已截断"));
        assertTrue(result.length() < huge.length());
    }

    @Test
    @DisplayName("id 缺失/找不到对应项/空结果都不影响其它调用")
    void toleratesMissingInputs() {
        List<Map<String, Object>> invs = new ArrayList<>(List.of(invocation("a", "calculator")));

        ToolInvocationEnricher.attach(invs, "missing", "结果");
        ToolInvocationEnricher.attach(invs, null, "结果");
        ToolInvocationEnricher.attach(invs, "a", null);

        assertNull(invs.get(0).get("result"));
        assertDoesNotThrow(() -> ToolInvocationEnricher.attach(null, "a", "x"));
        assertDoesNotThrow(() -> ToolInvocationEnricher.attach(List.of(), "a", "x"));
    }
}
