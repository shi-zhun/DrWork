package com.drwork.agent.config;

import com.drwork.agent.auth.SecurityContext;
import com.drwork.agent.cluster.RateLimitStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * V3.0-rc F-40.3 API 限流 (文档 §14.3)。
 * <p>
 * 固定窗口计数, 用户 + IP 双维度:
 * <ul>
 *   <li>登录用户: {@code user:<userId>}, 默认 300 req/min (agent.v3.rate-limit.user-requests-per-minute)</li>
 *   <li>匿名/兜底: {@code ip:<clientIp>}, 默认 240 req/min (ip-requests-per-minute)</li>
 * </ul>
 * 仅拦截 {@code /api/**} (actuator/静态资源不限); 超限返回 429 + Retry-After。
 * <p>
 * 实现为高优先级 WebFilter Bean (非 @Component, 避免与 SecurityWebFilterChain 双重注册):
 * userId 从 {@code SecurityContextWebFilter} 填充的 exchange attributes 读取
 * (未登录为 null, 走 IP 维度)。
 * <p>
 * <b>V3.1 F-46</b>: 计数状态从"内联的进程内 Map"改为委托 {@link RateLimitStore} ——
 * 目的是让多实例部署能把计数搬到集中式存储(进程内计数在 N 个实例下会把总限额放大 N 倍)。
 * 默认 {@code backend=memory} 时仍是进程内实现, 行为与迁移前一致; 且过滤器的热路径全程非阻塞,
 * 集中式实现也用响应式客户端(不占住 reactor 事件循环线程)。
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class RateLimitWebFilter {

    private final V3Properties v3Properties;
    private final RateLimitStore rateLimitStore;

    /** 窗口大小 1 分钟 */
    private static final Duration WINDOW = Duration.ofMinutes(1);

    @Bean
    @Order(-50) // 在 SecurityWebFilterChain(-100) 之后执行, 可读取已填充的 userId attribute
    public WebFilter apiRateLimitFilter() {
        return (exchange, chain) -> {
            if (!v3Properties.getRateLimit().isEnabled()
                    || !exchange.getRequest().getPath().value().startsWith("/api/")) {
                return chain.filter(exchange);
            }
            String userId = SecurityContext.getUserId(exchange);
            String key = userId != null
                    ? "user:" + userId
                    : "ip:" + resolveClientIp(exchange);
            int limit = userId != null
                    ? v3Properties.getRateLimit().getUserRequestsPerMinute()
                    : v3Properties.getRateLimit().getIpRequestsPerMinute();
            if (limit <= 0) {
                return chain.filter(exchange);
            }
            return rateLimitStore.tryAcquire(key, limit, WINDOW)
                    // 防御(review 发现): 两个实现按约定都会发一个元素, 但若某天出现空流,
                    // flatMap 不会执行 → 请求既不放行也不响应, 客户端表现为**永久挂起**。
                    // 空流按放行处理(fail-open), 与限流"保护性能力"的定位一致。
                    .defaultIfEmpty(true)
                    .flatMap(allowed -> Boolean.TRUE.equals(allowed)
                            ? chain.filter(exchange)
                            : reject(exchange, key, limit));
        };
    }

    private Mono<Void> reject(ServerWebExchange exchange, String key, int limit) {
        log.warn("限流触发: {} ({} req/min 超限)", key, limit);
        exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        exchange.getResponse().getHeaders().set("Retry-After", "60");
        byte[] body = "{\"code\":429,\"message\":\"请求过于频繁, 请稍后再试\",\"error\":\"RATE_LIMITED\"}"
                .getBytes(StandardCharsets.UTF_8);
        return exchange.getResponse().writeWith(
                Mono.just(exchange.getResponse().bufferFactory().wrap(body)));
    }

    /**
     * 限流用的客户端 IP。
     * <p>X-Forwarded-For 可以由客户端任意伪造(轮换即绕过按 IP 限流), 故只在对端本身是
     * <b>可信代理</b>(环回/私网地址 —— 同机反代或 Docker 网络内的代理)时才采信它,
     * 且取<b>末段</b>(可信代理会把真实对端追加在链末, 客户端自填的伪造段在更前面)。
     * 直连暴露时对端是公网地址, 头一律忽略, 用 TCP 对端地址。反代不在本机/私网对端时
     * 限流按代理 IP 全局计数 —— 这是宁严勿松的取舍, 与注册限频同口径。
     */
    private String resolveClientIp(ServerWebExchange exchange) {
        var remote = exchange.getRequest().getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return "unknown";
        }
        var remoteAddr = remote.getAddress();
        if (!com.drwork.agent.common.util.OutboundUrlGuard.isPublicAddress(remoteAddr)) {
            String forwarded = exchange.getRequest().getHeaders().getFirst("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String[] parts = forwarded.split(",");
                String last = parts[parts.length - 1].trim();
                if (!last.isBlank()) return last;
            }
        }
        return remoteAddr.getHostAddress();
    }
}
