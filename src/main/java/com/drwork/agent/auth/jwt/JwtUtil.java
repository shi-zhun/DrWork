package com.drwork.agent.auth.jwt;

import com.drwork.agent.auth.config.AuthProperties;
import com.drwork.agent.common.util.SecretGuard;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

/**
 * V2.2 JWT 工具类: 签发 / 解析 / 校验。
 * <p>
 * Token Claim 设计:
 * <ul>
 *   <li>{@code sub} - 用户 ID</li>
 *   <li>{@code username} - 用户名</li>
 *   <li>{@code role} - 角色</li>
 *   <li>{@code type} - access / refresh (区分访问令牌与刷新令牌)</li>
 *   <li>{@code iat}/{@code exp} - 标准签发/过期时间</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtUtil {

    private final AuthProperties properties;
    private SecretKey signingKey;

    @PostConstruct
    public void init() {
        AuthProperties.Jwt jwt = properties.getJwt();
        // 默认密钥是公开可知的: 用它签发的 Token 谁都能伪造。这里直接拒绝启动, 而不是打一行
        // 容易被启动日志淹没的 WARN —— 详见 SecretGuard 的类注释
        SecretGuard.rejectPublicDefault(SecretGuard.JWT_SECRET, jwt.getSecret(),
                AuthProperties.Jwt.DEFAULT_SECRET, jwt.isAllowDefaultSecret());

        byte[] keyBytes = jwt.getSecret().getBytes(StandardCharsets.UTF_8);
        // HMAC-SHA256 要求密钥 >= 256 bit (32 字节)。不足直接拒绝启动: 补零只是凑够长度, 不增加熵 ——
        // JWT_SECRET=test 这类低熵值能通过 SecretGuard(只拒空/公开默认值), 补零后照样可爆破伪造任意 Token。
        if (keyBytes.length < 32) {
            throw new IllegalStateException(
                    "JWT 密钥长度不足 32 字节(当前 " + keyBytes.length + " 字节), 请通过 JWT_SECRET 配置至少 32 字节的随机密钥");
        }
        this.signingKey = Keys.hmacShaKeyFor(keyBytes);
    }

    /** 签发 Access Token (用于 API 鉴权) */
    public String issueAccessToken(String userId, String username, String role) {
        return issueToken(userId, username, role, "access", properties.getJwt().getAccessTtl(), null);
    }

    /** 签发带用户 Token 版本的 Access Token(tv 声明仅作审计/排查, 即时失效仍走黑名单边界) */
    public String issueAccessToken(String userId, String username, String role, int tokenVersion) {
        return issueToken(userId, username, role, "access", properties.getJwt().getAccessTtl(), tokenVersion);
    }

    /** 签发 Refresh Token (用于续签, 不能直接访问 API); tv 与用户表 token_version 比对, 不一致即整体作废 */
    public String issueRefreshToken(String userId, String username, String role, int tokenVersion) {
        return issueToken(userId, username, role, "refresh", properties.getJwt().getRefreshTtl(), tokenVersion);
    }

    /** 工作区 HTML 预览令牌类型; 与 access/refresh 隔离, 不能当 Bearer Token 调业务 API */
    public static final String TYPE_WORKSPACE_PREVIEW = "workspace_preview";

    /**
     * 签发工作区 HTML 预览令牌。
     * <p>
     * 预览 iframe 的子资源请求带不上 Authorization 头, 所以把令牌放在 URL 路径里、由预览端点
     * 自己验签。令牌只绑定 workspaceId + 短期过期, 不携带角色/权限 —— 即使泄漏也只能读取
     * 该工作区内白名单扩展名的静态资源, 且受路径解析器与 deny 规则约束。
     */
    public String issueWorkspacePreviewToken(String workspaceId, Duration ttl) {
        Instant now = Instant.now();
        return Jwts.builder()
                .issuer(properties.getJwt().getIssuer())
                .subject(workspaceId)
                .claim("type", TYPE_WORKSPACE_PREVIEW)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ttl)))
                .signWith(signingKey)
                .compact();
    }

    /** 校验是否为工作区预览令牌 */
    public boolean isWorkspacePreviewToken(Claims claims) {
        return TYPE_WORKSPACE_PREVIEW.equals(claims.get("type", String.class));
    }

    /**
     * 签发指定时长的 Access Token（游客体验用）。
     * <p>
     * 为什么不复用 {@link #issueAccessToken}: 游客是一次性会话, 不该拿到与登录用户相同的 24h 凭证；
     * 但 type 仍是 {@code access} —— SecurityContextWebFilter 只验签不校验 type,
     * 用别的 type 反而会让它被当成 Refresh Token 的语义, 徒增混淆。
     */
    public String issueAccessTokenWithTtl(String userId, String username, String role, Duration ttl) {
        return issueToken(userId, username, role, "access", ttl, null);
    }

    private String issueToken(String userId, String username, String role, String type, Duration ttl,
                              Integer tokenVersion) {
        Instant now = Instant.now();
        var builder = Jwts.builder()
                .issuer(properties.getJwt().getIssuer())
                .subject(userId)
                .claim("username", username)
                .claim("role", role)
                .claim("type", type)
                // F-40.9 毫秒级签发时刻: 用于 Access Token 黑名单(登出/换发即失效)作废边界比较
                .claim("iatMs", now.toEpochMilli())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ttl)));
        if (tokenVersion != null) {
            builder.claim("tv", tokenVersion);
        }
        return builder.signWith(signingKey).compact();
    }

    /** 取 Refresh Token 的版本声明; 升级前签发的老 Token 没有 tv, 按 1 解读(与存量用户版本号缺省对齐) */
    public int tokenVersionOf(Claims claims) {
        Integer tv = claims.get("tv", Integer.class);
        return tv == null ? 1 : tv;
    }

    /**
     * 解析并校验 Token。
     *
     * @return Claims 解析成功; 过期抛 {@link ExpiredJwtException}, 其他异常抛 {@link JwtException}
     */
    public Claims parse(String token) {
        return Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    /** 校验 Token 是否合法且未过期; 不抛异常, 失败返回 false */
    public boolean isValid(String token) {
        try {
            parse(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }

    /** 校验是否为 Access Token 类型(避免 Refresh Token 被滥用直接访问 API) */
    public boolean isAccessToken(Claims claims) {
        return "access".equals(claims.get("type", String.class));
    }

    /** 校验是否为 Refresh Token 类型 */
    public boolean isRefreshToken(Claims claims) {
        return "refresh".equals(claims.get("type", String.class));
    }
}
