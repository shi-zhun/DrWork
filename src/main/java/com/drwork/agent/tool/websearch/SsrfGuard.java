package com.drwork.agent.tool.websearch;

import com.drwork.agent.common.util.OutboundUrlGuard;

/**
 * 抓取目标地址的 SSRF 防护(纯静态, 无状态)。
 *
 * <p>两个抓取源共用同一道闸: 本地抓取直接请求目标地址; DeepSeek Fetch 则把目标地址发给外部服务去抓
 * —— 后者虽然读不到内网内容, 但把 {@code 10.0.0.5:8080} 这类内网拓扑发给第三方本身也是信息泄露。
 *
 * <p><b>能力边界</b>: 校验委托 {@link OutboundUrlGuard} —— scheme 白名单 + 主机名解析后全部地址
 * 必须在公网段(2026-12 安全审查后从"只拦 IP 字面量"升级: 域名解析到内网、IPv4-mapped IPv6
 * 等写法现在都拦)。残余的 DNS rebinding TOCTOU 窗口见 OutboundUrlGuard 类注释, 不在此假装根治。
 */
public final class SsrfGuard {

    private SsrfGuard() {
    }

    /**
     * 判断该 URL 是否允许被抓取。
     *
     * @param url     目标地址
     * @param enabled 是否启用防护; 关闭时一律放行(仅在需要抓内网站点时关闭)
     */
    public static boolean isSafe(String url, boolean enabled) {
        if (!enabled) {
            return true;
        }
        return OutboundUrlGuard.isSafeHttpUrl(url);
    }
}
