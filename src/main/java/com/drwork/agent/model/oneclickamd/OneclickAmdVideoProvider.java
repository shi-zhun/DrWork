package com.drwork.agent.model.oneclickamd;

import com.drwork.agent.common.constant.ModelType;
import com.drwork.agent.common.util.WebClientFactory;
import com.drwork.agent.dto.GenerationDTO;
import com.drwork.agent.dto.VideoRequest;
import com.drwork.agent.model.provider.ModelCallFailures;
import com.drwork.agent.model.provider.VideoModelProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * OneClick AMD 创作平台视频 Provider（MiniMax-H3 等）。
 * <p>
 * 协议与可灵/万相都不同，故单独实现而不往它们身上加分支：
 * 1. POST /v2/video_generation（Bearer）提交，body 用 content:[{type:text,text:...}]，根级返回 task_id；
 * 2. GET  /v2/query/video_generation/{taskId} 轮询，task.status = succeeded / failed；
 * 3. 成功后 task.content.url 是预签名链接，由 VideoGenerationWorker 下载转存为长期内网地址。
 * <p>
 * 同步阻塞调用（5s 片段约 25s），由 VideoGenerationWorker 在 videoExecutor 线程池中异步执行。
 */
@Slf4j
public class OneclickAmdVideoProvider implements VideoModelProvider {

    private static final Duration MAX_WAIT = Duration.ofMinutes(5);
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(3);
    private static final Duration REQ_TIMEOUT = Duration.ofSeconds(30);

    private final WebClient webClient;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String key;
    private final String name;
    private final String model;
    private final boolean demo;

    public OneclickAmdVideoProvider(String baseUrl, String apiKey, String model, String key, String name) {
        this(WebClientFactory.build(baseUrl, null,
                        Map.of("Authorization", "Bearer " + apiKey, "Content-Type", "application/json")),
                apiKey, model, key, name);
    }

    /** 复用外部 WebClient（自定义模型由 WebClientFactory 统一连接池） */
    public OneclickAmdVideoProvider(WebClient webClient, String apiKey, String model, String key, String name) {
        this.webClient = webClient;
        this.model = model;
        this.key = key;
        this.name = name;
        this.demo = apiKey == null || apiKey.isBlank() || apiKey.toLowerCase().contains("demo");
    }

    @Override public String getKey() { return key; }
    @Override public String getName() { return name; }
    @Override public ModelType getType() { return ModelType.VIDEO; }
    @Override public String getLabel() { return model; }
    @Override public String getProvider() { return "oneclickamd"; }

    @Override
    public GenerationDTO generate(VideoRequest request) {
        if (demo) {
            log.warn("AMD 视频处于演示模式(API Key 未配置), 返回兜底视频");
            return demoResult(request);
        }

        try {
            String taskId = createTask(request);
            log.info("AMD 视频任务已创建, taskId={}, model={}", taskId, model);

            String videoUrl = pollTask(taskId);
            log.info("AMD 视频生成完成, taskId={}", taskId);

            GenerationDTO result = new GenerationDTO();
            result.setType("video");
            result.setPrompt(request.getPrompt());
            result.setModel(request.getModel());
            result.setResultUrl(videoUrl);
            result.setThumbnailUrl(videoUrl);
            result.setStatus("completed");
            result.setCreatedAt(LocalDateTime.now());
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.info("AMD 视频生成被中断: 原因={}", ModelCallFailures.reason(e));
            throw new RuntimeException("视频生成已取消", e);
        } catch (Exception e) {
            log.error("AMD 视频生成失败: 原因={}", ModelCallFailures.reason(e), e);
            throw new RuntimeException("视频生成失败: " + e.getMessage(), e);
        }
    }

    /** 提交任务：AMD 只吃 content 数组，没有 prompt 字段 */
    private String createTask(VideoRequest request) {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        if (request.getDuration() != null && !request.getDuration().isBlank()) {
            body.put("duration", parseDuration(request.getDuration()));
        }
        if (request.getAspectRatio() != null && !request.getAspectRatio().isBlank()) {
            body.put("aspect_ratio", request.getAspectRatio());
        }
        ArrayNode content = body.putArray("content");
        ObjectNode text = content.addObject();
        text.put("type", "text");
        text.put("text", request.getPrompt());

        String resp = post("/v2/video_generation", body.toString());
        try {
            JsonNode root = mapper.readTree(resp);
            String taskId = root.path("task_id").asText();
            if (taskId.isEmpty()) {
                throw new RuntimeException("创建视频任务未返回 task_id: " + resp);
            }
            return taskId;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("解析视频任务响应失败: " + e.getMessage(), e);
        }
    }

    /** 轮询到终态：succeeded 取 task.content.url，failed 原样带响应便于定位上游错误 */
    private String pollTask(String taskId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + MAX_WAIT.toMillis();
        while (System.currentTimeMillis() < deadline) {
            String resp = get("/v2/query/video_generation/" + taskId);
            try {
                JsonNode root = mapper.readTree(resp);
                JsonNode task = root.path("task");
                String status = task.path("status").asText();
                log.debug("AMD 视频任务状态: taskId={}, status={}", taskId, status);
                if ("succeeded".equalsIgnoreCase(status)) {
                    String url = task.path("content").path("url").asText();
                    if (url.isEmpty()) {
                        throw new RuntimeException("视频任务完成但未返回 URL: " + resp);
                    }
                    return url;
                }
                if ("failed".equalsIgnoreCase(status)) {
                    throw new RuntimeException("视频任务失败: " + resp);
                }
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                log.warn("解析视频任务状态响应失败, 继续轮询", e);
            }
            Thread.sleep(POLL_INTERVAL.toMillis());
        }
        log.error("AMD 视频生成超时: 原因=轮询超过{}分钟", MAX_WAIT.toMinutes());
        throw new RuntimeException("视频生成超时(>" + MAX_WAIT.toMinutes() + "分钟)");
    }

    private String post(String uri, String body) {
        try {
            return webClient.post().uri(uri)
                    .bodyValue(body)
                    .retrieve().bodyToMono(String.class)
                    .timeout(REQ_TIMEOUT)
                    .block();
        } catch (WebClientResponseException ex) {
            log.error("AMD 创建任务失败 [{}]: {}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
            throw new RuntimeException("AMD 创建任务失败 [" + ex.getStatusCode() + "]", ex);
        }
    }

    private String get(String uri) {
        try {
            return webClient.get().uri(uri)
                    .retrieve().bodyToMono(String.class)
                    .timeout(REQ_TIMEOUT)
                    .block();
        } catch (WebClientResponseException ex) {
            log.error("AMD 查询任务失败 [{}]: {}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
            throw new RuntimeException("AMD 查询任务失败 [" + ex.getStatusCode() + "]", ex);
        }
    }

    /** "5s" -> 5（AMD 收整数秒） */
    private static int parseDuration(String duration) {
        String num = duration.replaceAll("[^0-9]", "");
        return num.isEmpty() ? 5 : Integer.parseInt(num);
    }

    /** 演示模式兜底: 返回一个示例视频占位 */
    private GenerationDTO demoResult(VideoRequest request) {
        GenerationDTO result = new GenerationDTO();
        result.setType("video");
        result.setPrompt(request.getPrompt());
        result.setModel(request.getModel());
        result.setResultUrl("https://www.w3schools.com/html/mov_bbb.mp4");
        result.setThumbnailUrl(result.getResultUrl());
        result.setStatus("completed");
        result.setCreatedAt(LocalDateTime.now());
        return result;
    }
}
