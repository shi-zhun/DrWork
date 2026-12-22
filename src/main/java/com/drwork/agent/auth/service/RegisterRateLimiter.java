package com.drwork.agent.auth.service;

import com.drwork.agent.auth.config.AuthProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 注册接口按 IP 限频(滑动窗口计数)。
 * <p>
 * 与验证码分工: 验证码答"这一次像不像人", 限频答"这个 IP 是不是在拿注册接口当批量入口"
 * —— 换着合法验证码高频注册的脚本, 单靠验证码拦不住, 窗口计数能。
 * 计的是<b>尝试次数</b>(含失败): 拿验证码错误信息反复试错本身就是要被限速的行为。
 * <p>
 * 状态存进程内存, 与登录失败计数、验证码同一已知约束(单实例个人部署; 多实例需迁 Redis)。
 * 反代后取到的是代理 IP 时阈值等价于全局上限 —— 这是取舍不是bug, 部署方在 yml 里按暴露方式调。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RegisterRateLimiter {

    private final AuthProperties authProperties;

    /** clientIp -> 窗口内尝试时间戳(单调递增追加在队尾) */
    private final Map<String, Deque<Long>> attemptsByIp = new ConcurrentHashMap<>();

    /**
     * 登记一次注册尝试; 窗口内已达上限时返回 false(本次不予放行, 且不登记 —— 不让被拒的重试续命窗口)。
     * 关闭状态、或拿不到 IP 时直接放行: 没有 IP 就没有可限的对象, 硬编一个共享桶会误伤所有人。
     */
    public boolean tryAcquire(String clientIp) {
        if (!authProperties.getRegisterLimit().isEnabled()) {
            return true;
        }
        return tryAcquireKey("register:" + clientIp,
                authProperties.getRegisterLimit().getMaxAttempts(), window());
    }

    /**
     * 通用滑动窗口计数(验证码签发限频等复用同一存储与清理逻辑, 各自独立的 key 空间)。
     * key 为空直接放行 —— 拿不到 IP 时没有可限的对象, 硬编共享桶会误伤所有人。
     */
    public boolean tryAcquireKey(String key, int maxAttempts, Duration window) {
        if (key == null || key.isBlank() || key.endsWith(":null")) {
            return true;
        }
        long now = System.currentTimeMillis();
        long cutoff = now - window.toMillis();
        Deque<Long> attempts = attemptsByIp.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (attempts) {
            while (!attempts.isEmpty() && attempts.peekFirst() < cutoff) {
                attempts.pollFirst();
            }
            if (attempts.size() >= Math.max(1, maxAttempts)) {
                log.warn("限频拦截: key={} 窗口内已达上限 {} 次", key, attempts.size());
                return false;
            }
            attempts.addLast(now);
            return true;
        }
    }

    /** 每小时清一轮无用条目(IP 键随攻击者轮换会无限膨胀, 与登录失败记录的清理同口径)。 */
    @Scheduled(fixedDelay = 60 * 60 * 1000L)
    public void cleanup() {
        long cutoff = System.currentTimeMillis() - window().toMillis();
        attemptsByIp.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                while (!e.getValue().isEmpty() && e.getValue().peekFirst() < cutoff) {
                    e.getValue().pollFirst();
                }
                return e.getValue().isEmpty();
            }
        });
    }

    private Duration window() {
        Duration window = authProperties.getRegisterLimit().getWindow();
        return window == null ? Duration.ofHours(1) : window;
    }
}
