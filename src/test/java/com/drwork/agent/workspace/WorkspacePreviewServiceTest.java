package com.drwork.agent.workspace;

import com.drwork.agent.auth.config.AuthProperties;
import com.drwork.agent.auth.jwt.JwtUtil;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.WorkspaceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 工作区 HTML 预览令牌与静态资源服务测试。
 */
class WorkspacePreviewServiceTest {

    @TempDir
    Path root;

    private final WorkspaceProperties properties = new WorkspaceProperties();
    private final WorkspacePathResolver resolver = new WorkspacePathResolver(properties);
    private JwtUtil jwtUtil;
    private WorkspaceRepository repository;
    private WorkspacePreviewService service;
    private WorkspaceEntity workspace;

    @BeforeEach
    void setUp() {
        AuthProperties auth = new AuthProperties();
        auth.getJwt().setSecret("preview-test-secret-key-that-is-long-enough-for-hs256");
        jwtUtil = new JwtUtil(auth);
        jwtUtil.init();

        repository = mock(WorkspaceRepository.class);
        service = new WorkspacePreviewService(resolver, properties, jwtUtil, repository);

        workspace = new WorkspaceEntity();
        workspace.setId("ws_1");
        workspace.setName("测试空间");
        workspace.setRootPath(root.toAbsolutePath().toString());
        workspace.setUserId("u1");
        workspace.setAccessLevel(WorkspaceAccess.WRITE);
        when(repository.findById("ws_1")).thenReturn(Optional.of(workspace));
    }

    @Test
    @DisplayName("签发链接: URL 指向预览令牌路径, 能打开 HTML 与同目录 JS")
    void issuesLinkAndOpensHtmlAndJs() throws Exception {
        Files.writeString(root.resolve("index.html"), "<!doctype html><script src=\"./app.js\"></script>");
        Files.writeString(root.resolve("app.js"), "window.x = 1;");
        Files.createDirectories(root.resolve("assets"));
        Files.writeString(root.resolve("assets/site.css"), "body{}");

        WorkspacePreviewService.PreviewLink link = service.createLink(workspace, "index.html");
        assertTrue(link.url().startsWith("/api/workspaces/ws_1/preview/"));
        assertTrue(link.url().endsWith("/index.html"));
        assertEquals(1800, link.expiresInSeconds());

        String token = tokenOf(link);
        WorkspacePreviewService.PreviewFile html = service.open("ws_1", token, "index.html");
        assertEquals("text/html; charset=utf-8", html.contentType());
        assertEquals("index.html", html.relativePath());

        WorkspacePreviewService.PreviewFile js = service.open("ws_1", token, "app.js");
        assertEquals("application/javascript; charset=utf-8", js.contentType());
        assertEquals("app.js", js.relativePath());

        WorkspacePreviewService.PreviewFile css = service.open("ws_1", token, "assets/site.css");
        assertEquals("text/css; charset=utf-8", css.contentType());
    }

    @Test
    @DisplayName("扩展名白名单: 非静态资源拒绝签发与打开, 防止预览入口读任意文件")
    void rejectsNonPreviewableExtension() throws Exception {
        Files.writeString(root.resolve("secret.bin"), "x");
        Files.writeString(root.resolve(".env"), "SECRET=1");

        BusinessException ext = assertThrows(BusinessException.class,
                () -> service.createLink(workspace, "secret.bin"));
        assertEquals(403, ext.getCode());

        // .env 同时命中 denyRead 与扩展名白名单, 无论哪条先拦都必须是拒绝
        BusinessException env = assertThrows(BusinessException.class,
                () -> service.createLink(workspace, ".env"));
        assertTrue(env.getCode() == 403 || env.getCode() == 400);
    }

    @Test
    @DisplayName("令牌绑定: 换工作区 / 拿普通 Access Token 都不能打开预览")
    void rejectsWrongWorkspaceOrTokenType() throws Exception {
        Files.writeString(root.resolve("index.html"), "<h1>x</h1>");
        String previewToken = tokenOf(service.createLink(workspace, "index.html"));

        BusinessException wrongWs = assertThrows(BusinessException.class,
                () -> service.open("ws_other", previewToken, "index.html"));
        assertEquals(403, wrongWs.getCode());

        String accessToken = jwtUtil.issueAccessToken("u1", "tester", "USER");
        BusinessException wrongType = assertThrows(BusinessException.class,
                () -> service.open("ws_1", accessToken, "index.html"));
        assertEquals(403, wrongType.getCode());
    }

    @Test
    @DisplayName("过期令牌: 返回 401 提示重新打开预览")
    void rejectsExpiredToken() throws Exception {
        Files.writeString(root.resolve("index.html"), "<h1>x</h1>");
        properties.setPreviewTokenTtl(Duration.ofSeconds(-1));
        String token = tokenOf(service.createLink(workspace, "index.html"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.open("ws_1", token, "index.html"));
        assertEquals(401, e.getCode());
    }

    @Test
    @DisplayName("路径穿越与父目录文件: 解析器拒绝, 预览不能越界")
    void rejectsTraversal() throws Exception {
        Files.writeString(root.resolve("index.html"), "<h1>x</h1>");
        String token = tokenOf(service.createLink(workspace, "index.html"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.open("ws_1", token, "../outside.html"));
        assertTrue(e.getCode() == 403 || e.getCode() == 400);
    }

    @Test
    @DisplayName("中文/空格路径: URL 分段编码, 令牌打开可还原")
    void encodesSpecialPathSegments() throws Exception {
        Files.createDirectories(root.resolve("我的 页面"));
        Files.writeString(root.resolve("我的 页面/首页.html"), "<h1>x</h1>");

        WorkspacePreviewService.PreviewLink link = service.createLink(workspace, "我的 页面/首页.html");
        assertTrue(link.url().contains("%E6%88%91%E7%9A%84%20%E9%A1%B5%E9%9D%A2"));
        assertTrue(link.url().endsWith("/%E9%A6%96%E9%A1%B5.html"));

        WorkspacePreviewService.PreviewFile file =
                service.open("ws_1", tokenOf(link), "我的 页面/首页.html");
        assertNotNull(file);
        assertEquals("我的 页面/首页.html", file.relativePath());
        assertEquals(Files.size(root.resolve("我的 页面/首页.html")), file.size());
        assertEquals("<h1>x</h1>", Files.readString(file.file(), StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("单文件过大: 413")
    void rejectsOversizedResource() throws Exception {
        Files.writeString(root.resolve("index.html"), "<h1>" + "x".repeat(100) + "</h1>");
        String token = tokenOf(service.createLink(workspace, "index.html"));
        properties.setMaxDownloadFileSize(org.springframework.util.unit.DataSize.ofBytes(10));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.open("ws_1", token, "index.html"));
        assertEquals(413, e.getCode());
    }

    /** 从预览 URL 中取出 JWT 段 */
    private static String tokenOf(WorkspacePreviewService.PreviewLink link) {
        String[] parts = link.url().split("/");
        return parts[5];
    }
}
