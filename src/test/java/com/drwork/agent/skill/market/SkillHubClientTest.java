package com.drwork.agent.skill.market;

import com.drwork.agent.common.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SkillHub 客户端参数契约与整包下载重定向安全测试。
 * <p>重定向测试用 JDK 内置 {@link HttpServer} 起本地随机端口，不依赖外部网络。</p>
 */
class SkillHubClientTest {

    private final List<HttpServer> servers = new ArrayList<>();

    @AfterEach
    void stopServers() {
        for (HttpServer s : servers) s.stop(0);
    }

    private HttpServer startServer() throws IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.start();
        servers.add(s);
        return s;
    }

    private static String baseOf(HttpServer s) {
        return "http://127.0.0.1:" + s.getAddress().getPort();
    }

    private static SkillHubClient clientFor(String baseUrl) {
        SkillHubProperties props = new SkillHubProperties();
        props.setEnabled(true);
        props.setDownloadEnabled(true);
        props.setDownloadBaseUrl(baseUrl);
        props.setDownloadTimeoutSeconds(5);
        return new SkillHubClient(props, new ObjectMapper());
    }

    private static void sendBytes(com.sun.net.httpserver.HttpExchange ex, int status, byte[] body,
                                  long contentLength) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "application/zip");
        ex.sendResponseHeaders(status, contentLength);
        if (contentLength != -1) {
            ex.getResponseBody().write(body);
        }
        ex.close();
    }

    @Test
    @DisplayName("页码: 对外 0 起 → 上游 1 起")
    void upstreamPageConvertsZeroBasedToUpstreamOneBased() {
        assertEquals("1", SkillHubClient.upstreamPage(0));
        assertEquals("2", SkillHubClient.upstreamPage(1));
        assertEquals("11", SkillHubClient.upstreamPage(10));
    }

    @Test
    @DisplayName("页码: 非法值夹到合法区间, 不把 400 留给上游")
    void upstreamPageClampsInvalidValues() {
        assertEquals("1", SkillHubClient.upstreamPage(-1));
        assertEquals("1", SkillHubClient.upstreamPage(Integer.MIN_VALUE));
    }

    @Test
    @DisplayName("整包下载 URL: 带 slug/namespace/version，去尾斜杠")
    void downloadUriCarriesCoordinate() {
        assertEquals(
                "https://api.skillhub.cn/api/v1/download?slug=demo-skill&namespace=ns&version=1.0.0",
                SkillHubClient.downloadUri("https://api.skillhub.cn/", "demo-skill", "ns", "1.0.0").toString());
        assertEquals(
                "https://api.skillhub.cn/api/v1/download?slug=demo-skill",
                SkillHubClient.downloadUri("https://api.skillhub.cn", "demo-skill", null, "").toString());
    }

    @Test
    @DisplayName("同源判定与 API Key 携带: scheme+host+规范化端口一致才带 key")
    void apiKeyOnlyAttachedToSameOrigin() {
        URI base = URI.create("https://api.skillhub.cn");
        assertTrue(SkillHubClient.shouldAttachApiKey(URI.create("https://api.skillhub.cn/api/v1/download"), base, "k"));
        assertTrue(SkillHubClient.shouldAttachApiKey(URI.create("https://api.skillhub.cn:443/x"), base, "k"),
                "https 默认端口 -1 与 443 应视为同源");
        assertFalse(SkillHubClient.shouldAttachApiKey(URI.create("https://oss.example.com/x"), base, "k"));
        assertFalse(SkillHubClient.shouldAttachApiKey(URI.create("https://api.skillhub.cn:8443/x"), base, "k"));
        assertFalse(SkillHubClient.shouldAttachApiKey(URI.create("http://api.skillhub.cn/x"), base, "k"));
        assertFalse(SkillHubClient.shouldAttachApiKey(URI.create("https://api.skillhub.cn/x"), base, "  "));
        assertTrue(SkillHubClient.sameOrigin(URI.create("http://127.0.0.1:8080"),
                URI.create("http://127.0.0.1:8080/")));
        assertFalse(SkillHubClient.sameOrigin(URI.create("http://127.0.0.1:8080"),
                URI.create("http://127.0.0.1:8081")));
    }

    @Test
    @DisplayName("重定向目标校验: 跨源 http、内网/链路本地 IP、非 http(s) 与缺 host 一律拒绝")
    void redirectTargetSecurityRules() {
        URI httpsBase = URI.create("https://api.skillhub.cn");
        // 跨源 http（即使是公网 IP）拒绝
        assertThrows(BusinessException.class,
                () -> SkillHubClient.checkRedirectTarget(URI.create("http://8.8.8.8/x"), httpsBase));
        // 跨源 https 公网地址允许
        SkillHubClient.checkRedirectTarget(URI.create("https://8.8.8.8/x"), httpsBase);
        // https 也不能跳链路本地/环回/站点本地
        for (String bad : List.of("https://169.254.169.254/latest/meta-data", "https://127.0.0.1:9/x",
                "https://10.0.0.5/x", "https://192.168.1.10/x", "https://[::1]/x")) {
            BusinessException e = assertThrows(BusinessException.class,
                    () -> SkillHubClient.checkRedirectTarget(URI.create(bad), httpsBase));
            assertEquals("SKILL_HUB_DOWNLOAD_REDIRECT", e.getErrorCode());
        }
        // 缺 host / 非 http 协议拒绝
        assertThrows(BusinessException.class,
                () -> SkillHubClient.checkRedirectTarget(URI.create("file:///etc/passwd"), httpsBase));
        assertThrows(BusinessException.class,
                () -> SkillHubClient.checkRedirectTarget(URI.create("https:///nohost"), httpsBase));
        // 与 downloadBaseUrl 同源的 http（本地/内网调试 base）放行
        SkillHubClient.checkRedirectTarget(URI.create("http://127.0.0.1:8080/real.zip"),
                URI.create("http://127.0.0.1:8080"));
    }

    @Test
    @DisplayName("302 集成: 同源跳转携带 X-API-Key 并成功下载")
    void sameOriginRedirectCarriesApiKey() throws Exception {
        HttpServer server = startServer();
        AtomicReference<String> firstKey = new AtomicReference<>();
        AtomicReference<String> secondKey = new AtomicReference<>();
        byte[] zip = new byte[]{80, 75, 3, 4};
        server.createContext("/api/v1/download", ex -> {
            firstKey.set(ex.getRequestHeaders().getFirst("X-API-Key"));
            ex.getResponseHeaders().set("Location", "/real.zip");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/real.zip", ex -> {
            secondKey.set(ex.getRequestHeaders().getFirst("X-API-Key"));
            sendBytes(ex, 200, zip, zip.length);
        });

        SkillHubProperties props = new SkillHubProperties();
        props.setDownloadEnabled(true);
        props.setDownloadBaseUrl(baseOf(server));
        props.setDownloadApiKey("secret-key");
        props.setDownloadTimeoutSeconds(5);
        byte[] result = new SkillHubClient(props, new ObjectMapper()).downloadZip("demo-skill", null, null);

        assertEquals(zip.length, result.length);
        assertEquals("secret-key", firstKey.get());
        assertEquals("secret-key", secondKey.get(), "同源跳转应继续携带 API Key");
    }

    @Test
    @DisplayName("302 集成: 跨源跳转被拒绝且绝不请求目标，不会泄露 API Key")
    void crossOriginRedirectRejectedBeforeLeakingKey() throws Exception {
        HttpServer serverA = startServer();
        HttpServer serverB = startServer();
        AtomicBoolean targetCalled = new AtomicBoolean(false);
        serverB.createContext("/stolen", ex -> {
            targetCalled.set(true);
            sendBytes(ex, 200, new byte[]{1}, 1);
        });
        AtomicReference<String> locationToTest = new AtomicReference<>();
        serverA.createContext("/api/v1/download", ex -> {
            ex.getResponseHeaders().set("Location", locationToTest.get());
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });

        // 1) 跨源 http（跨端口即跨源）
        locationToTest.set(baseOf(serverB) + "/stolen");
        BusinessException e1 = assertThrows(BusinessException.class,
                () -> clientFor(baseOf(serverA)).downloadZip("demo-skill", null, null));
        assertEquals("SKILL_HUB_DOWNLOAD_REDIRECT", e1.getErrorCode());
        assertFalse(targetCalled.get(), "非法跨源目标不应被请求");

        // 2) 跨源 https 但目标是内网回环地址
        locationToTest.set("https://127.0.0.1:" + serverB.getAddress().getPort() + "/stolen");
        BusinessException e2 = assertThrows(BusinessException.class,
                () -> clientFor(baseOf(serverA)).downloadZip("demo-skill", null, null));
        assertEquals("SKILL_HUB_DOWNLOAD_REDIRECT", e2.getErrorCode());
        assertFalse(targetCalled.get());
    }

    @Test
    @DisplayName("302 集成: 超过 maxRedirects 立即抛错并释放连接")
    void maxRedirectsExceededThrows() throws Exception {
        HttpServer server = startServer();
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/api/v1/download", ex -> {
            hits.incrementAndGet();
            ex.getResponseHeaders().set("Location", "/api/v1/download");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });

        SkillHubProperties props = new SkillHubProperties();
        props.setDownloadEnabled(true);
        props.setDownloadBaseUrl(baseOf(server));
        props.setDownloadApiKey("k");
        props.setMaxRedirects(2);
        props.setDownloadTimeoutSeconds(5);

        BusinessException e = assertThrows(BusinessException.class,
                () -> new SkillHubClient(props, new ObjectMapper()).downloadZip("demo-skill", null, null));
        assertEquals("SKILL_HUB_DOWNLOAD_REDIRECT", e.getErrorCode());
        assertEquals(3, hits.get(), "初始请求 + maxRedirects 次跟随，第 4 次不应再发出");
    }

    @Test
    @DisplayName("大小上限: chunked 无 Content-Length 超限也拒绝为 400 TOO_LARGE")
    void chunkedBodyOverLimitRejected() throws Exception {
        HttpServer server = startServer();
        server.createContext("/api/v1/download", ex -> {
            byte[] big = new byte[8192];
            // contentLength=0 在 JDK HttpServer 中表示 chunked 传输，不写 Content-Length
            sendBytes(ex, 200, big, 0);
        });
        SkillHubProperties props = new SkillHubProperties();
        props.setDownloadEnabled(true);
        props.setDownloadBaseUrl(baseOf(server));
        props.setMaxDownloadBytes(1024);
        props.setDownloadTimeoutSeconds(5);

        BusinessException e = assertThrows(BusinessException.class,
                () -> new SkillHubClient(props, new ObjectMapper()).downloadZip("demo-skill", null, null));
        assertEquals(400, e.getCode());
        assertEquals("SKILL_HUB_DOWNLOAD_TOO_LARGE", e.getErrorCode());
    }

    @Test
    @DisplayName("大小上限: 带 Content-Length 且超 maxDownloadBytes 同样拒绝")
    void contentLengthBodyOverLimitRejected() throws Exception {
        HttpServer server = startServer();
        byte[] body = "0123456789".getBytes(StandardCharsets.UTF_8);
        server.createContext("/api/v1/download", ex -> sendBytes(ex, 200, body, body.length));
        SkillHubProperties props = new SkillHubProperties();
        props.setDownloadEnabled(true);
        props.setDownloadBaseUrl(baseOf(server));
        props.setMaxDownloadBytes(4);
        props.setDownloadTimeoutSeconds(5);

        BusinessException e = assertThrows(BusinessException.class,
                () -> new SkillHubClient(props, new ObjectMapper()).downloadZip("demo-skill", null, null));
        assertEquals(400, e.getCode());
        assertEquals("SKILL_HUB_DOWNLOAD_TOO_LARGE", e.getErrorCode());
        assertTrue(e.getMessage().contains("上限"));
    }
}
