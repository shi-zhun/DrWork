package com.drwork.agent.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 模型上下文窗口简写(1M/128K)的解析测试。
 *
 * <p>锁死两件事: ①1024 进制(不是 1000) —— 厂商宣传的 1M 就是 2²⁰, 前端也按 1024 折回显示,
 * 这里若按 1000 解析会出现"配置 1M、面板显示 976K"的静默错位; ②非法输入退化为
 * "未声明"(null), 而不是抛异常把整个模型清单的注册拖垮 —— 一个型号写错不该让其余模型消失。
 */
class ModelWindowTokenTest {

    private final AgentProperties.ModelConfig config = new AgentProperties.ModelConfig();

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "1M, 1048576",
            "128K, 131072",
            "200K, 204800",
            "1m, 1048576",
            "4 k, 4096",
            "1048576, 1048576",
            "  1M  , 1048576"
    })
    @DisplayName("简写按 1024 进制解析, 纯数字原样; 大小写与空格容忍")
    void parsesKnownForms(String input, int expected) {
        config.setMaxInputTokens(input);
        assertEquals(expected, config.resolvedMaxInputTokens());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "abc", "1G", "1.5M", "-1", "M", "12KM"})
    @DisplayName("空值或无法解析的输入退化为 null(未声明), 不抛异常")
    void returnsNullForInvalid(String input) {
        config.setMaxInputTokens(input);
        assertNull(config.resolvedMaxInputTokens());
    }

    @Test
    @DisplayName("超出 Integer 范围的窗口按未声明处理")
    void returnsNullForOverflow() {
        config.setMaxInputTokens("3000M");
        assertNull(config.resolvedMaxInputTokens());
    }
}
