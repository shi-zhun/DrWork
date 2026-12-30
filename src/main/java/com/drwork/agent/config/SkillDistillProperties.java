package com.drwork.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 会话沉淀为技能（前缀 {@code agent.chat.skill-distill}）。
 *
 * <p>与追问建议一样是额外的一次模型调用，所以同样自带开关：代码默认 false，
 * 关掉后端点拒绝请求、前端只看到错误提示；仓库 yml 覆盖为 true，开箱即用。
 */
@Data
@ConfigurationProperties(prefix = "agent.chat.skill-distill")
public class SkillDistillProperties {

    /** 总开关。false = 不调模型、不产生费用 */
    private boolean enabled = false;

    /** 生成用模型（空 = 默认对话模型） */
    private String model = "";

    /** 响应式层超时秒数（后台调用不因超时中断，仍会自然跑完并记账） */
    private int timeoutSeconds = 60;

    /** 喂给模型的会话正文上限（字符），超出保留首尾 */
    private int maxInputChars = 12000;

    /** 提示词外置文件位置；文件缺失时走服务内兜底 */
    private String promptLocation = "classpath:prompts/skill-distill.md";
}
