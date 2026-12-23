package com.drwork.agent.tool.skill;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillMarketDtos;
import com.drwork.agent.entity.MessageEntity;
import com.drwork.agent.repository.MessageRepository;
import com.drwork.agent.skill.SkillContextHolder;
import com.drwork.agent.skill.market.SkillMarketService;
import com.drwork.agent.tool.AbstractTool;
import com.drwork.agent.tool.ToolInfo;
import com.drwork.agent.tool.sandbox.SandboxContextHolder;
import com.drwork.agent.workspace.PlanMode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 技能市场搜索/安装工具 (V4.1) —— 对话里安装技能的受控入口。
 * <p>
 * 对齐 WorkBuddy 的 {@code search_and_install_skills}：模型不能自己用 shell 写技能目录，
 * 只能经本工具走 SkillHub 发现层 + {@link SkillMarketService#install} 的整包下载/落盘链路。
 * <ul>
 *   <li>{@code action=search}: 按 1–5 个关键词搜索市场，过滤已安装技能，结果按会话缓存；</li>
 *   <li>{@code action=install}: 只接受当前会话最近一次搜索里的 name（逐字匹配）。
 *       首次对某候选安装只返回 {@code confirm_required} 与一次性 {@code confirm_token}（不落盘），
 *       须用户给出新消息后携凭证重试才真正安装 —— 防止模型在同一轮工具循环里自己搜完自己装；
 *       并发安装加锁、同来源已安装返回 already_installed、同名冲突返回 conflict、失败返回 refused。</li>
 * </ul>
 * 工具只暴露市场目录，不接受任意 URL；安装本身不执行脚本，脚本仍只能经 {@code skill_run}
 * 在 OS 隔离容器中运行。
 */
@Slf4j
@Component
public class SkillInstallTool extends AbstractTool {

    /** 平台机制工具名（不受 Agent 白名单限制） */
    public static final String NAME = "skill_install";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String AUDIT_ACTION = "skill_install";
    private static final int MAX_KEYWORDS = 5;
    private static final int MAX_INSTALL_NAMES = 10;
    private static final int SEARCH_LIMIT = 8;
    private static final int MAX_CACHED_SESSIONS = 200;
    /** 安装确认凭证有效期（30 分钟），过期必须重新走首次确认 */
    private static final long CONFIRM_TTL_MS = 30 * 60 * 1000L;

    private final SkillMarketService marketService;
    private final AuditService auditService;
    private final MessageRepository messageRepository;

    /** 会话 → 最近一次搜索结果（name → 候选）；实际执行安装后按项移除 */
    private final Map<String, Map<String, Candidate>> searchCache = new ConcurrentHashMap<>();
    /** 一次性安装确认凭证（token → 绑定会话/候选/签发时用户消息 seq） */
    private final Map<String, PendingConfirm> pendingConfirms = new ConcurrentHashMap<>();
    /** 正在安装的技能，防同一技能被并发安装 */
    private final Set<String> installing = ConcurrentHashMap.newKeySet();

    private record Candidate(String slug, String namespace, String key, String displayName,
                             String description, String version) {
    }

    private record PendingConfirm(String token, String sessionId, String candidateKey, String fingerprint,
                                  long userSeq, long expiresAt) {
    }

    public SkillInstallTool(SkillMarketService marketService, AuditService auditService,
                            MessageRepository messageRepository) {
        this.marketService = marketService;
        this.auditService = auditService;
        this.messageRepository = messageRepository;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "搜索技能市场并安装技能（对话中安装技能的唯一入口）。\n" +
                "\n" +
                "【用法】\n" +
                "- action=search：传 1–5 个关键词（keywords），返回可安装技能的 name / display_name / description；\n" +
                "  先搜索并把候选展示给用户，只安装用户明确要求或确认过的技能。\n" +
                "- action=install：传 skill_names（必须是当前会话最近一次 search 返回的 name，逐字复制）；\n" +
                "  首次对某候选 install 会返回 confirm_required 和 confirm_token（此时未安装！），\n" +
                "  请先向用户展示候选并询问是否安装，等用户明确同意后再带 confirm_token 重新发起 install；\n" +
                "  安装会下载整包（SKILL.md + references/assets/scripts）。\n" +
                "\n" +
                "【结果】\n" +
                "- 按项返回 confirm_required / installed / already_installed / conflict / refused 及原因；只报告实际结果，不要把未安装说成已安装。\n" +
                "- installed 项附带 enabled、instructions_pending、warnings（如安全结论非 benign 会自动停用、下载失败会降级为骨架）。\n" +
                "- 不要用 shell/文件工具手工安装技能；技能脚本只在隔离容器中执行。";
    }

    @Override
    public JsonObjectSchema getParameters() {
        return JsonObjectSchema.builder()
                .addProperty("action", JsonStringSchema.builder()
                        .description("search 或 install").build())
                .addProperty("keywords", JsonArraySchema.builder()
                        .items(JsonStringSchema.builder().description("关键词短语").build())
                        .description("search 必填：1–5 个关键词，例如 [\"code review\"]").build())
                .addProperty("skill_names", JsonArraySchema.builder()
                        .items(JsonStringSchema.builder().description("搜索返回的 name").build())
                        .description("install 必填：逐字复制自本会话最近一次 search 的 name").build())
                .addProperty("confirm_token", JsonStringSchema.builder()
                        .description("install 返回 confirm_required 后，经用户确认重试时携带的确认凭证（多个可用逗号分隔）").build())
                .required(List.of("action"))
                .build();
    }

    @Override
    public String execute(Map<String, Object> params) {
        String sessionId = blank(SandboxContextHolder.sessionId());
        if (sessionId == null) {
            return error("当前会话缺少会话上下文，无法搜索或安装技能");
        }
        String userId = SandboxContextHolder.userId();
        if (userId == null) userId = SkillContextHolder.get();
        String action = params == null ? null : lower(params.get("action"));
        try {
            if ("search".equals(action)) {
                return search(readStringList(params.get("keywords"), MAX_KEYWORDS, "keywords"), userId, sessionId);
            }
            if ("install".equals(action)) {
                return install(readStringList(params.get("skill_names"), MAX_INSTALL_NAMES, "skill_names"),
                        readTokens(params.get("confirm_token")), userId, sessionId);
            }
            return error("action 必须是 search 或 install");
        } catch (BusinessException e) {
            return error(e.getMessage());
        } catch (Exception e) {
            log.warn("skill_install 执行失败: action={}, error={}", action, e.getMessage());
            return error("技能安装失败: " + e.getMessage());
        }
    }

    // ===== search =====

    private String search(List<String> keywords, String userId, String sessionId) {
        if (keywords == null || keywords.isEmpty() || keywords.size() > MAX_KEYWORDS) {
            return error("search 需要 1–" + MAX_KEYWORDS + " 个非空关键词");
        }
        Map<String, Candidate> found = new LinkedHashMap<>();
        for (String keyword : keywords) {
            for (SkillMarketDtos.MarketSkillView v : marketService.search(keyword, SEARCH_LIMIT, userId)) {
                if (v == null || blank(v.getSlug()) == null) continue;
                if (marketService.isInstalled(v.getSlug())) continue;
                String key = candidateKey(v);
                if (key == null || found.containsKey(key)) continue;
                found.put(key, new Candidate(v.getSlug(), blank(v.getNamespace()), key,
                        nz(v.getName(), v.getSlug()), nz(v.getSummary(), ""), v.getVersion()));
            }
        }
        Map<String, Candidate> catalog = new LinkedHashMap<>(found);
        searchCache.put(sessionId, catalog);
        evictOldSessions();
        List<Map<String, Object>> skills = new ArrayList<>();
        for (Candidate c : catalog.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", c.key());
            item.put("display_name", c.displayName());
            item.put("description", c.description());
            if (c.namespace() != null) item.put("namespace", c.namespace());
            if (c.version() != null) item.put("version", c.version());
            skills.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skills", skills);
        if (skills.isEmpty()) out.put("message", "没有找到匹配的可安装技能，请换关键词再试");
        return json(out);
    }

    // ===== install =====

    private String install(List<String> skillNames, Set<String> confirmTokens, String userId, String sessionId) {
        // 写磁盘副作用闸：Plan 模式直接拒绝（BusinessException 由 execute 捕获转为文案，不抛进工具循环）
        PlanMode.requireNotPlanning();
        if (skillNames == null || skillNames.isEmpty() || skillNames.size() > MAX_INSTALL_NAMES) {
            return error("install 需要 1–" + MAX_INSTALL_NAMES + " 个非空 skill_names");
        }
        Map<String, Candidate> catalog = searchCache.get(sessionId);
        long currentUserSeq = latestUserSeq(sessionId);
        List<Map<String, Object>> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String raw : skillNames) {
            String name = raw.trim();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", name);
            if (!seen.add(name)) {
                results.add(refused(item, "duplicate skill name in this call"));
                continue;
            }
            Candidate c = catalog == null ? null : catalog.get(name);
            if (c == null) {
                results.add(refused(item, catalog == null
                        ? "search in this conversation before every install"
                        : "not in the latest marketplace search result"));
                continue;
            }
            item.put("display_name", c.displayName());
            Map<String, Object> confirmation = checkUserConfirmation(c, sessionId, confirmTokens, currentUserSeq, item);
            if (confirmation != null) {
                results.add(confirmation);
                audit(userId, sessionId, c, confirmation);
                continue;
            }
            catalog.remove(name);
            Map<String, Object> done = installOne(c, userId, sessionId);
            results.add(done);
            audit(userId, sessionId, c, done);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("results", results);
        return json(out);
    }

    /**
     * 防「模型同轮 search 完自己立刻 install」：首次对候选安装只签发一次性凭证不落盘；
     * 携凭证重试时必须校验距签发后出现了新的真实用户消息（按会话最后一条 user 消息 seq 比较），
     * 确保模型在同一用户轮次里自己连调两次也装不上。凭证用后即删，不可复用。
     *
     * @return 需要直接返回的结果项；null 表示确认校验通过、可执行安装
     */
    private Map<String, Object> checkUserConfirmation(Candidate c, String sessionId, Set<String> confirmTokens,
                                                       long currentUserSeq, Map<String, Object> baseItem) {
        long now = System.currentTimeMillis();
        String fingerprint = fingerprint(c);
        PendingConfirm matched = null;
        for (String token : confirmTokens) {
            PendingConfirm p = pendingConfirms.get(token);
            if (p == null || p.expiresAt() <= now) {
                pendingConfirms.remove(token);
                continue;
            }
            if (p.sessionId().equals(sessionId) && p.candidateKey().equals(c.key())
                    && p.fingerprint().equals(fingerprint)) {
                matched = p;
                break;
            }
        }
        Map<String, Object> item = new LinkedHashMap<>(baseItem);
        if (matched == null) {
            String token = UUID.randomUUID().toString().replace("-", "");
            pendingConfirms.put(token, new PendingConfirm(token, sessionId, c.key(), fingerprint,
                    currentUserSeq, now + CONFIRM_TTL_MS));
            item.put("status", "confirm_required");
            item.put("confirm_token", token);
            item.put("reason", "首次安装需用户确认：请向用户展示该技能并询问是否安装；用户明确同意后，携带 confirm_token 重新发起 install");
            return item;
        }
        if (currentUserSeq < 0 || currentUserSeq <= matched.userSeq()) {
            return refused(item, "尚未收到用户的新回复确认（自确认请求以来没有新的用户消息），拒绝自动安装");
        }
        pendingConfirms.remove(matched.token());
        return null;
    }

    private Map<String, Object> installOne(Candidate c, String userId, String sessionId) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", c.key());
        item.put("display_name", c.displayName());
        String installKey = c.key();
        if (!installing.add(installKey)) {
            return refused(item, "this skill is being installed in another conversation");
        }
        try {
            if (marketService.isInstalled(c.slug())) {
                item.put("status", "already_installed");
            } else {
                SkillMarketDtos.InstallRequest req = new SkillMarketDtos.InstallRequest();
                req.setSlug(c.slug());
                req.setNamespace(c.namespace());
                SkillMarketDtos.InstallResult r = marketService.install(req, userId);
                item.put("status", "installed");
                item.put("local_name", r.getName());
                item.put("action", r.getAction());
                item.put("enabled", r.isEnabled());
                item.put("instructions_pending", r.isInstructionsPending());
                if (r.getWarnings() != null && !r.getWarnings().isEmpty()) {
                    item.put("warnings", r.getWarnings());
                }
            }
        } catch (BusinessException e) {
            if (e.getCode() == 409 && marketService.isInstalled(c.slug())) {
                // 只有确认是同一来源（slug 对应本地名归一化后已存在）才算已安装
                item.put("status", "already_installed");
            } else if (e.getCode() == 409) {
                // SKILL_EXISTS 同名冲突：本地已有其它技能占了这个名字（或包内 name 与 slug 不一致）
                item.put("status", "conflict");
                item.put("reason", "本地同名技能冲突（非同一来源已安装）: " + e.getMessage());
            } else {
                refused(item, e.getMessage());
            }
        } catch (Exception e) {
            refused(item, e.getMessage() == null ? "installation failed" : e.getMessage());
        } finally {
            installing.remove(installKey);
        }
        return item;
    }

    private long latestUserSeq(String sessionId) {
        try {
            Optional<MessageEntity> last = messageRepository
                    .findFirstBySessionIdAndRoleOrderBySeqDesc(sessionId, "user");
            // 查不到用户消息或查询异常返回 -1：确认重试按失败关闭处理（绝不放行）
            return last.map(m -> (long) m.getSeq()).orElse(-1L);
        } catch (Exception e) {
            log.warn("查询会话最后一条用户消息失败: {}", e.getMessage());
            return -1L;
        }
    }

    private static String fingerprint(Candidate c) {
        return c.slug() + "|" + c.namespace() + "|" + c.version();
    }

    private static Set<String> readTokens(Object raw) {
        Set<String> out = new HashSet<>();
        if (raw instanceof String s) {
            for (String part : s.split("[,\\s]+")) {
                if (!part.isBlank()) out.add(part.trim());
            }
        } else if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o != null && !o.toString().isBlank()) out.add(o.toString().trim());
            }
        }
        return out;
    }

    private static Map<String, Object> refused(Map<String, Object> item, String reason) {
        item.put("status", "refused");
        item.put("reason", reason);
        return item;
    }

    private void audit(String userId, String sessionId, Candidate c, Map<String, Object> item) {
        try {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("slug", c.slug());
            detail.put("name", c.key());
            detail.put("status", item.get("status"));
            if (item.containsKey("reason")) detail.put("reason", item.get("reason"));
            if (item.containsKey("enabled")) detail.put("enabled", item.get("enabled"));
            if (item.containsKey("instructions_pending")) {
                detail.put("instructionsPending", item.get("instructions_pending"));
            }
            auditService.record(AUDIT_ACTION, "session", sessionId, detail, userId);
        } catch (Exception e) {
            log.warn("技能安装审计记录失败: {}", e.getMessage());
        }
    }

    private void evictOldSessions() {
        long now = System.currentTimeMillis();
        pendingConfirms.entrySet().removeIf(e -> e.getValue().expiresAt() <= now);
        while (searchCache.size() > MAX_CACHED_SESSIONS) {
            String first = searchCache.keySet().stream().findFirst().orElse(null);
            if (first == null) break;
            searchCache.remove(first);
        }
    }

    // ===== 参数/序列化辅助 =====

    private static String candidateKey(SkillMarketDtos.MarketSkillView v) {
        String canonical = blank(v.getCanonicalName());
        if (canonical != null) return canonical;
        String slug = blank(v.getSlug());
        if (slug == null) return null;
        String ns = blank(v.getNamespace());
        return ns == null ? slug : ns + "/" + slug;
    }

    private static List<String> readStringList(Object raw, int max, String field) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            String s = o == null ? "" : String.valueOf(o).trim();
            if (!s.isEmpty()) out.add(s);
            if (out.size() > max) break;
        }
        return out;
    }

    private static String error(String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("error", message);
        return json(out);
    }

    private static String json(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            return "{\"error\":\"序列化失败\"}";
        }
    }

    private static String lower(Object value) {
        return value == null ? null : String.valueOf(value).trim().toLowerCase(Locale.ROOT);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String nz(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s;
    }

    @Override
    public ToolInfo executeWithInfo(Map<String, Object> params) {
        return ToolInfo.text(execute(params));
    }

    @Override
    public boolean untrustedOutput() {
        // 搜索结果描述来自外部市场，属不可信内容，需要 TOOL-DATA 边界
        return true;
    }
}
