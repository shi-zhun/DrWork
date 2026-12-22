package com.drwork.agent.auth.service;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.auth.config.AuthProperties;
import com.drwork.agent.auth.dto.AuthDtos;
import com.drwork.agent.auth.jwt.JwtUtil;
import com.drwork.agent.auth.security.AccessTokenBlacklist;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.UserEntity;
import com.drwork.agent.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 注册链路接线: 限频最先拦、验证码次之拦, 两者都过时原有注册行为不变。 */
class AuthRegisterCaptchaTest {

    private UserRepository userRepository;
    private CaptchaService captchaService;
    private RegisterRateLimiter registerRateLimiter;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        captchaService = mock(CaptchaService.class);
        registerRateLimiter = mock(RegisterRateLimiter.class);
        when(registerRateLimiter.tryAcquire(any())).thenReturn(true);
        JwtUtil jwtUtil = mock(JwtUtil.class);
        when(jwtUtil.issueAccessToken(any(), any(), any(), any(Integer.class))).thenReturn("access-token");
        when(jwtUtil.issueRefreshToken(any(), any(), any(), any(Integer.class))).thenReturn("refresh-token");
        // 注册的建号段跑在 TransactionTemplate 里(首用户判定要锁住提交), 测试用假事务管理器顶替
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        TransactionStatus txStatus = mock(TransactionStatus.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenReturn(txStatus);
        authService = new AuthService(userRepository, captchaService, registerRateLimiter, jwtUtil,
                new AuthProperties(), mock(AccessTokenBlacklist.class), mock(AuditService.class), txManager);
    }

    private AuthDtos.RegisterRequest request() {
        AuthDtos.RegisterRequest req = new AuthDtos.RegisterRequest();
        req.setUsername("alice");
        req.setPassword("Passw0rd");
        req.setCaptchaId("cid-1");
        req.setSliderX(120);
        req.setPowNonce("42");
        req.setDurationMs(1200L);
        AuthDtos.SliderPoint p = new AuthDtos.SliderPoint();
        p.setX(120);
        p.setT(1200L);
        req.setPoints(List.of(p));
        return req;
    }

    @Test
    void rateLimitedBlocksBeforeCaptchaAndLookup() {
        when(registerRateLimiter.tryAcquire("1.2.3.4")).thenReturn(false);

        BusinessException e = assertThrows(BusinessException.class,
                () -> authService.register(request(), "1.2.3.4"));
        assertEquals(429, e.getCode());
        verifyNoInteractions(captchaService);
        verify(userRepository, never()).save(any(UserEntity.class));
    }

    @Test
    void badCaptchaBlocksRegistrationBeforeAnyUserLookup() {
        doThrow(new BusinessException(400, "滑块位置不正确, 请对准缺口", "CAPTCHA_INVALID"))
                .when(captchaService).verify(eq("cid-1"), eq(120), eq("42"), eq(1200L), any());

        BusinessException e = assertThrows(BusinessException.class,
                () -> authService.register(request(), "1.2.3.4"));
        assertEquals("滑块位置不正确, 请对准缺口", e.getMessage());
        verify(captchaService).verify(eq("cid-1"), eq(120), eq("42"), eq(1200L), any());
        verify(userRepository, never()).save(any(UserEntity.class));
    }

    @Test
    void goodCaptchaKeepsOriginalRegisterBehavior() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.empty());
        when(userRepository.count()).thenReturn(0L);
        when(userRepository.save(any(UserEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        AuthDtos.AuthResponse resp = authService.register(request(), "1.2.3.4");

        verify(registerRateLimiter).tryAcquire("1.2.3.4");
        verify(captchaService).verify(eq("cid-1"), eq(120), eq("42"), eq(1200L), any());
        assertEquals("access-token", resp.getAccessToken());
        assertEquals("admin", resp.getUser().getRole()); // 首位用户仍自动成为管理员
    }
}
