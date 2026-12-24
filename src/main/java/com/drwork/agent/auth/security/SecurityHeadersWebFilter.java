package com.drwork.agent.auth.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * V3.0 F-40.9 安全加固: 统一设置安全响应头。
 * <p>
 * 作为普通 {@link WebFilter} 注册(由 Spring Boot 自动应用), 在每个 HTTP 响应上补充:
 * <ul>
 *   <li>{@code X-Content-Type-Options: nosniff} — 禁止 MIME 嗅探, 防样式/脚本注入</li>
 *   <li>{@code X-Frame-Options: DENY} — 禁止被 iframe 引用, 防点击劫持(SELF 场景可改 SAMEORIGIN)</li>
 *   <li>{@code Referrer-Policy: no-referrer} — 不携带来源信息</li>
 *   <li>{@code X-Permitted-Cross-Domain-Policies: none} — 限制 ACrobat/Flash 跨域读取</li>
 *   <li>{@code Content-Security-Policy} — 脚本只许同源、内联事件处理器与 javascript: 导航被禁,
 *       作为 XSS 的第二道防线(第一道是渲染管线本身的转义/白名单)。文件响应(SVG)自带更严的
 *       沙箱 CSP, 由 FileController 在处理器里覆盖本头。</li>
 *   <li>{@code Strict-Transport-Security} — 仅 HTTPS 请求下发(http 本地下发只会让浏览器
 *       记住并强制升级到不存在的 https 服务上, 反而连不上)。</li>
 *   <li>{@code Permissions-Policy} — 关掉摄像头/麦克风/定位/支付等未使用的浏览器能力</li>
 * </ul>
 * 简单幂等: 直接 set(覆盖同名头为固定安全值, 不叠加)。认证关闭分支(单用户)同样生效。
 * CSP 取值说明: style 必须放行 'unsafe-inline'(Element Plus 的内联样式写法), img/media 放行
 * https 是因为生成图与来源 favicon 是远程 URL; script-src 不放行 'unsafe-inline'/'unsafe-eval'
 * 是这条策略的全部价值所在 —— Vite 生产构建是外置 bundle 文件, 不需要内联脚本。
 */
@Slf4j
@Component
@Order(-500)
public class SecurityHeadersWebFilter implements WebFilter {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        HttpHeaders headers = exchange.getResponse().getHeaders();
        String path = exchange.getRequest().getPath().value();
        // 工作区 HTML 预览要允许被同源 iframe 嵌入, 并且 HTML 里可能含内联脚本/外部 CDN 资源:
        // X-Frame-Options 与全站 CSP 由 WorkspacePreviewController 按预览场景覆盖,
        // 这里不能先写死 DENY / script-src 'self' (否则预览页直接被浏览器拦成空白)
        boolean preview = isWorkspacePreviewPath(path);
        headers.set("X-Content-Type-Options", "nosniff");
        if (!preview) headers.set("X-Frame-Options", "DENY");
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("X-Permitted-Cross-Domain-Policies", "none");
        // Swagger UI 的入口页有内联初始化脚本, script-src 'self' 会直接拦掉整页 —— 文档路径
        // (已在 SecurityConfig 收紧为仅管理员)豁免 CSP, 其余安全头照常下发; 业务页面不豁免
        if (!preview && !path.startsWith("/swagger-ui") && !path.startsWith("/v3/api-docs")) {
            headers.set("Content-Security-Policy",
                    "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                            + "img-src 'self' data: blob: https:; media-src 'self' blob: https:; "
                            + "connect-src 'self' https: wss:; frame-src 'self' blob: data:; "
                            + "worker-src 'self' blob:; object-src 'none'; base-uri 'self'; "
                            + "form-action 'self'; frame-ancestors 'none'");
        }
        headers.set("Permissions-Policy", "camera=(), microphone=(), geolocation=(), payment=()");
        if (isHttps(exchange)) {
            headers.set("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        }
        return chain.filter(exchange);
    }

    /** 工作区预览资源路径: /api/workspaces/{id}/preview/{token}/{paths...} */
    private static boolean isWorkspacePreviewPath(String path) {
        if (path == null || !path.startsWith("/api/workspaces/")) return false;
        String[] parts = path.split("/", 6);
        return parts.length >= 6
                && !parts[3].isEmpty()
                && "preview".equals(parts[4])
                && !parts[5].isEmpty();
    }

    /** HTTPS 判定: 本机直连看 scheme; 经反代/隧道时看 X-Forwarded-Proto(仅认单个 https 值) */
    private boolean isHttps(ServerWebExchange exchange) {
        if ("https".equalsIgnoreCase(exchange.getRequest().getURI().getScheme())) {
            return true;
        }
        String forwardedProto = exchange.getRequest().getHeaders().getFirst("X-Forwarded-Proto");
        return forwardedProto != null && "https".equalsIgnoreCase(forwardedProto.trim());
    }
}