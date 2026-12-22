package com.drwork.agent.common.util;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 上传/生成文件的保留期清理(默认关闭)。
 * <p>
 * 背景: /api/files/uploads|generated|videos 是匿名能力 URL(靠随机文件名不可枚举), 文件本身永久留存 ——
 * 泄漏出去的链接永远有效, 且无人清理的目录会随使用无限膨胀。本清理器按最后修改时间超过
 * {@code agent.storage.retention-days} 的文件删除(只删文件, 不删空目录骨架)。
 * <p>
 * <b>为什么默认 0=不清理</b>: 生成图/上传附件被会话历史引用, 到期删除会让旧对话里的图片裂开 ——
 * 这是产品语义("生成图长期可访问")与安全卫生之间的取舍, 只能由部署方按实例性质选(对外实例建议设 30~90,
 * 纯个人实例保持 0)。开启后历史里过期的图会 404, 这是设定天数时要接受的代价, 故不替部署方默认开启。
 */
@Slf4j
@Component
public class FileRetentionCleaner {

    private final List<Path> dirs;
    private final int retentionDays;

    public FileRetentionCleaner(
            @Value("${agent.storage.upload-dir:./data/uploads}") String uploadDir,
            @Value("${agent.storage.generated-dir:./data/generated}") String generatedDir,
            @Value("${agent.storage.video-dir:./data/videos}") String videoDir,
            @Value("${agent.storage.retention-days:0}") int retentionDays) {
        this.dirs = List.of(Paths.get(uploadDir), Paths.get(generatedDir), Paths.get(videoDir));
        this.retentionDays = retentionDays;
    }

    /** 每日凌晨 3 点扫一轮(与备份/归档错开到低峰); 关闭时整段跳过 */
    @Scheduled(cron = "0 0 3 * * ?")
    public void cleanExpired() {
        if (retentionDays <= 0) return;
        Instant cutoff = Instant.now().minus(Duration.ofDays(retentionDays));
        long deleted = 0;
        long freedBytes = 0;
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir)) continue;
            try (var stream = Files.walk(dir)) {
                for (Path file : (Iterable<Path>) stream::iterator) {
                    if (!Files.isRegularFile(file)) continue;
                    try {
                        BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
                        FileTime modified = attrs.lastModifiedTime();
                        if (modified != null && modified.toInstant().isBefore(cutoff)) {
                            long size = attrs.size();
                            Files.deleteIfExists(file);
                            deleted++;
                            freedBytes += size;
                        }
                    } catch (IOException e) {
                        log.warn("保留期清理跳过文件 {}: {}", file.getFileName(), e.getMessage());
                    }
                }
            } catch (IOException e) {
                log.warn("保留期清理扫描目录失败 {}: {}", dir, e.getMessage());
            }
        }
        if (deleted > 0) {
            log.info("文件保留期清理完成: 删除 {} 个过期文件, 释放 {} 字节(保留 {} 天)",
                    deleted, freedBytes, retentionDays);
        }
    }
}
