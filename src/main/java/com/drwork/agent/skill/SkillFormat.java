package com.drwork.agent.skill;

import com.drwork.agent.common.exception.BusinessException;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * SKILL.md 解析与序列化 (V4.1 重构)。
 * <p>
 * <b>为什么用 SnakeYAML 而不是手写正则</b>: frontmatter 是 YAML 的子集, 值里会出现冒号、
 * 引号、中文与多行; 手写解析迟早踩边界。SnakeYAML 已随 Spring Boot 传递依赖在编译路径上,
 * 不需要新增依赖。用 {@link SafeConstructor} 是因为 frontmatter 来自外部技能包, 不能让
 * YAML 反序列化构造任意 Java 对象。
 * <p>
 * <b>fail loud</b>: 缺 name/description、路径越界一律抛 {@link BusinessException}
 * (400 + {@code SKILL_FORMAT_INVALID}), 由发现层收集成 per-skill error, 不静默跳过。
 * <p>
 * <b>两层大小上限的分工</b>: {@code maxPackageFileBytes/maxPackageTotalBytes} (5MB/20MB) 只用于
 * ZIP 解压阶段防解压炸弹打爆磁盘; 这里的 {@code maxScriptChars/maxResourceChars/maxResourceCount}
 * (64K 字符/50 条) 防的是超大文本进入模型上下文或拖垮读取审计。两层不互相替代: 包能通过 ZIP 解压上限,
 * 但若脚本/资源超过本类字符上限, 仍会在落盘校验时以 400 明确报出实际字符上限。
 */
public final class SkillFormat {

