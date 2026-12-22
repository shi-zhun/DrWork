package com.drwork.agent.rag.embedding;

import com.drwork.agent.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Embedding Provider 注册中心 (V2.1 RAG)。
 * <p>
 * 与 {@code ModelRegistry} 平行, 仅管理 Embedding Provider。
 * 遵循开闭原则: 新增 provider 只需实现接口 + 注册, 不改此类。
 * <p>
 * 注册表 key 与 chat/image/video/audio 一致, 用 {@link EmbeddingProvider#getModel()}(逻辑主键),
 * 因此 {@code agent.models.default-embedding} 填 {@code agent-models.yml embedding[].model}。
 */
@Slf4j
@Component
public class EmbeddingRegistry {

    private final Map<String, EmbeddingProvider> providers = new ConcurrentHashMap<>();
    private String defaultProviderName;

    public void register(EmbeddingProvider provider) {
        String key = provider.getModel();
        EmbeddingProvider prev = providers.put(key, provider);
        if (prev != null) {
            log.warn("Embedding 模型逻辑主键重复(model={}), 后者覆盖前者; 请检查 agent-models.yml 是否同型号重复配置", key);
        }
        log.info("注册 Embedding 模型: {} [{}] ({}, {}维)", key, provider.getName(), provider.getLabel(), provider.getDimensions());
    }

    public void setDefaultProviderName(String name) {
        this.defaultProviderName = name;
    }

    /** 按逻辑主键(model)获取, 不存在抛业务异常 */
    public EmbeddingProvider get(String key) {
        EmbeddingProvider p = providers.get(key);
        if (p == null) {
            throw new BusinessException(404, "Embedding 模型不存在: " + key, "EMBEDDING_NOT_FOUND");
        }
        return p;
    }

    /** 默认 provider: 优先配置指定, 否则取已注册的第一个 */
    public EmbeddingProvider getDefault() {
        if (defaultProviderName != null && providers.containsKey(defaultProviderName)) {
            return providers.get(defaultProviderName);
        }
        return providers.values().stream().findFirst()
                .orElseThrow(() -> new BusinessException(500, "没有可用的 Embedding 模型, 请检查 agent.models.embedding 配置",
                        "EMBEDDING_NOT_CONFIGURED"));
    }

    /** 是否有可用 provider */
    public boolean hasAvailable() {
        return !providers.isEmpty();
    }
}
