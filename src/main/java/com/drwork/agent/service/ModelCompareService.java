package com.drwork.agent.service;

import com.drwork.agent.agent.governance.CostSource;
import com.drwork.agent.agent.governance.CostTracker;
import com.drwork.agent.agent.log.LlmCallLogWriter;
import com.drwork.agent.agent.memory.Message;
import com.drwork.agent.agent.session.SessionSource;
import com.drwork.agent.common.log.LlmCallTrace;
import com.drwork.agent.dto.ChatRequest;
import com.drwork.agent.dto.ChatResponse;
import com.drwork.agent.dto.ModelCompareItem;
import com.drwork.agent.model.provider.ChatModelProvider;
import com.drwork.agent.model.registry.ModelRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 双模型并排对比：同一个问题分别问两个模型，各自返回答案与耗时/token。
 * <p>单边失败只返回该边 error，不影响另一边展示；每次调用都记账（model_compare）。
 * 这是独立的一问一答对比，不写入任何会话历史 —— 避免"对比用的回答"污染正常上下文。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelCompareService {

    private final ModelRegistry modelRegistry;
    private final CostTracker costTracker;
    private final LlmCallLogWriter callLogWriter;

    public ModelCompareItem compare(String userId, String modelKey, String message) {
        long started = System.currentTimeMillis();
        ChatModelProvider provider;
        try {
            provider = modelRegistry.getChatProvider(modelKey);
        } catch (Exception e) {
            provider = null;
        }
        if (provider == null) {
            return new ModelCompareItem(modelKey, null, 0, null, null, "模型不存在或不可用: " + modelKey);
        }
        LlmCallTrace trace = LlmCallTrace.begin();
        callLogWriter.bind(trace, userId, null, "模型对比", SessionSource.USER);
        String endSignal = "ON_COMPLETE";
        try {
            ChatRequest request = new ChatRequest();
            request.setMessage(message);
            request.setStream(false);
            request.setTemperature(0.3);
            // 对比要的是"同一条件下谁答得好"：关掉思考，避免慢模型被思考链拖慢到无法比较
            request.setThinkingEnabled(false);
            ChatResponse response = provider.invoke(request,
                    List.of(Message.system("请直接、完整地回答用户的问题。")));
            long latency = System.currentTimeMillis() - started;
            ChatResponse.TokenUsage usage = response == null ? null : response.getTokenUsage();
            Map<String, Object> params = new LinkedHashMap<>();
            LlmCallTrace.putOutput(params, response == null ? null : response.getContent());
            trace.recordLlm("compare", provider.getKey(),
                    usage == null ? null : usage.getPrompt(),
                    usage == null ? null : usage.getCompletion(), latency, false, params);
            costTracker.record(userId, null, null, CostSource.MODEL_COMPARE, provider.getKey(), usage);
            return new ModelCompareItem(provider.getKey(), response == null ? "" : response.getContent(),
                    latency,
                    usage == null ? null : usage.getPrompt(),
                    usage == null ? null : usage.getCompletion(), null);
        } catch (Exception e) {
            endSignal = "ON_ERROR";
            trace.fail("模型对比", e.getMessage());
            log.warn("模型对比调用失败: model={}, err={}", modelKey, e.getMessage());
            return new ModelCompareItem(modelKey, null, System.currentTimeMillis() - started, null, null,
                    e.getMessage() == null ? "调用失败" : e.getMessage());
        } finally {
            trace.summary(endSignal);
        }
    }
}
