package com.drwork.agent.service;

import lombok.Data;

import java.nio.file.Path;
import java.time.LocalDateTime;

/**
 * 创作项目导出包的数据模型（ZIP 内 manifest.json / generations.json 的 JSON 结构）。
 * <p>
 * 单独成文件是为了让导出与导入两个服务共用同一份字段契约，避免两边各写一套导致字段漂移。
 */
public final class ProjectPackageModels {

    public static final String FORMAT = "dcdr-creative-project";
    public static final int VERSION = 1;
    public static final String MANIFEST = "manifest.json";
    public static final String GENERATIONS = "generations.json";
    public static final String DIR_RESULTS = "files/results/";
    public static final String DIR_THUMBS = "files/thumbnails/";
    public static final String DIR_REFER = "files/refer/";
    public static final String DIR_END = "files/end/";

    private ProjectPackageModels() {
    }

    /** 一次导出的临时 ZIP 结果，调用方在流结束后负责删除。 */
    public record ExportPackage(Path file, String filename, long bytes, int generationCount, int fileCount) {}

    @Data
    public static class Manifest {
        private String format;
        private int version;
        private String exportedAt;
        private ProjectInfo project;
        private int generationCount;
        private int fileCount;
    }

    @Data
    public static class ProjectInfo {
        private String name;
        private String mode;
        private String defaultModel;
        private LocalDateTime createdAt;
    }

    @Data
    public static class PackageGeneration {
        private String id;
        private String type;
        private String prompt;
        private String size;
        private String model;
        private String paramsJson;
        private int costCredits;
        private String status;
        private String errorMessage;
        private long durationMs;
        private Long startedAt;
        private LocalDateTime createdAt;
        private String resultFile;
        private String thumbnailFile;
        private String referImageFile;
        private String endImageFile;
        private String resultUrl;
        private String thumbnailUrl;
        private String referImageUrl;
        private String endImageUrl;
    }
}
