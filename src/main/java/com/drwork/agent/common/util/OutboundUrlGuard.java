package com.drwork.agent.common.util;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * 服务端主动抓取外部 URL 的统一守卫(SSRF): scheme 必须是 http/https, 且目标主机的
 * <b>全部</b>解析地址都不能落在环回/私网/链路本地/组播/未指定地址段。
 * <p>
 * 为什么三处口径必须一致: 此前通知 Webhook 的守卫最严(域名精确白名单), 网页抓取只拦 IP 字面量
 * (域名解析到内网即绕过), 生成图下载则只查前缀 —— 同一个"用户可控 URL 被服务端请求"的根因
 * 在三处防御强度完全不同。收敛到本类后, 强度由这一处决定。
 * <p>
 * 已知残余: 解析校验与实际建连之间存在 DNS rebinding 的 TOCTOU 窗口(校验时公网、连接时私网)。
 * 根治要在连接层把 IP 钉住并校验 TLS 的 SNI/证书主机名, 成本显著; 个人自部署场景下
 * "解析后校验 + 禁重定向到未校验地址"已把误触面收掉, 残余在此明示而不假装根治。
 * 另: 解析失败按不安全处理(fail-closed) —— 抓不到的域名本来也连不上。
 */
public final class OutboundUrlGuard {

    private OutboundUrlGuard() {
    }

    /** 该 URL 是否允许服务端主动请求(http/https + 主机名全部解析到公网地址) */
    public static boolean isSafeHttpUrl(String url) {
        if (url == null || url.isBlank()) return false;
        URI uri;
        try {
            uri = URI.create(url);
        } catch (Exception e) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            return false;
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) return false;
        return isPublicHost(host);
    }

    /**
     * 主机名是否可安全请求: localhost/内网后缀直接拒; 否则解析全部地址, 任一落入非公网段即拒。
     * 字面量 IP 不走 DNS(直接按段判定, 也避免 "::ffff:127.0.0.1" 这类写法逃过字符串匹配)。
     */
    public static boolean isPublicHost(String host) {
        if (host == null || host.isBlank()) return false;
        String h = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(h) || h.endsWith(".localhost")
                || h.endsWith(".local") || h.endsWith(".internal") || h.endsWith(".lan")) {
            return false;
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            return false;
        }
        if (addresses.length == 0) return false;
        for (InetAddress addr : addresses) {
            if (!isPublicAddress(addr)) return false;
        }
        return true;
    }

    /** 单个地址是否公网可达段(环回/链路本地/私网/组播/未指定一律不可达) */
    public static boolean isPublicAddress(InetAddress addr) {
        if (addr == null) return false;
        if (addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress() || addr.isMulticastAddress()
                || addr.isAnyLocalAddress()) {
            return false;
        }
        // IPv4-mapped IPv6(::ffff:a.b.c.d): isSiteLocalAddress 对映射地址不可靠, 拆出内嵌 IPv4 再判
        if (addr instanceof Inet6Address) {
            byte[] bytes = addr.getAddress();
            boolean mapped = bytes.length == 16;
            for (int i = 0; i < 10 && mapped; i++) mapped = bytes[i] == 0;
            mapped = mapped && bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff;
            if (mapped) {
                return isPublicAddress(unmap(bytes));
            }
            // IPv6 未指定地址之外的特殊段: fe80::/10 链路本地由 isLinkLocalAddress 覆盖;
            // fc00::/7 唯一本地由 isSiteLocalAddress 覆盖 —— 余下按公网放行
        }
        return addr instanceof Inet4Address || addr instanceof Inet6Address;
    }

    private static InetAddress unmap(byte[] v6bytes) {
        try {
            byte[] v4 = new byte[4];
            System.arraycopy(v6bytes, 12, v4, 0, 4);
            return InetAddress.getByAddress(v4);
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
