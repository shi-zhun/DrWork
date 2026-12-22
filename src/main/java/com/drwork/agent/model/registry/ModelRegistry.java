package com.drwork.agent.model.registry;

import com.drwork.agent.common.constant.ModelType;
import com.drwork.agent.common.constant.UIMode;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.ModelInfo;
import com.drwork.agent.model.provider.AudioModelProvider;
import com.drwork.agent.model.provider.ChatModelProvider;
import com.drwork.agent.model.provider.ImageModelProvider;
import com.drwork.agent.model.provider.VideoModelProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模型注册中心 - 管理所有 Provider
 * <p>
 * 遵循开闭原则: 新增模型只需实现接口 + 注册, 不改此类。
 */
@Slf4j
@Component
public class ModelRegistry {

    private final Map<String, ChatModelProvider> chatProviders = new ConcurrentHashMap<>();
    private final Map<String, ImageModelProvider> imageProviders = new ConcurrentHashMap<>();
    private final Map<String, VideoModelProvider> videoProviders = new ConcurrentHashMap<>();
    private final Map<String, AudioModelProvider> audioProviders = new ConcurrentHashMap<>();

    /**
     * 模型的上下文窗口(输入 token 上限), 仅用于 /api/models 展示。
     * <p>单独一张表而不是挂到 Provider 接口上: 窗口是"目录信息", 与"能不能调用"无关 ——
     * 挂到接口就得让每个 Provider 实现都持有它, 而它们的构造参数已经各不相同。
     * 真值源仍是 yaml 的 {@code max-input-tokens}, 这里只在启动注册时抄一份。
     */
    private final Map<String, Integer> maxInputTokens = new ConcurrentHashMap<>();

    /**
     * 视频模型可选时长(秒), 仅用于 /api/models 展示与前端时长下拉渲染。
     * <p>同 maxInputTokens: 这是"目录信息", 与能不能调用无关; 真值源是 yaml 的 {@code durations}
     * (自定义视频模型由协议默认值兜底), 这里只在启动注册时抄一份。
     */
    private final Map<String, List<Integer>> videoDurations = new ConcurrentHashMap<>();

    private String defaultChatProvider;

    // ===== 注册方法 =====

    public void registerChatProvider(ChatModelProvider provider) {
        put(chatProviders, provider.getKey(), provider, "对话");
        log.info("注册对话模型: {} [{}] ({})", provider.getKey(), provider.getName(), provider.getLabel());
    }

    public void registerImageProvider(ImageModelProvider provider) {
        put(imageProviders, provider.getKey(), provider, "图片");
        log.info("注册图片模型: {} [{}] ({})", provider.getKey(), provider.getName(), provider.getLabel());
    }

    public void registerVideoProvider(VideoModelProvider provider) {
        put(videoProviders, provider.getKey(), provider, "视频");
        log.info("注册视频模型: {} [{}] ({})", provider.getKey(), provider.getName(), provider.getLabel());
    }

    public void registerAudioProvider(AudioModelProvider provider) {
        put(audioProviders, provider.getKey(), provider, "语音");
        log.info("注册语音模型: {} [{}] ({})", provider.getKey(), provider.getName(), provider.getLabel());
    }

    /** 逻辑主键重复时后者覆盖前者并告警(内置清单只收官方端点, 同类型下 model 应唯一) */
    private <T> void put(Map<String, T> map, String key, T provider, String label) {
        if (key == null || key.isBlank()) {
            log.warn("{}模型缺少逻辑主键(model), 跳过注册", label);
            return;
        }
        T prev = map.put(key, provider);
        if (prev != null) {
            log.warn("{}模型逻辑主键重复(model={}), 后者覆盖前者; 请检查 agent-models.yml 是否同型号重复配置", label, key);
        }
    }

    public void setDefaultChatProvider(String key) {
        this.defaultChatProvider = key;
    }

    /** 登记模型的上下文窗口(展示用); key=模型逻辑主键, 非法值(空/<=0)忽略, 前端据此不显示 */
    public void registerMaxInputTokens(String key, Integer tokens) {
        if (key == null || tokens == null || tokens <= 0) return;
        maxInputTokens.put(key, tokens);
    }

    /**
     * 登记视频模型的可选时长(秒): key=模型逻辑主键, 空列表忽略(前端回退默认),
     * 过滤非正数后去重升序 —— 同模型重复配置不产生重复选项。
     */
    public void registerVideoDurations(String key, List<Integer> durations) {
        if (key == null || key.isBlank() || durations == null || durations.isEmpty()) return;
        List<Integer> cleaned = durations.stream()
                .filter(d -> d != null && d > 0).distinct().sorted().toList();
        if (!cleaned.isEmpty()) videoDurations.put(key, cleaned);
    }

    /**
     * 模型声明的上下文窗口(token)。
     *
     * @return {@code null} = 该模型没声明(自定义模型、或 yaml 里没写 {@code max-input-tokens}),
     *         调用方据此回落到用户设置 / 部署默认 —— 窗口是模型属性, 不该由用户猜。
     */
    public Integer maxInputTokensOf(String key) {
        return key == null ? null : maxInputTokens.get(key);
    }

