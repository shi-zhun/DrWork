package com.drwork.agent.rag.config;

import com.drwork.agent.config.AgentProperties;
import com.drwork.agent.rag.embedding.EmbeddingRegistry;
import com.drwork.agent.rag.embedding.LangChain4jEmbeddingProvider;
import com.drwork.agent.rag.embedding.OpenAiEmbeddingProvider;
import com.drwork.agent.rag.embedding.QwenEmbeddingProvider;
import com.drwork.agent.rag.embedding.ZhipuEmbeddingProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.drwork.agent.model.circuitbreaker.LlmCircuitBreaker;

/**
 * Embedding Provider 自动注册 (V2.1 RAG)。
 * <p>
 * 与 {@code ModelAutoConfiguration} 平行: 启动时遍历 {@code agent.models.embedding},
 * 按 provider 字段实例化对应实现并注册到 {@link EmbeddingRegistry}。
 * 启动期校验: 已启用 provider 的 dimensions 必须与 schema VECTOR(1536) 一致, 不一致直接失败。
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class EmbeddingAutoConfiguration {

    /** schema document_chunks.embedding 固定 1536 维, 启动期强校验 */
    private static final int SCHEMA_EMBEDDING_DIM = 1536;

    private final RagProperties properties;
    private final AgentProperties agentProperties;
    private final LlmCircuitBreaker circuitBreaker;

    @Bean
    public CommandLineRunner embeddingRegistrar(EmbeddingRegistry registry) {
        return args -> {
            if (!properties.isEnabled()) {
                log.info("RAG 已禁用 (agent.rag.enabled=false), 跳过 Embedding 注册");
                return;
            }
            AgentProperties.ModelsConfig models = agentProperties.getModels();
            var configs = models.getEmbedding();
            if (configs == null || configs.isEmpty()) {
                log.warn("未配置任何 Embedding provider (agent.models.embedding), RAG 上传/检索将不可用");
                return;
            }
            int count = 0;
            for (AgentProperties.ModelConfig c : configs) {
                if (!c.isEnabled()) continue;
                // 维度强校验: 与 schema 不匹配直接跳过并告警, 避免入库时才报错(已写入部分 chunk)
                if (c.getDimensions() != SCHEMA_EMBEDDING_DIM) {
                    log.error("跳过 Embedding provider [{}]: 维度 {} 与 schema VECTOR({}) 不匹配, "
                                    + "请改用 1536 维模型或同步修改 schema 维度",
                            c.getName(), c.getDimensions(), SCHEMA_EMBEDDING_DIM);
                    continue;
                }
                try {
                    // engine 分发: manual=手写 WebClient 实现(回退); 默认 langchain4j 框架内核
                    if ("manual".equals(c.getEngine())) {
                        switch (c.getProvider()) {
                            case "qwen" -> { registry.register(new QwenEmbeddingProvider(c)); count++; }
                            case "openai" -> { registry.register(new OpenAiEmbeddingProvider(c)); count++; }
                            case "zhipu" -> { registry.register(new ZhipuEmbeddingProvider(c)); count++; }
                            default -> log.warn("未知手写 Embedding provider: {} (name={})", c.getProvider(), c.getName());
                        }
                    } else {
                        registry.register(new LangChain4jEmbeddingProvider(c, circuitBreaker)); count++;
                    }
                } catch (Exception e) {
                    log.error("注册 Embedding 模型失败: {}", c.getName(), e);
                }
            }
            String defaultName = models.getDefaultEmbedding();
            if (defaultName != null && !defaultName.isBlank()) {
                registry.setDefaultProviderName(defaultName);
                try {
                    registry.get(defaultName);
                } catch (Exception e) {
                    log.warn("agent.models.default-embedding 指向未注册的模型 key: {} (应填 agent-models.yml "
                            + "embedding[].model, 不是展示名 name); 运行时将回退到第一个已注册模型", defaultName);
                }
            } else {
                log.warn("agent.models.default-embedding 未配置, 默认 Embedding 模型回退到第一个已注册模型");
            }
            log.info("Embedding 注册完成: {} 个, 默认: {}", count, defaultName != null && !defaultName.isBlank() ? defaultName : "(未指定, 取第一个)");
        };
    }
}
