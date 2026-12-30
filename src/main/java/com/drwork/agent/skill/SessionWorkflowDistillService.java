package com.drwork.agent.skill;

import com.drwork.agent.agent.governance.CostSource;
import com.drwork.agent.agent.governance.CostTracker;
import com.drwork.agent.agent.log.LlmCallLogWriter;
import com.drwork.agent.agent.memory.Message;
import com.drwork.agent.agent.prompt.PromptTemplateLoader;
import com.drwork.agent.agent.session.SessionSource;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.common.log.LlmCallTrace;
import com.drwork.agent.config.WorkflowDistillProperties;
import com.drwork.agent.dto.ChatRequest;
import com.drwork.agent.dto.ChatResponse;
import com.drwork.agent.dto.WorkflowDraft;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 会话沉淀为工作流：把会话提炼成顺序工作流草稿（只出草稿，不落盘）。
 * <p>变量占位由后端统一补：首步 ${user_message}，后续步骤 ${prev.output} ——
 * 不依赖模型记住变量命名规则，避免"生成出来的工作流一跑就缺输入"。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionWorkflowDistillService {

    private static final int MAX_STEPS = 6;
    private static final int MAX_PER_MESSAGE = 2500;
    private static final int MAX_STEP_NAME = 20;

    private static final String FALLBACK_PROMPT = """
            把用户给出的工作会话提炼成顺序工作流草稿。只返回 JSON：
            {"name":"名称","description":"简介","steps":[{"name":"步骤名","input":"这一步给模型的完整指令"}]}。
            2~5 步，steps 之间是上一步输出交给下一步的顺序关系；input 不要写 ${...} 变量。""";

    private final WorkflowDistillProperties properties;
    private final MessageRepository messageRepository;
    private final PromptTemplateLoader promptTemplateLoader;
    private final ModelRegistry modelRegistry;
    private final CostTracker costTracker;
    private final LlmCallLogWriter callLogWriter;
    private final ObjectMapper mapper = new ObjectMapper();

    public WorkflowDraft distill(String userId, String sessionId) {
        if (!properties.isEnabled()) {
            throw new BusinessException(403, "会话沉淀为工作流未启用", "WORKFLOW_DISTILL_DISABLED");
        }
        String transcript = buildTranscript(messageRepository.findBySessionIdOrderBySeqAsc(sessionId));
        if (transcript.isBlank()) {
            throw new BusinessException(400, "这个会话还没有可沉淀的对话内容", "WORKFLOW_DISTILL_EMPTY_SESSION");
        }
        long startedAt = System.currentTimeMillis();
        LlmCallTrace trace = LlmCallTrace.begin();
        callLogWriter.bind(trace, userId, sessionId, "沉淀为工作流", SessionSource.USER);
        String endSignal = "ON_COMPLETE";
        String modelKey = "";
        try {
            ChatModelProvider provider = resolveProvider();
            modelKey = provider.getKey();
            ChatRequest request = new ChatRequest();
            request.setMessage(transcript);
            request.setStream(false);
            request.setTemperature(0.2);
            request.setResponseFormat("json_object");
            request.setThinkingEnabled(false);
            ChatResponse response = provider.invoke(request, List.of(Message.system(systemPrompt())));
            long costMs = System.currentTimeMillis() - startedAt;
            ChatResponse.TokenUsage usage = response == null ? null : response.getTokenUsage();
            Map<String, Object> params = new LinkedHashMap<>();
            LlmCallTrace.putOutput(params, response == null ? null : response.getContent());
            trace.recordLlm("workflow-distill", modelKey,
                    usage == null ? null : usage.getPrompt(),
                    usage == null ? null : usage.getCompletion(), costMs, false, params);
            costTracker.record(userId, sessionId, null, CostSource.WORKFLOW_DISTILL, modelKey, usage);
            WorkflowDraft draft = parse(response == null ? null : response.getContent());
            log.info("工作流沉淀草稿生成: session={}, model={}, steps={}, 耗时={}ms",
                    sessionId, modelKey, draft.steps().size(), costMs);
            return draft;
        } catch (BusinessException e) {
            endSignal = "ON_ERROR";
            trace.fail("沉淀为工作流", e.getMessage());
            throw e;
        } catch (Exception e) {
            endSignal = "ON_ERROR";
            trace.fail("沉淀为工作流", e.getMessage());
            log.warn("工作流沉淀失败: session={}, model={}, 耗时={}ms, err={}",
                    sessionId, modelKey, System.currentTimeMillis() - startedAt, e.getMessage());
            throw new BusinessException(502, "工作流草稿生成失败，请稍后重试", "WORKFLOW_DISTILL_FAILED");
        } finally {
            trace.summary(endSignal);
        }
    }

    private ChatModelProvider resolveProvider() {
        String model = properties.getModel();
        ChatModelProvider provider = (model == null || model.isBlank())
                ? modelRegistry.getDefaultChatProvider() : modelRegistry.getChatProvider(model);
        if (provider == null) throw new IllegalStateException("未找到可用的对话模型");
        return provider;
    }

    private String systemPrompt() {
        String text = promptTemplateLoader.load(properties.getPromptLocation());
        return (text == null || text.isBlank()) ? FALLBACK_PROMPT : text;
    }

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
        int tail = max - 2500;
        return all.substring(0, Math.min(2500, max)) + "\n……（中间过程略）……\n"
                + all.substring(all.length() - Math.max(0, Math.min(tail, all.length())));
    }

    private WorkflowDraft parse(String content) {
        if (content == null || content.isBlank()) {
            throw new BusinessException(502, "模型没有返回工作流草稿，请重试", "WORKFLOW_DISTILL_EMPTY");
        }
        String text = stripFence(content);
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new BusinessException(502, "模型返回的工作流草稿格式不正确，请重试", "WORKFLOW_DISTILL_FORMAT");
        }
        JsonNode root;
        try {
            root = mapper.readTree(text.substring(start, end + 1));
        } catch (Exception e) {
            throw new BusinessException(502, "模型返回的工作流草稿格式不正确，请重试", "WORKFLOW_DISTILL_FORMAT");
        }
        String name = clip(root.path("name").asText("").strip(), 60);
        if (name.isBlank()) name = "会话沉淀的工作流";
        String description = clip(root.path("description").asText("").strip(), 200);
        if (description.isBlank()) description = "从一次已完成会话沉淀的顺序工作流";
        List<WorkflowDraft.Step> steps = new ArrayList<>();
        Set<String> names = new HashSet<>();
        JsonNode arr = root.path("steps");
        if (arr.isArray()) {
            for (JsonNode node : arr) {
                if (steps.size() >= MAX_STEPS) break;
                String rawName = node.path("name").asText("").replaceAll("[\\s${}]+", "").strip();
                String stepName = clip(rawName, MAX_STEP_NAME);
                int seq = steps.size() + 1;
                if (stepName.isBlank()) stepName = "步骤" + seq;
                if (!names.add(stepName)) stepName = stepName + seq;
                names.add(stepName);
                String input = node.path("input").asText("").strip();
                if (input.isBlank()) input = "根据上下文完成第 " + seq + " 步";
                String withContext = seq == 1
                        ? input + "\n\n【用户输入】\n${user_message}"
                        : input + "\n\n【上一步输出】\n${prev.output}";
                steps.add(new WorkflowDraft.Step(stepName, clip(withContext, 4000)));
            }
        }
        if (steps.isEmpty()) {
            throw new BusinessException(502, "模型没有返回工作流步骤，请重试", "WORKFLOW_DISTILL_EMPTY");
        }
        return new WorkflowDraft(name, description, "sequential", steps);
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
