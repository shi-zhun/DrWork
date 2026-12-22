package com.drwork.agent.model.provider;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 中断原因的统一判定。
 * <p>
 * 重点是 {@link SocketTimeoutException}：它同时属于 {@code InterruptedIOException} 家族,
 * 判定顺序写反会把它报成"用户取消", 排查时会往错误方向找。
 */
class ModelCallFailuresTest {

    @Test
    @DisplayName("InterruptedException: 识别为取消, 原因不含异常 message")
    void detectsInterrupt() {
        RuntimeException wrapped = new RuntimeException(new InterruptedException("sleep interrupted"));
        assertTrue(ModelCallFailures.isInterrupted(wrapped));
        assertFalse(ModelCallFailures.isTimeout(wrapped));
        assertTrue(ModelCallFailures.reason(wrapped).contains("调用被取消"));
    }

    @Test
    @DisplayName("超时: 包装在 cause 链里也能识别")
    void detectsTimeout() {
        RuntimeException wrapped = new RuntimeException("block timeout", new TimeoutException("timeout"));
        assertTrue(ModelCallFailures.isTimeout(wrapped));
        assertEquals("调用超时", ModelCallFailures.reason(wrapped));
    }

    @Test
    @DisplayName("SocketTimeoutException 是超时, 不是用户取消")
    void socketTimeoutIsNotInterrupt() {
        SocketTimeoutException e = new SocketTimeoutException("Read timed out");
        assertTrue(ModelCallFailures.isTimeout(e));
        assertFalse(ModelCallFailures.isInterrupted(e));
        assertEquals("调用超时", ModelCallFailures.reason(e));
    }

    @Test
    @DisplayName("IOException: 归为上游连接中断")
    void ioExceptionIsConnectionBroken() {
        RuntimeException e = new RuntimeException(new IOException("closed"));
        assertTrue(ModelCallFailures.reason(e).startsWith("上游连接中断"));
    }

    @Test
    @DisplayName("普通异常: 归为上游异常, 只带根因类型")
    void otherExceptionIsUpstreamError() {
        assertEquals("上游异常(IllegalStateException)", ModelCallFailures.reason(new IllegalStateException("bad")));
    }

    @Test
    @DisplayName("余额不足: 402 + 错误体可识别, 并取出 request_id 与错误类型")
    void detectsInsufficientBalanceByStatus() {
        String body = "{\"error\":{\"message\":\"Insufficient Balance (request_id: d0595ebb-d057-4e7a-af1d-040bed3d8585)\","
                + "\"type\":\"insufficient_balance_error\",\"param\":null}}";
        RuntimeException wrapped = new RuntimeException("stream failed",
                new dev.langchain4j.exception.HttpException(402, body));

        assertTrue(ModelCallFailures.isInsufficientBalance(wrapped));
        assertEquals("上游账户余额不足", ModelCallFailures.reason(wrapped));
        assertEquals("d0595ebb-d057-4e7a-af1d-040bed3d8585", ModelCallFailures.upstreamRequestId(wrapped));
        assertEquals("insufficient_balance_error", ModelCallFailures.upstreamErrorType(wrapped));
        assertTrue(ModelCallFailures.upstreamBrief(wrapped, 500).contains("Insufficient Balance"));
    }

    @Test
    @DisplayName("余额不足: 非 402 时按错误体关键字识别(各家措辞不同)")
    void detectsInsufficientBalanceByBody() {
        RuntimeException e = new RuntimeException(
                "{\"code\":\"Arrearage\",\"message\":\"账户欠费, 请充值后再试\",\"request_id\":\"abc123def\"}");

        assertTrue(ModelCallFailures.isInsufficientBalance(e));
        assertEquals("Arrearage", ModelCallFailures.upstreamErrorType(e));
        assertEquals("abc123def", ModelCallFailures.upstreamRequestId(e));
    }

    @Test
    @DisplayName("余额不足: code 只是通用的 invalid_request_error 时, 仍按 message 判出欠费")
    void balanceDetectedWhenCodeIsGeneric() {
        String body = "{\"code\":\"invalid_request_error\","
                + "\"message\":\"Insufficient Balance (request_id: d0595ebb-d057-4e7a-af1d-040bed3d8585)\"}";
        RuntimeException e = new RuntimeException(new dev.langchain4j.exception.HttpException(400, body));

        // 判定的主依据是 message 与 402, 不看 code —— 欠费被归进 4xx 兜底码是常态
        assertTrue(ModelCallFailures.isInsufficientBalance(e));
        assertEquals("d0595ebb-d057-4e7a-af1d-040bed3d8585", ModelCallFailures.upstreamRequestId(e));
        assertEquals("invalid_request_error", ModelCallFailures.upstreamErrorType(e));
    }

    @Test
    @DisplayName("错误码: code 是通用码、type 是余额语义时, 优先取余额语义那个")
    void prefersBalanceSpecificErrorType() {
        String body = "{\"code\":\"invalid_request_error\",\"type\":\"insufficient_balance_error\","
                + "\"message\":\"Insufficient Balance (request_id: abc123def456)\"}";
        RuntimeException e = new RuntimeException(new dev.langchain4j.exception.HttpException(400, body));

        assertEquals("insufficient_balance_error", ModelCallFailures.upstreamErrorType(e));
    }

    @Test
    @DisplayName("普通 400: 不能误判成余额不足")
    void plainBadRequestIsNotBalance() {
        RuntimeException e = new RuntimeException("call failed", new dev.langchain4j.exception.HttpException(400,
                "{\"error\":{\"message\":\"model not found\",\"type\":\"invalid_request_error\"}}"));

        assertFalse(ModelCallFailures.isInsufficientBalance(e));
        assertNull(ModelCallFailures.upstreamRequestId(e));
        assertEquals("上游异常(HttpException)", ModelCallFailures.reason(e));
        assertEquals("-", ModelCallFailures.upstreamBrief(new IllegalStateException(), 500));
    }

