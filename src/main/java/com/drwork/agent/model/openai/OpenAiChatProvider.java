package com.drwork.agent.model.openai;

import com.drwork.agent.config.AgentProperties;

/**
 * OpenAI 对话模型 Provider(模型名由配置提供)
 */
public class OpenAiChatProvider extends OpenAiCompatibleChatProvider {

    public OpenAiChatProvider(AgentProperties.ModelConfig config) {
        super(config.getBaseUrl(), config.getApiKey(),
                config.getModel(), config.getName(), config.getModel(), "openai", config.getModel(),
                config.getTemperature(), config.getMaxTokens(), config.getCapabilities());
    }
}
