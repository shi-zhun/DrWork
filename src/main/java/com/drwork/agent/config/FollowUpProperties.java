package com.drwork.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 追问建议配置（前缀 {@code agent.chat.followup}）。
 *
 * <p><b>为什么默认关</b>：它每轮多花一次模型调用。按 §15.6「每个能力自带开关」，
 * 代码默认 {@code false} = 关掉后不请求、不渲染、不调用模型，行为回到没有这个功能之前；
 * 仓库 {@code application.yml} 覆盖为 {@code true}，开箱即用。
 *
 * <p><b>为什么条数与字符上限可配</b>：chip 是一行版式，3 条以上就换行；
 * 单条长度上限与提示词里的要求是同一个数 —— 提示词管"别写长"，代码管"写长了截断"，
 * 两处都写死会让调整时漏改一处。
 */
@Data
@ConfigurationProperties(prefix = "agent.chat.followup")
public class FollowUpProperties {

    /** 总开关。false = 不调模型、不渲染，行为等于上一版 */
    private boolean enabled = false;

    /**
     * 生成条数（默认 3）。
     * <p>行业默认值也是 3，且正好是一行 chip 的版式上限；再多用户不会读完，只会稀释相关性。
     */
    private int count = 3;

    /**
     * 单条字符上限（默认 16，按汉字计）。
     * <p>超长截断，截断后不足 8 字直接丢弃 —— 半句话比没有更干扰判断。
     */
    private int maxChars = 16;

    /**
     * 超时秒数（默认 10）。
     * <p>关闭思考后正常 1~3s 返回，这里是兜底（慢网关 / 不支持关思考的模型）；
     * 超时即放弃本次建议，但底层调用不中断、自然跑完（见 ChatController#followUps）。
     */
    private int timeoutSeconds = 10;

    /**
     * 生成用模型名（空 = 默认对话模型）。
     * <p>只写 3 条短句，不值得用主力模型；仓库 yml 独立指向轻量模型 {@code DeepSeek-V4-Flash}，
     * 不再跟随默认对话模型（默认模型慢时追问会直接拖过超时）。改这里只需填 agent-models.yml 的 model 键。
     */
    private String model = "";

    /**
     * 提示词外置文件位置。
     * <p>提示词按项目约定不放 Java 字符串里；文件缺失时服务内部走兜底，不阻断。
     */
    private String promptLocation = "classpath:prompts/followup.md";
}
