package com.drwork.agent.model.provider;

import java.net.SocketTimeoutException;
import java.nio.channels.ClosedByInterruptException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模型调用中断/超时的统一判定与日志口径。
 * <p>
 * 各 Provider 原本各写一份 {@code isTimeout}/{@code isInterrupted}, 判定范围和日志文案不一致,
 * 排查时同一类中断在不同模型上会显示成不同原因。这里只做异常链分类, 不改变任何调用行为。
 * <p>
 * 只把<b>类型</b>写进日志: 异常 message 可能带上游 URI 与请求细节, 不适合直接作为原因文案。
 * <p>
 * 唯一的例外是「余额不足」: 这类失败的处置动作(充值是人工操作)决定日志必须带上游原话与
 * {@code request_id}, 否则值班只看到"上游异常", 既不能判断是不是欠费, 也无法向厂商举证。
 * 故 {@link #upstreamBrief} / {@link #upstreamRequestId} 只用于<b>日志取证</b>,
 * 不参与 {@link #reason} 的原因文案。
 * <p>
 * 「限流/模型繁忙」同理单列: 它会解析上游建议等待秒数({@link #retryAfterSeconds})并给出
 * 面向用户的短文案({@link #rateLimitedText}), 不把整段上游 JSON 下发给前端; 原文仍只进日志。
 * <p>
 * 「鉴权失败(API Key 无效/过期)」同理单列: 重试不会成功, 必须改配置; 原文只进日志。
 */
public final class ModelCallFailures {

    /**
     * 上游"限流 / 模型繁忙 / 并发已满"的措辞(小写匹配)。
     * <p>与余额不足不同, 这类失败是<b>瞬时的</b>: 稍后重试或切换其他模型就可能成功;
     * 但错误体里往往只有一段英文 JSON, 直接回给用户既看不懂, 也看不出该等多久。
     */
    private static final List<String> RATE_LIMIT_KEYWORDS = List.of(
            "rate_limit_error", "rate limit", "rate-limit", "too many requests",
            "model_concurrency_rate_limit_exceeded", "at capacity", "overloaded",
            "concurrency limit", "请求过于频繁", "模型繁忙", "并发已满", "触发限流");

    /**
     * 上游"余额不足 / 欠费"的措辞(小写匹配)。
     * <p>各家不同, 但都是同一件事: <b>充值之前重试多少次都不会成功</b>。
     * 记关键字而不是只认 402 —— 402 虽是 OpenAI 兼容网关的通行约定, 实际仍有网关回 400/429
     * 并在 body 里写原因(DashScope 的 {@code Arrearage}、部分国内网关的中文"余额不足")。
     */
    private static final List<String> BALANCE_KEYWORDS = List.of(
            "insufficient_balance", "insufficient balance", "insufficient_quota",
            "arrearage", "in arrears", "credit balance is too low",
            "余额不足", "欠费", "请充值", "payment required");

    /**
     * 上游"鉴权失败 / API Key 无效"的措辞(小写匹配)。
     * <p>判断依据只取明确的认证语义, 不把泛化的 {@code invalid_request_error} 算进来 ——
     * 那是 4xx 兜底码, 模型名错、参数错都会用它, 误判会让用户去改本来没问题的 Key。
     */
    private static final List<String> AUTH_KEYWORDS = List.of(
            "invalid bearer token", "invalid bearer", "bearer token is invalid",
            "unauthorized", "invalid api key", "invalid api-key", "api key is invalid",
            "invalid token", "authentication failed", "authentication_error",
            "invalid credentials", "invalid authentication",
            "密钥无效", "鉴权失败", "认证失败");

    /** 上游错误体里的 request_id(JSON 形态) */
    private static final Pattern REQUEST_ID_JSON = Pattern.compile("\"request_id\"\\s*:\\s*\"([^\"]{1,64})\"");
    /** 上游错误体里的 request_id(夹在 message 文本里的形态, 如 {@code Insufficient Balance (request_id: xxx)}) */
    private static final Pattern REQUEST_ID_TEXT = Pattern.compile("request_id\\s*[:=]\\s*([A-Za-z0-9_.\\-]{4,64})");
    /** 上游错误类型/错误码({@code "type"} 或 {@code "code"} 字段) */
    private static final Pattern ERROR_TYPE = Pattern.compile("\"(?:type|code)\"\\s*:\\s*\"([^\"]{1,64})\"");
    /** 上游建议等待秒数(英文): {@code retry in 5 seconds} / {@code retry after 15s} */
    private static final Pattern RETRY_IN_SECONDS = Pattern.compile(
            "retry\\s+(?:in|after)\\s+(\\d{1,3})\\s*(?:s\\b|sec|second)", Pattern.CASE_INSENSITIVE);
    /** 上游建议等待秒数(中文): {@code 请 5 秒后重试} */
    private static final Pattern RETRY_IN_SECONDS_ZH = Pattern.compile("(\\d{1,3})\\s*秒(?:后)?重试");

    private ModelCallFailures() {
    }

    /** 调用被取消/线程被中断(Reactor 取消阻塞调用、应用关闭等) */
    public static boolean isInterrupted(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof InterruptedException
                    || t instanceof ClosedByInterruptException
                    || t instanceof CancellationException) {
                return true;
            }
        }
        // 部分框架只置中断标志、不把 InterruptedException 包进异常链
        return Thread.currentThread().isInterrupted();
    }

    /** 调用超时(框架/Reactor/JDK HTTP 客户端的各种 TimeoutException) */
    public static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof TimeoutException
                    || t instanceof dev.langchain4j.exception.TimeoutException
                    || t instanceof java.net.http.HttpTimeoutException
                    || t instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    /**
     * 中断原因(中文一句话)。
     * <p>判定顺序: 超时优先于中断 —— {@link SocketTimeoutException} 也属于
     * {@link java.io.InterruptedIOException} 家族, 先判中断会把它误报成"用户取消"。
     */
    public static String reason(Throwable e) {
        if (isTimeout(e)) {
            return "调用超时";
        }
        if (isInterrupted(e)) {
            return "调用被取消(用户停止/连接断开/应用关闭)";
        }
        if (isInsufficientBalance(e)) {
            return "上游账户余额不足";
        }
        if (isRateLimited(e)) {
            return "上游限流(模型繁忙/并发已满)";
        }
        if (isAuthenticationFailed(e)) {
            return "上游鉴权失败(API Key 无效/过期)";
        }
        Throwable root = rootCause(e);
        if (root == null) {
            return "上游异常(unknown)";
        }
        if (root instanceof java.io.IOException) {
            return "上游连接中断(" + root.getClass().getSimpleName() + ")";
        }
        return "上游异常(" + root.getClass().getSimpleName() + ")";
    }

    /**
     * 上游是否因「账户余额不足 / 欠费」拒绝服务。
     * <p>
     * 判定两条线: ① HTTP <b>402</b>(Payment Required) —— OpenAI 兼容网关的通行约定,
     * 框架会把状态码与响应体一起包进 {@code HttpException}; ② 错误体/错误消息里的关键字 ——
     * 同一件事各家措辞不同, 且并非人人遵守 402。
     * <p>
     * <b>为什么值得单独判一次</b>: 它不是瞬时故障。重试、换轮次、熔断半开、换 prompt 都不会成功,
     * 唯一出路是充值; 混在"上游抖动"里时, 值班同学只能靠人肉读异常栈才能看出是欠费。
     */
    public static boolean isInsufficientBalance(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof dev.langchain4j.exception.HttpException http && http.statusCode() == 402) {
                return true;
            }
            if (containsBalanceSignal(t.getMessage())) {
                return true;
            }
            if (t.getCause() == t) {
                break;   // 自引用防护: 个别包装器会把自己设为 cause
            }
        }
        return false;
    }

    /**
     * 上游是否因「限流 / 模型并发已满 / 过载」拒绝服务。
     * <p>
     * 判定三条线: ① 框架把 HTTP 429 映射成的 {@link dev.langchain4j.exception.RateLimitException};
     * ② {@code HttpException} / Spring WebClient 的 429; ③ 错误体或消息里的关键字 ——
     * 有的网关回 400/503 但 body 写的是限流。
     * <p>
     * <b>为什么值得单独判一次</b>: 这是瞬时故障, 用户需要的是"等几秒再试 / 换个模型",
     * 而不是一段上游英文 JSON; 单独出码后调用链也能与余额不足(不可重试)、上游故障区分开。
     */
    public static boolean isRateLimited(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof dev.langchain4j.exception.RateLimitException) {
                return true;
            }
            if (t instanceof dev.langchain4j.exception.HttpException http && http.statusCode() == 429) {
                return true;
            }
            if (t instanceof org.springframework.web.reactive.function.client.WebClientResponseException web
                    && web.getStatusCode().value() == 429) {
                return true;
            }
            if (containsRateLimitSignal(t.getMessage())) {
                return true;
            }
            if (t.getCause() == t) {
                break;   // 自引用防护: 个别包装器会把自己设为 cause
            }
        }
        return false;
    }

    /**
     * 上游是否因「鉴权失败 / API Key 无效或过期」拒绝服务。
     * <p>
     * 判定两条线: ① HTTP <b>401</b>(LangChain4j {@code HttpException} 与 Spring
     * {@code WebClientResponseException}); ② 错误体/消息里的认证语义关键字 —— 有的网关把 401
     * 包成 400/403, 只从 body 里能看出是 Key 的问题。
     * <p>
     * <b>为什么值得单独判一次</b>: 重试、换 prompt、熔断半开都不会成功, 唯一出路是改配置;
     * 混在"上游抖动"里时, 用户只能反复重试, 值班也只能靠读原始 JSON 才知道是 Key 失效。
     */
    public static boolean isAuthenticationFailed(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof dev.langchain4j.exception.HttpException http && http.statusCode() == 401) {
                return true;
            }
            if (t instanceof org.springframework.web.reactive.function.client.WebClientResponseException web
                    && web.getStatusCode().value() == 401) {
                return true;
            }
            if (containsAuthSignal(t.getMessage())) {
                return true;
            }
            if (t.getCause() == t) {
                break;   // 自引用防护: 个别包装器会把自己设为 cause
            }
        }
        return false;
    }

    /**
     * 鉴权失败的用户可见文案(不带上游原始 JSON)。
     * <p>固定文案, 不解析异常: 用户需要的是"去哪改 Key", 不是一段 {@code Invalid bearer token}。
     */
    public static String authenticationFailedText() {
        return "模型 API Key 无效或已过期，请检查对应模型的密钥配置后重试"
                + "（内置模型检查 .env，自定义模型请在管理页重新填写）";
    }

    /**
     * 上游错误体里的请求建议等待秒数(取不到返回 null)。
     * <p>只从异常消息里解析第一处命中的数字并钳到 1~300 秒; 仅用于文案提示, 不参与调度。
     */
    public static Integer retryAfterSeconds(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && !message.isEmpty()) {
                Matcher en = RETRY_IN_SECONDS.matcher(message);
                if (en.find()) {
                    return clampSeconds(en.group(1));
                }
                Matcher zh = RETRY_IN_SECONDS_ZH.matcher(message);
                if (zh.find()) {
                    return clampSeconds(zh.group(1));
                }
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return null;
    }

    /**
     * 限流/模型繁忙的用户可见文案(不带上游原始 JSON)。
     * <p>用户需要知道"等多久 / 还能做什么": 上游明确给了等待秒数时写进文案, 否则只提示稍后重试;
     * 两个 Provider 共用这一份说法, 避免流式/同步或不同引擎文案漂移。
     */
    public static String rateLimitedText(Throwable e) {
        Integer retryAfter = retryAfterSeconds(e);
        return "模型当前繁忙（并发已满或触发限流），"
                + (retryAfter == null ? "请稍后重试" : "请 " + retryAfter + " 秒后重试")
                + "，或切换其他模型";
    }

    /**
     * 上游错误体里的 {@code request_id} (取不到返回 null)。
     * <p>它是与厂商对账 / 提工单时唯一能对上的凭据, 所以既进日志也进用户可见文案。
     */
    public static String upstreamRequestId(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String id = firstGroup(REQUEST_ID_JSON, t.getMessage());
            if (id == null) {
                id = firstGroup(REQUEST_ID_TEXT, t.getMessage());
            }
            if (id != null) {
                return id;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return null;
    }

    /**
     * 上游错误类型 / 错误码(如 {@code insufficient_balance_error} / {@code Arrearage}), 取不到返回 null。
     * <p>
     * 同一个响应体里可能同时有 {@code "type"} 与 {@code "code"}, 而 {@code "code"} 常常只是通用分类
     * (欠费也被归进 {@code invalid_request_error} —— 4xx 的兜底码)。两处都命中时<b>优先返回带余额语义的那个</b>,
     * 否则日志里只剩一句"参数错误", 值班看不出其实是欠费; 只有通用码时才退回去用它。
     */
    public static String upstreamErrorType(Throwable e) {
        String generic = null;
        for (Throwable t = e; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && !message.isEmpty()) {
                Matcher m = ERROR_TYPE.matcher(message);
                while (m.find()) {
                    String candidate = m.group(1);
                    if (containsBalanceSignal(candidate)) {
                        return candidate;   // 余额语义的码才是这次要的答案
                    }
                    if (generic == null) {
                        generic = candidate;
                    }
                }
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return generic;
    }

    /**
     * 上游错误原文(单行、截断), 只用于日志取证。
     * <p>取异常链<b>最内层</b>的消息: 框架在外层包的是 {@code InvalidRequestException} 之类的分类名,
     * 真正的 code / message / request_id 在根因(HttpException)的响应体里。
     */
    public static String upstreamBrief(Throwable e, int maxChars) {
        String message = null;
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && !t.getMessage().isBlank()) {
                message = t.getMessage();   // 一路往内层走, 最后一次非空即最接近上游原文
            }
            if (t.getCause() == t) {
                break;
            }
        }
        if (message == null) {
            return "-";
        }
        String single = message.replaceAll("\\s+", " ").trim();
        return single.length() <= maxChars ? single : single.substring(0, maxChars) + "…(截断)";
    }

    private static boolean containsBalanceSignal(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        // Locale.ROOT: 关键字里有英文, 用默认 Locale 时(土耳其语 i/İ)会匹配不到
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        for (String keyword : BALANCE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsRateLimitSignal(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        for (String keyword : RATE_LIMIT_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAuthSignal(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        for (String keyword : AUTH_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static Integer clampSeconds(String raw) {
        int seconds = Integer.parseInt(raw);
        return Math.max(1, Math.min(300, seconds));
    }

    private static String firstGroup(Pattern pattern, String message) {
        if (message == null || message.isEmpty()) {
            return null;
        }
        Matcher m = pattern.matcher(message);
        return m.find() ? m.group(1) : null;
    }

    /** 根因(只用于分类, 不带 message) */
    private static Throwable rootCause(Throwable e) {
        Throwable root = e;
        while (root != null && root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root;
    }
}
