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
 * 生成视频存储: 将远程视频 URL 下载落盘到本地 video 目录,
 * 返回长期可访问的内网 URL, 避免厂商临时链接过期。
 * <p>
 * 与 {@link GeneratedImageStorage} 对称, 专用于视频文件。
 */
@Component
public class GeneratedVideoStorage {

    private static final Logger log = LoggerFactory.getLogger(GeneratedVideoStorage.class);
    private static final String URL_PREFIX = "/api/files/videos/";
    private final Path dir;
    private final HttpClient httpClient;

    /** 生成视频落盘上限(300MB): 覆盖常规生成视频的量级, 防大响应体打爆磁盘 */
    private static final long MAX_BYTES = 300L * 1024 * 1024;

    public GeneratedVideoStorage(@Value("${agent.storage.video-dir:./data/videos}") String videoDir) {
        this.dir = Paths.get(videoDir);
        // Redirect.NEVER: 重定向逐跳过守卫(见 GuardedDownloader), 自动跟随会绕过 SSRF 校验
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * 将远程视频 URL 下载到本地, 并返回可访问的内网 URL。
     * URL 不在公网段、超限或下载异常时原样返回。
     */
    public String store(String remoteUrl) {
        if (remoteUrl == null || (!remoteUrl.startsWith("http://") && !remoteUrl.startsWith("https://"))) {
            return remoteUrl;
        }
        try {
            String dateDir = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy/MM/dd"));
            Path targetDir = dir.resolve(dateDir);
            Files.createDirectories(targetDir);
            Path tmp = targetDir.resolve(UUID.randomUUID() + ".tmp");
            GuardedDownloader.Result result = GuardedDownloader.download(
                    httpClient, remoteUrl, tmp, MAX_BYTES, Duration.ofMinutes(3));
            if (!result.ok()) {
                log.warn("下载生成视频被守卫拦截或失败, 回退原始 URL");
                return remoteUrl;
            }
            String ext = resolveExt(remoteUrl, result.contentType());
            String filename = UUID.randomUUID() + "." + ext;
            Path target = targetDir.resolve(filename);
            Files.move(tmp, target);
            log.info("生成视频已落盘: {} 字节, ext={}", result.bytes(), ext);
            return URL_PREFIX + dateDir + "/" + filename;
        } catch (IOException e) {
            log.warn("下载生成视频 IO 异常, 回退为原始 URL: {}", e.getMessage());
            return remoteUrl;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("下载生成视频被中断, 回退为原始 URL");
            return remoteUrl;
        } catch (Exception e) {
            log.warn("下载生成视频异常, 回退为原始 URL: {}", e.getMessage());
            return remoteUrl;
        }
    }

    /**
     * 本地 URL → 磁盘文件(仅允许 video-dir 内普通文件); 非本地 URL 或不存在返回 null。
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
        if (ext == null) return "mp4";
        String e = ext.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return switch (e) {
            case "mp4", "webm", "mov" -> e;
            default -> "mp4";
        };
    }

    private String resolveExt(String url, String contentType) {
        String u = url.split("\\?")[0].toLowerCase();
        if (u.endsWith(".mp4")) return "mp4";
        if (u.endsWith(".webm")) return "webm";
        if (u.endsWith(".mov")) return "mov";
        if (contentType.contains("mp4")) return "mp4";
        if (contentType.contains("webm")) return "webm";
        if (contentType.contains("quicktime")) return "mov";
        return "mp4";
    }
}
