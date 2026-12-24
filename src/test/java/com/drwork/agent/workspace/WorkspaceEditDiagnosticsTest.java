package com.drwork.agent.workspace;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceEditDiagnosticsTest {

    @Test
    void 精确找不到但只是前导空格多一个时给出具体行号和空格数() {
        String haystack = "line1\n  const a = 1;\n  const b = 2;\n";

        String msg = WorkspaceEditDiagnostics.notFoundMessage(haystack, "   const a = 1;");

        assertTrue(msg.startsWith(WorkspaceEditDiagnostics.NOT_FOUND));
        assertTrue(msg.contains("第 2 行"), msg);
        assertTrue(msg.contains("前导空白不一致"), msg);
        assertTrue(msg.contains("你传了 3 个空格"), msg);
        assertTrue(msg.contains("实际 2 个空格"), msg);
    }

    @Test
    void 多行片段里只有分隔线缩进不一致时定位到具体行且不误报其他行() {
        String haystack = "  const esc = 1;\n ------ \n  const uid = (p) => p;\n";
        String needle = "  ------\n  const uid =";

        String msg = WorkspaceEditDiagnostics.notFoundMessage(haystack, needle);

        assertTrue(msg.contains("第 2-3 行"), msg);
        assertTrue(msg.contains("第2行前导空白不一致"), msg);
        assertTrue(msg.contains("你传了 2 个空格"), msg);
        assertTrue(msg.contains("实际 1 个空格"), msg);
        assertFalse(msg.contains("第3行"), msg);
    }

    @Test
    void 行尾空白不一致时给出提示() {
        String haystack = "alpha  \nbeta\n";

        String msg = WorkspaceEditDiagnostics.notFoundMessage(haystack, "alpha\n");

        assertTrue(msg.contains("第 1 行"), msg);
        assertTrue(msg.contains("行尾空白不一致"), msg);
        assertTrue(msg.contains("你传了 0 个"), msg);
        assertTrue(msg.contains("实际 2 个空格"), msg);
    }

    @Test
    void Tab与空格缩进差异能说清占比() {
        String haystack = "  foo\n";

        String msg = WorkspaceEditDiagnostics.notFoundMessage(haystack, "\tfoo");

        assertTrue(msg.contains("你传了 1 个 Tab"), msg);
        assertTrue(msg.contains("实际 2 个空格"), msg);
    }

    @Test
    void 忽略空白后出现多处候选时报候选数量与行号() {
        String haystack = "  foo\nbar\n  foo\n";

        String msg = WorkspaceEditDiagnostics.notFoundMessage(haystack, "   foo");

        assertTrue(msg.contains("2 处候选匹配"), msg);
        assertTrue(msg.contains("第 1、3 行"), msg);
    }

    @Test
    void 内容本身不同时保持原有报错不带误导诊断() {
        String msg = WorkspaceEditDiagnostics.notFoundMessage("hello\n", "world");

        assertEquals(WorkspaceEditDiagnostics.NOT_FOUND, msg);
    }

    @Test
    void 纯空白old_string不会死循环且退回原文案() {
        String msg = WorkspaceEditDiagnostics.notFoundMessage("abc", "   ");

        assertEquals(WorkspaceEditDiagnostics.NOT_FOUND, msg);
    }

    @Test
    void 多行块尾随空白差异限制展示条数() {
        StringBuilder hay = new StringBuilder();
        StringBuilder needle = new StringBuilder();
        for (int i = 1; i <= 8; i++) {
            hay.append("x").append(i).append("  \n");
            needle.append("x").append(i).append("\n");
        }

        String msg = WorkspaceEditDiagnostics.notFoundMessage(hay.toString(), needle.toString());

        assertTrue(msg.contains("另有 2 处空白差异"), msg);
    }
}
