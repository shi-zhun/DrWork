package com.drwork.agent.common.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * 服务端下载外部媒体的统一入口: 每一跳(初始 URL 与每个重定向目标)都过 {@link OutboundUrlGuard},
 * 流式落盘并执行字节上限 —— 替代旧实现"只查前缀 + 自动跟随重定向 + readAllBytes 全量进内存"。
 * <p>
 * 调用方 {@code HttpClient} 必须配 {@code Redirect.NEVER}: 重定向由本类逐跳校验后手动跟随,
 * 自动跟随会绕过校验打到内网(302 到 169.254.169.254 是经典全读 SSRF 形态)。
 * 失败一律返回 {@code ok=false} 且删掉半成品文件 —— 调用方回退为原始远程 URL, 不影响主流程。
 */
public final class GuardedDownloader {

    /** 下载结果: ok 时 contentType/bytes 为最终响应的信息 */
    public record Result(boolean ok, String contentType, long bytes) {
        static final Result FAILED = new Result(false, "", 0);
    }

    private GuardedDownloader() {
    }

    /**
     * @param client    必须 Redirect.NEVER 的客户端
     * @param url       初始 URL
     * @param target    落盘目标(父目录须已存在)
     * @param maxBytes  字节上限(边下边数, 超限立即中止并删文件)
     * @param timeout   单跳请求超时
     */
    public static Result download(HttpClient client, String url, Path target, long maxBytes, Duration timeout)
            throws IOException, InterruptedException {
        String current = url;
        for (int hop = 0; hop <= 3; hop++) {
            if (!OutboundUrlGuard.isSafeHttpUrl(current)) {
                return Result.FAILED;
            }
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(current))
                    .timeout(timeout)
                    .header("User-Agent", "Mozilla/5.0")
                    .GET().build();
            HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            int status = resp.statusCode();
            if (status >= 300 && status < 400) {
                String location = resp.headers().firstValue("Location").orElse(null);
                closeQuietly(resp.body());
                if (location == null || hop == 3) return Result.FAILED;
                current = URI.create(current).resolve(location).toString();
                continue;
            }
            if (status != 200 || resp.body() == null) {
                closeQuietly(resp.body());
                return Result.FAILED;
            }
            String contentType = resp.headers().firstValue("Content-Type").orElse("");
            long written = copyLimited(resp.body(), target, maxBytes);
            if (written < 0) {
                Files.deleteIfExists(target);
                return Result.FAILED;
            }
            return new Result(true, contentType, written);
        }
        return Result.FAILED;
    }

    /** 流式拷贝到文件并计数; 超限返回 -1(调用方删文件) */
    private static long copyLimited(InputStream in, Path target, long maxBytes) throws IOException {
        long total = 0;
        byte[] buffer = new byte[8192];
        try (in; OutputStream out = Files.newOutputStream(target)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > maxBytes) return -1;
                out.write(buffer, 0, read);
            }
        }
        return total;
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {
                // 已被替换为下一跳, 关失败无后果
            }
        }
    }
}
