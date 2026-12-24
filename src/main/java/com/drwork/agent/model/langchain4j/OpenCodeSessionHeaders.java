package com.drwork.agent.model.langchain4j;

import java.util.Locale;
import java.util.Map;

/**
 * OpenCode Console / Go 网关要求的请求标识。
 * <p>
 * 官方口径(opencode.ai/docs/console/harnesses): 每个会话带稳定的
 * {@code x-opencode-session}, 客户端用自己的 User-Agent 而不是通用 SDK/HTTP 库标识;
 * Go 订阅明确要求带会话头, 网关据此保证同一会话路由一致并复用 prompt cache。
 * <p>
 * 为什么用 ThreadLocal 而不是给模型实例一个固定头: 会话 ID 是请求级信息(同一模型被多个会话共用),
 * 而 LangChain4j 的 {@code customHeaders(Supplier)} 在组装 HTTP 请求时求值 —— 那一步与
 * {@code chat()} 调用同线程(已核对 DefaultOpenAiClient.buildRequestHeaders), 因此 Provider 在调用
 * 前后 begin/end 即可传入当前请求的会话 ID, 无需改框架或另写 Provider。
 * 用 provider=opencode 标识而不是按模型逐个判断: 同网关的模型会有很多, 配置层只标一次。
 */
final class OpenCodeSessionHeaders {

    /** 配置层标识: agent-models.yml 的 provider 填这个值即开启本类的请求头 */
    static final String PROVIDER = "opencode";
    static final String SESSION_HEADER = "x-opencode-session";
    /** 上游建议客户端用自己的 UA, 不用框架默认的 langchain4j-openai */
    static final String USER_AGENT = "drwork-agent";

    /** 没有会话上下文的内部调用(路由/摘要/追问)也要带稳定值, 避免上游按缺头处理 */
    private static final String DEFAULT_SESSION = "ses_drwork_default";
    private static final String SESSION_PREFIX = "ses_";

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private OpenCodeSessionHeaders() {
    }

    /**
     * 是否属于 OpenCode 网关: provider 标识优先, base-url 兜底(防止照抄配置时漏改 provider)。
     */
    static boolean applies(String provider, String baseUrl) {
        if (provider != null && PROVIDER.equalsIgnoreCase(provider.trim())) {
            return true;
        }
        return baseUrl != null && baseUrl.toLowerCase(Locale.ROOT).contains("opencode.ai");
    }

    static void begin(String sessionId) {
        CURRENT.set(sessionHeader(sessionId));
    }

    static void end() {
        CURRENT.remove();
    }

    /** 当前请求的自定义头(无会话上下文时回退固定值, 保证每次请求都有会话头) */
    static Map<String, String> headers() {
        String sid = CURRENT.get();
        return Map.of("User-Agent", USER_AGENT, SESSION_HEADER, sid != null ? sid : DEFAULT_SESSION);
    }

    /** 会话 ID → 请求头值; 只保留安全字符, 避免上游拒绝或头注入 */
    static String sessionHeader(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return DEFAULT_SESSION;
        }
        return SESSION_PREFIX + sessionId.trim().replaceAll("[^A-Za-z0-9_-]", "_");
    }
}