    // ===== 获取方法 =====

    public ChatModelProvider getChatProvider(String key) {
        ChatModelProvider p = chatProviders.get(key);
        if (p == null) {
            throw new BusinessException(404, "对话模型不存在: " + key, "MODEL_NOT_FOUND");
        }
        return p;
    }

    public ImageModelProvider getImageProvider(String key) {
        ImageModelProvider p = imageProviders.get(key);
        if (p == null) {
            throw new BusinessException(404, "图片模型不存在: " + key, "MODEL_NOT_FOUND");
        }
        return p;
    }

    /** 默认图片模型: 返回已配置的第一个图片 Provider(复用创作模式已配模型) */
    public ImageModelProvider getDefaultImageProvider() {
        return imageProviders.values().stream().findFirst().orElse(null);
    }

    public VideoModelProvider getVideoProvider(String key) {
        VideoModelProvider p = videoProviders.get(key);
        if (p == null) {
            throw new BusinessException(404, "视频模型不存在: " + key, "MODEL_NOT_FOUND");
        }
        return p;
    }

    public AudioModelProvider getAudioProvider(String key) {
        AudioModelProvider p = audioProviders.get(key);
        if (p == null) {
            throw new BusinessException(404, "语音模型不存在: " + key, "MODEL_NOT_FOUND");
        }
        return p;
    }

    /** 默认语音模型: 返回已配置的第一个语音 Provider */
    public AudioModelProvider getDefaultAudioProvider() {
        return audioProviders.values().stream().findFirst().orElse(null);
    }

    public ChatModelProvider getDefaultChatProvider() {
        if (defaultChatProvider != null && chatProviders.containsKey(defaultChatProvider)) {
            return chatProviders.get(defaultChatProvider);
        }
        return chatProviders.values().stream().findFirst()
                .orElseThrow(() -> new BusinessException(500, "没有可用的对话模型"));
    }

    /** 获取任一支持视觉的对话模型(用于图片识别降级路由) */
    public ChatModelProvider getFirstVisionChatProvider() {
        return chatProviders.values().stream()
                .filter(ChatModelProvider::supportsVision)
                .findFirst().orElse(null);
    }

    /**
     * 按逻辑主键获取任意类型的 Provider
     */
    public Object getProvider(String key) {
        if (chatProviders.containsKey(key)) return chatProviders.get(key);
        if (imageProviders.containsKey(key)) return imageProviders.get(key);
        if (videoProviders.containsKey(key)) return videoProviders.get(key);
        if (audioProviders.containsKey(key)) return audioProviders.get(key);
        throw new BusinessException(404, "模型不存在: " + key, "MODEL_NOT_FOUND");
    }

    /**
     * 列出所有可用模型(按类型分组, 返回给前端)
     */
    public List<ModelInfo> listModels() {
        List<ModelInfo> list = new ArrayList<>();
        chatProviders.values().forEach(p -> list.add(toModelInfo(p.getKey(), p.getName(), p.getType(), p.getProvider(), p.getLabel(), null, isDefaultChat(p.getKey()), p.getReasoningEfforts())));
        imageProviders.values().forEach(p -> list.add(toModelInfo(p.getKey(), p.getName(), p.getType(), p.getProvider(), p.getLabel(), null, false, null)));
        videoProviders.values().forEach(p -> list.add(toModelInfo(p.getKey(), p.getName(), p.getType(), p.getProvider(), p.getLabel(), p.capabilities(), false, null)));
        audioProviders.values().forEach(p -> list.add(toModelInfo(p.getKey(), p.getName(), p.getType(), p.getProvider(), p.getLabel(), null, false, null)));
        return list;
    }

    private boolean isDefaultChat(String key) {
        return defaultChatProvider != null && defaultChatProvider.equals(key);
    }

    private ModelInfo toModelInfo(String key, String name, ModelType type, String provider, String label,
                                  List<String> capabilities, boolean isDefault, List<String> reasoningEfforts) {
        ModelInfo info = new ModelInfo();
        info.setKey(key);
        info.setName(name);
        info.setType(type);
        info.setProvider(provider);
        info.setLabel(label);
        info.setCapabilities(capabilities != null ? capabilities : Collections.emptyList());
        info.setReasoningEfforts(reasoningEfforts != null ? reasoningEfforts : Collections.emptyList());
        info.setEnabled(true);
        info.setUiMode(UIMode.fromModelType(type).getValue());
        info.setDefault(isDefault);
        info.setMaxInputTokens(maxInputTokens.get(key));
        info.setDurations(videoDurations.get(key));
        return info;
    }

    /** 获取模型类型 */
    public ModelType getModelType(String key) {
        if (chatProviders.containsKey(key)) return ModelType.CHAT;
        if (imageProviders.containsKey(key)) return ModelType.IMAGE;
        if (videoProviders.containsKey(key)) return ModelType.VIDEO;
        if (audioProviders.containsKey(key)) return ModelType.AUDIO;
        throw new BusinessException(404, "模型不存在: " + key, "MODEL_NOT_FOUND");
    }
}
