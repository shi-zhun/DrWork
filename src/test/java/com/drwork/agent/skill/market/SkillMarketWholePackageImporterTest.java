package com.drwork.agent.skill.market;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillDtos;
import com.drwork.agent.dto.SkillMarketDtos;
import com.drwork.agent.skill.SkillFormat;
import com.drwork.agent.skill.SkillProperties;
import com.drwork.agent.skill.SkillService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SkillMarketWholePackageImporter} 降级边界与本地名称对齐测试。
 */
class SkillMarketWholePackageImporterTest {

    private SkillHubProperties props;
    private SkillProperties skillProps;
    private SkillHubClient client;
    private SkillService skillService;
    private SkillMarketWholePackageImporter importer;

    @BeforeEach
    void setUp() {
        props = new SkillHubProperties();
        props.setDownloadEnabled(true);
        skillProps = new SkillProperties();
        client = mock(SkillHubClient.class);
        skillService = mock(SkillService.class);
        importer = new SkillMarketWholePackageImporter(props, client, skillService, skillProps);
    }

    private static SkillMarketDtos.MarketSkillDetail detail() {
        SkillMarketDtos.MarketSkillDetail d = new SkillMarketDtos.MarketSkillDetail();
        d.setSlug("demo-skill");
        d.setNamespace("ns");
        d.setVersion("1.0.0");
        d.setCanonicalName("@ns/demo-skill");
        d.setSecurityStatus("benign");
        d.setSourceUrl("https://skillhub.cn/skills/ns/demo-skill");
        return d;
    }

    private static String skillMd(String name) {
        return "---\nname: " + name + "\ndescription: 演示技能\ncustom-key: keep-me\n---\n\n"
                + "# 正文标题\n正文内容保持原样。\n";
    }

