package com.drwork.agent.workspace;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.WorkspaceEntity;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 工作区文件内容搜索(V4.1 优化: 拆出 WorkspaceFileService 的搜索实现)。
 * <p>
 * 有两条路径:
 * <ul>
 *   <li><b>ripgrep 加速</b>({@code search.engine=auto} 且本机有 rg): 只让 rg 找命中行号,
 *       安全复检/解码/上下文渲染仍走本类 Java 逻辑;</li>
 *   <li><b>Java 兜底</b>: 沿用原 {@code walkFileTree + Pattern} 实现, 保证无 rg、正则不兼容
 *       或超时场景行为不退化。</li>
 * </ul>
 * 两条路径共用同一套拒绝名单、真实路径校验、命中上限与字符预算, 返回格式一致。
 */
@Slf4j
final class WorkspaceSearchService {

    /** 单次搜索最多回多少处命中: 带上下文后真正的上限通常先被字符预算撞到 */
    static final int MAX_SEARCH_HITS = 30;
    /** 结果头部的字符预留(命中数 + 两条截断提示) */
    private static final int HEADER_RESERVE = 400;
    /** 单行展示上限: 压缩产物或超长 SQL 一行就能把预算吃光 */
    private static final int MAX_HIT_LINE_CHARS = 300;
    /** 二进制探测窗口, 对齐 WorkspaceFileService */
    private static final int BINARY_PROBE_BYTES = 8192;

    private final WorkspaceProperties properties;
    private final WorkspacePathResolver resolver;
    private final WorkspaceFileService fileService;

    WorkspaceSearchService(WorkspaceProperties properties, WorkspacePathResolver resolver,
                           WorkspaceFileService fileService) {
        this.properties = properties;
        this.resolver = resolver;
        this.fileService = fileService;
    }

    /**
     * 按正则搜索文件内容, 命中行前后带上下文。
     * <p>contextLines 为 null 用配置默认值; 超过上限按上限执行。
     */
    String search(WorkspaceEntity workspace, String pattern, String relPath, String glob,
                  Integer contextLines) {
        if (pattern == null || pattern.isBlank()) {
            throw new BusinessException(400, "请提供要搜索的 pattern(正则表达式)");
        }
        Pattern regex;
        try {
            regex = Pattern.compile(pattern);
        } catch (PatternSyntaxException e) {
            throw new BusinessException(400, "正则表达式非法: " + e.getMessage());
        }
        Path base = resolver.resolve(workspace, relPath, WorkspaceIntent.READ);
        if (!Files.isDirectory(base)) {
            throw new BusinessException(400, "搜索起点必须是目录: " + relPath);
        }
        int ctx = contextLines == null
                ? properties.getSearchContextLines()
                : Math.max(0, Math.min(contextLines, properties.getSearchMaxContextLines()));

        Optional<WorkspaceRipgrep.Result> fast = new WorkspaceRipgrep(properties).search(base, pattern, glob);
        if (fast.isPresent()) {
            WorkspaceRipgrep.Result r = fast.get();
            if (r.timedOut()) {
                return "[workspace_search] 搜索超时(" + properties.getSearch().getRipgrepTimeoutMs()
                        + "ms), 请缩小 path/glob 或改用更精确的 pattern";
            }
            return renderRipgrep(base, r, pattern, glob, ctx);
        }
        return searchJava(base, pattern, regex, glob, ctx);
    }

    // ===== 路径 1: ripgrep 只找行号, 渲染与安全复检复用 Java =====

