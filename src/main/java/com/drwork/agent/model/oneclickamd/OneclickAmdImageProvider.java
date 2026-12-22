package com.drwork.agent.model.oneclickamd;

import com.drwork.agent.common.constant.ModelType;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.common.util.WebClientFactory;
import com.drwork.agent.dto.ImageRequest;
import com.drwork.agent.dto.ImageResponse;
import com.drwork.agent.model.provider.ImageModelProvider;
import com.drwork.agent.model.provider.ModelCallFailures;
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
import java.util.Locale;
import java.util.Set;

/**
 * OneClick AMD 创作平台图片 Provider（MiniMax-H3-Image / Qwen-Image-2.1 等）。
 * <p>
 * 协议与 OpenAI {@code /images/generations} 不同，故走 manual 引擎单独实现：
 * 1. POST /v2/image_generation（Bearer）提交，body 用 content:[{type:text,text:...}]，根级返回 task_id；
 * 2. GET  /v2/query/image_generation/{taskId} 轮询，task.status = succeeded / failed；
 * 3. 成功后 task.content.url 是预签名链接，由 ImageGenerationWorker 下载转存为长期内网地址。
 * <p>
 * 只做文生图：AMD 的图生图走 image_roles=reference，与平台"自定义图片模型不支持参考图"口径一致，
 * 这里显式拒绝而不是静默丢弃。steps / quality 不传，由服务端按模型取默认值。
 */
@Slf4j
public class OneclickAmdImageProvider implements ImageModelProvider {

    private static final Duration MAX_WAIT = Duration.ofMinutes(3);
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(3);
    private static final Duration REQ_TIMEOUT = Duration.ofSeconds(30);

    /** 取自 /v1/models 各图片模型的 aspect_ratios；"auto" 不是有效值，须折算 */
    private static final Set<String> ASPECT_RATIOS = Set.of("1:1", "16:9", "9:16", "4:3", "3:4", "21:9");

    private final WebClient webClient;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String key;
    private final String name;
    private final String model;
    private final boolean demo;

    public OneclickAmdImageProvider(String baseUrl, String apiKey, String model, String key, String name) {
        this(WebClientFactory.build(baseUrl, null,
                        Map.of("Authorization", "Bearer " + apiKey, "Content-Type", "application/json")),
                apiKey, model, key, name);
    }

    /** 复用外部 WebClient（自定义模型由 WebClientFactory 统一连接池） */
    public OneclickAmdImageProvider(WebClient webClient, String apiKey, String model, String key, String name) {
        this.webClient = webClient;
        this.model = model;
        this.key = key;
        this.name = name;
        this.demo = apiKey == null || apiKey.isBlank() || apiKey.toLowerCase().contains("demo");
    }

    @Override public String getKey() { return key; }
    @Override public String getName() { return name; }
    @Override public ModelType getType() { return ModelType.IMAGE; }
    @Override public String getLabel() { return model; }
    @Override public String getProvider() { return "oneclickamd"; }

    @Override
    public ImageResponse generate(ImageRequest request) {
        if (request.getReferImage() != null && !request.getReferImage().isBlank()) {
            throw new BusinessException(400, "AMD 图片模型暂不支持参考图编辑，请改用内置图生图模型",
                    "AMD_IMAGE_I2I_UNSUPPORTED");
        }
        if (demo) {
            log.warn("AMD 图片处于演示模式(API Key 未配置), 返回兜底图片");
            return demoResult(request);
        }

        try {
            String taskId = createTask(request);
            log.info("AMD 图片任务已创建, taskId={}, model={}", taskId, model);

            String imageUrl = pollTask(taskId);
            log.info("AMD 图片生成完成, taskId={}", taskId);

            ImageResponse response = new ImageResponse();
            response.setId("gen_" + taskId);
            response.setImageUrl(imageUrl);
            response.setThumbnailUrl(imageUrl);
            response.setPrompt(request.getPrompt());
            response.setModel(model);
            response.setCreatedAt(LocalDateTime.now());
            return response;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.info("AMD 图片生成被中断: 原因={}", ModelCallFailures.reason(e));
            throw new RuntimeException("图片生成已取消", e);
        } catch (Exception e) {
            log.error("AMD 图片生成失败: 原因={}", ModelCallFailures.reason(e), e);
            throw new RuntimeException("图片生成失败: " + e.getMessage(), e);
        }
    }

