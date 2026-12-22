package com.drwork.agent.auth.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 游客体验模式配置（对外展示实例专用）。
 * <p>
 * <b>默认关闭</b>: 它放宽了认证边界（公开接口换 Token），只在专门对外展示的实例上开。
 * 关掉 = 行为回到上一版：游客接口 403、写拦截与每日额度全部失效。
 */
@Data
@ConfigurationProperties(prefix = "agent.guest")
public class GuestProperties {

    /** 总开关 */
    private boolean enabled = false;

    /**
     * 全站每日对话次数上限（所有游客共用）。
     * <p>
     * 为什么是全局而不是每人: 展示实例的成本需要一个确定的天花板，换 IP / 换浏览器都绕不过去。
     * 0 = 不限。
     */
    private int dailyChatLimit = 50;

    /** 游客 Token 有效期；比登录用户短得多，一次性会话不需要长期凭证 */
    private Duration tokenTtl = Duration.ofHours(2);

    /** 游客工作区根；与 agent.workspace.guest-mode.allowed-root 保持同值 */
    private String workspaceRoot = "/app/workspace";
}
