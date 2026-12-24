package com.drwork.agent.model.langchain4j;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** OpenCode 网关请求标识(会话头 + 客户端 UA)的判定与线程隔离回归。 */
class OpenCodeSessionHeadersTest {

    @Test
    @DisplayName("provider=opencode 或 base-url 指向 opencode.ai 时启用")
    void appliesByProviderOrBaseUrl() {
        assertTrue(OpenCodeSessionHeaders.applies("opencode", "https://opencode.ai/inference/go/openai/v1"));
        assertTrue(OpenCodeSessionHeaders.applies(" OpenCode ", ""));
        // 兜底: 照抄配置漏改 provider 时也能认出 OpenCode 端点
        assertTrue(OpenCodeSessionHeaders.applies("deepseek", "https://opencode.ai/inference/go/openai/v1"));
        assertFalse(OpenCodeSessionHeaders.applies("deepseek", "https://api.deepseek.com"));
        assertFalse(OpenCodeSessionHeaders.applies(null, null));
    }

    @Test
    @DisplayName("会话头: 加 ses_ 前缀、非安全字符替换为下划线、空会话用稳定兜底值")
    void sessionHeaderPrefixesAndSanitizes() {
        assertEquals("ses_abc-123_456", OpenCodeSessionHeaders.sessionHeader("abc-123 456"));
        assertEquals("ses_drwork_default", OpenCodeSessionHeaders.sessionHeader(null));
        assertEquals("ses_drwork_default", OpenCodeSessionHeaders.sessionHeader("  "));
    }

    @Test
    @DisplayName("请求头带客户端标识与当前会话; 未 begin 时回退稳定会话值")
    void headersCarryUserAgentAndSession() {
        OpenCodeSessionHeaders.end();
        Map<String, String> fallback = OpenCodeSessionHeaders.headers();
        assertEquals("drwork-agent", fallback.get("User-Agent"));
        assertEquals("ses_drwork_default", fallback.get("x-opencode-session"));

        OpenCodeSessionHeaders.begin("sess-1");
        try {
            Map<String, String> headers = OpenCodeSessionHeaders.headers();
            assertEquals("drwork-agent", headers.get("User-Agent"));
            assertEquals("ses_sess-1", headers.get("x-opencode-session"));
        } finally {
            OpenCodeSessionHeaders.end();
        }
        assertEquals("ses_drwork_default", OpenCodeSessionHeaders.headers().get("x-opencode-session"));
    }

    @Test
    @DisplayName("会话上下文按线程隔离: 并发请求各自带自己的会话头")
    void sessionContextIsThreadLocal() throws Exception {
        OpenCodeSessionHeaders.begin("main-session");
        AtomicReference<String> other = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            OpenCodeSessionHeaders.begin("other-session");
            try {
                other.set(OpenCodeSessionHeaders.headers().get("x-opencode-session"));
            } finally {
                OpenCodeSessionHeaders.end();
            }
        });
        thread.start();
        thread.join();
        try {
            assertEquals("ses_other-session", other.get());
            assertEquals("ses_main-session", OpenCodeSessionHeaders.headers().get("x-opencode-session"));
        } finally {
            OpenCodeSessionHeaders.end();
        }
    }
}
