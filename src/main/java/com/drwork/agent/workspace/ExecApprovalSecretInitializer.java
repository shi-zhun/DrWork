package com.drwork.agent.workspace;

import com.drwork.agent.auth.config.AuthProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 命令审批凭证的服务端密钥注入(2026-12 安全审查后新增)。
 * <p>
 * 密钥从 JWT 签名密钥派生(加域标与审批用途绑定): 部署已强制 JWT_SECRET 为足够强随机值
 * (见 SecretGuard), 派生后审批 token 无法被任何持登录令牌者自算。重启后由同一 JWT 密钥
 * 复现同一派生值 —— 挂起中的 B 形态行内 hash 复验不受重启影响; A 形态 token 的过期时间
 * 本就只有 30 分钟, 跨重启残留也随之失效。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ExecApprovalSecretInitializer {

    private final AuthProperties authProperties;

    @PostConstruct
    void init() {
        ExecApprovalGate.initSecret(authProperties.getJwt().getSecret() + ":exec-approval-v1");
        log.debug("命令审批凭证密钥已注入");
    }
}