    /** 技能标识格式: kebab-case, 3~64 位 (与 V3.1 口径一致) */
    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}[a-z0-9]$");
    /** 交换格式版本: V4.1 只认新值 */
    public static final String SCHEMA = "drwork-skill/v1";
    private static final String LEGACY_SCHEMA = "dcdr-skill/v1";
    private static final String DELIMITER = "---";
    /** 可执行脚本目录前缀; 脚本只在沙箱执行, 不在宿主直接跑 */
    public static final String SCRIPTS_PREFIX = "scripts/";
    /** 市场骨架占位正文的特征标记 (与 SkillMarketService#buildPlaceholder 一致) */
    static final String SKELETON_MARKER = "**正文待补全**";

    /**
     * 解析结果: frontmatter + 正文 + 文本资源。
     * 后 4 个字段为可选元数据(categoryId/sourceUrl/sourceRef/instructionsPending), 序列化与解析对称。
     */
    public record Parsed(
            String name,
            String displayName,
            String description,
            String instructions,
            Map<String, String> resources,
            List<String> allowedTools,
            String license,
            boolean disable,
            boolean agentCreated,
            String categoryId,
            String sourceUrl,
            String sourceRef,
            boolean instructionsPending) {
        /** 兼容旧 10 参构造 (无扩展元数据) */
        public Parsed(String name, String displayName, String description, String instructions,
                      Map<String, String> resources, List<String> allowedTools, String license,
                      boolean disable, boolean agentCreated) {
            this(name, displayName, description, instructions, resources, allowedTools, license,
                    disable, agentCreated, null, null, null, false);
        }
    }

    private SkillFormat() {
    }

    /**
     * 解析 SKILL.md 正文与已读好的文本资源。
     *
     * @param markdown  SKILL.md 全文
     * @param resources 资源路径 → 文本内容(已由发现层从 references/、assets/、scripts/ 读入)
     * @param limits    校验上限(来自配置)
     */
    public static Parsed parse(String markdown, Map<String, String> resources, SkillProperties limits) {
        if (markdown == null || markdown.isBlank()) {
            throw invalid("SKILL.md 不能为空");
        }
        String[] blocks = splitFrontmatter(markdown);
        Map<String, Object> meta = loadYaml(blocks[0]);
        String name = requireName(meta);
        String description = requireDescription(meta);
        String instructions = blocks[1].strip();
        if (instructions.isEmpty()) {
            throw invalid("技能指令正文不能为空 —— 技能的核心就是这段指令");
        }
        if (instructions.length() > limits.getMaxInstructionsChars()) {
            throw invalid("技能指令过长 (上限 " + limits.getMaxInstructionsChars()
                    + " 字符); 建议拆分为技能 + 参考资源");
        }

        Map<String, String> checked = checkResources(resources, limits);
        List<String> tools = readStringList(meta.get("allowed-tools"));
        String categoryId = firstNonBlank(asString(meta.get("category")), asString(meta.get("x-category")));
        String sourceUrl = firstNonBlank(asString(meta.get("source_url")), asString(meta.get("source-url")));
        String sourceRef = firstNonBlank(asString(meta.get("source_ref")),
                firstNonBlank(asString(meta.get("source-ref")), asString(meta.get("x-source-ref"))));
        boolean pending = asBool(meta.get("skeleton")) || asBool(meta.get("x-skeleton"))
                || asBool(meta.get("instructions_pending")) || instructions.contains(SKELETON_MARKER);
        return new Parsed(
                name, asString(meta.get("display-name")), description, instructions, checked, tools,
                asString(meta.get("license")), asBool(meta.get("disable")), asBool(meta.get("agent_created")),
                categoryId, sourceUrl, sourceRef, pending);
    }

    /** 拆出 frontmatter 与正文; 返回长度恒为 2 的数组 [yaml, body] */
    private static String[] splitFrontmatter(String markdown) {
        String text = markdown.stripLeading();
        if (!text.startsWith(DELIMITER)) {
            throw invalid("SKILL.md 必须以 YAML frontmatter 起始 (第一行应为 ---)");
        }
        int firstNl = text.indexOf('\n');
        if (firstNl < 0) {
            throw invalid("SKILL.md frontmatter 未闭合 (缺少第二行 ---)");
        }
        String rest = text.substring(firstNl + 1);
        int close = rest.indexOf("\n---");
        if (close < 0) {
            throw invalid("SKILL.md frontmatter 未闭合 (缺少结束的 ---)");
        }
        String yaml = rest.substring(0, close);
        String body = rest.substring(close + 4);
        int bodyNl = body.indexOf('\n');
        return new String[]{yaml, bodyNl < 0 ? "" : body.substring(bodyNl + 1)};
    }

    private static Map<String, Object> loadYaml(String yaml) {
        try {
            Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
            if (loaded == null) return Map.of();
            if (!(loaded instanceof Map<?, ?> raw)) {
                throw invalid("SKILL.md frontmatter 必须是 key: value 映射");
            }
            Map<String, Object> out = new LinkedHashMap<>();
            raw.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(400, "SKILL.md frontmatter 解析失败: " + e.getMessage(), "SKILL_FORMAT_INVALID");
        }
    }

    private static String requireName(Map<String, Object> meta) {
        String name = asString(meta.get("name"));
        if (name == null || !NAME_PATTERN.matcher(name).matches()) {
            throw invalid("技能标识必须是 kebab-case (小写字母/数字/连字符, 3~64 位): " + name);
        }
        return name;
    }

    private static String requireDescription(Map<String, Object> meta) {
        String desc = asString(meta.get("description"));
        if (desc == null || desc.isBlank()) {
            throw invalid("技能描述 (description) 必填且不能为空 —— 它是模型判断何时加载的唯一信号");
        }
        return desc.strip();
    }

    /** 校验并归一化资源: 路径白名单 + 单文件与总量上限 */
    private static Map<String, String> checkResources(Map<String, String> raw, SkillProperties limits) {
        if (raw == null || raw.isEmpty()) return Map.of();
        if (raw.size() > limits.getMaxResourceCount()) {
            throw invalid("参考资源条目过多 (上限 " + limits.getMaxResourceCount() + ")");
        }
        Map<String, String> out = new LinkedHashMap<>();
        long total = 0;
        for (Map.Entry<String, String> en : raw.entrySet()) {
            String path = normalizeResourcePath(en.getKey());
            String content = en.getValue() == null ? "" : en.getValue();
            int max = path.startsWith(SCRIPTS_PREFIX) ? limits.getMaxScriptChars() : limits.getMaxResourceChars();
            if (content.length() > max) {
                throw invalid("技能文件过大: " + path + " (上限 " + max + " 字符"
                        + (path.startsWith(SCRIPTS_PREFIX) ? ", 脚本字符上限用于防超大脚本拖垮读取与审计" : "") + ")");
            }
            total += content.length();
            if (total > limits.getMaxResourcesTotalChars()) {
                throw invalid("技能文件总量过大 (上限 " + limits.getMaxResourcesTotalChars() + " 字符)");
            }
            out.put(path, content);
        }
        return out;
    }

    /**
     * 资源/脚本路径归一化: 拒绝绝对路径、盘符、{@code ..}、以点或空格结尾的路径段、NUL 与 SKILL.md 自身。
     * <p>
     * <b>不做后缀白名单</b>: 保留 {@code .py/.js/.sh/.html} 等后缀, 安全性由 OS 隔离容器兜底。
     * 拒绝尾部点/空格是因为 Win32 会把 {@code ".. "} 截断成 {@code ".."} 造成目录穿越。
     */
    static String normalizeResourcePath(String rawPath) {
        String p = rawPath == null ? "" : rawPath.trim().replace('\\', '/');
        while (p.startsWith("./")) p = p.substring(2);
        if (p.isEmpty()) throw invalid("技能文件路径不能为空");
        if (p.startsWith("/") || p.contains(":") || p.contains("..") || p.endsWith("/") || p.indexOf('\0') >= 0) {
            throw invalid("非法的技能文件路径: " + rawPath);
        }
        for (String seg : p.split("/", -1)) {
            if (seg.isEmpty() || seg.equals(".") || seg.endsWith(".") || seg.endsWith(" ")) {
                throw invalid("非法的技能文件路径段: " + rawPath);
            }
        }
        if (p.equalsIgnoreCase("SKILL.md") || p.equalsIgnoreCase("_skillhub_meta.json")) {
            throw invalid("资源路径不能覆盖技能内部文件: " + p);
        }
        return p;
    }

    /** 是否为受管资源目录(references/assets/scripts)下的路径 —— update 清理旧资源时只碰这些目录 */
    static boolean isManagedResourcePath(String path) {
        return path != null && (path.startsWith("references/") || path.startsWith("assets/")
                || path.startsWith(SCRIPTS_PREFIX));
    }

    /** 序列化为 SKILL.md 文本。frontmatter 用 SnakeYAML 输出, 保证中文与转义正确。 */
    public static String serialize(Parsed parsed) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("name", parsed.name());
        if (parsed.displayName() != null && !parsed.displayName().isBlank()) meta.put("display-name", parsed.displayName());
        meta.put("description", parsed.description());
        if (parsed.license() != null && !parsed.license().isBlank()) meta.put("license", parsed.license());
        if (parsed.allowedTools() != null && !parsed.allowedTools().isEmpty()) {
            meta.put("allowed-tools", parsed.allowedTools());
        }
        if (parsed.disable()) meta.put("disable", true);
        if (parsed.agentCreated()) meta.put("agent_created", true);
        if (parsed.categoryId() != null && !parsed.categoryId().isBlank()) meta.put("category", parsed.categoryId().strip());
        if (parsed.sourceUrl() != null && !parsed.sourceUrl().isBlank()) meta.put("source_url", parsed.sourceUrl().strip());
        if (parsed.sourceRef() != null && !parsed.sourceRef().isBlank()) meta.put("source_ref", parsed.sourceRef().strip());
        if (parsed.instructionsPending()) meta.put("skeleton", true);
        String yaml = new Yaml().dump(meta);
        String body = parsed.instructions() == null ? "" : parsed.instructions();
        return DELIMITER + "\n" + yaml + DELIMITER + "\n\n" + body + "\n";
    }

    /** 拒绝旧 schema —— V4.1 不兼容转换, 直接给出明确提示 */
    public static void rejectLegacySchema(String schema) {
        if (LEGACY_SCHEMA.equals(schema)) {
            throw new BusinessException(400,
                    "旧技能包格式 " + LEGACY_SCHEMA + " 不再兼容; 请按 " + SCHEMA + " 重新导出", "SKILL_SCHEMA_OBSOLETE");
        }
        if (!SCHEMA.equals(schema)) {
            throw new BusinessException(400,
                    "未知技能包格式: " + schema + "; 仅支持 " + SCHEMA, "SKILL_SCHEMA_UNKNOWN");
        }
    }

    /** 取文件后缀(小写，不含点)；无后缀返回空串。与 SkillProperties 同源口径 */
    public static String extensionOf(String path) {
        return SkillProperties.extensionOf(path);
    }

    private static String asString(Object v) {
        String s = v == null ? null : String.valueOf(v).strip();
        return s == null || s.isEmpty() ? null : s;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }

    private static boolean asBool(Object v) {
        return Boolean.TRUE.equals(v) || (v instanceof String s && Boolean.parseBoolean(s.strip()));
    }

    private static List<String> readStringList(Object v) {
        if (v == null) return List.of();
        if (v instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object o : list) if (o != null && !String.valueOf(o).isBlank()) out.add(String.valueOf(o).strip());
            return out;
        }
        String raw = String.valueOf(v).strip();
        if (raw.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) if (!part.strip().isEmpty()) out.add(part.strip());
        return out;
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(400, message, "SKILL_FORMAT_INVALID");
    }
}