    private String renderRipgrep(Path base, WorkspaceRipgrep.Result result, String pattern,
                                 String glob, int ctx) {
        int budget = Math.max(2000, properties.getMaxReadChars() - HEADER_RESERVE);
        StringBuilder body = new StringBuilder();
        int hits = 0;
        boolean hitLimit = result.hitLimit();
        boolean budgetLimit = false;
        boolean firstFile = true;

        List<String> rels = new ArrayList<>(result.hitsByRel().keySet());
        Collections.sort(rels);
        for (String rel : rels) {
            Path file = resolveCandidate(base, rel, glob);
            if (file == null) continue;
            List<Integer> rawLines = result.hitsByRel().get(rel);
            if (rawLines == null || rawLines.isEmpty()) continue;

            byte[] bytes;
            WorkspaceFileService.Decoded decoded;
            try {
                bytes = fileService.readAll(file);
                if (WorkspaceFileService.looksBinary(Arrays.copyOf(bytes, Math.min(bytes.length, BINARY_PROBE_BYTES)))) {
                    continue;
                }
                decoded = fileService.decode(bytes);
            } catch (Exception e) {
                log.debug("搜索跳过文件 {}: {}", file, e.getMessage());
                continue;
            }
            String[] lines = decoded.text().split("\n", -1);
            List<Integer> hitLines = new ArrayList<>();
            for (Integer ln : rawLines) {
                if (ln != null && ln >= 1 && ln <= lines.length) hitLines.add(ln);
            }
            if (hitLines.isEmpty()) continue;

            int remaining = MAX_SEARCH_HITS - hits;
            if (hitLines.size() > remaining) {
                hitLines = new ArrayList<>(hitLines.subList(0, Math.max(0, remaining)));
                hitLimit = true;
            }
            if (hitLines.isEmpty()) {
                hitLimit = true;
                break;
            }
            hits += hitLines.size();
            if (appendHitBlock(body, rel, lines, hitLines, ctx, budget, firstFile)) {
                budgetLimit = true;
                break;
            }
            firstFile = false;
        }
        if (hits == 0) return "[workspace_search] 未找到匹配: " + pattern + "  (已用 ripgrep 扫描)";
        return header(pattern, hits, hitLimit, budgetLimit, ctx) + body;
    }

    /**
     * rg 返回的相对路径安全复检: 必须落在 base 内、非符号链接逃逸、未被 denyRead 拒绝、
     * 大小不超限且符合 glob。与 Java 路径校验同源。
     */
    private Path resolveCandidate(Path base, String rel, String glob) {
        String norm = rel.replace('\\', '/');
        while (norm.startsWith("./")) norm = norm.substring(2);
        if (norm.isEmpty() || norm.startsWith("../") || norm.startsWith("/")) return null;
        try {
            Path file = base.resolve(norm).normalize();
            if (!file.startsWith(base) || !Files.isRegularFile(file)) return null;
            if (Files.size(file) > properties.getMaxFileSize().toBytes()) return null;
            if (glob != null && !glob.isBlank() && !matchGlob(file.getFileName().toString(), glob)) return null;
            if (!file.toRealPath().startsWith(base)) return null;
            return fileService.isDenied(base, file) ? null : file;
        } catch (Exception e) {
            return null;
        }
    }

    // ===== 路径 2: 原 Java 实现(无 rg / 正则不兼容 / 超时以外的回退) =====

    private String searchJava(Path base, String pattern, Pattern regex, String glob, int ctx) {
        JavaScan scan = new JavaScan(base, regex, glob, ctx);
        try {
            Files.walkFileTree(base, EnumSet.noneOf(java.nio.file.FileVisitOption.class),
                    properties.getMaxDepth(), scan);
        } catch (IOException e) {
            throw new BusinessException(500, "搜索失败: " + e.getMessage());
        }
        if (scan.hits == 0) {
            return "[workspace_search] 未找到匹配: " + pattern + "  (扫描 " + scan.scanned + " 个文件)";
        }
        return header(pattern, scan.hits, scan.hitLimit, scan.budgetLimit, ctx) + scan.body;
    }

    /** 一次 Java 扫描的可变状态; 超出方法行数限制所以独立成类 (原 search 内联的大段逻辑) */
    private final class JavaScan extends SimpleFileVisitor<Path> {
        private final Path base;
        private final Pattern regex;
        private final String glob;
        private final int ctx;
        private final long maxFile = properties.getMaxFileSize().toBytes();
        private final int budget = Math.max(2000, properties.getMaxReadChars() - HEADER_RESERVE);
        private final Set<String> ignored = new HashSet<>(properties.getDefaultIgnore());
        private final StringBuilder body = new StringBuilder();
        private int scanned;
        private int hits;
        private boolean hitLimit;
        private boolean budgetLimit;

        JavaScan(Path base, Pattern regex, String glob, int ctx) {
            this.base = base;
            this.regex = regex;
            this.glob = glob;
            this.ctx = ctx;
        }

