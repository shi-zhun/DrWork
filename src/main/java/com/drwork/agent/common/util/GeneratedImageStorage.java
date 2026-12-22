package com.drwork.agent.common.util;

import com.drwork.agent.common.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

/**
 * 生成图存储: 文生图模型返回的多为厂商临时 URL(约 1 小时失效),
 * 这里将其下载落盘到本地, 并把 resultUrl 替换为长期可访问的内网 URL,
 * 使创作历史中的图片不再因厂商链接过期而裂图。
 * 下载失败或 URL 非 http(s) 时原样返回, 不影响主流程。
 */
@Component
public class GeneratedImageStorage {

    private static final Logger log = LoggerFactory.getLogger(GeneratedImageStorage.class);
    private static final String URL_PREFIX = "/api/files/generated/";
    private final Path dir;
    private final HttpClient httpClient;

    /** 生成图落盘上限: 正常图片远在 MB 级; 此限防恶意/被攻陷的上游用大响应体打爆内存与磁盘 */
    private static final long MAX_BYTES = 25L * 1024 * 1024;

    public GeneratedImageStorage(@Value("${agent.storage.generated-dir:./data/generated}") String generatedDir) {
        this.dir = Paths.get(generatedDir);
        // Redirect.NEVER: 重定向逐跳过守卫(见 GuardedDownloader), 自动跟随会绕过 SSRF 校验
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * 将远程图片 URL 下载到本地, 并返回可访问的内网 URL。
     * URL 不在公网段(内网/元数据地址)、超限或下载异常时原样返回。
     */
    public String store(String remoteUrl) {
        if (remoteUrl == null || (!remoteUrl.startsWith("http://") && !remoteUrl.startsWith("https://"))) {
            return remoteUrl;
        }
        try {
            String dateDir = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy/MM/dd"));
            Path targetDir = dir.resolve(dateDir);
            Files.createDirectories(targetDir);
            // 先用临时名落盘试探类型? 不必: 扩展名由 URL/Content-Type 定, 先以 .tmp 命名写、成功后改名
            Path tmp = targetDir.resolve(UUID.randomUUID() + ".tmp");
            GuardedDownloader.Result result = GuardedDownloader.download(
                    httpClient, remoteUrl, tmp, MAX_BYTES, Duration.ofSeconds(30));
            if (!result.ok()) {
                log.warn("下载生成图被守卫拦截或失败(状态/地址不合规/超限), 回退原始 URL, bytes={}", result.bytes());
                return remoteUrl;
            }
            String ext = resolveExt(remoteUrl, result.contentType());
            String filename = UUID.randomUUID() + "." + ext;
            Path target = targetDir.resolve(filename);
            Files.move(tmp, target);
            // 不打完整 URL: localUrl 的文件名即能力凭据(匿名可读), 进日志等于把取图链接写进日志文件
            log.info("生成图已落盘: {} 字节, ext={}", result.bytes(), ext);
            return URL_PREFIX + dateDir + "/" + filename;
        } catch (IOException e) {
            log.warn("下载生成图 IO 异常, 回退为原始 URL: {}", e.getMessage());
            return remoteUrl;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("下载生成图被中断, 回退为原始 URL");
            return remoteUrl;
        } catch (Exception e) {
            log.warn("下载生成图异常, 回退为原始 URL: {}", e.getMessage());
            return remoteUrl;
        }
    }

    /**
     * 本地 URL → 磁盘文件(仅允许 generated-dir 内普通文件); 非本地 URL 或不存在返回 null。
     * 项目包导出据此把生成结果打进 zip。
     */
    public Path localFile(String url) {
        if (url == null || !url.startsWith(URL_PREFIX)) return null;
        String rel = url.substring(URL_PREFIX.length());
        Path root = dir.toAbsolutePath().normalize();
        try {
            Path target = root.resolve(rel).normalize();
            if (!target.startsWith(root) || !Files.isRegularFile(target)) return null;
            if (!target.toRealPath().startsWith(root.toRealPath())) return null;
            return target;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 项目包导入: 把 zip 条目流式落盘并返回与 {@link #store(String)} 相同格式的长期 URL。
     * 边写边计数, 超过上限立即中止并删除半成品。
     */
    public String storeStream(InputStream in, String ext, long maxBytes) {
        String dateDir = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy/MM/dd"));
        Path targetDir = dir.resolve(dateDir);
        Path tmp = null;
        try {
            Files.createDirectories(targetDir);
            tmp = targetDir.resolve(UUID.randomUUID() + ".tmp");
            long total = 0;
            byte[] buf = new byte[8192];
            try (InputStream src = in; OutputStream out = Files.newOutputStream(tmp)) {
                int n;
                while ((n = src.read(buf)) > 0) {
                    total += n;
                    if (total > maxBytes) {
                        throw new BusinessException(400, "项目包内文件超过大小上限", "PACKAGE_TOO_LARGE");
                    }
                    out.write(buf, 0, n);
                }
            }
            String filename = UUID.randomUUID() + "." + normalizeExt(ext);
            Path target = targetDir.resolve(filename);
            Files.move(tmp, target);
            tmp = null;
            return URL_PREFIX + dateDir + "/" + filename;
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(500, "保存导入文件失败: " + e.getMessage());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // 清理半成品失败不掩盖原始错误
                }
            }
        }
    }

    private static String normalizeExt(String ext) {
        if (ext == null) return "jpg";
        String e = ext.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return switch (e) {
            case "png", "jpg", "jpeg", "webp", "gif" -> e;
            default -> "jpg";
        };
    }

    private String resolveExt(String url, String contentType) {
        String u = url.split("\\?")[0].toLowerCase();
        if (u.endsWith(".png")) return "png";
        if (u.endsWith(".jpg") || u.endsWith(".jpeg")) return "jpg";
        if (u.endsWith(".webp")) return "webp";
        if (u.endsWith(".gif")) return "gif";
        if (contentType.contains("png")) return "png";
        if (contentType.contains("webp")) return "webp";
        if (contentType.contains("gif")) return "gif";
        return "jpg";
    }
}
