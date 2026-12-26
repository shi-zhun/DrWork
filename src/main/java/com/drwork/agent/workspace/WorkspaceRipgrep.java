package com.drwork.agent.workspace;

import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * {@code workspace_search} 的 ripgrep 加速通道(V4.1 优化)。
 * <p>
 * 只做"找命中行号": 用固定参数直接拉起 rg({@code --vimgrep}, 不经过 shell), 输出
 * {@code 相对路径:行号:列号:命中文本}, 解析成 路径 → 行号列表。真正的拒绝列表、真实路径、
 * 文件大小、编码解码、上下文渲染仍由 {@link WorkspaceSearchService} 用 Java 复检/复用 ——
 * rg 只是加速扫描, 不能越过安全边界。
 * <p>
 * 失败语义: rg 不存在 / 启动失败 / Java 与 Rust 正则语法不兼容(exit 2 且无结果) 一律返回
 * {@link Optional#empty()} 让调用方回退原来的 Java 扫描, 行为不退化; 超时返回带 timedOut
 * 标记的结果由上层给出明确提示, 不无限等待。
 */
@Slf4j
final class WorkspaceRipgrep {

    /** 解析结果: 按首次出现顺序记录文件与命中行号; hitLimit = 已达到上限被提前终止 */
    record Result(Map<String, List<Integer>> hitsByRel, boolean hitLimit, boolean timedOut) {
    }

    private final WorkspaceProperties properties;

    WorkspaceRipgrep(WorkspaceProperties properties) {
        this.properties = properties;
    }

    Optional<Result> search(Path base, String pattern, String glob) {
        WorkspaceProperties.SearchConfig cfg = properties.getSearch();
        if (cfg == null || !"auto".equalsIgnoreCase(cfg.getEngine())) return Optional.empty();
        if (cfg.getRipgrepTimeoutMs() <= 0) return Optional.empty();
        Process process = start(base, buildArgs(pattern, glob), cfg);
        if (process == null) return Optional.empty();

        CompletableFuture<Result> parser = CompletableFuture.supplyAsync(() -> parse(process));
        boolean finished;
        try {
            finished = process.waitFor(cfg.getRipgrepTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            return Optional.empty();
        }
        if (!finished) process.destroyForcibly();
        Result result;
        try {
            result = parser.get(2, TimeUnit.SECONDS);
        } catch (Exception e) {
            process.destroyForcibly();
            return Optional.empty();
        }
        if (!finished) return Optional.of(new Result(result.hitsByRel(), result.hitLimit(), true));

        int exit;
        try {
            exit = process.exitValue();
        } catch (IllegalThreadStateException e) {
            process.destroyForcibly();
            return Optional.empty();
        }
        // exit 2 = 用法/正则错误(如 Rust regex 不支持 lookaround); 无任何结果时回退 Java 实现
        if (exit == 2 && result.hitsByRel().isEmpty()) {
            log.debug("ripgrep 不兼容或执行失败, 回退 Java 搜索: pattern={}", pattern);
            return Optional.empty();
        }
        return Optional.of(result);
    }

    private Process start(Path base, List<String> args, WorkspaceProperties.SearchConfig cfg) {
        List<String> candidates = new ArrayList<>();
        String configured = cfg.getRipgrepPath();
        if (configured != null && !configured.isBlank()) {
            candidates.add(configured.strip());
        } else {
            // 先项目自带二进制(不依赖运行环境 PATH / 其它工具缓存), 再回退系统 PATH
            String bundled = bundledPath();
            if (bundled != null) candidates.add(bundled);
            candidates.add("rg");
            if (isWindows()) candidates.add("rg.exe");
        }
        for (String exe : candidates) {
            List<String> cmd = new ArrayList<>();
            cmd.add(exe);
            cmd.addAll(args);
            try {
                return new ProcessBuilder(cmd)
                        .directory(base.toFile())
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start();
            } catch (IOException e) {
                log.debug("启动 {} 失败, 尝试下一个候选: {}", exe, e.getMessage());
            }
        }
        return null;
    }

    private List<String> buildArgs(String pattern, String glob) {
        List<String> args = new ArrayList<>();
        args.add("--vimgrep");
        args.add("--no-heading");
        args.add("--color=never");
        args.add("--no-messages");
        args.add("--no-config");
        args.add("--hidden");
        args.add("--no-ignore");
        args.add("--max-filesize=" + properties.getMaxFileSize().toBytes());
        args.add("--max-depth=" + properties.getMaxDepth());
        if (glob != null && !glob.isBlank()) args.add("--iglob=" + glob);
        // 排除规则只是让 rg 少读敏感/忽略目录; 输出路径仍会在上层逐条复检, 不依赖 glob 做安全闸
        for (String ex : excludeGlobs()) args.add("--iglob=" + ex);
        args.add("--");
        args.add(pattern);
        args.add(".");
        return args;
    }

    /**
     * 把树里配置的 defaultIgnore 与 denyRead 翻译成 rg 的排除 glob(不区分大小写)。
     * <p>规则口径对齐 WorkspacePathResolver: 含 {@code /} 按前缀、以 {@code *.} 开头按后缀、
     * 其余按任一路径段名。翻译不完整也没关系 —— 渲染前还会走一遍 Resolver 拒绝校验。
     */
    private Set<String> excludeGlobs() {
        Set<String> out = new LinkedHashSet<>();
        for (String name : properties.getDefaultIgnore()) {
            if (name == null || name.isBlank()) continue;
            out.add("!**/" + name + "/**");
            out.add("!" + name + "/**");
        }
        for (String raw : properties.getDenyRead()) {
            if (raw == null || raw.isBlank()) continue;
            String p = raw.trim().replace('\\', '/');
            if (p.contains("/")) {
                while (p.startsWith("/")) p = p.substring(1);
                while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
                if (p.isEmpty()) continue;
                out.add("!" + p);
                out.add("!" + p + "/**");
                out.add("!**/" + p);
                out.add("!**/" + p + "/**");
            } else if (p.startsWith("*.")) {
                String suffix = p.substring(1); // ".env"
                out.add("!**/*" + suffix);
                out.add("!*" + suffix);
            } else {
                out.add("!**/" + p);
                out.add("!**/" + p + "/**");
                out.add("!" + p);
                out.add("!" + p + "/**");
            }
        }
        return out;
    }

    /** 流式读 rg 输出, 达到全局命中上限时主动终止进程(避免被超大结果拖垮) */
    private static Result parse(Process process) {
        Map<String, List<Integer>> hitsByRel = new LinkedHashMap<>();
        boolean hitLimit = false;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            int total = 0;
            while ((line = reader.readLine()) != null) {
                int c1 = line.indexOf(':');
                if (c1 <= 0) continue;
                int c2 = line.indexOf(':', c1 + 1);
                if (c2 < 0) continue;
                String rel = line.substring(0, c1).replace('\\', '/');
                while (rel.startsWith("./")) rel = rel.substring(2);
                int lineNo;
                try {
                    lineNo = Integer.parseInt(line.substring(c1 + 1, c2));
                } catch (NumberFormatException e) {
                    continue;
                }
                if (rel.isEmpty() || lineNo <= 0) continue;
                List<Integer> lines = hitsByRel.computeIfAbsent(rel, k -> new ArrayList<>());
                if (lines.contains(lineNo)) continue;
                lines.add(lineNo);
                total++;
                if (total >= WorkspaceSearchService.MAX_SEARCH_HITS) {
                    hitLimit = true;
                    process.destroyForcibly();
                    break;
                }
            }
        } catch (IOException e) {
            // 进程被主动终止时 readLine 可能抛异常; 已收集到的命中仍然有效
            log.debug("读取 ripgrep 输出中断: {}", e.getMessage());
        }
        return new Result(hitsByRel, hitLimit, false);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /**
     * 项目自带的平台二进制路径：{@code <user.dir>/tools/ripgrep/<platform>/rg(.exe)}。
     * <p>平台目录取当前 OS/架构；不存在返回 null(调用方继续找 PATH)。
     * 不扫描 OpenCode 等第三方工具缓存目录 —— 那些路径带版本号且不受本项目控制。
     */
    static String bundledPath() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String arch = System.getProperty("os.arch", "").toLowerCase();
        boolean arm = arch.contains("aarch64") || arch.contains("arm64");
        String platform;
        String exe;
        if (os.contains("win")) {
            if (arm) return null; // 当前只随仓发布 win-x64; 需要时按 README 补 win-arm64 目录
            platform = "win-x64";
            exe = "rg.exe";
        } else if (os.contains("mac")) {
            platform = arm ? "macos-arm64" : "macos-x64";
            exe = "rg";
        } else {
            platform = arm ? "linux-arm64" : "linux-x64";
            exe = "rg";
        }
        String dir = System.getProperty("user.dir", ".");
        Path p = java.nio.file.Paths.get(dir, "tools", "ripgrep", platform, exe)
                .toAbsolutePath().normalize();
        return java.nio.file.Files.isRegularFile(p) ? p.toString() : null;
    }
}
