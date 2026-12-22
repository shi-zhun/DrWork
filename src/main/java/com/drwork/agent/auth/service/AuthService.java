package com.drwork.agent.auth.service;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.auth.security.AccessTokenBlacklist;
import com.drwork.agent.auth.config.AuthProperties;
import com.drwork.agent.auth.dto.AuthDtos;
import com.drwork.agent.auth.jwt.JwtUtil;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.UserEntity;
import com.drwork.agent.repository.UserRepository;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * V2.2 认证服务: 注册 / 登录 / 刷新 / 改密 / 当前用户。
 * <p>
 * 密码哈希采用 BCrypt(workFactor=10); 登录失败次数与锁定状态暂存内存
 * (单实例场景够用, 多实例部署需迁至 Redis)。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final CaptchaService captchaService;
    private final RegisterRateLimiter registerRateLimiter;
    private final JwtUtil jwtUtil;
    private final AuthProperties authProperties;
    private final AccessTokenBlacklist accessTokenBlacklist;
    private final AuditService auditService;
    private final PlatformTransactionManager txManager;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder(10);

    /** 用户不存在时也要跑一次 BCrypt 抹平时序差(否则响应耗时差本身就是账号存在性预言机) */
    private static final String DUMMY_HASH =
            new BCryptPasswordEncoder(10).encode("not-a-real-password-for-timing");

    /** 首用户判定锁: 锁必须罩住整个事务(提交后才放行), 见 register() 的实现说明 */
    private final Object registrationLock = new Object();

    /** 登录失败计数: username+IP -> FailureRecord */
    private final Map<String, FailureRecord> failureMap = new ConcurrentHashMap<>();

    /**
     * 用户注册。
     * <p>首位注册用户自动成为 admin(便于首次部署初始化管理员)。
     *
     * @param clientIp 调用方 IP(控制器从请求取), 供注册限频; 为空时限频放行
     */
    public AuthDtos.AuthResponse register(AuthDtos.RegisterRequest req, String clientIp) {
        // 限频最先: 同 IP 高频尝试连验证码签发/校验的算力都不值得为它花, 且失败尝试也计数防试错爆破
        if (!registerRateLimiter.tryAcquire(clientIp)) {
            throw new BusinessException(429, "注册尝试过于频繁, 请稍后再试", "REGISTER_RATE_LIMITED");
        }
        // 人机验证次之: 验证码用过即失效, 放在用户名唯一校验之前, 避免批量注册探测用户名占用状态
        captchaService.verify(req.getCaptchaId(), req.getSliderX(), req.getPowNonce(),
                req.getDurationMs(), req.getPoints());
        // 首用户判定必须串行且罩住事务提交: count()==0 检查与落库在同一临界区内完成,
        // 否则两个并发注册可同时读到空库并双双成为 admin(锁只罩方法体不罩提交等于没锁 ——
        // @Transactional 在方法返回后才提交, 故这里用 TransactionTemplate 把提交收进锁内)。
        synchronized (registrationLock) {
            return new TransactionTemplate(txManager).execute(status -> registerInternal(req));
        }
    }

    private AuthDtos.AuthResponse registerInternal(AuthDtos.RegisterRequest req) {
        // 存在性不做预言机: 用户名/邮箱任一被占用都报同一句话, 不区分是哪一个被占
        boolean usernameTaken = userRepository.findByUsername(req.getUsername()).isPresent();
        boolean emailTaken = req.getEmail() != null && !req.getEmail().isBlank()
                && userRepository.existsByEmail(req.getEmail());
        if (usernameTaken || emailTaken) {
            throw new BusinessException(409, "用户名或邮箱已被占用", "USERNAME_OR_EMAIL_EXISTS");
        }

        UserEntity user = new UserEntity();
        user.setId("u_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        user.setUsername(req.getUsername());
        user.setPasswordHash(passwordEncoder.encode(req.getPassword()));
        user.setEmail(req.getEmail());
        // 首位用户自动为 admin
        boolean firstUser = userRepository.count() == 0;
        user.setRole(firstUser ? "admin" : "user");
        user.setStatus("active");
        LocalDateTime now = LocalDateTime.now();
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        userRepository.save(user);
        log.info("用户注册成功: {} (role={}, firstUser={})", user.getUsername(), user.getRole(), firstUser);

        // V2.2 审计: 记录注册事件(actor=注册用户本人)
        auditService.record("register", "user", user.getId(),
                Map.of("username", user.getUsername(), "role", user.getRole(), "firstUser", firstUser),
                user.getId());
        return buildAuthResponse(user);
    }

    /**
     * 用户登录(含失败锁定)。
     * <p>锁定按"用户名+IP"双维计数: 只按用户名计会被人故意连错 5 次把受害者锁 30 分钟(登录 DoS);
     * 只按 IP 计又拦不住换 IP 撞库。双维后攻击者只能锁死"自己这个 IP 对这个账号"的组合。
     * 用户不存在时跑一次 dummy BCrypt 抹平时序差; 禁用状态在验密之后才暴露(先验密, 对了才告诉你被禁用)。
     */
    public AuthDtos.AuthResponse login(AuthDtos.LoginRequest req, String clientIp) {
        String username = req.getUsername();
        String lockKey = lockKey(username, clientIp);
        // 锁定校验(阈值走配置 login-lock.max-failures)
        FailureRecord record = failureMap.get(lockKey);
        if (record != null && record.isLocked(authProperties.getLoginLock().getLockTtl(),
                authProperties.getLoginLock().getMaxFailures())) {
            long remain = authProperties.getLoginLock().getLockTtl().toMinutes()
                    - Duration.between(record.lastFailAt, LocalDateTime.now()).toMinutes();
            throw new BusinessException(423, "登录失败次数过多, 请 " + Math.max(1, remain) + " 分钟后再试", "ACCOUNT_LOCKED");
        }

        Optional<UserEntity> found = userRepository.findByUsername(username);
        if (found.isEmpty()) {
            passwordEncoder.matches(req.getPassword(), DUMMY_HASH); // 抹平时序, 结果丢弃
            recordFailure(lockKey);
            throw new BusinessException(401, "用户名或密码错误", "BAD_CREDENTIALS");
        }
        UserEntity user = found.get();

        if (!passwordEncoder.matches(req.getPassword(), user.getPasswordHash())) {
            recordFailure(lockKey);
            log.warn("登录密码错误: {}", username);
            throw new BusinessException(401, "用户名或密码错误", "BAD_CREDENTIALS");
        }
        if (!"active".equals(user.getStatus())) {
            throw new BusinessException(403, "账号已被禁用", "ACCOUNT_DISABLED");
        }

        // 登录成功: 清空失败计数
        failureMap.remove(lockKey);
        log.info("用户登录成功: {} (role={})", username, user.getRole());
        // V2.2 审计: 记录登录成功事件(同步落库, 因为是关键安全事件)
        auditService.recordSync("login", "user", user.getId(),
                Map.of("username", user.getUsername(), "role", user.getRole()), user.getId(), null);
        return buildAuthResponse(user);
    }

    /** 使用 Refresh Token 续签 */
    public AuthDtos.AuthResponse refresh(AuthDtos.RefreshRequest req) {
        Claims claims;
        try {
            claims = jwtUtil.parse(req.getRefreshToken());
        } catch (Exception e) {
            throw new BusinessException(401, "Refresh Token 无效或已过期", "INVALID_REFRESH_TOKEN");
        }
        if (!jwtUtil.isRefreshToken(claims)) {
            throw new BusinessException(401, "请提供 Refresh Token", "WRONG_TOKEN_TYPE");
        }
        String userId = claims.getSubject();
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(401, "用户不存在", "USER_NOT_FOUND"));
        if (!"active".equals(user.getStatus())) {
            throw new BusinessException(403, "账号已被禁用", "ACCOUNT_DISABLED");
        }
        // Refresh 版本校验: 登出/改密/禁用/降级后版本号已递增, 旧 Refresh Token 在此整体失效
        // (此前刷新只增签新对、旧 refresh 仍可用 —— 登出在共享设备上换不回被盗的刷新凭证)
        if (jwtUtil.tokenVersionOf(claims) != currentTokenVersion(user)) {
            throw new BusinessException(401, "登录已失效, 请重新登录", "INVALID_REFRESH_TOKEN");
        }
        // F-40.9 换发即失效: 使刷新前签发的全部 Access Token 立即失效(旧令牌不可再用)
        accessTokenBlacklist.revokeAll(userId);
        return buildAuthResponse(user);
    }

    /** 登出: 递增 Token 版本作废全部 Refresh Token, 并作废此前签发的全部 Access Token */
    public void logout(String userId) {
        userRepository.findById(userId).ifPresent(user -> {
            user.setTokenVersion(currentTokenVersion(user) + 1);
            user.setUpdatedAt(LocalDateTime.now());
            userRepository.save(user);
        });
        accessTokenBlacklist.revokeAll(userId);
        log.info("用户 {} 登出, 已作废其全部 Token", userId);
    }

    /** 获取当前登录用户信息 */
    public AuthDtos.UserInfo getCurrentUser(String userId) {
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(404, "用户不存在", "USER_NOT_FOUND"));
        return toUserInfo(user);
    }

    /** 修改密码 */
    @Transactional
    public void changePassword(String userId, AuthDtos.ChangePasswordRequest req) {
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(404, "用户不存在", "USER_NOT_FOUND"));
        if (!passwordEncoder.matches(req.getOldPassword(), user.getPasswordHash())) {
            throw new BusinessException(400, "原密码错误", "BAD_OLD_PASSWORD");
        }
        if (passwordEncoder.matches(req.getNewPassword(), user.getPasswordHash())) {
            throw new BusinessException(400, "新密码不能与原密码相同", "SAME_PASSWORD");
        }
        user.setPasswordHash(passwordEncoder.encode(req.getNewPassword()));
        // 改密即作废全部旧凭证: 版本递增让旧 Refresh 失效, 黑名单让旧 Access 立即失效(不再沿用"有效至过期")
        user.setTokenVersion(currentTokenVersion(user) + 1);
        user.setUpdatedAt(LocalDateTime.now());
        userRepository.save(user);
        accessTokenBlacklist.revokeAll(userId);
        log.info("用户 {} 修改密码成功", user.getUsername());
        // V2.2 审计: 记录改密事件(actor=改密用户本人)
        auditService.record("change_password", "user", user.getId(),
                Map.of("username", user.getUsername()), userId);
    }

    // ===== 内部方法 =====

    /** 当前 Token 版本(存量 null 按 1) */
    static int currentTokenVersion(UserEntity user) {
        Integer v = user.getTokenVersion();
        return v == null || v < 1 ? 1 : v;
    }

    private AuthDtos.AuthResponse buildAuthResponse(UserEntity user) {
        AuthDtos.AuthResponse resp = new AuthDtos.AuthResponse();
        int version = currentTokenVersion(user);
        resp.setAccessToken(jwtUtil.issueAccessToken(user.getId(), user.getUsername(), user.getRole(), version));
        resp.setRefreshToken(jwtUtil.issueRefreshToken(user.getId(), user.getUsername(), user.getRole(), version));
        resp.setExpiresIn(authProperties.getJwt().getAccessTtl().getSeconds());
        resp.setUser(toUserInfo(user));
        return resp;
    }

    private AuthDtos.UserInfo toUserInfo(UserEntity user) {
        AuthDtos.UserInfo info = new AuthDtos.UserInfo();
        info.setId(user.getId());
        info.setUsername(user.getUsername());
        info.setEmail(user.getEmail());
        info.setRole(user.getRole());
        info.setStatus(user.getStatus());
        info.setCreatedAt(user.getCreatedAt());
        return info;
    }

    private static String lockKey(String username, String clientIp) {
        return (clientIp == null || clientIp.isBlank() ? "*" : clientIp) + "|" + username;
    }

    private void recordFailure(String lockKey) {
        FailureRecord record = failureMap.computeIfAbsent(lockKey, k -> new FailureRecord());
        int failures = record.failures.incrementAndGet();
        record.lastFailAt = LocalDateTime.now();
        log.debug("登录失败计数: {} -> {}", lockKey, failures);
    }

    /** 每小时清理过期的失败记录(避免内存膨胀) */
    @Scheduled(fixedDelay = 60 * 60 * 1000L)
    public void cleanupFailureRecords() {
        Duration lockTtl = authProperties.getLoginLock().getLockTtl();
        LocalDateTime threshold = LocalDateTime.now().minus(lockTtl);
        failureMap.entrySet().removeIf(e -> e.getValue().lastFailAt.isBefore(threshold));
    }

    /** 登录失败记录(计数原子递增: 并发失败不丢计数, 否则锁定阈值会被并发抬高) */
    private static class FailureRecord {
        final AtomicInteger failures = new AtomicInteger();
        volatile LocalDateTime lastFailAt;
        boolean isLocked(Duration lockTtl, int maxFailures) {
            return failures.get() >= Math.max(1, maxFailures) && lastFailAt != null
                    && lastFailAt.plus(lockTtl).isAfter(LocalDateTime.now());
        }
    }
}
