package com.drwork.agent.service;

import com.drwork.agent.agent.session.ProjectManager;
import com.drwork.agent.common.util.GeneratedImageStorage;
import com.drwork.agent.common.util.GeneratedVideoStorage;
import com.drwork.agent.common.util.ReferImageStorage;
import com.drwork.agent.dto.GenerationDTO;
import com.drwork.agent.dto.ProjectDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 创作项目包导出/导入往返：记录、提示词/参数、结果文件、参考图与尾帧参考图都要原样还原。
 */
class ProjectPackageServiceTest {

    @TempDir
    Path temp;

    private ObjectMapper mapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    private ProjectPackageExporter exporter(ReferImageStorage refer, GeneratedImageStorage gen,
                                             GeneratedVideoStorage video) {
        return new ProjectPackageExporter(refer, gen, video, mapper());
    }

    private ProjectPackageImporter importer(ProjectManager pm, ReferImageStorage refer,
                                            GeneratedImageStorage gen, GeneratedVideoStorage video) {
        return new ProjectPackageImporter(pm, refer, gen, video, mapper());
    }

    @Test
    @DisplayName("导出含 manifest / generations / 结果文件 / 参考图 / 尾帧参考图")
    void exportIncludesRecordsAndReferenceImages() throws Exception {
        Path genDir = temp.resolve("generated");
        Path imgDir = temp.resolve("images");
        GeneratedImageStorage gen = new GeneratedImageStorage(genDir.toString());
        GeneratedVideoStorage video = new GeneratedVideoStorage(temp.resolve("videos").toString());
        ReferImageStorage refer = new ReferImageStorage(imgDir.toString());

        Path resultFile = genDir.resolve("2026/12/21/result.png");
        Files.createDirectories(resultFile.getParent());
        Files.write(resultFile, new byte[]{1, 2, 3, 4});

        byte[] referBytes = "refer-image".getBytes(StandardCharsets.UTF_8);
        byte[] endBytes = "end-image".getBytes(StandardCharsets.UTF_8);
        String referPath = refer.storeBytes(referBytes, "png");
        String endPath = refer.storeBytes(endBytes, "png");

        GenerationDTO g = new GenerationDTO();
        g.setId("gen_1");
        g.setType("video");
        g.setPrompt("一只猫在跳舞");
        g.setModel("test-model");
        g.setParamsJson("{\"duration\":\"5s\"}");
        g.setStatus("completed");
        g.setCreatedAt(LocalDateTime.of(2026, 12, 21, 10, 0));
        g.setResultUrl("/api/files/generated/2026/12/21/result.png");
        g.setThumbnailUrl(g.getResultUrl());
        g.setReferImageUrl(referPath);
        g.setEndImageUrl(endPath);

        ProjectDTO project = new ProjectDTO();
        project.setId("proj_1");
        project.setName("演示项目");
        project.setMode("video");
        project.setDefaultModel("test-model");

        ProjectPackageModels.ExportPackage pkg = exporter(refer, gen, video).export(project, List.of(g));
        try {
            Map<String, byte[]> entries = readZip(pkg.file());
            assertTrue(entries.containsKey("manifest.json"));
            assertTrue(entries.containsKey("generations.json"));
            assertTrue(entries.containsKey("files/results/gen_1.png"));
            String generationsJson = new String(entries.get("generations.json"), StandardCharsets.UTF_8);
            assertTrue(generationsJson.contains("一只猫在跳舞"));
            assertTrue(generationsJson.contains("\"paramsJson\""));
            assertTrue(generationsJson.contains("\"referImageFile\""));
            assertTrue(generationsJson.contains("\"endImageFile\""));
            assertTrue(entries.keySet().stream().anyMatch(n -> n.startsWith("files/refer/") && n.endsWith(".png")));
            assertTrue(entries.keySet().stream().anyMatch(n -> n.startsWith("files/end/") && n.endsWith(".png")));
            assertEquals(1, pkg.generationCount());
            assertEquals(3, pkg.fileCount(), "结果文件 + 参考图 + 尾帧参考图");
            assertTrue(pkg.filename().endsWith(".zip"));
        } finally {
            Files.deleteIfExists(pkg.file());
        }
    }

