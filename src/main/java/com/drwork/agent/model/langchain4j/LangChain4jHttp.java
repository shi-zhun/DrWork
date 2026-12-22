package com.drwork.agent.model.langchain4j;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.jdk.JdkHttpClientBuilder;
import dev.langchain4j.http.client.sse.ServerSentEvent;
import dev.langchain4j.http.client.sse.ServerSentEventContext;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;

import java.time.Duration;

/**
 * LangChain4j 框架 Provider 共用的 HTTP 客户端工厂。
 * <p>
 * 强制 HTTP/1.1(而非 JDK HttpClient 默认的 H2 优先), 消除高频 {@code Connection reset}:
 * <ul>
 *   <li>H2 多路复用: 上游网关(DashScope 等)关闭一条 H2 连接会连带其上<b>所有在途流</b>一起失败
 *       (Http2Connection.shutdown → Stream.cancelImpl → Connection reset), 且网关的"空闲"判定
 *       与客户端不一致(SSE 长流在网关侧可能被判定为空闲)</li>
 *   <li>JDK H2 连接池的过期驱逐是惰性清理, 存在复用竞态 —— 即使 keepalive 收紧到 5s
 *       仍无法消除窗口期</li>
 *   <li>H1.1 下一条连接同一时刻仅一个在途请求, 池按空闲时间驱逐(5s), 行为可预测</li>
 * </ul>
 * LLM 调用是低 QPS 长时延场景, H2 多路复用无收益, 强制 H1.1 无代价。
 * <p>
 * 注意: JdkHttpClient 构造时会将 connectTimeout 应用到传入的 builder 后再 build,
 * 模型层 {@code .timeout()} 作为请求级超时不受影响。
 */
public final class LangChain4jHttp {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private LangChain4jHttp() {
    }

    /** 强制 HTTP/1.1 的 JdkHttpClientBuilder, 各框架 Provider 的模型 builder 统一注入 */
    public static JdkHttpClientBuilder forcedHttp11() {
        return new JdkHttpClientBuilder()
                .httpClientBuilder(java.net.http.HttpClient.newBuilder()
                        .version(java.net.http.HttpClient.Version.HTTP_1_1));
    }

    /**
     * 对话模型专用客户端: 在 HTTP/1.1 基础上把部分网关返回的 {@code reasoning} 字段
     * 归一化为 LangChain4j 认识的 {@code reasoning_content}(delta / message 两处)。
     * <p>
     * 背景: AMD Radeon 等 OpenAI 兼容网关把思维链放在 {@code reasoning} 字段,
     * 而 langchain4j-open-ai 1.19.0 只解析 {@code reasoning_content};
     * 不归一化时思考 token 会被框架静默丢弃(前端表现为"没有思考")。
     * 只在响应体里真出现该字段时才重写, 其他厂商零额外开销。
     * 快速判断只搜字段名: JSON 允许 "reasoning" 与冒号之间有空格, 写成 "reasoning": 会漏判,
     * 多进一次 parse 比漏掉思考便宜得多。
     */
    public static HttpClientBuilder chatHttpClient() {
        return new ReasoningAliasHttpClientBuilder(forcedHttp11());
    }

    /** SSE 事件/同步 JSON 体里可能同时带 reasoning_content(兼容字段), 优先保留原值 */
    static String normalizeReasoningAlias(String body) {
        if (body == null || !body.contains("\"reasoning\"")) {
            return body;
        }
        try {
            JsonNode root = MAPPER.readTree(body);
            if (root == null || !root.isObject()) {
                return body;
            }
            boolean changed = false;
            JsonNode choices = root.path("choices");
            if (choices.isArray()) {
                for (JsonNode choice : choices) {
                    if (!(choice instanceof ObjectNode choiceNode)) continue;
                    for (String holderName : new String[]{"delta", "message"}) {
                        JsonNode holder = choiceNode.get(holderName);
                        if (!(holder instanceof ObjectNode holderNode) || !holderNode.has("reasoning")) continue;
                        JsonNode reasoning = holderNode.get("reasoning");
                        JsonNode existing = holderNode.get("reasoning_content");
                        boolean hasExisting = existing != null && !existing.isNull() && !existing.asText("").isEmpty();
                        if (!hasExisting && reasoning != null && !reasoning.isNull() && !reasoning.asText("").isEmpty()) {
                            holderNode.set("reasoning_content", reasoning);
                            changed = true;
                        }
                        holderNode.remove("reasoning");
                    }
                }
            }
            return changed ? MAPPER.writeValueAsString(root) : body;
        } catch (Exception e) {
            // 非 JSON 或结构异常: 原样透传, 不能因归一化失败打断对话
            return body;
        }
    }

    private static final class ReasoningAliasHttpClientBuilder implements HttpClientBuilder {

        private final JdkHttpClientBuilder delegate;

        private ReasoningAliasHttpClientBuilder(JdkHttpClientBuilder delegate) {
            this.delegate = delegate;
        }

        @Override
        public Duration connectTimeout() {
            return delegate.connectTimeout();
        }

        @Override
        public HttpClientBuilder connectTimeout(Duration connectTimeout) {
            delegate.connectTimeout(connectTimeout);
            return this;
        }

        @Override
        public Duration readTimeout() {
            return delegate.readTimeout();
        }

        @Override
        public HttpClientBuilder readTimeout(Duration readTimeout) {
            delegate.readTimeout(readTimeout);
            return this;
        }

        @Override
        public HttpClient build() {
            return new ReasoningAliasHttpClient(delegate.build());
        }
    }

    private static final class ReasoningAliasHttpClient implements HttpClient {

        private final HttpClient delegate;

        private ReasoningAliasHttpClient(HttpClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public SuccessfulHttpResponse execute(HttpRequest request) throws HttpException {
            SuccessfulHttpResponse response = delegate.execute(request);
            String normalized = normalizeReasoningAlias(response.body());
            if (normalized == null || normalized.equals(response.body())) {
                return response;
            }
            return SuccessfulHttpResponse.builder()
                    .statusCode(response.statusCode())
                    .headers(response.headers())
                    .body(normalized)
                    .build();
        }

        @Override
        public void execute(HttpRequest request, ServerSentEventListener listener) {
            delegate.execute(request, new RewritingListener(listener));
        }

        @Override
        public void execute(HttpRequest request, ServerSentEventParser parser, ServerSentEventListener listener) {
            delegate.execute(request, parser, new RewritingListener(listener));
        }
    }

    private static final class RewritingListener implements ServerSentEventListener {

        private final ServerSentEventListener delegate;

        private RewritingListener(ServerSentEventListener delegate) {
            this.delegate = delegate;
        }

        private static ServerSentEvent rewrite(ServerSentEvent event) {
            if (event == null) return null;
            String normalized = normalizeReasoningAlias(event.data());
            if (normalized == null || normalized.equals(event.data())) {
                return event;
            }
            return new ServerSentEvent(event.event(), normalized);
        }

        @Override
        public void onOpen(SuccessfulHttpResponse response) {
            delegate.onOpen(response);
        }

        @Override
        public void onEvent(ServerSentEvent event) {
            delegate.onEvent(rewrite(event));
        }

        @Override
        public void onEvent(ServerSentEvent event, ServerSentEventContext context) {
            delegate.onEvent(rewrite(event), context);
        }

        @Override
        public void onError(Throwable error) {
            delegate.onError(error);
        }

        @Override
        public void onClose() {
            delegate.onClose();
        }
    }
}