    private String createTask(ImageRequest request) {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        body.put("aspect_ratio", resolveAspectRatio(request));
        ArrayNode content = body.putArray("content");
        ObjectNode text = content.addObject();
        text.put("type", "text");
        text.put("text", composePrompt(request));

        String resp = post("/v2/image_generation", body.toString());
        try {
            String taskId = mapper.readTree(resp).path("task_id").asText();
            if (taskId.isEmpty()) {
                throw new RuntimeException("创建图片任务未返回 task_id: " + resp);
            }
            return taskId;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("解析图片任务响应失败: " + e.getMessage(), e);
        }
    }

    /** "auto" 与尺寸串都不是上游合法值；默认 1024x1024 对应 1:1 */
    private static String resolveAspectRatio(ImageRequest request) {
        String ratio = request.getAspectRatio();
        return ratio != null && ASPECT_RATIOS.contains(ratio) ? ratio : "1:1";
    }

    /**
     * 组合最终提示词：AMD 图片协议没有 OpenAI 的 style 字段，风格只能靠文本传达。
     * 前端风格选项（vivid/natural/anime/oil）若被丢弃，用户选了"动漫"也只会得到写实图，
     * 故把选项翻译成风格描述追加到提示词尾部。
     */
    private static String composePrompt(ImageRequest request) {
        String prompt = request.getPrompt();
        String suffix = styleSuffix(request.getStyle());
        return suffix.isEmpty() ? prompt : prompt + ", " + suffix;
    }

    private static String styleSuffix(String style) {
        if (style == null || style.isBlank()) {
            return "";
        }
        return switch (style.toLowerCase(Locale.ROOT)) {
            case "anime" -> "anime style, Japanese 2D animation illustration, cel shading, clean line art, expressive eyes, vibrant colors";
            case "oil" -> "oil painting style, visible brushstrokes, impasto, canvas texture, rich pigments";
            case "natural" -> "natural lighting, realistic colors, authentic textures, photographic realism";
            case "vivid" -> "vivid colors, high saturation, strong contrast, crisp details, dramatic lighting";
            case "watercolor" -> "watercolor painting style, soft washes, wet-on-wet, pigment bleeding, paper texture";
            default -> "";
        };
    }

    private String pollTask(String taskId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + MAX_WAIT.toMillis();
        while (System.currentTimeMillis() < deadline) {
            String resp = get("/v2/query/image_generation/" + taskId);
            try {
                JsonNode task = mapper.readTree(resp).path("task");
                String status = task.path("status").asText();
                log.debug("AMD 图片任务状态: taskId={}, status={}", taskId, status);
                if ("succeeded".equalsIgnoreCase(status)) {
                    String url = task.path("content").path("url").asText();
                    if (url.isEmpty()) {
                        throw new RuntimeException("图片任务完成但未返回 URL: " + resp);
                    }
                    return url;
                }
                if ("failed".equalsIgnoreCase(status)) {
                    throw new RuntimeException("图片任务失败: " + resp);
                }
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                log.warn("解析图片任务状态响应失败, 继续轮询", e);
            }
            Thread.sleep(POLL_INTERVAL.toMillis());
        }
        log.error("AMD 图片生成超时: 原因=轮询超过{}分钟", MAX_WAIT.toMinutes());
        throw new RuntimeException("图片生成超时(>" + MAX_WAIT.toMinutes() + "分钟)");
    }

    private String post(String uri, String body) {
        try {
            return webClient.post().uri(uri)
                    .bodyValue(body)
                    .retrieve().bodyToMono(String.class)
                    .timeout(REQ_TIMEOUT)
                    .block();
        } catch (WebClientResponseException ex) {
            log.error("AMD 创建图片任务失败 [{}]: {}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
            throw new RuntimeException("AMD 创建图片任务失败 [" + ex.getStatusCode() + "]", ex);
        }
    }

    private String get(String uri) {
        try {
            return webClient.get().uri(uri)
                    .retrieve().bodyToMono(String.class)
                    .timeout(REQ_TIMEOUT)
                    .block();
        } catch (WebClientResponseException ex) {
            log.error("AMD 查询图片任务失败 [{}]: {}", ex.getStatusCode().value(), ex.getResponseBodyAsString());
            throw new RuntimeException("AMD 查询图片任务失败 [" + ex.getStatusCode() + "]", ex);
        }
    }

    /** 演示模式兜底: 返回一个示例图片占位 */
    private ImageResponse demoResult(ImageRequest request) {
        ImageResponse response = new ImageResponse();
        response.setId("gen_" + System.currentTimeMillis());
        response.setImageUrl("https://www.w3schools.com/html/pic_trulli.jpg");
        response.setThumbnailUrl(response.getImageUrl());
        response.setPrompt(request.getPrompt());
        response.setModel(model);
        response.setCreatedAt(LocalDateTime.now());
        return response;
    }
}
