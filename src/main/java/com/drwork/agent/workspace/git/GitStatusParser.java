package com.drwork.agent.workspace.git;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析 {@code git status --porcelain=v1 -z --branch} 的输出（纯函数，可穷举测试）。
 * <p>
 * 为什么用 {@code -z}：不带时中文/空格路径会被转义成八进制（还需要 core.quotepath=false 配合），
 * 且重命名条目在一行里以 "old -> new" 拼接；带 {@code -z} 后字段以 NUL 分隔、路径原样、重命名多出
 * 一个"原路径"字段，解析最稳。示例：{@code ## main...origin/main [ahead 1, behind 2]\0 M a.txt\0RM b.txt\0a.txt\0}
 */
final class GitStatusParser {

    private static final Pattern AHEAD = Pattern.compile("ahead (\\d+)");
    private static final Pattern BEHIND = Pattern.compile("behind (\\d+)");

    private GitStatusParser() {
    }

    /** 解析结果：分支头信息 + 未提交变更（含重命名原路径的条目只保留新路径） */
    record Parsed(String branch, boolean detached, int ahead, int behind,
                  int staged, int unstaged, int untracked, int conflicted,
                  List<GitDtos.ChangeView> changes, boolean truncated) {
    }

    static Parsed parse(String output, int maxChanges) {
        String branch = null;
        boolean detached = false;
        int ahead = 0;
        int behind = 0;
        int staged = 0;
        int unstaged = 0;
        int untracked = 0;
        int conflicted = 0;
        List<GitDtos.ChangeView> changes = new ArrayList<>();

        if (output == null || output.isEmpty()) {
            return new Parsed(null, false, 0, 0, 0, 0, 0, 0, List.of(), false);
        }
        String[] tokens = output.split("\0", -1);
        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i];
            if (token.isEmpty()) continue;
            if (token.startsWith("## ")) {
                Header header = parseHeader(token.substring(3));
                branch = header.branch();
                detached = header.detached();
                ahead = header.ahead();
                behind = header.behind();
                continue;
            }
            if (token.length() < 3) continue;
            char x = token.charAt(0);
            char y = token.charAt(1);
            String path = token.substring(3);
            // 重命名/复制条目在 -z 下紧跟一个原路径字段，跳过它避免被当成独立条目
            if ("RC".indexOf(x) >= 0 || "RC".indexOf(y) >= 0) {
                if (i + 1 < tokens.length) i++;
            }
            boolean ignored = x == '!' && y == '!';
            if (ignored) continue;
            if (x == '?' && y == '?') {
                untracked++;
            } else {
                if (isUnmerged(x, y)) {
                    conflicted++;
                } else {
                    if (x != ' ') staged++;
                    if (y != ' ') unstaged++;
                }
            }
            changes.add(new GitDtos.ChangeView(path, String.valueOf(x), String.valueOf(y)));
        }
        // git 默认按路径排序，这里再排一次保证截断与展示顺序稳定（与 git 输出语义一致）
        changes.sort(Comparator.comparing(GitDtos.ChangeView::path));
        boolean truncated = maxChanges > 0 && changes.size() > maxChanges;
        if (truncated) {
            changes = new ArrayList<>(changes.subList(0, maxChanges));
        }
        return new Parsed(branch, detached, ahead, behind, staged, unstaged, untracked, conflicted,
                List.copyOf(changes), truncated);
    }

    private static boolean isUnmerged(char x, char y) {
        String pair = "" + x + y;
        return switch (pair) {
            case "DD", "AU", "UD", "UA", "DU", "AA", "UU" -> true;
            default -> false;
        };
    }

    private record Header(String branch, boolean detached, int ahead, int behind) {
    }

    private static Header parseHeader(String info) {
        if (info.startsWith("HEAD (no branch)")) {
            return new Header(null, true, 0, 0);
        }
        if (info.startsWith("No commits yet on ")) {
            return new Header(info.substring("No commits yet on ".length()).trim(), false, 0, 0);
        }
        if (info.startsWith("Initial commit on ")) {
            return new Header(info.substring("Initial commit on ".length()).trim(), false, 0, 0);
        }
        int sep = info.indexOf("...");
        String left = sep >= 0 ? info.substring(0, sep) : info;
        String right = sep >= 0 ? info.substring(sep + 3) : "";
        int bracket = left.indexOf(" [");
        if (bracket >= 0) left = left.substring(0, bracket);
        int ahead = matchInt(AHEAD, right);
        int behind = matchInt(BEHIND, right);
        return new Header(left.trim(), false, ahead, behind);
    }

    private static int matchInt(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }
}
