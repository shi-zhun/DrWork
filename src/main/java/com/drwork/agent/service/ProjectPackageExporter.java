package com.drwork.agent.service;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.common.util.GeneratedImageStorage;
import com.drwork.agent.common.util.GeneratedVideoStorage;
import com.drwork.agent.common.util.ReferImageStorage;
import com.drwork.agent.dto.GenerationDTO;
import com.drwork.agent.dto.ProjectDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 创作项目包导出：把项目全部生成记录、结果文件、参考图与视频尾帧打成可导入的 ZIP。
 * <p>
 * 为什么写临时文件而不是直接进内存：项目里可能有几百 MB 的视频，一次 readAllBytes
 * 既容易打满堆，也无法在写响应头前发现超限。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProjectPackageExporter {

    private static final int CHUNK = 64 * 1024;

    private final ReferImageStorage referImageStorage;
    private final GeneratedImageStorage generatedImageStorage;
    private final GeneratedVideoStorage generatedVideoStorage;
    private final ObjectMapper objectMapper;

    @Value("${agent.storage.project-package-max-bytes:1073741824}")
    private long maxPackageBytes = 1073741824L;

    /**
     * 打包项目，返回临时 ZIP 文件；调用方负责在流结束后删除。
     */
    public ProjectPackageModels.ExportPackage export(ProjectDTO project, List<GenerationDTO> generations) {
        Path tmp = null;
        try {
            tmp = Files.createTempFile("dcdr-project-export-", ".zip");
            ExportState state = new ExportState();
            try (ZipOutputStream zip = new ZipOutputStream(
                    new BufferedOutputStream(Files.newOutputStream(tmp), CHUNK), StandardCharsets.UTF_8)) {
                List<ProjectPackageModels.PackageGeneration> records = new ArrayList<>(generations.size());
                for (GenerationDTO g : generations) {
                    records.add(toPackageGeneration(g, zip, state));
                }
                ProjectPackageModels.Manifest manifest = buildManifest(project, records.size(), state.fileCount);
                writeJson(zip, ProjectPackageModels.MANIFEST, manifest, state);
                writeJson(zip, ProjectPackageModels.GENERATIONS, records, state);
            }
            long bytes = Files.size(tmp);
            ProjectPackageModels.ExportPackage pkg = new ProjectPackageModels.ExportPackage(
                    tmp, exportFilename(project), bytes, generations.size(), state.fileCount);
            tmp = null;
            return pkg;
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(500, "项目打包失败: " + e.getMessage());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException e) {
                    log.warn("删除项目包临时文件失败(可手动清理): {} ({})", tmp, e.getMessage());
                }
            }
        }
    }

    private ProjectPackageModels.Manifest buildManifest(ProjectDTO p, int generationCount, int fileCount) {
        ProjectPackageModels.Manifest m = new ProjectPackageModels.Manifest();
        m.setFormat(ProjectPackageModels.FORMAT);
        m.setVersion(ProjectPackageModels.VERSION);
        m.setExportedAt(LocalDateTime.now().toString());
        m.setGenerationCount(generationCount);
        m.setFileCount(fileCount);
        ProjectPackageModels.ProjectInfo info = new ProjectPackageModels.ProjectInfo();
        info.setName(p.getName());
        info.setMode(p.getMode());
        info.setDefaultModel(p.getDefaultModel());
        info.setCreatedAt(p.getCreatedAt());
        m.setProject(info);
        return m;
    }

    private ProjectPackageModels.PackageGeneration toPackageGeneration(
            GenerationDTO g, ZipOutputStream zip, ExportState state) throws IOException {
        ProjectPackageModels.PackageGeneration r = new ProjectPackageModels.PackageGeneration();
        r.setId(g.getId());
        r.setType(g.getType());
        r.setPrompt(g.getPrompt());
        r.setSize(g.getSize());
        r.setModel(g.getModel());
        r.setParamsJson(g.getParamsJson());
        r.setCostCredits(g.getCostCredits());
        r.setStatus(g.getStatus());
        r.setErrorMessage(g.getErrorMessage());
        r.setDurationMs(g.getDurationMs());
        r.setStartedAt(g.getStartedAt());
        r.setCreatedAt(g.getCreatedAt());
        r.setResultUrl(g.getResultUrl());
        r.setThumbnailUrl(g.getThumbnailUrl());
        r.setReferImageUrl(g.getReferImageUrl());
        r.setEndImageUrl(g.getEndImageUrl());

        String base = safeName(g.getId(), "gen");
        Path result = resolveMedia(g.getResultUrl());
        if (result != null) {
            r.setResultFile(addFile(zip, state, result, ProjectPackageModels.DIR_RESULTS, base, extOf(result)));
        }
        if (Objects.equals(g.getThumbnailUrl(), g.getResultUrl())) {
            r.setThumbnailFile(r.getResultFile());
        } else {
            Path thumb = resolveMedia(g.getThumbnailUrl());
            if (thumb != null) {
                r.setThumbnailFile(addFile(zip, state, thumb, ProjectPackageModels.DIR_THUMBS,
                        base + "_thumb", extOf(thumb)));
            }
        }
        r.setReferImageFile(addReferImage(zip, state, g.getReferImageUrl(), ProjectPackageModels.DIR_REFER));
        r.setEndImageFile(addReferImage(zip, state, g.getEndImageUrl(), ProjectPackageModels.DIR_END));
        return r;
    }

    private Path resolveMedia(String url) {
        if (url == null || url.isBlank()) return null;
        Path p = generatedImageStorage.localFile(url);
        return p != null ? p : generatedVideoStorage.localFile(url);
    }

    private String addFile(ZipOutputStream zip, ExportState state, Path source, String dir, String base, String ext)
            throws IOException {
        String key = source.toAbsolutePath().normalize().toString();
        String existing = state.sourceToEntry.get(key);
        if (existing != null) return existing;
        String name = dir + base + "." + ext;
        int seq = 1;
        while (!state.usedEntries.add(name)) {
            name = dir + base + "_" + (seq++) + "." + ext;
        }
        state.sourceToEntry.put(key, name);
        state.addBytes(Files.size(source));
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(Files.getLastModifiedTime(source).toMillis());
        zip.putNextEntry(entry);
        try (InputStream in = Files.newInputStream(source)) {
            byte[] buf = new byte[CHUNK];
            int n;
            while ((n = in.read(buf)) > 0) zip.write(buf, 0, n);
        }
        zip.closeEntry();
        state.fileCount++;
        return name;
    }

    private String addReferImage(ZipOutputStream zip, ExportState state, String stored, String dir) throws IOException {
        ReferBytes rb = readReferBytes(stored);
        if (rb == null) return null;
        String name = dir + sha256Hex(rb.data()).substring(0, 32) + "." + rb.ext();
        if (!state.usedEntries.add(name)) return name;
        state.addBytes(rb.data().length);
        zip.putNextEntry(new ZipEntry(name));
        zip.write(rb.data());
        zip.closeEntry();
        state.fileCount++;
        return name;
    }

    private ReferBytes readReferBytes(String stored) {
        if (stored == null || stored.isBlank()) return null;
        if (stored.startsWith("data:image")) {
            try {
                int comma = stored.indexOf(',');
                if (comma < 0) return null;
                String meta = stored.substring(0, comma);
                byte[] data = Base64.getDecoder().decode(stored.substring(comma + 1));
                return new ReferBytes(data, extFromMeta(meta));
            } catch (Exception e) {
                log.warn("解析参考图 data URL 失败, 导出包跳过该参考图: {}", e.getMessage());
                return null;
            }
        }
        Path file = referImageStorage.localFile(stored);
        if (file == null) return null;
        try {
            return new ReferBytes(Files.readAllBytes(file), extOf(file));
        } catch (IOException e) {
            log.warn("读取参考图失败, 导出包跳过该参考图: {}", e.getMessage());
            return null;
        }
    }

    private void writeJson(ZipOutputStream zip, String name, Object value, ExportState state) throws IOException {
        byte[] bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(value);
        state.addBytes(bytes.length);
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    private final class ExportState {
        final Map<String, String> sourceToEntry = new HashMap<>();
        final Set<String> usedEntries = new HashSet<>();
        long totalBytes;
        int fileCount;

        void addBytes(long n) {
            totalBytes += n;
            if (totalBytes > maxPackageBytes) {
                throw new BusinessException(400, "项目包超过大小上限(" + human(maxPackageBytes) + ")",
                        "PACKAGE_TOO_LARGE");
            }
        }
    }

    private record ReferBytes(byte[] data, String ext) {}

    // ===== 工具 =====

    private static String exportFilename(ProjectDTO p) {
        String name = p.getName() == null ? "" : p.getName().replaceAll("[\\\\/:*?\"<>|\\s]+", "_").trim();
        if (name.isEmpty()) name = "project";
        if (name.length() > 60) name = name.substring(0, 60);
        return name + ".zip";
    }

    private static String safeName(String id, String fallback) {
        String s = id == null ? "" : id.replaceAll("[^A-Za-z0-9_.-]", "_");
        return s.isEmpty() ? fallback : s;
    }

    private static String extOf(Path file) {
        return extOfName(file.getFileName().toString());
    }

    private static String extOfName(String name) {
        if (name == null) return "bin";
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        return ext.matches("[a-z0-9]{1,5}") ? ext : "bin";
    }

    private static String extFromMeta(String meta) {
        if (meta.contains("png")) return "png";
        if (meta.contains("jpeg") || meta.contains("jpg")) return "jpg";
        if (meta.contains("webp")) return "webp";
        if (meta.contains("gif")) return "gif";
        return "png";
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static String human(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f GB", bytes / 1024.0 / 1024 / 1024);
        if (bytes >= 1024L * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024);
        if (bytes >= 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return bytes + " B";
    }
}