        @Override
        public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
            if (!d.equals(base) && ignored.contains(d.getFileName().toString())) {
                return FileVisitResult.SKIP_SUBTREE;
            }
            if (!d.equals(base) && fileService.isDenied(base, d)) {
                return FileVisitResult.SKIP_SUBTREE;
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
            if (hits >= MAX_SEARCH_HITS || scanned >= properties.getMaxEntries()) {
                hitLimit = true;
                return FileVisitResult.TERMINATE;
            }
            String name = f.getFileName().toString();
            if (glob != null && !glob.isBlank() && !matchGlob(name, glob)) {
                return FileVisitResult.CONTINUE;
            }
            if (attrs.size() > maxFile || fileService.looksBinary(f)) {
                return FileVisitResult.CONTINUE;
            }
            if (fileService.isDenied(base, f)) return FileVisitResult.CONTINUE;
            try {
                if (!f.toRealPath().startsWith(base)) return FileVisitResult.CONTINUE;
            } catch (IOException e) {
                return FileVisitResult.CONTINUE;
            }
            scanned++;
            try {
                WorkspaceFileService.Decoded d = fileService.decode(fileService.readAll(f));
                String[] lines = d.text().split("\n", -1);
                String rel = base.relativize(f).toString().replace('\\', '/');
                List<Integer> hitLines = new ArrayList<>();
                for (int i = 0; i < lines.length; i++) {
                    if (!regex.matcher(lines[i]).find()) continue;
                    hitLines.add(i + 1);
                    if (hits + hitLines.size() >= MAX_SEARCH_HITS) {
                        hitLimit = true;
                        break;
                    }
                }
                if (hitLines.isEmpty()) return FileVisitResult.CONTINUE;
                boolean firstFile = hits == 0;
                hits += hitLines.size();
                if (appendHitBlock(body, rel, lines, hitLines, ctx, budget, firstFile)) {
                    budgetLimit = true;
                    return FileVisitResult.TERMINATE;
                }
            } catch (Exception e) {
                // 单个文件读失败不影响整体搜索
                log.debug("搜索跳过文件 {}: {}", f, e.getMessage());
            }
            return FileVisitResult.CONTINUE;
        }
    }

    // ===== 两条路径共用的结果格式化 =====

    private static String header(String pattern, int hits, boolean hitLimit, boolean budgetLimit, int ctx) {
        StringBuilder head = new StringBuilder("[workspace_search] ").append(pattern)
                .append("  命中 ").append(hits).append(" 处");
        if (hitLimit) {
            head.append(" (已达上限 ").append(MAX_SEARCH_HITS).append(" 处, 请缩小范围或指定 path/glob)");
        }
        if (budgetLimit) {
            head.append(" (结果已达字符上限, 后续命中未显示; 请缩小范围, 或用 workspace_read 精读具体位置)");
        }
        if (ctx == 0) {
            head.append("  [仅命中行, 传 contextLines 可带上下文]");
        }
        return head.append('\n').toString();
    }

    /**
     * 把一个文件的命中渲染成「命中行 ± ctx 行」的块并追加到 out; 重叠区间合并(理由见原实现)。
     *
     * @return true 表示字符预算到顶, 还有内容没放进来
     */
    private static boolean appendHitBlock(StringBuilder out, String rel, String[] lines,
                                          List<Integer> hitLines, int ctx, int budget,
                                          boolean firstFile) {
        Set<Integer> marks = new HashSet<>(hitLines);
        List<int[]> ranges = new ArrayList<>();
        for (int ln : hitLines) {
            int from = Math.max(1, ln - ctx);
            int to = Math.min(lines.length, ln + ctx);
            int[] last = ranges.isEmpty() ? null : ranges.get(ranges.size() - 1);
            if (last != null && from <= last[1] + 1) {
                last[1] = Math.max(last[1], to);
            } else {
                ranges.add(new int[]{from, to});
            }
        }

        out.append('\n').append(rel).append("  (").append(hitLines.size()).append(" 处命中)\n");
        int shown = 0;
        int emitted = 0;
        for (int[] range : ranges) {
            if (shown > 0 && range[0] > shown + 1) out.append("      …\n");
            for (int n = range[0]; n <= range[1]; n++) {
                String text = lines[n - 1];
                if (text.length() > MAX_HIT_LINE_CHARS) {
                    text = text.substring(0, MAX_HIT_LINE_CHARS) + "…";
                }
                String line = (marks.contains(n) ? "  > " : "    ")
                        + String.format("%5d| ", n) + text;
                if (out.length() + line.length() > budget) {
                    if (emitted > 0 || !firstFile) return true;
                    int room = Math.max(1, budget - out.length() - 16);
                    out.append(line, 0, Math.min(line.length(), room)).append(" …\n");
                    return true;
                }
                out.append(line).append('\n');
                emitted++;
            }
            shown = range[1];
        }
        return false;
    }

    private static boolean matchGlob(String name, String glob) {
        String regex = glob.replace(".", "\\.").replace("*", ".*").replace("?", ".");
        return name.matches("(?i)" + regex);
    }
}
