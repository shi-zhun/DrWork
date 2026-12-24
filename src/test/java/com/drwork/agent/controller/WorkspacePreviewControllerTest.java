package com.drwork.agent.controller;

import com.drwork.agent.auth.config.AuthProperties;
import com.drwork.agent.auth.jwt.JwtUtil;
import com.drwork.agent.auth.ownership.AuthContext;
import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.WorkspaceRepository;
import com.drwork.agent.workspace.WorkspaceAccess;
import com.drwork.agent.workspace.WorkspacePathResolver;
import com.drwork.agent.workspace.WorkspacePreviewService;
import com.drwork.agent.workspace.WorkspaceProperties;
import com.drwork.agent.workspace.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 预览端点装配测试: 响应头、正文流、令牌签发入口与路径解码拒绝。
 */
class WorkspacePreviewControllerTest {

    @TempDir
    Path root;

    private final WorkspaceProperties properties = new WorkspaceProperties();
    private final WorkspacePathResolver resolver = new WorkspacePathResolver(properties);
    private WorkspacePreviewService previewService;
    private WorkspaceService workspaceService;
    private OwnershipGuard guard;
    private WorkspacePreviewController controller;

    @BeforeEach
    void setUp() {
        AuthProperties auth = new AuthProperties();
        auth.getJwt().setSecret("preview-controller-secret-key-long-enough-for-hs256");
        JwtUtil jwtUtil = new JwtUtil(auth);
        jwtUtil.init();

        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setId("ws_1");
        ws.setName("测试");
        ws.setRootPath(root.toAbsolutePath().toString());
        ws.setUserId("u1");
        ws.setAccessLevel(WorkspaceAccess.WRITE);

        WorkspaceRepository repository = mock(WorkspaceRepository.class);
        when(repository.findById("ws_1")).thenReturn(Optional.of(ws));
        previewService = new WorkspacePreviewService(resolver, properties, jwtUtil, repository);

        workspaceService = mock(WorkspaceService.class);
        when(workspaceService.requireOwned(anyString(), anyString(), anyBoolean())).thenReturn(ws);
        guard = mock(OwnershipGuard.class);
        when(guard.currentContext()).thenReturn(Mono.just(new AuthContext("u1", false, true)));
        controller = new WorkspacePreviewController(workspaceService, guard, previewService);
    }

    @Test
    @DisplayName("预览 HTML: 正确 MIME/长度/CSP, sandbox 由前端控制, 后端允许同源嵌入")
    void servesHtmlWithPreviewHeaders() throws Exception {
        String html = "<!doctype html><script src=\"./app.js\"></script>";
        Files.writeString(root.resolve("index.html"), html);
        Files.writeString(root.resolve("app.js"), "window.x=1;");

        WorkspacePreviewController.PreviewToken ticket =
                controller.previewToken("ws_1", "index.html").block().getData();
        assertNotNull(ticket);
        assertTrue(ticket.url().contains("/preview/"));

        String token = ticket.url().split("/")[5];
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get(ticket.url()).build());
        ResponseEntity<Flux<DataBuffer>> res = controller.preview("ws_1", token, exchange).block();
        assertNotNull(res);
        assertEquals("text/html;charset=utf-8", res.getHeaders().getContentType().toString());
        assertEquals("SAMEORIGIN", res.getHeaders().getFirst("X-Frame-Options"));
        assertEquals("nosniff", res.getHeaders().getFirst("X-Content-Type-Options"));
        assertEquals("no-store", res.getHeaders().getFirst("Cache-Control"));
        assertNotNull(res.getHeaders().getFirst("Content-Security-Policy"));
        assertEquals(html, new String(join(res.getBody()), StandardCharsets.UTF_8));

        // 同令牌下取 JS
        MockServerWebExchange jsExchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/workspaces/ws_1/preview/" + token + "/app.js").build());
        ResponseEntity<Flux<DataBuffer>> js = controller.preview("ws_1", token, jsExchange).block();
        assertNotNull(js);
        assertEquals("application/javascript;charset=utf-8", js.getHeaders().getContentType().toString());
        assertNull(js.getHeaders().getFirst("Content-Security-Policy"),
                "非 HTML 资源不重复下发 HTML 页面 CSP");
    }

    @Test
    @DisplayName("路径解码: 拒绝 %2e%2e / %2f / 空段, 正常中文与空格可还原")
    void decodesAndRejectsEncodedTraversal() {
        assertEquals("src/首页.html", WorkspacePreviewController.decodeRelativePath("src/%E9%A6%96%E9%A1%B5.html"));
        assertEquals("a b/c.js", WorkspacePreviewController.decodeRelativePath("a%20b/c.js"));

        assertThrows(BusinessException.class,
                () -> WorkspacePreviewController.decodeRelativePath("src/%2e%2e/secret.html"));
        assertThrows(BusinessException.class,
                () -> WorkspacePreviewController.decodeRelativePath("src%2f..%2fsecret.html"));
        assertThrows(BusinessException.class,
                () -> WorkspacePreviewController.decodeRelativePath("src//app.js"));
    }

    private static byte[] join(Flux<DataBuffer> body) {
        DataBuffer joined = DataBufferUtils.join(body).block();
        assertNotNull(joined);
        try {
            byte[] bytes = new byte[joined.readableByteCount()];
            joined.read(bytes);
            return bytes;
        } finally {
            DataBufferUtils.release(joined);
        }
    }
}