    private static byte[] zipWith(String entryPath, String content) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry(entryPath));
            zos.write(content.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return bos.toByteArray();
    }

    private static byte[] validZip(String innerName) throws Exception {
        return zipWith("pkg/SKILL.md", skillMd(innerName));
    }

    private static SkillDtos.ImportResult importResult(String name) {
        SkillDtos.ImportResult r = new SkillDtos.ImportResult();
        r.setId(name);
        r.setName(name);
        r.setAction("created");
        r.setWarnings(new ArrayList<>());
        return r;
    }

    private void stubSuccessfulImport(String expectedName) {
        when(skillService.importExtracted(any(), anyBoolean(), anyString())).thenReturn(importResult(expectedName));
        when(skillService.get(eq(expectedName), anyString(), eq(false))).thenAnswer(inv -> {
            SkillDtos.SkillView v = new SkillDtos.SkillView();
            v.setName(inv.getArgument(0));
            v.setEnabled(true);
            return v;
        });
    }

    @Test
    @DisplayName("名称对齐: 改写 frontmatter name 为请求 name，先 parseDir 验包再 importExtracted，正文与其它键保留")
    void rewritesFrontmatterNameAndValidatesBeforeImport() throws Exception {
        byte[] zip = validZip("inner-pkg-name");
        when(client.downloadZip("demo-skill", "ns", "1.0.0")).thenReturn(zip);
        stubSuccessfulImport("my-local-name");

        AtomicReference<String> writtenMd = new AtomicReference<>();
        AtomicReference<Boolean> existsAtImport = new AtomicReference<>();
        when(skillService.importExtracted(any(), anyBoolean(), anyString())).thenAnswer(inv -> {
            Path dir = inv.getArgument(0);
            existsAtImport.set(Files.isDirectory(dir));
            writtenMd.set(Files.readString(dir.resolve("SKILL.md"), StandardCharsets.UTF_8));
            return importResult("my-local-name");
        });

        List<String> warnings = new ArrayList<>();
        SkillMarketDtos.InstallResult result = importer.tryInstall(
                detail(), false, "my-local-name", "u1", "skillhub:@ns/demo-skill", warnings);

        assertNotNull(result);
        assertEquals("my-local-name", result.getName());
        assertFalse(result.isInstructionsPending());
        assertEquals(Boolean.TRUE, existsAtImport.get(), "importExtracted 时临时目录必须仍存在");

        // 用项目正式解析器复核改写后的 SKILL.md 合法且 name 为期望本地名
        SkillFormat.Parsed parsed = SkillFormat.parse(writtenMd.get(), Map.of(), skillProps);
        assertEquals("my-local-name", parsed.name());
        assertTrue(parsed.instructions().contains("正文内容保持原样"));
        assertTrue(writtenMd.get().contains("custom-key: keep-me"), "非 name 的 frontmatter 键应保留");

        InOrder order = inOrder(skillService);
        order.verify(skillService).parseDir(any());
        order.verify(skillService).importExtracted(any(), eq(false), eq("u1"));
        verify(skillService).markOrigin("my-local-name", "skillhub:@ns/demo-skill");
        assertTrue(warnings.stream().noneMatch(w -> w.contains("与请求名") || w.contains("降级")),
                "不应再有名称不一致误导提示: " + warnings);
    }

    @Test
    @DisplayName("落盘阶段 500 SKILL_WRITE_FAILED 直接抛出，绝不降级骨架")
    void writeFailureDoesNotFallback() throws Exception {
        when(client.downloadZip(anyString(), any(), anyString())).thenReturn(validZip("inner"));
        when(skillService.importExtracted(any(), anyBoolean(), anyString()))
                .thenThrow(new BusinessException(500, "磁盘满", "SKILL_WRITE_FAILED"));

        List<String> warnings = new ArrayList<>();
        BusinessException e = assertThrows(BusinessException.class,
                () -> importer.tryInstall(detail(), true, "my-local-name", "u1", null, warnings));
        assertEquals(500, e.getCode());
        assertEquals("SKILL_WRITE_FAILED", e.getErrorCode());
        assertTrue(warnings.isEmpty(), "落盘失败不应写入骨架降级告警");
        verify(skillService, never()).markOrigin(anyString(), any());
    }

    @Test
    @DisplayName("落盘阶段内置保护 BUILTIN_SKILL_IMMUTABLE 与其它 400 直接抛出")
    void builtinAndOtherBadRequestDoNotFallback() throws Exception {
        when(client.downloadZip(anyString(), any(), anyString())).thenReturn(validZip("inner"));
        when(skillService.importExtracted(any(), anyBoolean(), anyString()))
                .thenThrow(new BusinessException(400, "内置技能不可覆盖: my-local-name", "BUILTIN_SKILL_IMMUTABLE"))
                .thenThrow(new BusinessException(400, "其它参数错误", "SKILL_SOME_OTHER"));

        List<String> w1 = new ArrayList<>();
        BusinessException e1 = assertThrows(BusinessException.class,
                () -> importer.tryInstall(detail(), true, "my-local-name", "u1", null, w1));
        assertEquals("BUILTIN_SKILL_IMMUTABLE", e1.getErrorCode());
        assertTrue(w1.isEmpty());

        List<String> w2 = new ArrayList<>();
        BusinessException e2 = assertThrows(BusinessException.class,
                () -> importer.tryInstall(detail(), true, "my-local-name", "u1", null, w2));
        assertEquals("SKILL_SOME_OTHER", e2.getErrorCode());
        assertTrue(w2.isEmpty());
    }

    @Test
    @DisplayName("落盘阶段 409 同名冲突直接抛出，不降级骨架绕过覆盖保护")
    void conflict409Propagates() throws Exception {
        when(client.downloadZip(anyString(), any(), anyString())).thenReturn(validZip("inner"));
        when(skillService.importExtracted(any(), anyBoolean(), anyString()))
                .thenThrow(new BusinessException(409, "已存在同名技能", "SKILL_EXISTS"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> importer.tryInstall(detail(), false, "my-local-name", "u1", null, new ArrayList<>()));
        assertEquals(409, e.getCode());
        assertEquals("SKILL_EXISTS", e.getErrorCode());
    }

    @Test
    @DisplayName("验包阶段包格式/内容失败降级骨架，且绝不调用 importExtracted")
    void invalidPackageFallsBackToSkeleton() throws Exception {
        // 1) 非 zip 垃圾字节
        when(client.downloadZip(anyString(), any(), anyString()))
                .thenReturn("not-a-zip".getBytes(StandardCharsets.UTF_8));
        List<String> w1 = new ArrayList<>();
        assertNull(importer.tryInstall(detail(), false, "my-local-name", "u1", null, w1));
        assertTrue(w1.stream().anyMatch(w -> w.contains("降级为元数据骨架")), w1.toString());

        // 2) zip 内无 SKILL.md
        when(client.downloadZip(anyString(), any(), anyString()))
                .thenReturn(zipWith("readme.txt", "hello"));
        List<String> w2 = new ArrayList<>();
        assertNull(importer.tryInstall(detail(), false, "my-local-name", "u1", null, w2));
        assertTrue(w2.stream().anyMatch(w -> w.contains("降级为元数据骨架")), w2.toString());

        // 3) parseDir 验包发现 SKILL.md 格式不合法（缺 description 等）
        when(client.downloadZip(anyString(), any(), anyString())).thenReturn(validZip("inner"));
        when(skillService.parseDir(any()))
                .thenThrow(new BusinessException(400, "技能描述 (description) 必填", "SKILL_FORMAT_INVALID"));
        List<String> w3 = new ArrayList<>();
        assertNull(importer.tryInstall(detail(), false, "my-local-name", "u1", null, w3));
        assertTrue(w3.stream().anyMatch(w -> w.contains("降级为元数据骨架")), w3.toString());

        verify(skillService, never()).importExtracted(any(), anyBoolean(), anyString());
    }

    @Test
    @DisplayName("下载阶段: 网络/超时/上游失败/未启用降级；超大包与权限参数 400 不降级")
    void downloadStageFallbackWhitelist() {
        // 允许降级
        for (BusinessException ex : List.of(
                new BusinessException(504, "网络不可达", "SKILL_HUB_DOWNLOAD_UNREACHABLE"),
                new BusinessException(504, "超时", "SKILL_HUB_DOWNLOAD_TIMEOUT"),
                new BusinessException(502, "HTTP 405", "SKILL_HUB_DOWNLOAD"),
                new BusinessException(503, "未启用", "SKILL_HUB_DOWNLOAD_DISABLED"))) {
            org.mockito.Mockito.doThrow(ex).when(client).downloadZip(anyString(), any(), any());
            List<String> warnings = new ArrayList<>();
            assertNull(importer.tryInstall(detail(), false, "n", "u1", null, warnings));
            assertTrue(warnings.stream().anyMatch(w -> w.contains("降级")), warnings.toString());
        }

        // 不允许降级：超大包 400、权限/参数类 400/403
        for (BusinessException ex : List.of(
                new BusinessException(400, "技能包过大", "SKILL_HUB_DOWNLOAD_TOO_LARGE"),
                new BusinessException(400, "参数错误", "SKILL_HUB_BAD_REQUEST"),
                new BusinessException(403, "无权限下载", "SKILL_HUB_FORBIDDEN"))) {
            org.mockito.Mockito.doThrow(ex).when(client).downloadZip(anyString(), any(), any());
            List<String> warnings = new ArrayList<>();
            BusinessException thrown = assertThrows(BusinessException.class,
                    () -> importer.tryInstall(detail(), false, "n", "u1", null, warnings));
            assertEquals(ex.getCode(), thrown.getCode());
            assertTrue(warnings.isEmpty());
        }
        verify(skillService, never()).importExtracted(any(), anyBoolean(), anyString());
    }

    @Test
    @DisplayName("下载未启用时直接降级骨架")
    void disabledDownloadFallsBack() {
        props.setDownloadEnabled(false);
        List<String> warnings = new ArrayList<>();
        assertNull(importer.tryInstall(detail(), false, "n", "u1", null, warnings));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("未启用")));
        verify(client, never()).downloadZip(anyString(), any(), any());
    }
}