    @Test
    @DisplayName("导入还原新项目、新记录 ID、本地文件与参考图")
    void importRestoresProjectAndFiles() throws Exception {
        Path genDir = temp.resolve("generated");
        Path imgDir = temp.resolve("images");
        GeneratedImageStorage gen = new GeneratedImageStorage(genDir.toString());
        GeneratedVideoStorage video = new GeneratedVideoStorage(temp.resolve("videos").toString());
        ReferImageStorage refer = new ReferImageStorage(imgDir.toString());

        Path resultFile = genDir.resolve("2026/12/21/result.png");
        Files.createDirectories(resultFile.getParent());
        byte[] resultBytes = new byte[]{9, 8, 7};
        Files.write(resultFile, resultBytes);
        byte[] referBytes = "refer-image".getBytes(StandardCharsets.UTF_8);
        byte[] endBytes = "end-image".getBytes(StandardCharsets.UTF_8);
        String referPath = refer.storeBytes(referBytes, "png");
        String endPath = refer.storeBytes(endBytes, "png");

        GenerationDTO g = new GenerationDTO();
        g.setId("gen_old");
        g.setType("image");
        g.setPrompt("一只猫");
        g.setModel("test-model");
        g.setParamsJson("{\"seed\":42}");
        g.setStatus("completed");
        g.setCreatedAt(LocalDateTime.of(2026, 12, 21, 10, 0));
        g.setResultUrl("/api/files/generated/2026/12/21/result.png");
        g.setThumbnailUrl(g.getResultUrl());
        g.setReferImageUrl(referPath);
        g.setEndImageUrl(endPath);

        ProjectDTO project = new ProjectDTO();
        project.setId("proj_old");
        project.setName("原项目");
        project.setMode("image");
        project.setDefaultModel("test-model");

        ProjectPackageModels.ExportPackage pkg = exporter(refer, gen, video).export(project, List.of(g));
        Path zipPath = pkg.file();
        try {
            ProjectManager pm = mock(ProjectManager.class);
            ProjectDTO created = new ProjectDTO();
            created.setId("proj_new");
            created.setName("原项目");
            when(pm.createProject(anyString(), anyString(), any(), any())).thenReturn(created);
            when(pm.getProject("proj_new")).thenReturn(created);

            ProjectDTO imported = importer(pm, refer, gen, video).importFromZip(zipPath, "u1");
            assertEquals("proj_new", imported.getId());

            ArgumentCaptor<GenerationDTO> captor = ArgumentCaptor.forClass(GenerationDTO.class);
            verify(pm).addGeneration(anyString(), captor.capture());
            GenerationDTO got = captor.getValue();
            assertEquals("proj_new", got.getProjectId());
            assertNotEquals("gen_old", got.getId(), "导入必须生成新记录 ID, 否则导回原实例会主键冲突");
            assertEquals("一只猫", got.getPrompt());
            assertEquals("{\"seed\":42}", got.getParamsJson());
            assertEquals(LocalDateTime.of(2026, 12, 21, 10, 0), got.getCreatedAt());
            assertTrue(got.getResultUrl().startsWith("/api/files/generated/"));
            Path importedResult = gen.localFile(got.getResultUrl());
            assertNotNull(importedResult);
            assertArrayEquals(resultBytes, Files.readAllBytes(importedResult));
            assertNotNull(got.getReferImageUrl());
            assertTrue(got.getReferImageUrl().contains("ref_"), "参考图应恢复到参考图存储");
            assertArrayEquals(referBytes, Files.readAllBytes(refer.localFile(got.getReferImageUrl())));
            assertNotNull(got.getEndImageUrl());
            assertArrayEquals(endBytes, Files.readAllBytes(refer.localFile(got.getEndImageUrl())));
            assertFalse(got.getResultUrl().equals(g.getResultUrl()), "导入结果应落到新的本地 URL");
        } finally {
            Files.deleteIfExists(zipPath);
        }
    }

    private static Map<String, byte[]> readZip(Path zipFile) throws Exception {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(zipFile), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                zin.transferTo(bos);
                out.put(entry.getName(), bos.toByteArray());
                zin.closeEntry();
            }
        }
        return out;
    }
}
