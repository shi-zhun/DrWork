package com.drwork.agent.auth;

import com.drwork.agent.auth.config.GuestProperties;
import com.drwork.agent.auth.controller.AuthController;
import com.drwork.agent.auth.dto.AuthDtos;
import com.drwork.agent.auth.jwt.JwtUtil;
import com.drwork.agent.auth.service.AuthService;
import com.drwork.agent.auth.security.Permission;
import com.drwork.agent.common.Result;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 游客体验模式: 临时身份签发与权限边界。 */
class GuestModeTest {

    private GuestProperties guestProperties;
    private AuthController controller;
    private JwtUtil jwtUtil;

    @BeforeEach
    void setUp() {
        guestProperties = new GuestProperties();
        guestProperties.setEnabled(true);
        AuthService authService = mock(AuthService.class);

        com.drwork.agent.auth.config.AuthProperties authProperties =
                new com.drwork.agent.auth.config.AuthProperties();
        authProperties.getJwt().setSecret(
                "test-only-secret-key-that-is-long-enough-for-hmac-sha256-1234567890");
        authProperties.getJwt().setAllowDefaultSecret(false);
        jwtUtil = new JwtUtil(authProperties);
        jwtUtil.init(); // 单测不走 Spring 容器，@PostConstruct 需手动触发
        controller = new AuthController(authService,
                new com.drwork.agent.auth.service.CaptchaService(authProperties),
                new com.drwork.agent.auth.service.RegisterRateLimiter(authProperties),
                authProperties, jwtUtil, guestProperties);
    }

    @Test
    @DisplayName("开启时签发 guest Token: role=guest, userId 带 guest_ 前缀")
    void issuesGuestToken() {
        Result<AuthDtos.GuestResponse> result = controller.guest();
        assertEquals(200, result.getCode());

        AuthDtos.GuestResponse resp = result.getData();
        assertNotNull(resp.getAccessToken());
        assertTrue(resp.getUser().getId().startsWith("guest_"));
        assertEquals("guest", resp.getUser().getRole());

        Claims claims = jwtUtil.parse(resp.getAccessToken());
        assertEquals(resp.getUser().getId(), claims.getSubject());
        assertEquals("guest", claims.get("role", String.class));
        assertEquals("access", claims.get("type", String.class));
    }

    @Test
    @DisplayName("关闭时返回 403，不发 Token")
    void rejectsWhenDisabled() {
        guestProperties.setEnabled(false);
        Result<AuthDtos.GuestResponse> result = controller.guest();
        assertEquals(403, result.getCode());
    }

    @Test
    @DisplayName("每次签发都是新身份: 游客之间会话隔离")
    void eachGuestGetsDistinctId() {
        String id1 = controller.guest().getData().getUser().getId();
        String id2 = controller.guest().getData().getUser().getId();
        assertTrue(!id1.equals(id2), "两个游客必须拿到不同的 userId，否则会串会话");
    }

    @Test
    @DisplayName("guest 角色不含写权限: 无 workspace:write / kb:write / workflow:execute")
    void guestHasNoWritePermissions() {
        var perms = Permission.permissionsOf("guest");
        assertTrue(perms.contains(Permission.CHAT_CHAT));
        assertTrue(perms.contains(Permission.SESSION_READ));
        assertTrue(perms.contains(Permission.WORKSPACE_READ));
        assertTrue(!perms.contains(Permission.WORKSPACE_WRITE));
        assertTrue(!perms.contains(Permission.KB_WRITE));
        assertTrue(!perms.contains(Permission.WORKFLOW_EXECUTE));
    }
}
