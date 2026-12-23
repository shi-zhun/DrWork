package com.drwork.agent.skill;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillDtos;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.tool.ToolRegistry;
import com.drwork.agent.workspace.WorkspaceContextHolder;
import com.drwork.agent.workspace.WorkspaceContextResolver;
import com.drwork.agent.workspace.WorkspaceIntent;
import com.drwork.agent.workspace.WorkspacePathResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * 技能发现 (V4.1 重构): 三级目录扫描 + 短 TTL 缓存（按工作区根分桶）。
 * <p>
 * <b>三级优先级</b>: 用户级 > 工作区级 > 内置级。同名后者覆盖前者；损坏技能进 errors，不影响其他技能。
 * <p>
 * <b>分桶与不可变快照</b>: 缓存 key 是工作区根真实路径（无工作区用固定常量 key），
 * {@link SkillDtos.SkillList} 与 {@code name → Path} 放在同一个不可变 {@link Snapshot} 里一次读写，
 * 避免跨工作区全局单槽缓存互相覆盖导致 {@code list} 与 {@code dirOf} 之间串工作区 (TOCTOU)。
 * <p>
 * <b>路径安全</b>: 工作区级经 {@code WorkspacePathResolver} 校验；跳过符号链接子目录/资源；
 * 固定根用 {@code toRealPath()} 规范化（根自身是软链/junction 时以真实路径为根），根不存在时回退逻辑路径。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SkillDiscovery {

    public static final String SRC_BUILTIN = "BUILTIN";
    public static final String SRC_WORKSPACE = "WORKSPACE";
    public static final String SRC_USER = "USER";
    private static final String NO_WORKSPACE_KEY = "<no-workspace>";
    private static final String META_FILE = "_skillhub_meta.json";
    private static final int MAX_BUCKETS = 128;

    private final SkillProperties props;
    private final WorkspacePathResolver workspacePathResolver;
    private final WorkspaceContextResolver workspaceContextResolver;
    private final ToolRegistry toolRegistry;

    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();

    private record Snapshot(long createdAtMs, String fingerprint,
                            SkillDtos.SkillList result, Map<String, Path> skillDirs) {}

    /** 列出当前上下文（ThreadLocal sessionId，若有）可见技能 */
    public SkillDtos.SkillList list(boolean forceReload) {
        return list(forceReload, WorkspaceContextHolder.sessionId());
    }

    /** 列出指定 session 工作区视角下可见技能；sessionId 为空时回退当前线程上下文 */
    public SkillDtos.SkillList list(boolean forceReload, String sessionId) {
        return snapshot(forceReload, sessionId).result();
    }

    /** 按名定位当前上下文可见技能目录；不存在返回 null */
    public Path dirOf(String name) {
        return dirOf(name, WorkspaceContextHolder.sessionId());
    }

    /** 只读当次快照的 name→dir 映射，不依赖外部先调 list 的顺序 */
    public Path dirOf(String name, String sessionId) {
        return snapshot(false, sessionId).skillDirs().get(name);
    }

    /** 写入后立即失效全部桶（工作区/用户目录变更即时生效） */
    public void invalidate() {
        snapshots.clear();
    }

    private Snapshot snapshot(boolean forceReload, String sessionId) {
        Path wsRoot = workspaceRootOrNull(sessionId);
        String key = wsRoot != null ? wsRoot.toString() : NO_WORKSPACE_KEY;
        String fingerprint = fingerprint(wsRoot);
        Snapshot hit = snapshots.get(key);
        long ttlMs = props.getCacheTtlSeconds() * 1000L;
        if (!forceReload && hit != null
                && System.currentTimeMillis() - hit.createdAtMs() < ttlMs
                && hit.fingerprint().equals(fingerprint)) {
            return hit;
        }
        Snapshot fresh = scanAll(wsRoot, fingerprint);
        if (snapshots.size() >= MAX_BUCKETS) snapshots.clear();
        snapshots.put(key, fresh);
        log.info("技能扫描完成: ws={}, {} 个技能, {} 个错误", key, fresh.result().items().size(), fresh.result().errors().size());
        return fresh;
    }

    /** 扫描全部三级目录并按优先级合并（目录列表与索引同快照产出） */
    private Snapshot scanAll(Path wsRoot, String fingerprint) {
        Map<String, SkillDtos.SkillItem> byName = new LinkedHashMap<>();
        Map<String, Path> dirs = new LinkedHashMap<>();
        List<SkillDtos.SkillError> errors = new ArrayList<>();

        scanRoot(builtinRoot(), SRC_BUILTIN, false, byName, dirs, errors);
        scanRoot(wsRoot, SRC_WORKSPACE, true, byName, dirs, errors);
        scanRoot(userRoot(), SRC_USER, true, byName, dirs, errors);

        List<SkillDtos.SkillItem> items = new ArrayList<>(byName.values());
        items.sort(Comparator.comparing(SkillDtos.SkillItem::name));
        SkillDtos.SkillList result = new SkillDtos.SkillList(List.copyOf(items), List.copyOf(errors));
        return new Snapshot(System.currentTimeMillis(), fingerprint, result, Map.copyOf(dirs));
    }

    /** 扫描单个根目录；跳过符号链接子目录，并校验真实路径仍在根内 */
    private void scanRoot(Path root, String source, boolean editable,
                          Map<String, SkillDtos.SkillItem> byName, Map<String, Path> dirs,
                          List<SkillDtos.SkillError> errors) {
        if (root == null || !Files.isDirectory(root)) return;
        Path realRoot;
        try {
            realRoot = root.toRealPath();
        } catch (IOException e) {
            errors.add(new SkillDtos.SkillError(source, root.toString(), "解析技能根目录失败: " + e.getMessage()));
            return;
        }
        try (Stream<Path> children = Files.list(root)) {
            List<Path> dirList = children
                    .filter(p -> !Files.isSymbolicLink(p) && Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))
                    .sorted().toList();
            for (Path dir : dirList) {
                try {
                    if (!dir.toRealPath().startsWith(realRoot)) {
                        errors.add(new SkillDtos.SkillError(source, dir.getFileName().toString(), "技能目录越出根目录，已跳过"));
                        continue;
                    }
                    SkillDtos.SkillItem item = readSkill(dir, source, editable);
                    byName.put(item.name(), item);
                    dirs.put(item.name(), dir);
                } catch (BusinessException e) {
                    errors.add(new SkillDtos.SkillError(source, dir.getFileName().toString(), e.getMessage()));
                } catch (IOException e) {
                    errors.add(new SkillDtos.SkillError(source, dir.getFileName().toString(), "读取技能失败: " + e.getMessage()));
                }
            }
        } catch (IOException e) {
            errors.add(new SkillDtos.SkillError(source, root.toString(), "扫描技能目录失败: " + e.getMessage()));
        }
    }

    /** 读取单个技能目录并组装目录项（含 5 个扩展字段，全部非 null 合理值） */
    private SkillDtos.SkillItem readSkill(Path dir, String source, boolean editable) throws IOException {
        Path skillMd = dir.resolve("SKILL.md");
        if (Files.isSymbolicLink(skillMd) || !Files.isRegularFile(skillMd, LinkOption.NOFOLLOW_LINKS)) {
            throw new BusinessException(400, "缺少 SKILL.md", "SKILL_FORMAT_INVALID");
        }
        String markdown = Files.readString(skillMd, StandardCharsets.UTF_8);
        Map<String, String> resources = readResources(dir, props);
        SkillFormat.Parsed parsed = SkillFormat.parse(markdown, resources, props);
        if (!dir.getFileName().toString().equals(parsed.name())) {
            log.warn("技能目录名与 frontmatter.name 不一致: dir={}, name={}", dir.getFileName(), parsed.name());
        }
        String displayName = parsed.displayName() == null || parsed.displayName().isBlank()
                ? dir.getFileName().toString() : parsed.displayName();
        String sourceRef = parsed.sourceRef() != null ? parsed.sourceRef() : readSidecarSourceRef(dir);
        List<String> missing = missingTools(parsed.allowedTools());
        String updatedAt = Files.getLastModifiedTime(skillMd).toInstant().toString();
        return new SkillDtos.SkillItem(
                parsed.name(), displayName, parsed.description(), source,
                parsed.allowedTools(), List.copyOf(resources.keySet()), editable, parsed.disable(),
                parsed.categoryId() != null ? parsed.categoryId() : "",
                sourceRef != null ? sourceRef : "", missing, parsed.instructionsPending(), updatedAt);
    }

    private String readSidecarSourceRef(Path dir) {
        try {
            Path meta = dir.resolve(META_FILE);
            if (Files.isSymbolicLink(meta) || !Files.isRegularFile(meta, LinkOption.NOFOLLOW_LINKS)) return null;
            Object v = SkillJson.readMap(Files.readString(meta, StandardCharsets.UTF_8)).get("sourceRef");
            return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v);
        } catch (Exception e) {
            return null; // 血缘是辅助信息，读不到不影响技能扫描
        }
    }

    private List<String> missingTools(List<String> required) {
        if (required == null || required.isEmpty()) return List.of();
        List<String> missing = new ArrayList<>();
        for (String t : required) {
            if (toolRegistry == null || toolRegistry.getTool(t) == null) missing.add(t);
        }
        return List.copyOf(missing);
    }

    /**
     * 读取 references/、assets/、scripts/ 下的文本文件；跳过符号链接与二进制资产。
     * <p>
     * <b>边遍历边校验上限</b>: 每读一个文件立即检查单文件字符、累计条目数和总字符数，
     * 一旦超限立刻中止抛 400（该畸形技能进 errors），绝不把几百 MB 全读进 map 才报错。
     */
    static Map<String, String> readResources(Path dir, SkillProperties props) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        long maxBytes = Math.max(props.getMaxScriptChars(), props.getMaxResourceChars()) * 4L;
        long totalChars = 0;
        for (String sub : List.of("references", "assets", "scripts")) {
            Path base = dir.resolve(sub);
            if (Files.isSymbolicLink(base) || !Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) continue;
            List<Path> candidates;
            try (Stream<Path> files = Files.walk(base)) {
                candidates = files.filter(f -> !Files.isSymbolicLink(f)
                        && Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).sorted().toList();
            }
            for (Path f : candidates) {
                if (hasSymlinkBetween(base, f)) continue; // 中间层目录链接也不跟随穿透
                String rel = base.getParent().relativize(f).toString().replace('\\', '/');
                if (Files.size(f) > maxBytes) {
                    throw new BusinessException(400, "技能文件过大: " + rel + " (字节上限 " + maxBytes + ")", "SKILL_FORMAT_INVALID");
                }
                String content;
                try {
                    content = Files.readString(f, StandardCharsets.UTF_8);
                } catch (CharacterCodingException e) {
                    continue; // 二进制资产保留在磁盘供导出，不进文本资源表
                }
                int charLimit = rel.startsWith(SkillFormat.SCRIPTS_PREFIX)
                        ? props.getMaxScriptChars() : props.getMaxResourceChars();
                if (content.length() > charLimit) {
                    throw new BusinessException(400, "技能文件过大: " + rel + " (上限 " + charLimit + " 字符)", "SKILL_FORMAT_INVALID");
                }
                if (out.size() + 1 > props.getMaxResourceCount()) {
                    throw new BusinessException(400, "参考资源条目过多 (上限 " + props.getMaxResourceCount() + ")", "SKILL_FORMAT_INVALID");
                }
                totalChars += content.length();
                if (totalChars > props.getMaxResourcesTotalChars()) {
                    throw new BusinessException(400, "技能文件总量过大 (上限 " + props.getMaxResourcesTotalChars() + " 字符)",
                            "SKILL_FORMAT_INVALID");
                }
                out.put(rel, content);
            }
        }
        return out;
    }

    private static boolean hasSymlinkBetween(Path base, Path file) {
        Path cur = file.getParent();
        while (cur != null && cur.startsWith(base)) {
            if (Files.isSymbolicLink(cur)) return true;
            if (cur.equals(base)) break;
            cur = cur.getParent();
        }
        return false;
    }

    private Path builtinRoot() {
        return safeRoot(Paths.get(props.getBuiltinDir()).toAbsolutePath().normalize());
    }

    private Path userRoot() {
        return userSkillsRoot();
    }

    /** 用户级技能根（规范化口径与扫描一致：存在则真实路径，不存在则逻辑绝对 normalize 路径） */
    public Path userSkillsRoot() {
        return safeRoot(Paths.get(System.getProperty("user.home"), props.getUserRelDir()));
    }

    /**
     * 按 sessionId 解析工作区级根（不依赖 ThreadLocal 绑空间结果）；sessionId 为空时回退 currentOrNull()。
     * 未绑定空间返回 null；越界/软链接逃逸等 BusinessException 记 warn 并返回 null，不拖垮其它两级扫描。
     */
    Path workspaceRootOrNull(String sessionId) {
        try {
            WorkspaceEntity workspace = (sessionId != null && !sessionId.isBlank())
                    ? workspaceContextResolver.resolveForSession(sessionId)
                    : workspaceContextResolver.currentOrNull();
            if (workspace == null) return null;
            Path resolved = workspacePathResolver.resolve(workspace, props.getWorkspaceRelDir(), WorkspaceIntent.READ);
            return resolved == null ? null : safeRoot(resolved);
        } catch (BusinessException e) {
            log.warn("工作区技能目录解析跳过: sessionId={}, err={}", sessionId, e.getMessage());
            return null;
        }
    }

    /** 根规范化：存在则返回 toRealPath（容忍根本身是软链/junction），不存在返回逻辑绝对 normalize 路径 */
    private static Path safeRoot(Path root) {
        if (root == null) return null;
        Path abs = root.toAbsolutePath().normalize();
        try {
            return abs.toRealPath();
        } catch (IOException e) {
            return abs;
        }
    }

    /** mtime 指纹: 基于本次解析出的同一组根目录计算，与扫描输入一致 */
    private String fingerprint(Path wsRoot) {
        StringBuilder sb = new StringBuilder();
        sb.append(props.getCacheTtlSeconds()).append('|');
        for (Path root : Arrays.asList(builtinRoot(), wsRoot, userRoot())) {
            if (root == null || !Files.isDirectory(root)) continue;
            sb.append(root).append(':').append(mtime(root)).append(';');
        }
        return sb.toString();
    }

    private static long mtime(Path root) {
        long max = 0;
        try (Stream<Path> files = Files.walk(root, 3)) {
            for (Path p : files.toList()) {
                try {
                    max = Math.max(max, Files.getLastModifiedTime(p, LinkOption.NOFOLLOW_LINKS).toMillis());
                } catch (IOException ignored) {
                    // 单个文件读不到时间戳不影响整体指纹
                }
            }
        } catch (IOException ignored) {
            return 0;
        }
        return max;
    }
}
