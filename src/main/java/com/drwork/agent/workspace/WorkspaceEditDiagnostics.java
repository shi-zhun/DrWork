package com.drwork.agent.workspace;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.StringJoiner;

/**
 * {@code workspace_edit} 精确匹配 0 命中后的补充诊断。
 * <p>
 * 实测失败大多不是内容真的变了，而是模型从 {@code workspace_read} 抄 {@code old_string} 时
 * 把行号后的分隔空格也算进了缩进（例如实际行首 1 个空格，抄成 2 个）。这里不自动改文件，
 * 只按"忽略每行首尾空白"再比对一次，把候选行号和缩进差异明确报给模型，让它一次改对。
 */
final class WorkspaceEditDiagnostics {

    static final String NOT_FOUND = "未找到要替换的内容。请先 workspace_read 确认实际文本(注意缩进与空白)。";
    private static final int MAX_REPORTED_DIFFS = 6;
    private static final int MAX_LISTED_LINES = 5;

    private WorkspaceEditDiagnostics() {
    }

    /**
     * 组装 400 报错文案：原文案 + 可选的空白差异诊断。
     * 入参的换行符需与精确匹配时一致（已统一为 {@code \n}）。
     */
    static String notFoundMessage(String haystack, String needle) {
        String hint = diagnose(haystack, needle);
        return hint == null ? NOT_FOUND : NOT_FOUND + "\n" + hint;
    }

    private static String diagnose(String haystack, String needle) {
        String canonicalHaystack = canonicalize(haystack);
        String canonicalNeedle = canonicalize(needle);
        // 纯空白 old_string 规范化后为空；空串做子串计数会死循环，也没有诊断价值
        if (canonicalNeedle.isEmpty()) return null;

        List<Integer> occurrences = findOccurrences(canonicalHaystack, canonicalNeedle);
        if (occurrences.isEmpty()) return null;
        if (occurrences.size() > 1) {
            return multipleCandidatesMessage(canonicalHaystack, occurrences);
        }

        return uniqueCandidateMessage(haystack, needle, canonicalHaystack,
                canonicalNeedle, occurrences.get(0));
    }

    private static String multipleCandidatesMessage(String canonicalHaystack,
                                                    List<Integer> occurrences) {
        List<Integer> lines = new ArrayList<>();
        for (int idx : occurrences) {
            lines.add(countNewlinesBefore(canonicalHaystack, idx) + 1);
        }
        String listed = joinInts(lines, MAX_LISTED_LINES);
        return "诊断: 忽略每行首尾空白后有 " + occurrences.size()
                + " 处候选匹配（第 " + listed + " 行"
                + (lines.size() > MAX_LISTED_LINES ? " 等" : "")
                + "），差异可能只在缩进或行尾空白；请按 workspace_read 原文重试，"
                + "或补充上下文使其唯一。";
    }

    private static String uniqueCandidateMessage(String haystack, String needle,
                                                 String canonicalHaystack,
                                                 String canonicalNeedle, int matchStart) {
        int startLine0 = countNewlinesBefore(canonicalHaystack, matchStart);
        List<String> needleLines = new ArrayList<>(Arrays.asList(needle.split("\n", -1)));
        boolean endsWithNewline = needle.endsWith("\n");
        boolean startsMidLine = matchStart > lineStartOf(canonicalHaystack, matchStart);

        // 对齐到实际文件行：首尾换行只代表片段边界，不单独占一行
        if (needle.startsWith("\n") && needleLines.size() > 1) {
            needleLines.remove(0);
            startLine0++;
            startsMidLine = false;
        }
        if (endsWithNewline && needleLines.size() > 1) {
            needleLines.remove(needleLines.size() - 1);
        }

        int lastCharIdx = matchStart + canonicalNeedle.length() - 1;
        boolean endsMidLine = !endsWithNewline && endsMidCanonicalLine(canonicalHaystack, lastCharIdx);
        String[] hayLines = haystack.split("\n", -1);

        List<String> diffs = new ArrayList<>();
        for (int k = 0; k < needleLines.size(); k++) {
            int hayLineIdx = startLine0 + k;
            if (hayLineIdx < 0 || hayLineIdx >= hayLines.length) break;
            boolean isLast = k == needleLines.size() - 1;
            boolean compareLeading = !(k == 0 && startsMidLine);
            boolean compareTrailing = !(isLast && endsMidLine);
            collectLineDiffs(hayLineIdx + 1, needleLines.get(k), hayLines[hayLineIdx],
                    compareLeading, compareTrailing, diffs);
        }

        int endLine1 = startLine0 + Math.max(1, needleLines.size());
        String lineRange = needlesLineRange(startLine0 + 1, endLine1);
        if (diffs.isEmpty()) {
            return "诊断: 忽略每行首尾空白后在第 " + lineRange
                    + " 行存在相似内容，请核对行内空白、截断标记或实际原文。";
        }
        StringBuilder sb = new StringBuilder("诊断: 忽略每行首尾空白后在第 ")
                .append(lineRange)
                .append(" 行唯一匹配到相似内容，差异只在空白:\n");
        int shown = Math.min(diffs.size(), MAX_REPORTED_DIFFS);
        for (int i = 0; i < shown; i++) {
            sb.append("  - ").append(diffs.get(i)).append('\n');
        }
        if (diffs.size() > MAX_REPORTED_DIFFS) {
            sb.append("  - 另有 ").append(diffs.size() - MAX_REPORTED_DIFFS).append(" 处空白差异\n");
        }
        sb.append("请按 workspace_read 原文修正 old_string 的缩进/空白后重试。");
        return sb.toString();
    }

