package com.drwork.agent.rag.config;

import com.drwork.agent.config.AgentProperties;
import com.drwork.agent.config.V3Properties;
import com.drwork.agent.model.circuitbreaker.LlmCircuitBreaker;
import com.drwork.agent.rag.embedding.EmbeddingRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * EmbeddingAutoConfiguration 单测: 配置已统一到 agent.models.embedding 后,
 * 启动仍按清单注册启用条目并尊重 agent.models.default-embedding。
 */
class EmbeddingAutoConfigurationTest {

    @Test
    @DisplayName("从 agent.models.embedding 注册启用的 Embedding 模型并设置默认模型")
    void registersEnabledEmbeddingModelsFromAgentModels() throws Exception {
        RagProperties rag = new RagProperties();
        rag.setEnabled(true);

        AgentProperties agent = new AgentProperties();
        agent.getModels().setDefaultEmbedding("Qwen3-Embedding-8B");
        agent.getModels().setEmbedding(List.of(
                embedding("qwen-embedding", "qwen", "text-embedding-v4", 1536, 10, true),
                embedding("Qwen3-Embedding-8B", "qwen", "Qwen3-Embedding-8B", 1536, 25, true),
                embedding("zhipu-embedding", "zhipu", "embedding-2", 1024, 64, false)));

        EmbeddingRegistry registry = new EmbeddingRegistry();
        EmbeddingAutoConfiguration config = new EmbeddingAutoConfiguration(
                rag, agent, new LlmCircuitBreaker(new V3Properties()));
        config.embeddingRegistrar(registry).run();

        assertEquals("Qwen3-Embedding-8B", registry.getDefault().getModel());
        assertEquals("Qwen3-Embedding-8B", registry.getDefault().getName());
        assertEquals("qwen-embedding", registry.get("text-embedding-v4").getName());
        assertEquals(1536, registry.get("Qwen3-Embedding-8B").getDimensions());
        assertTrue(registry.hasAvailable());
    }

    private static AgentProperties.ModelConfig embedding(String name, String provider, String model,
                                                          int dimensions, int batchSize, boolean enabled) {
        AgentProperties.ModelConfig c = new AgentProperties.ModelConfig();
        c.setName(name);
        c.setProvider(provider);
        c.setModel(model);
        c.setApiKey("test-key");
        c.setBaseUrl("https://example.com/v1");
        c.setDimensions(dimensions);
        c.setBatchSize(batchSize);
        c.setEnabled(enabled);
        return c;
    }
}
