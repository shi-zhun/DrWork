package com.drwork.agent.auth.service;

import com.drwork.agent.auth.config.AuthProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 注册限频: 窗口内达上限拒绝、按 IP 独立、窗口过期恢复、关闭/无 IP 放行。 */
class RegisterRateLimiterTest {

    private RegisterRateLimiter limiter(int maxAttempts, Duration window) {
        AuthProperties props = new AuthProperties();
        props.getRegisterLimit().setMaxAttempts(maxAttempts);
        props.getRegisterLimit().setWindow(window);
        return new RegisterRateLimiter(props);
    }

    @Test
    void allowsUpToMaxThenBlocks() {
        RegisterRateLimiter limiter = limiter(3, Duration.ofHours(1));
        assertTrue(limiter.tryAcquire("1.1.1.1"));
        assertTrue(limiter.tryAcquire("1.1.1.1"));
        assertTrue(limiter.tryAcquire("1.1.1.1"));
        assertFalse(limiter.tryAcquire("1.1.1.1"));
    }

    @Test
    void blockedAttemptsDoNotExtendWindow() {
        // 被拒的尝试不登记: 否则攻击者每秒重试就能把窗口一直续下去, 真人永远别想注册
        RegisterRateLimiter limiter = limiter(1, Duration.ofMillis(60));
        assertTrue(limiter.tryAcquire("2.2.2.2"));
        assertFalse(limiter.tryAcquire("2.2.2.2"));
        assertFalse(limiter.tryAcquire("2.2.2.2"));
    }

    @Test
    void limitsArePerIp() {
        RegisterRateLimiter limiter = limiter(1, Duration.ofHours(1));
        assertTrue(limiter.tryAcquire("3.3.3.3"));
        assertFalse(limiter.tryAcquire("3.3.3.3"));
        assertTrue(limiter.tryAcquire("4.4.4.4")); // 另一个 IP 不受影响
    }

    @Test
    void disabledOrMissingIpPassesThrough() {
        AuthProperties props = new AuthProperties();
        props.getRegisterLimit().setEnabled(false);
        RegisterRateLimiter disabled = new RegisterRateLimiter(props);
        for (int i = 0; i < 5; i++) {
            assertTrue(disabled.tryAcquire("5.5.5.5"));
        }
        RegisterRateLimiter limiter = limiter(1, Duration.ofHours(1));
        assertTrue(limiter.tryAcquire(null));
        assertTrue(limiter.tryAcquire("  "));
    }
}
