package com.drwork.agent.controller;

import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.Result;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.workspace.WorkspaceExportService;
import com.drwork.agent.workspace.WorkspacePreviewService;
import com.drwork.agent.workspace.WorkspaceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.UriUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;

/**
 * 工作区 HTML 预览接口(V4.0 补丁)。
 *
 * <h2>为什么分两个端点</h2>
 * <ul>
 *   <li>{@code GET /preview-token}: 要登录态, 走现有 JWT + 工作区归属校验, 给前端换一个短期预览 URL;</li>
 *   <li>{@code GET /preview/{token}/...}: iframe 及其子资源请求带不上 Authorization 头, 走令牌自验签,
 *       所以在白名单里按工作区预览通配路径放行, 不放行其他工作区接口。</li>
 * </ul>
 * 响应头在 {@link com.drwork.agent.auth.security.SecurityHeadersWebFilter} 里对预览路径做了豁免,
 * 由本接口设置预览专用 CSP 与 {@code X-Frame-Options: SAMEORIGIN}, 同时保留 iframe sandbox
 * 不给 {@code allow-same-origin} —— 页面即使能加载同目录 JS/CSS, 仍在 opaque origin 内运行。
 */
@RestController
@RequestMapping("/api/workspaces/{id}")
@RequiredArgsConstructor
@Tag(name = "工作区", description = "工作区管理：选择目录、授权档位、目录浏览")
public class WorkspacePreviewController {

    /** 预览页面专用 CSP: 允许内联脚本/样式与外部 CDN, 但禁止被本站以外的页面嵌入 */
    static final String PREVIEW_HTML_CSP =
            "default-src 'unsafe-inline' 'unsafe-eval' data: blob: http: https:; "
                    + "script-src 'unsafe-inline' 'unsafe-eval' data: blob: http: https:; "
                    + "style-src 'unsafe-inline' data: blob: http: https:; "
                    + "img-src data: blob: http: https:; "
                    + "font-src data: blob: http: https:; "
                    + "media-src data: blob: http: https:; "
                    + "connect-src data: blob: http: https: ws: wss:; "
                    + "frame-src data: blob: http: https:; "
                    + "worker-src blob: http: https:; "
                    + "object-src 'none'; base-uri 'self'; frame-ancestors 'self'";

    private final WorkspaceService workspaceService;
    private final OwnershipGuard ownershipGuard;
    private final WorkspacePreviewService previewService;

    /** 预览令牌接口返回体: url 是可直接交给 iframe / 新窗口 iframe 的相对地址 */
    public record PreviewToken(String url, long expiresInSeconds) {
    }

    private <T> Mono<T> onBlocking(Callable<T> body) {
        return Mono.fromCallable(body).subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "签发工作区 HTML 预览令牌",
            description = "返回带短期令牌的预览 URL, 供前端 HTML iframe 加载; "
                    + "同目录/子目录的 JS/CSS/图片按相对路径自动解析到同一令牌路径下")
    @ApiResponse(responseCode = "200", description = "预览 URL")
    @GetMapping("/preview-token")
    public Mono<Result<PreviewToken>> previewToken(
            @Parameter(description = "工作区 ID", required = true) @PathVariable String id,
            @Parameter(description = "相对工作区根的文件路径", required = true) @RequestParam String path) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            WorkspaceEntity ws = workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            WorkspacePreviewService.PreviewLink link = previewService.createLink(ws, path);
            return Result.success(new PreviewToken(link.url(), link.expiresInSeconds()));
        }));
    }

    @Operation(summary = "工作区预览资源(令牌鉴权)",
            description = "按预览令牌提供 HTML 及其相对路径引用的 JS/CSS/图片/字体等白名单静态资源")
    @GetMapping("/preview/{token}/**")
    public Mono<ResponseEntity<Flux<DataBuffer>>> preview(
            @Parameter(description = "工作区 ID", required = true) @PathVariable String id,
            @Parameter(description = "预览令牌", required = true) @PathVariable String token,
            ServerWebExchange exchange) {
        return onBlocking(() -> {
            String rawRel = extractRawRelativePath(exchange, token);
            String rel = decodeRelativePath(rawRel);
            WorkspacePreviewService.PreviewFile file = previewService.open(id, token, rel);

            ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(file.contentType()))
                    .contentLength(file.size())
                    .header("X-Content-Type-Options", "nosniff")
                    .header("X-Frame-Options", "SAMEORIGIN")
                    .header("Referrer-Policy", "no-referrer")
                    .header("Cache-Control", "no-store")
                    .header("Access-Control-Allow-Origin", "*");
            if (file.contentType().startsWith("text/html")) {
                builder.header("Content-Security-Policy", PREVIEW_HTML_CSP);
            }
            return builder.body(WorkspaceExportService.stream(file.file()));
        });
    }

    /** 从原始 URI 中截出 {token} 之后的相对路径(保留百分号编码, 稍后逐段解码) */
    static String extractRawRelativePath(ServerWebExchange exchange, String token) {
        String rawPath = exchange.getRequest().getURI().getRawPath();
        String marker = "/preview/" + token + "/";
        int idx = rawPath == null ? -1 : rawPath.indexOf(marker);
        if (idx < 0) {
            throw new BusinessException(400, "预览路径非法");
        }
        String rawRel = rawPath.substring(idx + marker.length());
        if (rawRel.isEmpty()) {
            throw new BusinessException(400, "请提供要预览的文件路径");
        }
        return rawRel;
    }

    /**
     * 逐段解码并拒绝编码后的越界/分隔符注入。
     * <p>
     * 浏览器通常会把 {@code ../} 先归一化掉; 但直接构造请求仍可能带 {@code %2e%2e} 或
     * {@code %2f}, 必须在进入路径解析器前显式拒绝 —— 路径解析器是最后一道, 不是唯一一道。
     */
    static String decodeRelativePath(String rawRel) {
        StringBuilder out = new StringBuilder();
        String[] segments = rawRel.split("/", -1);
        for (int i = 0; i < segments.length; i++) {
            String raw = segments[i];
            if (raw.isEmpty()) {
                throw new BusinessException(400, "预览路径非法");
            }
            String seg;
            try {
                seg = UriUtils.decode(raw, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new BusinessException(400, "预览路径编码非法");
            }
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)
                    || seg.indexOf('/') >= 0 || seg.indexOf('\\') >= 0
                    || seg.indexOf('\0') >= 0) {
                throw new BusinessException(400, "预览路径非法");
            }
            if (i > 0) out.append('/');
            out.append(seg);
        }
        return out.toString();
    }
}
