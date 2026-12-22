package com.drwork.agent.common.util;

import com.drwork.agent.common.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 参考图存储: 将前端传来的 base64 data URL 落盘, 数据库仅保存文件路径,
 * 避免超大 base64 写入 VARCHAR 列导致超长错误, 也避免数据库急剧膨胀。
 * 模型调用仍使用请求体中的原始 data URL, 不受此处影响。
 */
@Component
public class ReferImageStorage {

    private static final Logger log = LoggerFactory.getLogger(ReferImageStorage.class);
    private final Path dir;

    public ReferImageStorage(@Value("${agent.storage.image-dir:./data/images}") String imageDir) {
        this.dir = Path.of(imageDir);
    }

    /**
     * 若为 base64 data URL 则写入磁盘并返回文件路径; 否则(远程 URL/空)原样返回或返回 null。
     * 基于内容哈希命名, 相同图片不会产生重复文件。
     */
    public String save(String referImage) {
        if (referImage == null || referImage.isBlank()) {
            return null;
        }
        if (!referImage.startsWith("data:image")) {
            return referImage;
        }
        try {
            int comma = referImage.indexOf(',');
            if (comma < 0) return referImage;
            String meta = referImage.substring(0, comma);
            String base64 = referImage.substring(comma + 1);
            byte[] data = Base64.getDecoder().decode(base64);
            return writeHashed(data, extFromMeta(meta));
        } catch (IOException | RuntimeException e) {
            log.warn("参考图落盘失败, 回退为原始 data URL", e);
            return referImage;
        } catch (Exception e) {
            log.warn("参考图落盘失败(哈希计算异常), 回退为原始 data URL", e);
            return referImage;
        }
    }

    /**
     * 项目包导入: 直接写入已知字节的参考图, 返回数据库保存的路径。
     * 与 {@link #save(String)} 共用哈希命名, 同内容不会重复落盘。
     */
    public String storeBytes(byte[] data, String ext) {
        if (data == null || data.length == 0) return null;
        try {
            return writeHashed(data, normalizeExt(ext));
        } catch (Exception e) {
            throw new BusinessException(500, "保存参考图失败: " + e.getMessage());
        }
    }

    /**
     * 将数据库里的参考图值解析为 image-dir 内的本地文件; 远程 URL / data URL / 不存在返回 null。
     * 旧数据可能只保存了文件名或换机器后目录不同, 这里按「原路径 → 同目录文件名」兜底查找。
     */
    public Path localFile(String stored) {
        if (stored == null || stored.isBlank()
                || stored.startsWith("data:image")
                || stored.startsWith("http://") || stored.startsWith("https://")) {
            return null;
        }
        Path root = dir.toAbsolutePath().normalize();
        try {
            Path candidate = Path.of(stored);
            if (!candidate.isAbsolute()) candidate = candidate.toAbsolutePath();
            candidate = candidate.normalize();
            if (!candidate.startsWith(root)) {
                Path fileName = Path.of(stored).getFileName();
                if (fileName == null) return null;
                candidate = root.resolve(fileName.toString()).normalize();
            }
            if (!candidate.startsWith(root) || !Files.isRegularFile(candidate)) return null;
            if (!candidate.toRealPath().startsWith(root.toRealPath())) return null;
            return candidate;
        } catch (Exception e) {
            return null;
        }
    }

    private String writeHashed(byte[] data, String ext) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        String filename = "ref_" + hash + "." + ext;

        Files.createDirectories(dir);
        Path target = dir.resolve(filename);
        if (!Files.exists(target)) {
            Files.write(target, data);
            log.debug("参考图已落盘: {}", target);
        }
        return target.toString();
    }

    private static String extFromMeta(String meta) {
        if (meta.contains("png")) return "png";
        if (meta.contains("jpeg") || meta.contains("jpg")) return "jpg";
        if (meta.contains("webp")) return "webp";
        if (meta.contains("gif")) return "gif";
        return "img";
    }

    private static String normalizeExt(String ext) {
        if (ext == null) return "img";
        String e = ext.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return switch (e) {
            case "png", "jpg", "jpeg", "webp", "gif", "img" -> e;
            default -> "img";
        };
    }
}
