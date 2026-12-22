package com.drwork.agent.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

/**
 * Access Token 作废边界(按用户一条): 该时刻之前签发的 Access Token 一律失效。
 * <p>落库的存在理由: 纯内存黑名单进程重启即清空, 此前登出/刷新作废的 Token 会复活到自然过期。
 * 本表只存"用户 -> 边界毫秒", 随用户量受限; 校验时先查进程内缓存, 未命中才回表(见 AccessTokenBlacklist)。
 */
@Data
@Entity
@Table(name = "access_token_revocations")
@Schema(description = "Access Token 作废边界(按用户)")
public class AccessTokenRevocationEntity {

    @Id
    @Column(length = 64)
    private String userId;

    @Column(nullable = false)
    private long revokedSinceMs;
}
