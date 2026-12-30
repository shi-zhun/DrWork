package com.drwork.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 会话沉淀为工作流（前缀 {@code agent.chat.workflow-distill}）。
 * 与技能沉淀同理：额外一次模型调用，代码默认 false，仓库 yml 覆盖为 true。
 */
@Data
@ConfigurationProperties(prefix = "agent.chat.workflow-distill")
public class WorkflowDistillProperties {

    private boolean enabled = false;
    private String model = "";
    private int timeoutSeconds = 60;
    private int maxInputChars = 12000;
    private String promptLocation = "classpath:prompts/workflow-distill.md";
}
