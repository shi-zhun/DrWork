package com.drwork.agent.model.qwen;

import com.drwork.agent.config.AgentProperties;
import com.drwork.agent.model.openai.OpenAiCompatibleChatProvider;

/**
 * 通义千问对话模型 Provider (兼容OpenAI格式)
 */
public class QwenChatProvider extends OpenAiCompatibleChatProvider {

    public QwenChatProvider(AgentProperties.ModelConfig config) {
        super(config.getBaseUrl(), config.getApiKey(),
                config.getModel(), config.getName(), config.getModel(), "qwen", config.getModel(),
                config.getTemperature(), config.getMaxTokens(), config.getCapabilities());
    }

    @Override
    protected String getChatPath() {
        return "/chat/completions";
    }
}
