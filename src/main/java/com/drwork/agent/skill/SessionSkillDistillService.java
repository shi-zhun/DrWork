package com.drwork.agent.skill;

import com.drwork.agent.agent.governance.CostSource;
import com.drwork.agent.agent.governance.CostTracker;
import com.drwork.agent.agent.log.LlmCallLogWriter;
import com.drwork.agent.agent.memory.Message;
import com.drwork.agent.agent.prompt.PromptTemplateLoader;
import com.drwork.agent.agent.session.SessionSource;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.common.log.LlmCallTrace;
import com.drwork.agent.config.SkillDistillProperties;
import com.drwork.agent.dto.ChatRequest;
import com.drwork.agent.dto.ChatResponse;
import com.drwork.agent.dto.SkillDraft;
import com.drwork.agent.entity.MessageEntity;
import com.drwork.agent.model.provider.ChatModelProvider;
import com.drwork.agent.model.registry.ModelRegistry;
import com.drwork.agent.repository.MessageRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 会话沉淀为技能：把一段已完成的工作会话交给模型，提炼成 SKILL.md 草稿。
 *
 * <p><b>只出草稿，不自动落盘</b>：技能会常驻模型上下文，写进去就成了以后每一轮的行为约束；
 * 必须由用户看过名字、简介与正文后再保存。保存走现有 POST /api/skills，不新增写入通道。
 *
 * <p><b>为什么上下文从库里取</b>：与追问建议同一口径 —— 不让前端决定"给模型看什么"，
 * 也避免大段正文再走一次网络。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionSkillDistillService {

    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}[a-z0-9]$");
    private static final int MAX_DISPLAY_NAME = 60;
    private static final int MAX_DESCRIPTION = 200;
    private static final int MAX_INSTRUCTIONS = 8000;
    private static final int MAX_PER_MESSAGE = 2500;
    private static final int MAX_TAGS = 5;

    private static final String FALLBACK_PROMPT = """
            你是 DrWork 的技能整理助手。把用户给出的工作会话提炼成可复用的技能草稿。
            只返回 JSON：{"name":"kebab-case","displayName":"展示名","description":"一句话简介",
            "instructions":"Markdown 正文","tags":["标签"]}。
            只沉淀可复用方法与约束，不要复述对话，不要编造会话中没有的工具或能力。""";

    private final SkillDistillProperties properties;
    private final MessageRepository messageRepository;
    private final PromptTemplateLoader promptTemplateLoader;
    private final ModelRegistry modelRegistry;
    private final CostTracker costTracker;
    private final LlmCallLogWriter callLogWriter;
    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * @param userId    当前用户（记账用；后台线程没有 SecurityContext）
     * @param sessionId 会话 ID（归属已由 Controller 的 @PreAuthorize 校验）
     */
    public SkillDraft distill(String userId, String sessionId) {
        if (!properties.isEnabled()) {
            throw new BusinessException(403, "会话沉淀为技能未启用", "SKILL_DISTILL_DISABLED");
        }
        String transcript = buildTranscript(messageRepository.findBySessionIdOrderBySeqAsc(sessionId));
        if (transcript.isBlank()) {
            throw new BusinessException(400, "这个会话还没有可沉淀的对话内容", "SKILL_DISTILL_EMPTY_SESSION");
        }

        long startedAt = System.currentTimeMillis();
        LlmCallTrace trace = LlmCallTrace.begin();
        callLogWriter.bind(trace, userId, sessionId, "沉淀为技能", SessionSource.USER);
        String endSignal = "ON_COMPLETE";
        String modelKey = "";
        try {
            ChatModelProvider provider = resolveProvider();
            modelKey = provider.getKey();
            ChatRequest request = new ChatRequest();
            request.setMessage(transcript);
            request.setStream(false);
            // 低温: 要的是忠实提炼, 不是再创作
            request.setTemperature(0.2);
            request.setResponseFormat("json_object");
            request.setThinkingEnabled(false);
            ChatResponse response = provider.invoke(request, List.of(Message.system(systemPrompt())));
            long costMs = System.currentTimeMillis() - startedAt;
            ChatResponse.TokenUsage usage = response == null ? null : response.getTokenUsage();
            Map<String, Object> params = new LinkedHashMap<>();
            LlmCallTrace.putOutput(params, response == null ? null : response.getContent());
            trace.recordLlm("skill-distill", modelKey,
                    usage == null ? null : usage.getPrompt(),
                    usage == null ? null : usage.getCompletion(),
                    costMs, false, params);
            costTracker.record(userId, sessionId, null, CostSource.SKILL_DISTILL, modelKey, usage);
            SkillDraft draft = parse(response == null ? null : response.getContent(), sessionId);
            log.info("技能沉淀草稿生成: session={}, model={}, tokens={}/{}, 耗时={}ms",
                    sessionId, modelKey,
                    usage == null ? "-" : usage.getPrompt(), usage == null ? "-" : usage.getCompletion(), costMs);
            return draft;
        } catch (BusinessException e) {
            endSignal = "ON_ERROR";
            trace.fail("沉淀为技能", e.getMessage());
            throw e;
        } catch (Exception e) {
            endSignal = "ON_ERROR";
            trace.fail("沉淀为技能", e.getMessage());
            log.warn("技能沉淀失败: session={}, model={}, 耗时={}ms, err={}",
                    sessionId, modelKey, System.currentTimeMillis() - startedAt, e.getMessage());
            throw new BusinessException(502, "技能草稿生成失败，请稍后重试", "SKILL_DISTILL_FAILED");
        } finally {
            trace.summary(endSignal);
        }
    }

    private ChatModelProvider resolveProvider() {
        String model = properties.getModel();
        ChatModelProvider provider = (model == null || model.isBlank())
                ? modelRegistry.getDefaultChatProvider()
                : modelRegistry.getChatProvider(model);
        if (provider == null) throw new IllegalStateException("未找到可用的对话模型");
        return provider;
    }

    private String systemPrompt() {
        String text = promptTemplateLoader.load(properties.getPromptLocation());
        return (text == null || text.isBlank()) ? FALLBACK_PROMPT : text;
    }

    /** 只取 user / assistant 的正文；失败或中断的轮次不进草稿，避免把错误文案沉淀成步骤 */
    private String buildTranscript(List<MessageEntity> messages) {
        List<String> parts = new ArrayList<>();
        for (MessageEntity m : messages) {
            String role = m.getRole();
            if (!"user".equals(role) && !"assistant".equals(role)) continue;
            if (Boolean.TRUE.equals(m.getError()) || Boolean.TRUE.equals(m.getInterrupted())) continue;
            String content = m.getContent() == null ? "" : m.getContent().strip();
            if (content.isEmpty()) continue;
            parts.add(("user".equals(role) ? "【用户】\n" : "【助手】\n") + clip(content, MAX_PER_MESSAGE));
        }
        String all = String.join("\n\n", parts);
        int max = Math.max(2000, properties.getMaxInputChars());
        if (all.length() <= max) return all;
        // 超长时保留首尾: 原始需求与最终做法都要在, 中间过程可以舍弃
        int tail = max - 2500;
        return all.substring(0, Math.min(2500, max)) + "\n……（中间过程略）……\n"
                + all.substring(all.length() - Math.max(0, Math.min(tail, all.length())));
    }

    private SkillDraft parse(String content, String sessionId) {
        if (content == null || content.isBlank()) {
            throw new BusinessException(502, "模型没有返回技能草稿，请重试", "SKILL_DISTILL_EMPTY");
        }
        String text = stripFence(content);
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new BusinessException(502, "模型返回的技能草稿格式不正确，请重试", "SKILL_DISTILL_FORMAT");
        }
        JsonNode root;
        try {
            root = mapper.readTree(text.substring(start, end + 1));
        } catch (Exception e) {
            throw new BusinessException(502, "模型返回的技能草稿格式不正确，请重试", "SKILL_DISTILL_FORMAT");
        }
        String name = normalizeName(root.path("name").asText(""), sessionId);
        String displayName = clip(root.path("displayName").asText("").strip(), MAX_DISPLAY_NAME);
        String description = clip(root.path("description").asText("").strip(), MAX_DESCRIPTION);
        String instructions = clip(root.path("instructions").asText("").strip(), MAX_INSTRUCTIONS);
        if (instructions.isBlank()) {
            throw new BusinessException(502, "模型没有返回技能正文，请重试", "SKILL_DISTILL_EMPTY");
        }
        if (displayName.isBlank()) displayName = name;
        if (description.isBlank()) description = "从一次已完成会话沉淀的可复用工作方法";
        return new SkillDraft(name, displayName, description, instructions, tagsOf(root.path("tags")));
    }

    private static String normalizeName(String raw, String sessionId) {
        String slug = raw == null ? "" : raw.trim().toLowerCase()
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (slug.length() > 64) slug = slug.substring(0, 64).replaceAll("-+$", "");
        if (NAME_PATTERN.matcher(slug).matches()) return slug;
        String sid = (sessionId == null ? "00000000" : sessionId.replaceAll("[^a-zA-Z0-9]", "").toLowerCase() + "00000000");
        return "session-skill-" + sid.substring(0, 8);
    }

    private static List<String> tagsOf(JsonNode node) {
        Set<String> tags = new LinkedHashSet<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                String tag = clip(item.asText("").strip(), 20);
                if (!tag.isBlank()) tags.add(tag);
                if (tags.size() >= MAX_TAGS) break;
            }
        }
        return new ArrayList<>(tags);
    }

    private static String stripFence(String content) {
        String text = content.strip();
        if (!text.contains("```")) return text;
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n")) {
            if (line.strip().startsWith("```")) continue;
            sb.append(line).append('\n');
        }
        return sb.toString().strip();
    }

    private static String clip(String text, int max) {
        String s = text == null ? "" : text.strip();
        return s.length() > max ? s.substring(0, max) : s;
    }
}
