package com.drwork.agent.workspace;

import com.drwork.agent.auth.jwt.JwtUtil;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.WorkspaceRepository;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;

/**
 * 工作区 HTML 预览(V4.0 补丁): 把产物里的 HTML 放到可解析相对路径的真实 URL 下。
 *
 * <h2>为什么不再用 iframe srcdoc</h2>
 * {@code srcdoc} 文档里的相对路径没有可解析的基址, HTML 找同一个工作区里同批生成的
 * {@code app.js / style.css / 图片} 全部失败。这里签发一个短时预览令牌, 前端 iframe 改为加载
 * {@code /api/workspaces/{id}/preview/{token}/{path}} —— 浏览器按 URL 自然解析相对路径,
 * 子资源请求带同一令牌即可。
 *
 * <h2>安全边界</h2>
 * <ul>
 *   <li>令牌是独立类型的短时 JWT, 只绑定 workspaceId, 不能当 Access Token 调业务 API;</li>
 *   <li>iframe 仍是 {@code sandbox} 且不给 {@code allow-same-origin}, 脚本跑在 opaque origin,
 *       读不到本站的 localStorage / Cookie / 父页面 DOM —— 拿到 token 也无法冒充登录态;</li>
 *   <li>每个资源都过 {@link WorkspacePathResolver} READ 意图校验(越界/软链接/deny 名单)
 *       与扩展名白名单, 只提供浏览器渲染需要的静态类型, 不接受任意文件读取;</li>
 *   <li>只读流式返回, 单文件上限复用 {@link WorkspaceProperties#getMaxDownloadFileSize()}。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspacePreviewService {

    /** 允许浏览器预览加载的静态资源扩展名 → Content-Type */
    private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
            Map.entry(".html", "text/html; charset=utf-8"),
            Map.entry(".htm", "text/html; charset=utf-8"),
            Map.entry(".js", "application/javascript; charset=utf-8"),
            Map.entry(".mjs", "application/javascript; charset=utf-8"),
            Map.entry(".css", "text/css; charset=utf-8"),
            Map.entry(".json", "application/json; charset=utf-8"),
            Map.entry(".map", "application/json; charset=utf-8"),
            Map.entry(".txt", "text/plain; charset=utf-8"),
            Map.entry(".xml", "application/xml; charset=utf-8"),
            Map.entry(".svg", "image/svg+xml"),
            Map.entry(".png", "image/png"),
            Map.entry(".jpg", "image/jpeg"),
            Map.entry(".jpeg", "image/jpeg"),
            Map.entry(".gif", "image/gif"),
            Map.entry(".webp", "image/webp"),
            Map.entry(".ico", "image/x-icon"),
            Map.entry(".avif", "image/avif"),
            Map.entry(".bmp", "image/bmp"),
            Map.entry(".woff", "font/woff"),
            Map.entry(".woff2", "font/woff2"),
            Map.entry(".ttf", "font/ttf"),
            Map.entry(".otf", "font/otf"),
            Map.entry(".eot", "application/vnd.ms-fontobject"),
            Map.entry(".wasm", "application/wasm"),
            Map.entry(".mp4", "video/mp4"),
            Map.entry(".webm", "video/webm"),
            Map.entry(".mov", "video/quicktime"),
            Map.entry(".m4v", "video/x-m4v"),
            Map.entry(".ogv", "video/ogg"),
            Map.entry(".mp3", "audio/mpeg"),
            Map.entry(".wav", "audio/wav"),
            Map.entry(".ogg", "audio/ogg"),
            Map.entry(".m4a", "audio/mp4"),
            Map.entry(".aac", "audio/aac"),
            Map.entry(".flac", "audio/flac"),
            Map.entry(".opus", "audio/opus"),
            Map.entry(".glb", "model/gltf-binary"),
            Map.entry(".gltf", "model/gltf+json")
    );

    private final WorkspacePathResolver resolver;
    private final WorkspaceProperties properties;
    private final JwtUtil jwtUtil;
    private final WorkspaceRepository workspaceRepository;

    /** 预览入口: 带令牌的 URL + 有效期秒数 */
    public record PreviewLink(String url, long expiresInSeconds) {
    }

    /** 一次预览资源响应所需的信息 */
    public record PreviewFile(Path file, String relativePath, String contentType, long size) {
    }

    /**
     * 为工作区内的文件签发预览链接。
     * <p>
     * 会先按 READ 意图解析并做扩展名白名单校验: 不是可预览静态资源的路径不签发令牌,
     * 避免预览入口变成绕过既有权限模型的第二个文件读取接口。
     */
    public PreviewLink createLink(WorkspaceEntity workspace, String relPath) {
        Path file = resolvePreviewFile(workspace, relPath);
        String rel = resolver.relative(file, rootOf(workspace));
        String token = jwtUtil.issueWorkspacePreviewToken(workspace.getId(), properties.getPreviewTokenTtl());
        String url = "/api/workspaces/" + workspace.getId() + "/preview/" + token + "/" + encodePath(rel);
        return new PreviewLink(url, properties.getPreviewTokenTtl().toSeconds());
    }

    /**
     * 校验令牌并打开一个预览资源。
     *
     * @param workspaceId 路径里的工作区 ID, 必须与令牌绑定的一致
     * @param token       预览令牌
     * @param relPath     已 URL 解码、相对工作区根的资源路径
     */
    public PreviewFile open(String workspaceId, String token, String relPath) {
        Claims claims;
        try {
            claims = jwtUtil.parse(token);
        } catch (ExpiredJwtException e) {
            throw new BusinessException(401, "预览令牌已过期，请重新打开产物预览");
        } catch (JwtException | IllegalArgumentException e) {
            throw new BusinessException(403, "预览令牌无效");
        }
        if (!jwtUtil.isWorkspacePreviewToken(claims) || !workspaceId.equals(claims.getSubject())) {
            throw new BusinessException(403, "预览令牌无效");
        }
        WorkspaceEntity workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new BusinessException(404, "工作区不存在: " + workspaceId));
        Path file = resolvePreviewFile(workspace, relPath);

        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            throw new BusinessException(500, "读取资源大小失败: " + e.getMessage());
        }
        long max = properties.getMaxDownloadFileSize().toBytes();
        if (size > max) {
            throw new BusinessException(413, "预览资源过大(" + size + " 字节 > 上限 " + max + ")");
        }
        String rel = resolver.relative(file, rootOf(workspace));
        return new PreviewFile(file, rel, contentTypeOf(file.getFileName().toString()), size);
    }

    /** 解析相对路径、判存在/普通文件、判扩展名白名单 */
    private Path resolvePreviewFile(WorkspaceEntity workspace, String relPath) {
        if (relPath == null || relPath.isBlank()) {
            throw new BusinessException(400, "请提供要预览的文件路径");
        }
        Path file = resolver.resolve(workspace, relPath, WorkspaceIntent.READ);
        if (!Files.exists(file)) {
            throw new BusinessException(404, "文件不存在: " + relPath);
        }
        if (!Files.isRegularFile(file)) {
            throw new BusinessException(400, "不是普通文件: " + relPath);
        }
        if (contentTypeOf(file.getFileName().toString()) == null) {
            throw new BusinessException(403, "不支持预览该类型资源: " + relPath);
        }
        return file;
    }

    private static String contentTypeOf(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) return null;
        return CONTENT_TYPES.get(filename.substring(dot).toLowerCase(Locale.ROOT));
    }

    private static Path rootOf(WorkspaceEntity workspace) {
        return Paths.get(workspace.getRootPath()).toAbsolutePath().normalize();
    }

    /** 逐段编码相对路径: 保留 '/' 分隔, 空格/中文/特殊字符按 URL 规则编码 */
    private static String encodePath(String rel) {
        StringBuilder sb = new StringBuilder();
        for (String seg : rel.replace('\\', '/').split("/")) {
            if (seg.isEmpty()) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(UriUtils.encodePathSegment(seg, StandardCharsets.UTF_8));
        }
        return sb.toString();
    }
}
