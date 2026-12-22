package com.drwork.agent.auth.security;

import com.drwork.agent.entity.AccessTokenRevocationEntity;
import com.drwork.agent.repository.AccessTokenRevocationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * V2.2 F-40.9 安全加固: Access Token 黑名单(登出 / 换发即失效)。
 * <p>
 * 无状态 JWT 本身无法在签发后撤回, 本组件以"按用户记录的作废时刻"实现撤回语义:
 * <ul>
 *   <li>签发 Access Token 时写入毫秒级签发时刻 {@code iatMs}(见 JwtUtil);</li>
 *   <li>{@link #revokeAll(String)} 记录该用户的作废边界 = 当前时刻(登出 / 换发 / 改密 / 禁用时调用);</li>
 *   <li>校验时若 token 的 {@code iatMs} <b>早于</b>边界, 则认为已被作废(严格小于: 边界同一毫秒内紧接着
 *       换发的新 Token 不误杀 —— refresh 流程就是 revokeAll 后立刻签发新对, 用 <= 会把刚换发的判死)。</li>
 * </ul>
 * <p>
 * 边界落库({@code access_token_revocations})再经进程内缓存: 纯内存实现在进程重启后会清空,
 * 已登出 Token 复活到自然过期 —— 落库后重启只损失缓存、不损失作废事实。校验热点走缓存,
 * 仅每用户首次(重启后)回一次表。多实例部署时缓存靠各自回表收敛(写入会同刻更新本机缓存,
 * 其他实例在下次缓存未命中时才读到; 个人单实例部署为主, 多实例场景见部署文档)。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccessTokenBlacklist {

    private final AccessTokenRevocationRepository repository;

    /** userId -> 作废边界(epoch 毫秒)缓存; DB 是真值源, 缓存只为免去每请求查库 */
    private final ConcurrentMap<String, Long> revokedSince = new ConcurrentHashMap<>();

    /** 作废该用户此前签发的所有 Access Token */
    public void revokeAll(String userId) {
        if (userId == null || userId.isBlank()) return;
        long now = System.currentTimeMillis();
        revokedSince.put(userId, now);
        try {
            AccessTokenRevocationEntity entity = new AccessTokenRevocationEntity();
            entity.setUserId(userId);
            entity.setRevokedSinceMs(now);
            repository.save(entity);
        } catch (Exception e) {
            // 落库失败不回滚内存作废(本机立刻生效), 但重启后会丢这次作废 —— 记 WARN 供运维发现
            log.warn("Access Token 作废边界落库失败(内存已生效, 重启后可能复活): userId={}, err={}",
                    userId, e.getMessage());
        }
    }

    /**
     * 判断某 Access Token(userId + 签发时刻 iatMs)是否已被作废。
     *
     * @param iatMs token 的毫秒签发时刻(JWT 自定义 claim {@code iatMs}, null 视为允许)
     */
    public boolean isRevoked(String userId, Long iatMs) {
        if (userId == null || iatMs == null) return false;
        Long since = ceiling(userId);
        return since != null && iatMs < since;
    }

    /** 取作废边界: 先缓存, 未命中回表并写入缓存(每用户重启后仅一次) */
    private Long ceiling(String userId) {
        Long cached = revokedSince.get(userId);
        if (cached != null) return cached;
        try {
            return repository.findById(userId)
                    .map(AccessTokenRevocationEntity::getRevokedSinceMs)
                    .map(v -> {
                        revokedSince.put(userId, v);
                        return v;
                    })
                    .orElse(null);
        } catch (Exception e) {
            // 查不到边界就放行(与原内存实现一致): 安全过滤器不应因 DB 抖动整体瘫痪
            log.warn("查询 Access Token 作废边界失败, 按未作废放行: userId={}, err={}", userId, e.getMessage());
            return null;
        }
    }
}
