package com.drwork.agent.tool;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 子智能体总开关的默认回退语义（AC-12）：
 * agent.subagent.enabled 未配置/为 false 时 task 工具不注册；显式开启才注册。
 */
class TaskToolConditionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TaskTool.class);

    @Test
    @DisplayName("agent.subagent.enabled 默认关闭时不注册 task 工具")
    void notRegisteredByDefault() {
        runner.run(ctx -> assertThat(ctx).doesNotHaveBean(TaskTool.class));
    }

    @Test
    @DisplayName("agent.subagent.enabled=true 时注册 task 工具")
    void registeredWhenEnabled() {
        runner.withPropertyValues("agent.subagent.enabled=true")
                .run(ctx -> assertThat(ctx).hasSingleBean(TaskTool.class));
    }
}
