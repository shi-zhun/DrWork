package com.drwork.agent.auth.controller;

import com.drwork.agent.auth.SecurityContext;
import com.drwork.agent.auth.config.GuestProperties;
import com.drwork.agent.auth.dto.AuthDtos;
import com.drwork.agent.auth.jwt.JwtUtil;
import com.drwork.agent.auth.service.AuthService;
import com.drwork.agent.auth.service.CaptchaService;
import com.drwork.agent.auth.service.RegisterRateLimiter;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.common.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebExchange;

import java.util.UUID;

/**
 * V2.2 认证接口 (F-22-001/002/003)。
 * <p>
 * 端点清单(与 V2.0 规划文档 §10.1 对齐):
 * <ul>
 *   <li>GET  /api/auth/captcha    注册人机验证码(匿名)</li>
 *   <li>POST /api/auth/register   用户注册(需带验证码, agent.auth.captcha.enabled=true 时)</li>
 *   <li>POST /api/auth/login      用户登录</li>
 *   <li>POST /api/auth/refresh    刷新 Token</li>
 *   <li>GET  /api/auth/me         获取当前用户(需登录)</li>
 *   <li>PUT  /api/auth/password   修改密码(需登录)</li>
 *   <li>POST /api/auth/logout     登出(前端丢弃 Token 即可, 后端无状态)</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "用户认证", description = "注册、登录、Token 刷新、当前用户(V2.2)")
public class AuthController {

    private final AuthService authService;
    private final CaptchaService captchaService;
    private final RegisterRateLimiter registerRateLimiter;
    private final com.drwork.agent.auth.config.AuthProperties authProperties;
    private final JwtUtil jwtUtil;
    private final GuestProperties guestProperties;

    /**
     * 限频/锁定用的客户端 IP: 只取 TCP 对端地址。
     * <p>不信 X-Forwarded-For: 直连暴露时该头可由客户端任意伪造(轮换即绕过一切按 IP 的计数);
     * 反代部署时这里会是代理 IP —— 宁可把阈值按全局语义调, 也不让伪造头成为绕过口。
     */
    private static String clientIpOf(ServerWebExchange exchange) {
        var remote = exchange.getRequest().getRemoteAddress();
        return remote == null || remote.getAddress() == null
                ? null : remote.getAddress().getHostAddress();
    }

    @Operation(summary = "获取注册验证码", description = "匿名; 返回滑块题面与一次性 captchaId, 有效期内注册时带回校验")
    @GetMapping("/captcha")
    public Result<AuthDtos.CaptchaResponse> captcha(ServerWebExchange exchange) {
        // 签发限频: 匿名接口无限签发等于给解题农场免费预热题库(每题还吃一张图的算力)
        if (captchaService.isEnabled()) {
            int max = authProperties.getCaptcha().getMaxIssuesPerHour();
            if (!registerRateLimiter.tryAcquireKey("captcha:" + clientIpOf(exchange),
                    max, java.time.Duration.ofHours(1))) {
                throw new BusinessException(429, "验证码获取过于频繁, 请稍后再试", "CAPTCHA_RATE_LIMITED");
            }
        }
        return Result.success(captchaService.issue());
    }

    @Operation(summary = "用户注册", description = "首位注册用户自动成为 admin")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = AuthDtos.AuthResponse.class)))
    @ApiResponse(responseCode = "409", description = "用户名/邮箱已被占用")
    @PostMapping("/register")
    public Result<AuthDtos.AuthResponse> register(@Valid @RequestBody AuthDtos.RegisterRequest req,
                                                  ServerWebExchange exchange) {
        return Result.success(authService.register(req, clientIpOf(exchange)));
    }

    @Operation(summary = "用户登录", description = "返回 Access/Refresh Token; 连续失败 5 次锁定 30 分钟")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = AuthDtos.AuthResponse.class)))
    @ApiResponse(responseCode = "401", description = "用户名或密码错误")
    @ApiResponse(responseCode = "423", description = "账号锁定")
    @PostMapping("/login")
    public Result<AuthDtos.AuthResponse> login(@Valid @RequestBody AuthDtos.LoginRequest req,
                                               ServerWebExchange exchange) {
        return Result.success(authService.login(req, clientIpOf(exchange)));
    }

    @Operation(summary = "刷新 Token", description = "使用 Refresh Token 换取新的 Access/Refresh Token")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = AuthDtos.AuthResponse.class)))
    @ApiResponse(responseCode = "401", description = "Refresh Token 无效")
    @PostMapping("/refresh")
    public Result<AuthDtos.AuthResponse> refresh(@Valid @RequestBody AuthDtos.RefreshRequest req) {
        return Result.success(authService.refresh(req));
    }

    /**
     * 游客体验：无需账号，一次点击换一个短期低权 Token。
     * <p>
     * <b>为什么生成随机 userId 而不共用一个 guest 账号</b>：归属框架按 userId 隔离会话与工作区，
     * 共用一个 ID 会让所有游客看到彼此的对话历史。随机 ID 让每个浏览器成为独立访客，
     * 关掉页面再回来就是新身份 —— 演示场景反而更干净（不留存）。
     * <p>
     * <b>为什么不落库</b>：游客不是 User 实体，不进用户表、不参与 RBAC 的 user 角色；
     * 权限完全由 Token 里的 role=guest 决定，避免临时账号污染管理后台。
     */
    @Operation(summary = "游客体验", description = "无需账号，换取短期 guest Token；需 agent.guest.enabled=true")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = AuthDtos.GuestResponse.class)))
    @ApiResponse(responseCode = "403", description = "游客模式未启用")
    @PostMapping("/guest")
    public Result<AuthDtos.GuestResponse> guest() {
        if (!guestProperties.isEnabled()) {
            return Result.error(403, "游客模式未启用", "GUEST_MODE_DISABLED");
        }
        String guestId = "guest_" + UUID.randomUUID().toString().replace("-", "");
        String token = jwtUtil.issueAccessTokenWithTtl(
                guestId, "游客", "guest", guestProperties.getTokenTtl());

        AuthDtos.UserInfo info = new AuthDtos.UserInfo();
        info.setId(guestId);
        info.setUsername("游客");
        info.setRole("guest");
        info.setStatus("active");

        AuthDtos.GuestResponse resp = new AuthDtos.GuestResponse();
        resp.setAccessToken(token);
        resp.setExpiresIn(guestProperties.getTokenTtl().toSeconds());
        resp.setUser(info);
        return Result.success(resp);
    }

    @Operation(summary = "获取当前登录用户", description = "需携带 Access Token")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = AuthDtos.UserInfo.class)))
    @GetMapping("/me")
    public Result<AuthDtos.UserInfo> me(ServerWebExchange exchange) {
        String userId = SecurityContext.getUserId(exchange);
        if (userId == null) {
            return Result.error(401, "未登录", "UNAUTHORIZED");
        }
        return Result.success(authService.getCurrentUser(userId));
    }

    @Operation(summary = "修改密码", description = "需登录; 修改后旧 Token 仍有效至过期, 如需立即使其失效前端需重新登录")
    @PutMapping("/password")
    public Result<Void> changePassword(@Valid @RequestBody AuthDtos.ChangePasswordRequest req,
                                       ServerWebExchange exchange) {
        String userId = SecurityContext.getUserId(exchange);
        if (userId == null) {
            return Result.error(401, "未登录", "UNAUTHORIZED");
        }
        authService.changePassword(userId, req);
        return Result.success();
    }

    @Operation(summary = "登出", description = "作废当前用户已签发 Access Token, 后续携带旧 Token 访问将被拒绝; 前端随后可丢弃本地 Token")
    @PostMapping("/logout")
    public Result<Void> logout(ServerWebExchange exchange) {
        String userId = SecurityContext.getUserId(exchange);
        if (userId != null) {
            authService.logout(userId);
        }
        return Result.success();
    }
}