    private static void collectLineDiffs(int lineNo, String needleLine, String hayLine,
                                         boolean compareLeading, boolean compareTrailing,
                                         List<String> diffs) {
        boolean needleBlank = trimLineEdges(needleLine).isEmpty();
        if (needleBlank && trimLineEdges(hayLine).isEmpty()) {
            if (compareLeading && compareTrailing && !needleLine.equals(hayLine)) {
                diffs.add("第" + lineNo + "行空白不一致：你传了 "
                        + describeWhitespace(needleLine) + "，实际 " + describeWhitespace(hayLine));
            }
            return;
        }
        if (compareLeading) {
            String expected = leadingWhitespace(needleLine);
            String actual = leadingWhitespace(hayLine);
            if (!expected.equals(actual)) {
                diffs.add("第" + lineNo + "行前导空白不一致：你传了 "
                        + describeWhitespace(expected) + "，实际 " + describeWhitespace(actual));
            }
        }
        if (compareTrailing) {
            String expected = trailingWhitespace(needleLine);
            String actual = trailingWhitespace(hayLine);
            if (!expected.equals(actual)) {
                diffs.add("第" + lineNo + "行行尾空白不一致：你传了 "
                        + describeWhitespace(expected) + "，实际 " + describeWhitespace(actual));
            }
        }
    }

    private static String needlesLineRange(int startLine, int endLine) {
        return startLine == endLine ? String.valueOf(startLine) : startLine + "-" + endLine;
    }

    private static boolean endsMidCanonicalLine(String canonicalHaystack, int lastCharIdx) {
        if (lastCharIdx < 0 || lastCharIdx >= canonicalHaystack.length()) return false;
        int nextNewline = canonicalHaystack.indexOf('\n', lastCharIdx);
        int lineEnd = nextNewline < 0 ? canonicalHaystack.length() : nextNewline;
        return lastCharIdx + 1 < lineEnd;
    }

    private static String canonicalize(String text) {
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append('\n');
            sb.append(trimLineEdges(lines[i]));
        }
        return sb.toString();
    }

    private static String trimLineEdges(String line) {
        int end = line.length();
        while (end > 0 && isEdgeWhitespace(line.charAt(end - 1))) end--;
        int start = 0;
        while (start < end && isEdgeWhitespace(line.charAt(start))) start++;
        return line.substring(start, end);
    }

    private static String leadingWhitespace(String line) {
        int i = 0;
        while (i < line.length() && isEdgeWhitespace(line.charAt(i))) i++;
        return line.substring(0, i);
    }

    private static String trailingWhitespace(String line) {
        int i = line.length();
        while (i > 0 && isEdgeWhitespace(line.charAt(i - 1))) i--;
        return line.substring(i);
    }

    private static boolean isEdgeWhitespace(char c) {
        // Character.isWhitespace 包含全角空格但不含 NBSP(U+00A0)，NBSP 需显式补上
        return Character.isWhitespace(c) || c == '\u00A0';
    }

    private static String describeWhitespace(String ws) {
        if (ws.isEmpty()) return "0 个";
        int spaces = 0;
        int tabs = 0;
        int others = 0;
        for (int i = 0; i < ws.length(); i++) {
            char c = ws.charAt(i);
            if (c == ' ') spaces++;
            else if (c == '\t') tabs++;
            else others++;
        }
        List<String> parts = new ArrayList<>();
        if (spaces > 0) parts.add(spaces + " 个空格");
        if (tabs > 0) parts.add(tabs + " 个 Tab");
        if (others > 0) parts.add(others + " 个其他空白");
        return String.join(" + ", parts);
    }

    private static List<Integer> findOccurrences(String haystack, String needle) {
        List<Integer> occurrences = new ArrayList<>();
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            occurrences.add(idx);
            idx += needle.length();
        }
        return occurrences;
    }

    private static int countNewlinesBefore(String text, int index) {
        int lines = 0;
        int limit = Math.min(index, text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') lines++;
        }
        return lines;
    }

    private static int lineStartOf(String text, int index) {
        return text.lastIndexOf('\n', index - 1) + 1;
    }

    private static String joinInts(List<Integer> values, int limit) {
        StringJoiner joiner = new StringJoiner("、");
        for (int i = 0; i < values.size() && i < limit; i++) {
            joiner.add(String.valueOf(values.get(i)));
        }
        return joiner.toString();
    }
}
