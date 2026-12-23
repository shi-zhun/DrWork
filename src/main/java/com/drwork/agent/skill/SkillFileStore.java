package com.drwork.agent.skill;

import com.drwork.agent.common.exception.BusinessException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 技能目录落盘与原子替换纯文件操作（供 {@link SkillService} 调用，保持类粒度不超限）。
 * <p>
 * 安全口径：
 * <ul>
 *   <li>写盘前先由调用方在内存完成 {@link SkillFormat#parse} 全量校验，非法请求一个字节都不落盘。</li>
 *   <li>写入前逐个预检资源目标路径必须 {@code normalize()} 在技能目录内，且不存在指向外部的软链接。</li>
 *   <li>整包覆盖走「同级临时目录 → 旧目录改名备份 → 新目录改名就位 → 失败回滚备份」。</li>
 * </ul>
 */
final class SkillFileStore {

    private static final String SKILL_MD = "SKILL.md";

    private SkillFileStore() {
    }

    /** 写入 SKILL.md 与文本资源；pruneResources=true 时顺带清理本次未再包含的旧受管资源文件 */
    static void writeFiles(Path dir, SkillFormat.Parsed parsed,
                           boolean pruneResources, Set<String> oldResourceKeys) {
        assertNotSymlink(dir);
        // 1) 预检所有目标路径（在 createDirectories 之前，确保非法路径零落盘）
        Map<String, String> resources = parsed.resources() == null ? Map.of() : parsed.resources();
        Set<String> normalizedKeys = new LinkedHashSet<>();
        List<Map.Entry<Path, String>> pendingWrites = new ArrayList<>();
        for (Map.Entry<String, String> en : resources.entrySet()) {
            String norm = SkillFormat.normalizeResourcePath(en.getKey());
            Path target = resolveInside(dir, norm);
            normalizedKeys.add(norm);
            pendingWrites.add(Map.entry(target, en.getValue() == null ? "" : en.getValue()));
        }
        List<String> toPrune = new ArrayList<>();
        if (pruneResources && oldResourceKeys != null) {
            for (String old : oldResourceKeys) {
                if (!isManagedRelative(old) || normalizedKeys.contains(old)) continue;
                Path stale = resolveInside(dir, old);
                if (!isSymlinkInChain(dir, stale.getParent())) toPrune.add(stale.toString());
            }
        }

        try {
            Files.createDirectories(dir);
            Path md = dir.resolve(SKILL_MD);
            assertNotSymlink(md);
            Files.writeString(md, SkillFormat.serialize(parsed), StandardCharsets.UTF_8);
            for (Map.Entry<Path, String> en : pendingWrites) {
                Path target = en.getKey();
                assertNotSymlink(target);
                assertNotSymlink(target.getParent());
                Files.createDirectories(target.getParent());
                Files.writeString(target, en.getValue(), StandardCharsets.UTF_8);
            }
            for (String stale : toPrune) {
                Path p = Path.of(stale);
                Files.deleteIfExists(p);
                pruneEmptyParents(dir, p.getParent());
            }
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(500, "写入技能失败: " + e.getMessage(), "SKILL_WRITE_FAILED");
        }
    }

    /** 覆盖/新建技能目录：先拷同级临时目录并清理备份/回滚，避免删旧后写新失败丢原技能 */
    static void replaceDir(Path sourceDir, Path target) throws IOException {
        Path parent = target.getParent();
        if (parent == null) throw new IOException("目标目录缺少父目录: " + target);
        Files.createDirectories(parent);
        Path temp = Files.createTempDirectory(parent, ".skill-import-tmp-");
        Path backup = null;
        try {
            copyTree(sourceDir, temp);
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(target)) throw new IOException("目标技能目录是符号链接，拒绝覆盖: " + target);
                backup = parent.resolve(".skill-import-bak-" + UUID.randomUUID());
                moveDir(target, backup);
            }
            try {
                moveDir(temp, target);
            } catch (IOException | RuntimeException e) {
                if (backup != null) {
                    try {
                        moveDir(backup, target);
                        backup = null; // 已回滚到位，finally 无需再删
                    } catch (IOException rollbackErr) {
                        e.addSuppressed(rollbackErr);
                    }
                }
                throw e;
            }
            deleteQuietly(backup);
        } finally {
            deleteQuietly(temp);
            // 若新目录已就位但上方仍有异常残留 backup，或 rollback 后残余 backup，尽力清理
            if (backup != null && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                deleteQuietly(backup);
            }
        }
    }

    /** 递归删除目录（不跟随符号链接）；供删除技能使用 */
    static void deleteTree(Path dir) {
        try {
            if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return;
            deleteTreeChecked(dir);
        } catch (IOException e) {
            throw new BusinessException(500, "删除技能失败: " + e.getMessage(), "SKILL_DELETE_FAILED");
        }
    }

    static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            deleteTreeChecked(dir);
        } catch (IOException ignored) {
            // 临时目录/备份清理失败不影响主结果，下次写入根目录已隔离
        }
    }

    private static void deleteTreeChecked(Path dir) throws IOException {
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                if (exc != null) throw exc;
                Files.deleteIfExists(d);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** 拷贝目录树：跳过符号链接（文件与目录链接均不跟随、不复制），只拷常规文件 */
    static void copyTree(Path source, Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (Files.isSymbolicLink(dir)) return FileVisitResult.SKIP_SUBTREE;
                Path dst = target.resolve(source.relativize(dir).toString());
                if (Files.isSymbolicLink(dst)) throw new IOException("目标路径包含符号链接: " + dst);
                Files.createDirectories(dst);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    return FileVisitResult.CONTINUE;
                }
                Path dst = target.resolve(source.relativize(file).toString());
                assertNotSymlink(dst);
                Files.copy(file, dst, StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void moveDir(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to);
        }
    }

    private static Path resolveInside(Path dir, String relPath) {
        Path base = dir.toAbsolutePath().normalize();
        Path target = base.resolve(relPath).normalize();
        if (!target.startsWith(base) || target.equals(base)) {
            throw new BusinessException(400, "非法的技能文件路径: " + relPath, "SKILL_FORMAT_INVALID");
        }
        if (isSymlinkInChain(base, target)) {
            throw new BusinessException(400, "技能路径包含符号链接，拒绝写入: " + relPath, "SKILL_INVALID_PATH");
        }
        return target;
    }

    /** 检查从 base 到 target（含两端）是否存在符号链接 */
    private static boolean isSymlinkInChain(Path base, Path target) {
        Path cur = target;
        while (cur != null && cur.startsWith(base)) {
            if (Files.isSymbolicLink(cur)) return true;
            if (cur.equals(base)) break;
            cur = cur.getParent();
        }
        return false;
    }

    private static void assertNotSymlink(Path path) {
        if (path != null && Files.isSymbolicLink(path)) {
            throw new BusinessException(400, "技能路径是符号链接，拒绝写穿: " + path, "SKILL_INVALID_PATH");
        }
    }

    private static boolean isManagedRelative(String rel) {
        if (rel == null) return false;
        String norm = rel.replace('\\', '/');
        return SkillFormat.isManagedResourcePath(norm) && !norm.contains("..");
    }

    private static void pruneEmptyParents(Path root, Path parent) throws IOException {
        Path normRoot = root.toAbsolutePath().normalize();
        Path cur = parent == null ? null : parent.toAbsolutePath().normalize();
        while (cur != null && !cur.equals(normRoot) && cur.startsWith(normRoot)) {
            try (var children = Files.list(cur)) {
                if (children.findAny().isPresent()) return;
            }
            Files.deleteIfExists(cur);
            cur = cur.getParent();
        }
    }
}