    @Test
    @DisplayName("模型并发已满(429 + at capacity): 识别为限流并解析建议等待秒数")
    void detectsModelConcurrencyRateLimit() {
        String body = "{\"detail\":{\"error\":{\"message\":\"Model 'DeepSeek-V4.1-Flash' is at capacity; "
                + "you can also use another model. Please retry in 5 seconds. 请 5 秒后重试。\","
                + "\"type\":\"rate_limit_error\",\"code\":\"model_concurrency_rate_limit_exceeded\"}}}";
        RuntimeException wrapped = new RuntimeException("stream failed",
                new dev.langchain4j.exception.RateLimitException(body));

        assertTrue(ModelCallFailures.isRateLimited(wrapped));
        assertFalse(ModelCallFailures.isInsufficientBalance(wrapped));
        assertEquals("上游限流(模型繁忙/并发已满)", ModelCallFailures.reason(wrapped));
        assertEquals(Integer.valueOf(5), ModelCallFailures.retryAfterSeconds(wrapped));
        assertEquals("模型当前繁忙（并发已满或触发限流），请 5 秒后重试，或切换其他模型",
                ModelCallFailures.rateLimitedText(wrapped));
    }

    @Test
    @DisplayName("限流: HTTP 429 与中文等待提示均可识别, 文案不含上游原文")
    void detectsRateLimitByStatusAndParsesChineseHint() {
        RuntimeException byStatus = new RuntimeException(
                new dev.langchain4j.exception.HttpException(429, "gateway busy"));
        assertTrue(ModelCallFailures.isRateLimited(byStatus));
        assertNull(ModelCallFailures.retryAfterSeconds(byStatus));
        assertEquals("模型当前繁忙（并发已满或触发限流），请稍后重试，或切换其他模型",
                ModelCallFailures.rateLimitedText(byStatus));

        RuntimeException byHint = new RuntimeException("触发限流，请 12 秒后重试");
        assertTrue(ModelCallFailures.isRateLimited(byHint));
        assertEquals(Integer.valueOf(12), ModelCallFailures.retryAfterSeconds(byHint));
        assertTrue(ModelCallFailures.rateLimitedText(byHint).contains("请 12 秒后重试"));
        assertEquals("gateway busy", ModelCallFailures.upstreamBrief(byStatus, 500));
    }

    @Test
    @DisplayName("429 + insufficient_quota: 余额不足优先于限流, 不被当成普通繁忙")
    void balanceTakesPrecedenceOverRateLimit() {
        RuntimeException e = new RuntimeException(new dev.langchain4j.exception.HttpException(429,
                "{\"error\":{\"code\":\"insufficient_quota\",\"type\":\"insufficient_quota\"}}"));

        assertTrue(ModelCallFailures.isInsufficientBalance(e));
        assertTrue(ModelCallFailures.isRateLimited(e));
        assertEquals("上游账户余额不足", ModelCallFailures.reason(e));
    }

    @Test
    @DisplayName("鉴权失败: 401 + Invalid bearer token 识别为认证失败, 文案不含上游原文")
    void detectsAuthenticationFailureByStatus() {
        String body = "{\"detail\":\"Invalid bearer token\"}";
        RuntimeException wrapped = new RuntimeException("stream failed",
                new dev.langchain4j.exception.HttpException(401, body));

        assertTrue(ModelCallFailures.isAuthenticationFailed(wrapped));
        assertFalse(ModelCallFailures.isInsufficientBalance(wrapped));
        assertFalse(ModelCallFailures.isRateLimited(wrapped));
        assertEquals("上游鉴权失败(API Key 无效/过期)", ModelCallFailures.reason(wrapped));
        assertFalse(ModelCallFailures.authenticationFailedText().contains("bearer"));
        assertTrue(ModelCallFailures.upstreamBrief(wrapped, 500).contains("Invalid bearer token"));
    }

    @Test
    @DisplayName("鉴权失败: 错误体关键字与 WebClient 401 均可识别")
    void detectsAuthenticationFailureByBody() {
        RuntimeException byBody = new RuntimeException(
                "{\"detail\":{\"error\":{\"message\":\"Invalid API key provided\"}}}");
        assertTrue(ModelCallFailures.isAuthenticationFailed(byBody));

        RuntimeException byWebClient = new RuntimeException(
                org.springframework.web.reactive.function.client.WebClientResponseException.create(
                        401, "Unauthorized", org.springframework.http.HttpHeaders.EMPTY,
                        "{\"detail\":\"Invalid bearer token\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        java.nio.charset.StandardCharsets.UTF_8));
        assertTrue(ModelCallFailures.isAuthenticationFailed(byWebClient));
    }

    @Test
    @DisplayName("普通 400 与 429: 不能误判成鉴权失败")
    void plainErrorsAreNotAuthenticationFailure() {
        RuntimeException badRequest = new RuntimeException("call failed",
                new dev.langchain4j.exception.HttpException(400,
                        "{\"error\":{\"message\":\"model not found\",\"type\":\"invalid_request_error\"}}"));
        assertFalse(ModelCallFailures.isAuthenticationFailed(badRequest));

        RuntimeException rateLimited = new RuntimeException(
                new dev.langchain4j.exception.HttpException(429, "gateway busy"));
        assertFalse(ModelCallFailures.isAuthenticationFailed(rateLimited));
    }
}
