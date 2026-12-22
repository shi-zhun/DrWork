package com.drwork.agent.service;

import com.drwork.agent.agent.session.ProjectManager;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.common.util.GeneratedImageStorage;
import com.drwork.agent.common.util.GeneratedVideoStorage;
import com.drwork.agent.common.util.ReferImageStorage;
import com.drwork.agent.dto.GenerationDTO;
import com.drwork.agent.dto.ProjectDTO;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 创作项目包导入：上传 ZIP → 新建项目 → 还原生成记录、结果文件、参考图与尾帧。
 * <p>
 * 安全边界：上传包落临时文件并限制大小；解压全程按实际字节扣减预算（即使 zip 头伪造 size=-1 也拦得住），
 * 媒体文件流式写入现有生成目录，不按 zip 条目名落盘，避免 zip slip。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProjectPackageImporter {

    private static final int MAX_ENTRIES = 5000;
    private static final int MAX_GENERATIONS = 5000;
    private static final long MAX_JSON_BYTES = 4L * 1024 * 1024;
    private static final long MAX_REFER_BYTES = 64L * 1024 * 1024;

    private final ProjectManager projectManager;
    private final ReferImageStorage referImageStorage;
    private final GeneratedImageStorage generatedImageStorage;
    private final GeneratedVideoStorage generatedVideoStorage;
    private final ObjectMapper objectMapper;

    @Value("${agent.storage.project-package-max-bytes:1073741824}")
    private long maxPackageBytes = 1073741824L;

    /**
     * 接收上传的 ZIP 并导入为新项目。上传流式落临时文件并限制大小，解析在 boundedElastic 执行。
     */
    public Mono<ProjectDTO> importPackage(FilePart file, String userId) {
        String filename = file.filename() == null ? "" : file.filename().toLowerCase(Locale.ROOT);
        if (!filename.endsWith(".zip")) {
            return Mono.error(new BusinessException(400, "请上传项目导出的 .zip 文件", "INVALID_PACKAGE"));
        }
        Path tmp;
        try {
            tmp = Files.createTempFile("dcdr-project-import-", ".zip");
        } catch (IOException e) {
            return Mono.error(new BusinessException(500, "创建临时文件失败: " + e.getMessage()));
        }
        return DataBufferUtils.write(DataBufferUtils.takeUntilByteCount(file.content(), maxPackageBytes), tmp)
                .onErrorResume(DataBufferLimitException.class, e -> Mono.fromRunnable(() -> deleteQuietly(tmp))
                        .then(Mono.error(new BusinessException(400,
                                "导入包超过大小上限(" + human(maxPackageBytes) + ")", "PACKAGE_TOO_LARGE"))))
                .then(Mono.fromCallable(() -> importFromZip(tmp, userId)).subscribeOn(Schedulers.boundedElastic()))
                .doFinally(signal -> deleteQuietly(tmp));
    }

    ProjectDTO importFromZip(Path zipPath, String userId) {
        try (ZipFile zip = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            validateZipBounds(zip);
            ImportBudget budget = new ImportBudget(maxPackageBytes);
            byte[] manifestBytes = readSmallEntry(zip, ProjectPackageModels.MANIFEST, MAX_JSON_BYTES, budget);
            ProjectPackageModels.Manifest manifest = objectMapper.readValue(
                    manifestBytes, ProjectPackageModels.Manifest.class);
            if (manifest == null || !ProjectPackageModels.FORMAT.equals(manifest.getFormat())
                    || manifest.getVersion() != ProjectPackageModels.VERSION) {
                throw new BusinessException(400, "不是有效的项目导出包(格式/版本不匹配)", "INVALID_PACKAGE");
            }
            List<ProjectPackageModels.PackageGeneration> records = objectMapper.readValue(
                    readSmallEntry(zip, ProjectPackageModels.GENERATIONS, MAX_JSON_BYTES, budget),
                    new TypeReference<List<ProjectPackageModels.PackageGeneration>>() {});
            if (records == null) records = List.of();
            if (records.size() > MAX_GENERATIONS) {
                throw new BusinessException(400, "项目包内生成记录过多", "INVALID_PACKAGE");
            }
            ProjectPackageModels.ProjectInfo info = manifest.getProject();
            String projectName = truncate(info == null ? null : info.getName(), 100, "导入的项目");
            String mode = info != null && "video".equals(info.getMode()) ? "video" : "image";
            String defaultModel = truncate(info == null ? null : info.getDefaultModel(), 64, null);
            ProjectDTO project = projectManager.createProject(projectName, mode, defaultModel, userId);
            List<String> createdUrls = new ArrayList<>();
            try {
                for (ProjectPackageModels.PackageGeneration rec : records) {
                    GenerationDTO dto = toImportedGeneration(rec, project.getId(), zip, budget, createdUrls);
                    projectManager.addGeneration(project.getId(), dto);
                }
            } catch (RuntimeException e) {
                rollbackImport(project.getId(), createdUrls);
                throw e;
            }
            ProjectDTO imported = projectManager.getProject(project.getId());
            return imported != null ? imported : project;
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(400, "读取项目包失败: " + e.getMessage(), "INVALID_PACKAGE");
        }
    }

    private void validateZipBounds(ZipFile zip) {
        int count = 0;
        long declared = 0;
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry e = entries.nextElement();
            if (++count > MAX_ENTRIES) {
                throw new BusinessException(400, "项目包条目过多", "INVALID_PACKAGE");
            }
            long size = e.getSize();
            if (size > 0) {
                declared += size;
                if (declared > maxPackageBytes) {
                    throw new BusinessException(400, "项目包解压后超过大小上限", "PACKAGE_TOO_LARGE");
                }
            }
        }
    }

    private GenerationDTO toImportedGeneration(ProjectPackageModels.PackageGeneration rec, String projectId,
                                                ZipFile zip, ImportBudget budget, List<String> createdUrls)
            throws IOException {
        if (rec == null) throw new BusinessException(400, "项目包生成记录为空", "INVALID_PACKAGE");
        String type = "video".equals(rec.getType()) ? "video" : "image";
        String status = rec.getStatus();
        String errorMessage = rec.getErrorMessage();
        if (!"completed".equals(status) && !"failed".equals(status)) {
            status = "failed";
            if (errorMessage == null || errorMessage.isBlank()) errorMessage = "导入时任务未完成";
        }
        String resultUrl = importMedia(rec.getResultFile(), rec.getResultUrl(), type, zip, budget, createdUrls);
        String thumbnailUrl;
        if (rec.getThumbnailFile() != null && Objects.equals(rec.getThumbnailFile(), rec.getResultFile())) {
            thumbnailUrl = resultUrl;
        } else {
            thumbnailUrl = importMedia(rec.getThumbnailFile(), rec.getThumbnailUrl(), type, zip, budget, createdUrls);
        }
        String referImageUrl = importRefer(rec.getReferImageFile(), rec.getReferImageUrl(), zip, budget);
        String endImageUrl = importRefer(rec.getEndImageFile(), rec.getEndImageUrl(), zip, budget);

        GenerationDTO dto = new GenerationDTO();
        dto.setId("gen_" + UUID.randomUUID().toString().replace("-", ""));
        dto.setProjectId(projectId);
        dto.setType(type);
        dto.setPrompt(checkLength(rec.getPrompt(), 4000, "prompt"));
        dto.setSize(checkLength(rec.getSize(), 32, "size"));
        dto.setModel(checkLength(rec.getModel(), 64, "model"));
        dto.setParamsJson(checkLength(rec.getParamsJson(), 4000, "paramsJson"));
        dto.setCostCredits(rec.getCostCredits());
        dto.setStatus(status);
        dto.setErrorMessage(checkLength(errorMessage, 1000, "errorMessage"));
        dto.setDurationMs(rec.getDurationMs());
        dto.setStartedAt(rec.getStartedAt());
        dto.setCreatedAt(rec.getCreatedAt() != null ? rec.getCreatedAt() : LocalDateTime.now());
        dto.setResultUrl(checkLength(resultUrl, 1024, "resultUrl"));
        dto.setThumbnailUrl(checkLength(thumbnailUrl, 1024, "thumbnailUrl"));
        dto.setReferImageUrl(checkLength(referImageUrl, 1024, "referImageUrl"));
        dto.setEndImageUrl(checkLength(endImageUrl, 1024, "endImageUrl"));
        return dto;
    }

    private String importMedia(String file, String fallbackUrl, String type, ZipFile zip,
                               ImportBudget budget, List<String> createdUrls) throws IOException {
        if (file == null || file.isBlank()) return fallbackUrl;
        ZipEntry entry = zip.getEntry(file);
        if (entry == null) {
            throw new BusinessException(400, "项目包缺少文件: " + file, "INVALID_PACKAGE");
        }
        String ext = extOfName(file);
        boolean useVideo = isVideoExt(ext) || ("video".equals(type) && !isImageExt(ext));
        String url;
        try (InputStream in = new BudgetInputStream(zip.getInputStream(entry), budget)) {
            url = useVideo
                    ? generatedVideoStorage.storeStream(in, ext, maxPackageBytes)
                    : generatedImageStorage.storeStream(in, ext, maxPackageBytes);
        }
        createdUrls.add(url);
        return url;
    }

    private String importRefer(String file, String fallbackUrl, ZipFile zip, ImportBudget budget) throws IOException {
        if (file == null || file.isBlank()) return fallbackUrl;
        ZipEntry entry = zip.getEntry(file);
        if (entry == null) {
            throw new BusinessException(400, "项目包缺少参考图: " + file, "INVALID_PACKAGE");
        }
        byte[] data = readEntry(zip, entry, MAX_REFER_BYTES, budget);
        return referImageStorage.storeBytes(data, extOfName(file));
    }

    private byte[] readSmallEntry(ZipFile zip, String name, long maxBytes, ImportBudget budget) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) {
            throw new BusinessException(400, "项目包缺少 " + name, "INVALID_PACKAGE");
        }
        return readEntry(zip, entry, maxBytes, budget);
    }

    private byte[] readEntry(ZipFile zip, ZipEntry entry, long maxBytes, ImportBudget budget) throws IOException {
        try (InputStream in = new BudgetInputStream(zip.getInputStream(entry), budget)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (bos.size() + (long) n > maxBytes) {
                    throw new BusinessException(400, "项目包内 " + entry.getName() + " 过大", "INVALID_PACKAGE");
                }
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private void rollbackImport(String projectId, List<String> createdUrls) {
        try {
            projectManager.deleteProject(projectId);
        } catch (Exception e) {
            log.warn("回滚导入项目失败: {}", e.getMessage());
        }
        for (String url : createdUrls) {
            try {
                Path p = generatedImageStorage.localFile(url);
                if (p == null) p = generatedVideoStorage.localFile(url);
                if (p != null) Files.deleteIfExists(p);
            } catch (IOException e) {
                log.debug("清理导入文件失败(可手动清理): {}", e.getMessage());
            }
        }
    }

    private static final class ImportBudget {
        long remaining;
        ImportBudget(long max) { this.remaining = max; }
    }

    /** 全程按实际解压字节扣减预算: 即使 zip 头里把 size 伪造成 -1, 也拦得住 zip bomb */
    private static final class BudgetInputStream extends FilterInputStream {
        private final ImportBudget budget;
        BudgetInputStream(InputStream in, ImportBudget budget) {
            super(in);
            this.budget = budget;
        }
        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) consume(1);
            return b;
        }
        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) consume(n);
            return n;
        }
        private void consume(int n) {
            budget.remaining -= n;
            if (budget.remaining < 0) {
                throw new BusinessException(400, "项目包解压后超过大小上限", "PACKAGE_TOO_LARGE");
            }
        }
    }

    // ===== 工具 =====

    private static String extOfName(String name) {
        if (name == null) return "bin";
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        return ext.matches("[a-z0-9]{1,5}") ? ext : "bin";
    }

    private static boolean isVideoExt(String ext) {
        return "mp4".equals(ext) || "webm".equals(ext) || "mov".equals(ext);
    }

    private static boolean isImageExt(String ext) {
        return "png".equals(ext) || "jpg".equals(ext) || "jpeg".equals(ext)
                || "webp".equals(ext) || "gif".equals(ext);
    }

    private static String checkLength(String value, int max, String field) {
        if (value != null && value.length() > max) {
            throw new BusinessException(400, "项目包字段过长: " + field, "INVALID_PACKAGE");
        }
        return value;
    }

    private static String truncate(String value, int max, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        String v = value.trim();
        return v.length() > max ? v.substring(0, max) : v;
    }

    private static String human(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f GB", bytes / 1024.0 / 1024 / 1024);
        if (bytes >= 1024L * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024);
        if (bytes >= 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return bytes + " B";
    }

    private static void deleteQuietly(Path file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("删除项目包临时文件失败(可手动清理): {} ({})", file, e.getMessage());
        }
    }
}
