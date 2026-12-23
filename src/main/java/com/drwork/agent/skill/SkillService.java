package com.drwork.agent.skill;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillDtos;
import com.drwork.agent.tool.ToolRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 技能生命周期 (V4.1 重构): 文件 CRUD + 导入导出, 运行时真相是磁盘上的 SKILL.md 目录包。
 * <p>
 * <b>校验先于落盘</b>: create/update 先在内存构造完整 {@link SkillFormat.Parsed} 并经
 * {@link SkillFormat#parse} 全量校验（frontmatter 必填/正文非空与长度/资源路径与数量与字符上限），
 * 通过后才写盘 —— 杜绝 400 校验失败后留下脏目录导致重试撞 409。
 * <p>
 * 用户 id 参数保留在签名上只为兼容市场/编排层的调用形状, 归属已由目录层级决定。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkillService {

    private static final String SKILL_MD = "SKILL.md";
    private static final String META_FILE = "_skillhub_meta.json";

    private final SkillProperties props;
    private final SkillDiscovery discovery;
    private final ToolRegistry toolRegistry;

    // ===== 查询 =====

    /** 列表: 走当前上下文分桶的扫描缓存, forceReload=true 时强制重扫 */
    public SkillDtos.SkillList list(boolean forceReload) {
        return discovery.list(forceReload);
    }

    /** 列表（指定 session 视角，供会话 prompt 注入使用） */
    public SkillDtos.SkillList list(boolean forceReload, String sessionId) {
        return discovery.list(forceReload, sessionId);
    }

    /** 详情: 读取 SKILL.md 正文与资源内容 */
    public SkillDtos.SkillView get(String name, String userId, boolean isAdmin) {
        Path dir = discovery.dirOf(name);
        return toView(findItem(name), dir, true);
    }

    /** 已发现技能的实际目录(含内置/工作区/用户级); 不存在 404 */
    public Path dirOf(String name) {
        Path dir = discovery.dirOf(name);
        if (dir == null) {
            throw new BusinessException(404, "技能不存在: " + name, "SKILL_NOT_FOUND");
        }
        return dir;
    }

    /** 按 session 工作区视角定位技能目录（供需要显式 sessionId 的调用方重载使用） */
    public Path dirOf(String name, String sessionId) {
        Path dir = discovery.dirOf(name, sessionId);
        if (dir == null) {
            throw new BusinessException(404, "技能不存在: " + name, "SKILL_NOT_FOUND");
        }
        return dir;
    }

    /** 解析一个技能目录(供整包导入在校验临时目录时复用同一套规则) */
    public SkillFormat.Parsed parseDir(Path dir) {
        return readParsed(dir);
    }

    // ===== 创建 / 更新 / 删除 =====

    /**
     * 创建技能: 写到用户级目录。允许与内置技能同名（用户级覆盖内置，SPEC US5）；
     * 用户级目录已存在同名才 409。落盘前完成全量校验与用户级数量上限检查。
     */
    public SkillDtos.SkillView create(SkillDtos.SaveSkillRequest req, String userId) {
        if (req == null) throw invalid("创建请求不能为空");
        String name = requireName(req.getName());
        Path root = discovery.userSkillsRoot();
        Path dir = root.resolve(name).normalize();
        if (!dir.startsWith(root) || dir.equals(root)) {
            throw invalid("非法技能目录: " + name);
        }
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(dir)) {
            throw new BusinessException(409, "技能已存在: " + name, "SKILL_EXISTS");
        }
        checkUserSkillLimit(root);
        SkillFormat.Parsed validated = buildValidated(req, name, false, null,
                Boolean.TRUE.equals(req.getInstructionsPending()), req.getSourceRef());
        try {
            SkillFileStore.writeFiles(dir, validated, false, Set.of());
        } catch (RuntimeException e) {
            SkillFileStore.deleteQuietly(dir); // 写盘异常也不留半拉子目录
            discovery.invalidate();
            throw e;
        }
        discovery.invalidate();
        log.info("技能创建: {} (user)", name);
        return get(name, userId, false);
    }

    /** 更新技能: 名称必须与路径 id 一致；内置不可改；req.resources==null 时保留磁盘旧资源 */
    public SkillDtos.SkillView update(String id, SkillDtos.SaveSkillRequest req, String userId, boolean isAdmin) {
        String name = requireName(id);
        if (req == null) throw invalid("更新请求不能为空");
        if (req.getName() != null && !req.getName().isBlank() && !name.equals(req.getName().trim())) {
            throw new BusinessException(400, "更新技能名称与路径标识不一致: id=" + name + ", name=" + req.getName(),
                    "SKILL_NAME_MISMATCH");
        }
        Path dir = writableDir(name);
        SkillFormat.Parsed existing = readParsed(dir);
        Map<String, String> resources = req.getResources() != null ? req.getResources() : existing.resources();
        String sourceRef = (req.getSourceRef() != null && !req.getSourceRef().isBlank())
                ? req.getSourceRef() : existing.sourceRef();
        // 更新保存新正文即视为补全：instructionsPending 传 false（若仍含占位正文特征则由内容派生保留 true）
        SkillFormat.Parsed validated = buildValidated(req, name, existing.disable(), existing, false, sourceRef, resources);
        SkillFileStore.writeFiles(dir, validated, req.getResources() != null, existing.resources().keySet());
        discovery.invalidate();
        log.info("技能更新: {}", name);
        return get(name, userId, isAdmin);
    }

    /** 删除技能: 内置级不可删 */
    public void delete(String id, String userId, boolean isAdmin) {
        Path dir = writableDir(id);
        SkillFileStore.deleteTree(dir);
        discovery.invalidate();
        log.info("技能删除: {}", id);
    }

    // ===== 整包导入落盘 =====

    /**
     * 整包导入落盘: 同名默认 409，overwrite=true 覆盖；内置级不可覆盖(400)。
     * 覆盖采用同级临时目录 + 备份回滚的原子替换，绝不先删原目录再拷贝。
     */
    public SkillDtos.ImportResult importExtracted(Path sourceDir, boolean overwrite, String userId) {
        if (sourceDir == null || Files.isSymbolicLink(sourceDir)) {
            throw new BusinessException(400, "导入源目录非法", "SKILL_PACKAGE_INVALID");
        }
        SkillFormat.Parsed parsed = readParsed(sourceDir);
        String name = parsed.name();
        SkillDtos.SkillList list = discovery.list(false);
        SkillDtos.SkillItem existing = list.items().stream()
                .filter(i -> i.name().equals(name)).findFirst().orElse(null);
        if (existing != null && !overwrite) {
            throw new BusinessException(409,
                    "已存在同名技能: " + name + " (如需覆盖请传 overwrite=true, 否则请先改名或删除)",
                    "SKILL_EXISTS");
        }
        if (existing != null && SkillDiscovery.SRC_BUILTIN.equals(existing.source())) {
            throw new BusinessException(400, "内置技能不可覆盖: " + name, "BUILTIN_SKILL_IMMUTABLE");
        }
        Path target = existing != null ? discovery.dirOf(name) : discovery.userSkillsRoot().resolve(name);
        if (target == null) target = discovery.userSkillsRoot().resolve(name);
        if (Files.isSymbolicLink(target)) {
            throw new BusinessException(400, "目标技能目录是符号链接，拒绝覆盖: " + name, "SKILL_INVALID_PATH");
        }
        if (existing == null && Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !overwrite) {
            throw new BusinessException(409, "已存在同名技能: " + name, "SKILL_EXISTS");
        }
        try {
            SkillFileStore.replaceDir(sourceDir, target);
        } catch (IOException e) {
            throw new BusinessException(500, "导入技能失败: " + e.getMessage(), "SKILL_WRITE_FAILED");
        }
        discovery.invalidate();
        SkillDtos.SkillView view = get(name, userId, false);
        List<String> warnings = new ArrayList<>();
        if (view.getMissingTools() != null && !view.getMissingTools().isEmpty()) {
            warnings.add("以下依赖工具当前未注册, 相关能力暂不可用: " + String.join(", ", view.getMissingTools()));
        }
        SkillDtos.ImportResult result = new SkillDtos.ImportResult();
        result.setId(view.getId());
        result.setName(view.getName());
        result.setAction(existing != null ? "overwritten" : "created");
        result.setWarnings(warnings);
        log.info("技能整包导入: name={}, action={}, 告警 {} 条", name, result.getAction(), warnings.size());
        return result;
    }

    // ===== 启停 / 血缘 / 工具加载 =====

    /** 启用/停用: 改写 frontmatter.disable, 不改其它内容 */
    public SkillDtos.SkillView setEnabled(String id, boolean enabled, String userId, boolean isAdmin) {
        Path dir = writableDir(id);
        SkillFormat.Parsed p = readParsed(dir);
        boolean disabled = !enabled;
        if (p.disable() != disabled) {
            SkillFileStore.writeFiles(dir, new SkillFormat.Parsed(
                    p.name(), p.displayName(), p.description(), p.instructions(), p.resources(),
                    p.allowedTools(), p.license(), disabled, p.agentCreated(),
                    p.categoryId(), p.sourceUrl(), p.sourceRef(), p.instructionsPending()), false, Set.of());
            discovery.invalidate();
        }
        return get(id, userId, isAdmin);
    }

    /** 来源血缘: 写入技能目录的 sidecar 文件(不污染 frontmatter) */
    public void markOrigin(String id, String sourceRef) {
        if (sourceRef == null || sourceRef.isBlank()) return; // 空值表示"不改", 不是"清空"
        Path dir = writableDir(id);
        try {
            Files.writeString(dir.resolve(META_FILE),
                    SkillJson.writeMap(Map.of("sourceRef", sourceRef.trim())), StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("技能来源登记失败: {} ({})", id, e.getMessage());
        }
        discovery.invalidate();
    }

    /** 加载技能正文或某份资源 —— skill_load 工具的落地点 */
    public String loadContent(String userId, String name, String path) {
        Path dir = discovery.dirOf(name);
        if (dir == null) {
            return "未找到可用技能: " + name + "。请只使用技能目录中列出的名称; 若确实需要其它技能, 请让用户先在技能管理中启用。";
        }
        try {
            SkillFormat.Parsed parsed = readParsed(dir);
            String content = (path == null || path.isBlank())
                    ? parsed.instructions() : parsed.resources().get(path.trim());
            if (content == null) {
                return "技能 " + name + " 中不存在资源: " + path
                        + "。可用资源: " + (parsed.resources().isEmpty() ? "(无)" : String.join(", ", parsed.resources().keySet()));
            }
            return clip(content, props.getMaxLoadChars());
        } catch (BusinessException e) {
            return "技能 " + name + " 内容不可用: " + e.getMessage();
        }
    }

    /** 取技能指令正文(已截断) —— 供手动指定技能时直接注入 */
    public String instructionsOf(String name) {
        return instructionsOf(name, null);
    }

    /** 取指定 session 工作区视角下的技能指令正文；sessionId 为空时用当前线程上下文 */
    public String instructionsOf(String name, String sessionId) {
        Path dir = sessionId != null ? discovery.dirOf(name, sessionId) : discovery.dirOf(name);
        return dir == null ? "" : clip(readParsed(dir).instructions(), props.getMaxLoadChars());
    }

    /** 读取技能脚本原文 —— skill_run 工具的落地点（交给沙箱执行，不在宿主跑） */
    public String loadScript(String name, String scriptPath) {
        String path = normalizeScriptPath(scriptPath);
        Path dir = discovery.dirOf(name);
        if (dir == null) throw new BusinessException(404, "技能不存在: " + name, "SKILL_NOT_FOUND");
        if (findItem(name).disabled()) {
            throw new BusinessException(400, "技能已停用, 不能执行其脚本: " + name, "SKILL_DISABLED");
        }
        String content = readParsed(dir).resources().get(path);
        if (content == null) {
            throw new BusinessException(404, "技能 " + name + " 中不存在脚本: " + scriptPath, "SKILL_SCRIPT_NOT_FOUND");
        }
        return content;
    }

    /** 归一化并校验技能脚本路径（必须在 scripts/ 下） */
    public String normalizeScriptPath(String raw) {
        String path = SkillFormat.normalizeResourcePath(raw);
        if (!path.startsWith(SkillFormat.SCRIPTS_PREFIX)) {
            throw new BusinessException(400, "只能执行 scripts/ 下的脚本: " + raw, "SKILL_SCRIPT_PATH");
        }
        return path;
    }

    /** 技能全部文本资源（scripts/references/assets）—— 空间执行时原样落到临时目录 */
    public Map<String, String> resourcesOf(String name) {
        Path dir = discovery.dirOf(name);
        if (dir == null) throw new BusinessException(404, "技能不存在: " + name, "SKILL_NOT_FOUND");
        if (findItem(name).disabled()) {
            throw new BusinessException(400, "技能已停用: " + name, "SKILL_DISABLED");
        }
        return readParsed(dir).resources();
    }

    // ===== 内部辅助 =====

    private SkillDtos.SkillItem findItem(String name) {
        return list(false).items().stream().filter(i -> i.name().equals(name)).findFirst()
                .orElseThrow(() -> new BusinessException(404, "技能不存在: " + name, "SKILL_NOT_FOUND"));
    }

    /** 可写技能目录: 内置级拒绝写；目录本身是符号链接拒绝写穿 */
    private Path writableDir(String name) {
        Path dir = discovery.dirOf(name);
        if (dir == null) {
            Path userCandidate = discovery.userSkillsRoot().resolve(name);
            if (Files.isSymbolicLink(userCandidate)) {
                throw new BusinessException(400, "技能目录是符号链接，拒绝写入: " + name, "SKILL_INVALID_PATH");
            }
            throw new BusinessException(404, "技能不存在: " + name, "SKILL_NOT_FOUND");
        }
        if (SkillDiscovery.SRC_BUILTIN.equals(findItem(name).source())) {
            throw new BusinessException(400, "内置技能不可修改, 如需停用请复制为用户技能后操作", "BUILTIN_SKILL_IMMUTABLE");
        }
        if (Files.isSymbolicLink(dir)) {
            throw new BusinessException(400, "技能目录是符号链接，拒绝写入: " + name, "SKILL_INVALID_PATH");
        }
        return dir;
    }

    private SkillFormat.Parsed buildValidated(SkillDtos.SaveSkillRequest req, String name,
                                             boolean disabled, SkillFormat.Parsed base,
                                             boolean pending, String sourceRef) {
        Map<String, String> resources = req.getResources() != null
                ? req.getResources() : (base != null ? base.resources() : Map.of());
        return buildValidated(req, name, disabled, base, pending, sourceRef, resources);
    }

    /** 内存中构造并完整校验 Parsed（serialize → parse 走同一套 frontmatter/正文/资源校验），不写盘 */
    private SkillFormat.Parsed buildValidated(SkillDtos.SaveSkillRequest req, String name,
                                             boolean disabled, SkillFormat.Parsed base,
                                             boolean pending, String sourceRef,
                                             Map<String, String> resources) {
        if (req.getInstructions() == null || req.getInstructions().isBlank()) {
            throw invalid("技能指令正文 (instructions) 必填且不能为空");
        }
        if (req.getDescription() == null || req.getDescription().isBlank()) {
            throw invalid("技能描述 (description) 必填且不能为空");
        }
        String license = base != null ? base.license() : null;
        boolean agentCreated = base == null || base.agentCreated();
        String categoryId = req.getCategoryId() != null ? req.getCategoryId() : (base != null ? base.categoryId() : null);
        String sourceUrl = req.getSourceUrl() != null ? req.getSourceUrl() : (base != null ? base.sourceUrl() : null);
        SkillFormat.Parsed raw = new SkillFormat.Parsed(
                name, req.getDisplayName(), req.getDescription(), req.getInstructions(), resources,
                req.getRequiredTools() == null ? List.of() : req.getRequiredTools(),
                license, disabled, agentCreated, categoryId, sourceUrl, sourceRef, pending);
        return SkillFormat.parse(SkillFormat.serialize(raw), raw.resources(), props);
    }

    /** 只统计用户级目录下的一级真实子目录（不把内置/工作区算进去） */
    private void checkUserSkillLimit(Path userRoot) {
        if (!Files.isDirectory(userRoot)) return;
        long count;
        try (Stream<Path> s = Files.list(userRoot)) {
            count = s.filter(p -> !Files.isSymbolicLink(p) && Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).count();
        } catch (IOException e) {
            throw new BusinessException(500, "读取用户技能目录失败: " + e.getMessage(), "SKILL_READ_FAILED");
        }
        if (count >= props.getMaxSkillsPerUser()) {
            throw new BusinessException(400, "用户级技能数已达上限 (" + props.getMaxSkillsPerUser() + " 个)，请先清理不再使用的技能",
                    "SKILL_USER_LIMIT_EXCEEDED");
        }
    }

    private SkillFormat.Parsed readParsed(Path dir) {
        try {
            Path md = dir.resolve(SKILL_MD);
            if (Files.isSymbolicLink(md)) {
                throw invalid("SKILL.md 不能是符号链接");
            }
            Map<String, String> resources = SkillDiscovery.readResources(dir, props);
            return SkillFormat.parse(Files.readString(md, StandardCharsets.UTF_8), resources, props);
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(500, "读取技能失败: " + e.getMessage(), "SKILL_READ_FAILED");
        }
    }

    private SkillDtos.SkillView toView(SkillDtos.SkillItem item, Path dir, boolean withDetail) {
        SkillDtos.SkillView v = new SkillDtos.SkillView();
        v.setId(item.name());
        v.setName(item.name());
        v.setDisplayName(item.displayName());
        v.setDescription(item.description());
        v.setSource(item.source().equalsIgnoreCase(SkillDiscovery.SRC_BUILTIN) ? "builtin" : "local");
        v.setRequiredTools(item.requiredTools());
        v.setMissingTools(missingTools(item.requiredTools()));
        v.setResourcePaths(item.resourcePaths());
        v.setEnabled(!item.disabled());
        v.setEditable(item.editable());
        v.setCategoryId(item.categoryId());
        v.setSourceRef(item.sourceRef().isEmpty() ? null : item.sourceRef());
        v.setInstructionsPending(item.instructionsPending());
        v.setCreatedAt(LocalDateTime.now());
        v.setUpdatedAt(LocalDateTime.now());
        if (withDetail && dir != null) {
            SkillFormat.Parsed parsed = readParsed(dir);
            v.setInstructions(parsed.instructions());
            v.setResources(parsed.resources());
            v.setCategoryId(parsed.categoryId() != null ? parsed.categoryId() : v.getCategoryId());
            v.setSourceUrl(parsed.sourceUrl());
            v.setInstructionsPending(parsed.instructionsPending());
            try {
                Path md = dir.resolve(SKILL_MD);
                if (Files.isRegularFile(md)) {
                    v.setUpdatedAt(LocalDateTime.ofInstant(Files.getLastModifiedTime(md).toInstant(),
                            ZoneId.systemDefault()));
                }
                Path meta = dir.resolve(META_FILE);
                if (Files.isRegularFile(meta) && !Files.isSymbolicLink(meta)) {
                    String sidecarRef = SkillJson.readMap(Files.readString(meta, StandardCharsets.UTF_8)).get("sourceRef");
                    if (sidecarRef != null && !sidecarRef.isBlank()) v.setSourceRef(sidecarRef);
                }
            } catch (IOException ignored) {
                // 血缘与时间是辅助信息, 读不到不影响技能可用
            }
        }
        return v;
    }

    private List<String> missingTools(List<String> required) {
        if (required == null || required.isEmpty()) return List.of();
        List<String> missing = new ArrayList<>();
        for (String t : required) if (toolRegistry.getTool(t) == null) missing.add(t);
        return missing;
    }

    private String requireName(String raw) {
        String name = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!name.matches("^[a-z0-9][a-z0-9-]{1,62}[a-z0-9]$")) {
            throw new BusinessException(400, "技能标识必须是 kebab-case (小写字母/数字/连字符, 3~64 位): " + raw,
                    "SKILL_INVALID_NAME");
        }
        return name;
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(400, message, "SKILL_FORMAT_INVALID");
    }

    private static String clip(String text, int max) {
        String s = text == null ? "" : text;
        return s.length() <= max ? s
                : s.substring(0, max) + "\n…（内容过长, 已按 " + max + " 字符截断）";
    }
}
