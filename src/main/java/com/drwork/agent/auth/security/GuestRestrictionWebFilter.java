package com.drwork.agent.auth.security;

import com.drwork.agent.auth.SecurityContext;
import com.drwork.agent.auth.config.GuestProperties;
import com.drwork.agent.cluster.RateLimitStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

/**
 * 游客体验模式的运行时限制（对外展示实例专用）。
 * <p>
 * 两道闸：
 * <ol>
 *   <li><b>写操作拦截</b>：role=guest 的 Token 只能对话，不能上传/文生图/改知识库/跑工作流/建工作区。
 *       为什么需要它：{@code SecurityConfig} 里 {@code /api/**} 兜底是 {@code authenticated()}，
 *       游客拿着合法 Token 也能调那些没显式声明权限的端点（如 {@code /api/files/upload}）。</li>
 *   <li><b>全站每日对话额度</b>：所有游客共用一个自然日计数，换 IP / 换浏览器都绕不过去。
 *       只要额度用完，整个展示实例当天不再接受新对话。</li>
 * </ol>
 * <p>
 * 为什么放在 WebFilter 而不是各 Controller：限制是横切的，散到每个端点迟早漏一个；
 * 这里有明确的 order，且只拦 {@code /api/**}，不影响静态资源与 actuator。
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class GuestRestrictionWebFilter {

    private final GuestProperties guestProperties;
    private final RateLimitStore rateLimitStore;

    /** 只在这些路径上计数对话（同步 / 流式 / follow-ups 不算新对话） */
    private static final List<String> CHAT_PATHS = List.of("/api/chat", "/api/chat/stream");

    /**
     * 游客唯一放行的非 GET/HEAD 路径(精确匹配, 不做前缀): 对话、停止自己的对话、登出。
     * <p>
     * 为什么改允许清单而非黑名单: 黑名单要穷举所有写端点 —— 之前漏了生图/生视频/语音/follow-ups,
     * 游客能绕过每日对话额度改走付费生成接口。新端点默认拒绝, 加能力时必须显式加进这张表。
     * 工作区文件树等 GET 仍可读(归属与档位在服务层复检), 创建/改档/删除全在清单外被拒。
     */
    private static final List<String> ALLOWED_WRITE_PATHS = List.of(
            "/api/chat",
            "/api/chat/stream",
            "/api/chat/stop",
            "/api/auth/logout"
    );

    @Bean
    @Order(-40) // 在 SecurityWebFilterChain(-100) 与通用限流(-50) 之后，此时 role 已解析
    public WebFilter guestRestrictionFilter() {
        return (exchange, chain) -> {
            if (!guestProperties.isEnabled()
                    || !exchange.getRequest().getPath().value().startsWith("/api/")) {
                return chain.filter(exchange);
            }
            SecurityContext.CurrentUser user = SecurityContext.fromExchange(exchange);
            if (user == null || !"guest".equals(user.getRole())) {
                return chain.filter(exchange);
            }

            String path = exchange.getRequest().getPath().value();
            HttpMethod method = exchange.getRequest().getMethod();
            boolean readOnlyMethod = HttpMethod.GET.equals(method) || HttpMethod.HEAD.equals(method);
            // 路径规范化后比对: 双斜杠/反斜杠/大小写变体不能借道清单外端点(WebFlux 路由用解码后路径,
            // 这里把判定口径收得比路由更严, 宁可误拒)
            String normalized = path.replace('\\', '/').replaceAll("/+", "/").toLowerCase();
            if (!readOnlyMethod && !ALLOWED_WRITE_PATHS.contains(normalized)) {
                return reject(exchange, HttpStatus.FORBIDDEN, 403,
                        "游客模式只读，不支持此操作", "GUEST_READ_ONLY");
            }

            if (!CHAT_PATHS.contains(path)
                    || !HttpMethod.POST.equals(exchange.getRequest().getMethod())) {
                return chain.filter(exchange);
            }

            int limit = guestProperties.getDailyChatLimit();
            if (limit <= 0) {
                return chain.filter(exchange);
            }
            // key 带日期：自然日自动换桶，无需定时任务清理
            String key = "guest:daily:" + LocalDate.now();
            return rateLimitStore.tryAcquire(key, limit, Duration.ofDays(1))
                    .defaultIfEmpty(true) // 计数后端异常时放行（保护性能力 fail-open，与通用限流一致）
                    .flatMap(allowed -> Boolean.TRUE.equals(allowed)
                            ? chain.filter(exchange)
                            : reject(exchange, HttpStatus.TOO_MANY_REQUESTS, 429,
                            "今日体验额度已用完，请明天再来", "GUEST_DAILY_LIMIT"));
        };
    }

    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, int code,
                              String message, String error) {
        log.warn("游客请求被拒绝: {} {} ({})", exchange.getRequest().getMethod(),
                exchange.getRequest().getPath().value(), error);
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        exchange.getResponse().getHeaders().set("Retry-After",
                HttpStatus.TOO_MANY_REQUESTS.equals(status) ? "86400" : "0");
        String body = String.format("{\"code\":%d,\"message\":\"%s\",\"error\":\"%s\"}", code, message, error);
        return exchange.getResponse().writeWith(Mono.just(
                exchange.getResponse().bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8))));
    }
}
