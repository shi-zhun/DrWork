package com.drwork.agent.model.langchain4j;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 思考参数的"厂商方言": 决定某端点怎么关思考、怎么下档位、有哪些档位。
 * <p>
 * 各厂商参数名与取值都不同(非 OpenAI 标准), 经框架 customParameters 透传;
 * 识别不出的端点(自部署 vLLM / 中转站)一律 {@link #NONE} —— 多带一个未知字段会直接 400,
 * 所以"不认识就不发"是硬约束, 不是保守。
 * <p>
 * 单独抽成 public 类是因为它不止 Provider 用: 用户自定义模型的档位声明也要按方言判
 * (见 {@code UserModelService}), 两处各写一份判断迟早会漂。
 * <p>
 * 配置里写 {@code code}(小写, 如 {@code deepseek}); 前端下拉选项由后端枚举下发, 不再前端另写一份。
 */
public enum ThinkingDialect {

    /** Qwen3 混合推理: 关闭 enable_thinking=false; 档位 reasoning_effort(low/medium/xhigh) */
    DASHSCOPE("dashscope", "通义千问（enable_thinking / reasoning_effort）"),
    /** OpenAI 官方: 推理模型不支持关; 档位 reasoning_effort(low/medium/high) */
    OPENAI("openai", "OpenAI"),
    /** DeepSeek: 关闭 thinking.type=disabled; 档位 reasoning_effort(low/high/max, 其余名为别名) */
    DEEPSEEK("deepseek", "DeepSeek（reasoning_effort / thinking）"),
    /** Moonshot Kimi K3: 始终推理, 无法关闭; 档位 reasoning_effort(low/high/max) */
    MOONSHOT("moonshot", "Kimi（Moonshot）"),
    /** 火山方舟(豆包 Seed): 关闭 thinking.type=disabled; 只有开关, 无公开档位 */
    ARK("ark", "火山方舟（豆包）"),
    /** 智谱 GLM: 关闭 thinking.type=disabled; 无公开稳定的档位口径, 不下发 */
    ZHIPU("zhipu", "智谱 GLM"),
    /**
     * MiniMax M3.1: 始终推理(传 thinking.type=disabled 直接 400, 只能调低档位);
     * 档位 reasoning_effort(low/medium/high/xhigh/max), 省略时默认 max
     */
    MINIMAX("minimax", "MiniMax"),
    /**
     * 腾讯混元(TokenHub): 默认开启, 关闭 thinking.type=disabled;
     * 官方只给了 high 一档(hy3 另有 low), 调了等于没调 → 不声明档位
     */
    HUNYUAN("hunyuan", "腾讯混元"),
    /** 未识别端点: 关闭与档位都不发 */
    NONE("none", "不发送思考参数");

    /** 配置/接口里的自动识别取值(不落库, 对应 thinking-dialect 留空) */
    public static final String CONFIG_AUTO = "auto";

    private final String code;
    private final String label;

    ThinkingDialect(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /** 配置/接口/数据库里的稳定取值(小写) */
    @JsonValue
    public String getCode() {
        return code;
    }

    /** 前端下拉展示文案 */
    public String getLabel() {
        return label;
    }

    /** 配置/接口值 → 枚举; 空、auto 或未知值返回 null(=不显式指定, 走 base-url 自动识别) */
    @JsonCreator
    public static ThinkingDialect fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (CONFIG_AUTO.equals(normalized)) {
            return null;
        }
        for (ThinkingDialect d : values()) {
            if (d.code.equals(normalized)) {
                return d;
            }
        }
        return null;
    }

    /**
     * 解析思考方言: 显式配置优先(网关/中转/聚合端点不在内置名单时, 由部署方或自定义模型配置指定),
     * 否则按 base-url 自动识别官方端点。
     */
    public static ThinkingDialect resolve(ThinkingDialect configured, String baseUrl) {
        return configured != null ? configured : of(baseUrl);
    }

    public static ThinkingDialect of(String baseUrl) {
        if (baseUrl == null) {
            return NONE;
        }
        String url = baseUrl.toLowerCase();
        if (url.contains("dashscope.aliyuncs.com")) {
            return DASHSCOPE;
        }
        if (url.contains("open.bigmodel.cn")) {
            return ZHIPU;
        }
        if (url.contains("api.openai.com")) {
            return OPENAI;
        }
        if (url.contains("api.deepseek.com")) {
            return DEEPSEEK;
        }
        if (url.contains("api.moonshot.cn")) {
            return MOONSHOT;
        }
        if (url.contains("volces.com")) {
            return ARK;
        }
        if (url.contains("api.minimax.cn")) {
            return MINIMAX;
        }
        // TokenHub 同样是多厂商聚合端点(DeepSeek/GLM/Kimi 也在上面), 各型号能否关闭并不一致;
        // 与 ARK 同样的取舍: 按混元自己的口径识别, 指向该端点的其他厂商自定义模型风险自担
        if (url.contains("tokenhub.tencentmaas.com")) {
            return HUNYUAN;
        }
        return NONE;
    }

    /**
     * 该端点文档口径的可调档位; 未识别端点为空(前端置灰)。
     * <p>只列官方文档明确给出的档位名: DeepSeek 的 minimal/medium/xhigh 是别名, 不重复列。
     */
    public List<String> defaultReasoningEfforts() {
        return switch (this) {
            // Qwen3.8 官方三档就是 low/medium/xhigh, 没有 "high"
            case DASHSCOPE -> List.of("low", "medium", "xhigh");
            case OPENAI -> List.of("low", "medium", "high");
            case DEEPSEEK, MOONSHOT -> List.of("low", "high", "max");
            case MINIMAX -> List.of("low", "medium", "high", "xhigh", "max");
            default -> List.of();
        };
    }

    /** 关闭思考的参数; null = 该厂商不支持关闭(忽略用户开关) */
    public Map<String, Object> disableParams() {
        return switch (this) {
            case DASHSCOPE -> Map.of("enable_thinking", false);
            case DEEPSEEK, ZHIPU, ARK, HUNYUAN -> Map.of("thinking", Map.of("type", "disabled"));
            default -> null;
        };
    }

    /** 档位名原样透传: 各厂商自己认自己的词, 平台不再做"低中高"翻译 */
    public Map<String, Object> effortParams(String effort) {
        if (effort == null) {
            return null;
        }
        return switch (this) {
            case DASHSCOPE, OPENAI, DEEPSEEK, MOONSHOT, MINIMAX -> Map.of("reasoning_effort", effort);
            // 智谱与未识别端点: 不下发, 避免严格端点 400
            default -> null;
        };
    }
}
