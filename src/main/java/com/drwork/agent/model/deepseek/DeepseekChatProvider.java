package com.drwork.agent.model.deepseek;

import com.drwork.agent.config.AgentProperties;
import com.drwork.agent.model.openai.OpenAiCompatibleChatProvider;

/**
 *  Deepseek对话模型 Provider (兼容OpenAI格式)
 */
public class DeepseekChatProvider extends OpenAiCompatibleChatProvider {

    public DeepseekChatProvider(AgentProperties.ModelConfig config) {
        super(config.getBaseUrl(), config.getApiKey(),
                config.getModel(), config.getName(), config.getModel(), "deepseek", config.getModel(),
                config.getTemperature(), config.getMaxTokens(), config.getCapabilities());
    }

    @Override
    protected String getChatPath() {
        return "/chat/completions";
    }
}
