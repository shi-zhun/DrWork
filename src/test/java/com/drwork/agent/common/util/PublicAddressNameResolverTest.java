package com.drwork.agent.common.util;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DNS 绑定解析器与统一外呼守卫的字面量口径(全部离线可测: IP 字面量不触发真实 DNS) */
class PublicAddressNameResolverTest {

    @Test
    void privateAndLoopbackLiteralsRejected() {
        for (String host : List.of("127.0.0.1", "10.0.0.5", "172.16.0.1", "192.168.1.1",
                "169.254.169.254", "0.0.0.0", "::1", "fe80::1", "::ffff:127.0.0.1")) {
            assertThrows(UnknownHostException.class,
                    () -> PublicAddressNameResolver.validate(host), host);
        }
    }

    @Test
    void publicLiteralAllowed() throws Exception {
        List<InetAddress> addrs = PublicAddressNameResolver.validate("8.8.8.8");
        assertEquals(1, addrs.size());
        assertEquals("8.8.8.8", addrs.get(0).getHostAddress());
    }

    @Test
    void localhostNameRejected() {
        // localhost 经本机 hosts 解析到环回地址, 应被整批拒绝
        assertThrows(UnknownHostException.class, () -> PublicAddressNameResolver.validate("localhost"));
    }

    @Test
    void guardUrlChecks() {
        assertFalse(OutboundUrlGuard.isSafeHttpUrl("http://127.0.0.1/admin"));
        assertFalse(OutboundUrlGuard.isSafeHttpUrl("http://[::ffff:7f00:1]/"));
        assertFalse(OutboundUrlGuard.isSafeHttpUrl("javascript:alert(1)"));
        assertFalse(OutboundUrlGuard.isSafeHttpUrl("http://foo.internal/"));
        assertTrue(OutboundUrlGuard.isSafeHttpUrl("https://8.8.8.8/path"));
    }
}
