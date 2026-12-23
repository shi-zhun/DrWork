package com.drwork.agent.skill;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillDtos;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.tool.ToolRegistry;
import com.drwork.agent.workspace.WorkspaceContextResolver;
import com.drwork.agent.workspace.WorkspacePathResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 整包 ZIP 导入/导出单元测试 (V4.1)：后缀不限、目录结构保留、覆盖语义与解压安全边界。
 */
class SkillPackageServiceTest {

    @TempDir
    Path temp;

    private Path user;
    private SkillProperties props;
    private SkillDiscovery discovery;
    private SkillService service;
    private SkillPackageService packageService;
    private String originalHome;

    @BeforeEach
    void setUp() throws IOException {
        Path builtin = Files.createDirectories(temp.resolve("builtin"));
        user = Files.createDirectories(temp.resolve("user"));
        Path workspaceRoot = Files.createDirectories(temp.resolve("workspace"));
        props = new SkillProperties();
        props.setBuiltinDir(builtin.toString());
        props.setUserRelDir("");
        originalHome = System.getProperty("user.home");
        System.setProperty("user.home", user.toString());

        WorkspacePathResolver pathResolver = Mockito.mock(WorkspacePathResolver.class);
        WorkspaceContextResolver contextResolver = Mockito.mock(WorkspaceContextResolver.class);
        Mockito.doReturn(new WorkspaceEntity()).when(contextResolver).currentOrNull();
        when(pathResolver.resolve(any(), anyString(), any()))
                .thenAnswer(inv -> workspaceRoot.resolve((String) inv.getArgument(1)));
        discovery = new SkillDiscovery(props, pathResolver, contextResolver, Mockito.mock(ToolRegistry.class));
        service = new SkillService(props, discovery, Mockito.mock(ToolRegistry.class));
        packageService = new SkillPackageService(service, props);
    }

    @AfterEach
    void tearDown() {
        if (originalHome != null) System.setProperty("user.home", originalHome);
    }

    private static String skillMd(String name) {
        return "---\nname: " + name + "\ndescription: 整包测试技能\n---\n\n技能正文\n";
    }

    private static byte[] zip(Map<String, String> entries) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String> en : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(en.getKey()));
                zos.write(en.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    private static List<String> entryNames(byte[] zipBytes) throws IOException {
        List<String> names = new java.util.ArrayList<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) names.add(entry.getName());
        }
        return names;
    }

    @Test
    @DisplayName("整包导入：保留其它后缀与目录结构，整包文件都落盘")
    void importWholePackageWithOtherSuffixes() throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("SKILL.md", skillMd("whole-package"));
        files.put("references/guide.html", "<p>guide</p>");
        files.put("scripts/run.mjs", "console.log(1)");
        files.put("scripts/run.sh", "echo 1");
        files.put("CHANGELOG.md", "v1");

        SkillDtos.ImportResult result = packageService.importZip(zip(files), false, "u1");
        assertEquals("created", result.getAction());
        assertEquals("whole-package", result.getName());

        Path dir = user.resolve("whole-package");
        assertTrue(Files.exists(dir.resolve("references/guide.html")));
        assertTrue(Files.exists(dir.resolve("scripts/run.mjs")));
        assertTrue(Files.exists(dir.resolve("CHANGELOG.md")));
        SkillDtos.SkillView view = service.get("whole-package", "u1", false);
        assertTrue(view.getResources().containsKey("references/guide.html"));
        assertTrue(view.getResources().containsKey("scripts/run.mjs"));
    }

    @Test
    @DisplayName("整包导入：兼容压缩包只包一层目录")
    void importSingleWrapperDir() throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("my-skill/SKILL.md", skillMd("wrapped-skill"));
        files.put("my-skill/references/a.md", "参考");
        SkillDtos.ImportResult result = packageService.importZip(zip(files), false, "u1");
        assertEquals("wrapped-skill", result.getName());
        assertTrue(Files.exists(user.resolve("wrapped-skill/references/a.md")));
    }

    @Test
    @DisplayName("同名默认 409，overwrite=true 才覆盖")
    void overwriteSemantics() throws IOException {
        packageService.importZip(zip(Map.of("SKILL.md", skillMd("dup-skill"),
                "references/a.md", "旧")), false, "u1");
        BusinessException e = assertThrows(BusinessException.class,
                () -> packageService.importZip(zip(Map.of("SKILL.md", skillMd("dup-skill"),
                        "references/a.md", "新")), false, "u1"));
        assertEquals(409, e.getCode());

        SkillDtos.ImportResult result = packageService.importZip(zip(Map.of("SKILL.md", skillMd("dup-skill"),
                "references/a.md", "新")), true, "u1");
        assertEquals("overwritten", result.getAction());
        assertEquals("新", service.get("dup-skill", "u1", false).getResources().get("references/a.md"));
    }

    @Test
    @DisplayName("解压路径穿越被拒绝")
    void zipSlipRejected() throws IOException {
        BusinessException e = assertThrows(BusinessException.class,
                () -> packageService.importZip(zip(Map.of("SKILL.md", skillMd("evil-skill"),
                        "../escape.md", "bad")), false, "u1"));
        assertEquals(400, e.getCode());
        assertTrue(!Files.exists(temp.resolve("escape.md")));
    }

    @Test
    @DisplayName("导出整包 zip 可再次导入，内容等价")
    void exportRoundTrip() throws IOException {
        packageService.importZip(zip(Map.of(
                "SKILL.md", skillMd("round-trip"),
                "references/a.md", "参考内容",
                "scripts/run.mjs", "console.log(1)")), false, "u1");

        byte[] exported = packageService.exportZip("round-trip", "u1", false);
        List<String> names = entryNames(exported);
        assertTrue(names.contains("SKILL.md"));
        assertTrue(names.contains("references/a.md"));
        assertTrue(names.contains("scripts/run.mjs"));

        service.delete("round-trip", "u1", false);
        SkillDtos.ImportResult result = packageService.importZip(exported, false, "u1");
        assertEquals("created", result.getAction());
        assertEquals("参考内容", service.get("round-trip", "u1", false).getResources().get("references/a.md"));
    }

    @Test
    @DisplayName("zip 条目以点/空格结尾的路径段被拒绝，防 Win32 截断穿越")
    void trailingDotOrSpaceEntryRejected() throws IOException {
        for (String bad : List.of("dir/.. /evil.md", "dir./evil.md", "dir /evil.md", "dir/.. /")) {
            BusinessException e = assertThrows(BusinessException.class,
                    () -> SkillPackageService.normalizeEntryName(bad), bad);
            assertEquals(400, e.getCode());
        }
        assertEquals("my-skill/SKILL.md", SkillPackageService.normalizeEntryName("my-skill/SKILL.md"));

        BusinessException zipe = assertThrows(BusinessException.class, () -> packageService.importZip(
                zip(Map.of("SKILL.md", skillMd("space-evil"), "references/.. /escape.md", "bad")), false, "u1"));
        assertEquals(400, zipe.getCode());
        assertTrue(!Files.exists(user.resolve("space-evil")));
    }

    @Test
    @DisplayName("覆盖导入原子替换：清理旧多余文件；校验失败的导入不丢原技能")
    void overwriteAtomicAndFailureKeepsOriginal() throws IOException {
        packageService.importZip(zip(Map.of("SKILL.md", skillMd("atomic-skill"),
                "references/old.md", "旧参考")), false, "u1");
        // 非法整包覆盖：frontmatter 缺 description，原目录不变
        byte[] badZip = zip(Map.of("SKILL.md", "---\nname: atomic-skill\n---\n\n新正文\n", "references/new.md", "新"));
        assertThrows(BusinessException.class, () -> packageService.importZip(badZip, true, "u1"));
        assertTrue(Files.exists(user.resolve("atomic-skill/references/old.md")));
        assertEquals("整包测试技能", service.get("atomic-skill", "u1", false).getDescription());

        // 合法 overwrite：整体替换，旧的 old.md 不残留
        SkillDtos.ImportResult ok = packageService.importZip(zip(Map.of("SKILL.md", skillMd("atomic-skill"),
                "references/new.md", "新")), true, "u1");
        assertEquals("overwritten", ok.getAction());
        assertFalse(Files.exists(user.resolve("atomic-skill/references/old.md")));
        assertEquals("新", service.get("atomic-skill", "u1", false).getResources().get("references/new.md"));
        // 同级不残留临时/备份目录
        try (var s = Files.list(user)) {
            assertTrue(s.noneMatch(p -> p.getFileName().toString().startsWith(".skill-import-")));
        }
    }

    @Test
    @DisplayName("市场骨架导入标记 instructionsPending=true，补全 update 后变 false")
    void skeletonPendingLifecycle() {
        SkillDtos.SkillPackage pkg = new SkillDtos.SkillPackage();
        pkg.setName("skeleton-skill");
        pkg.setDescription("骨架简介");
        pkg.setCategoryId("cat-x");
        pkg.setSourceRef("skillhub:demo/skeleton-skill");
        pkg.setInstructions("# skeleton-skill\n\n> ⚠️ **正文待补全**: 本技能由技能市场引入，内容是待替换的骨架。\n");
        SkillDtos.ImportRequest req = new SkillDtos.ImportRequest();
        req.setSkill(pkg);
        packageService.importPackage(req, "u1", false);

        SkillDtos.SkillItem item = service.list(true).items().stream()
                .filter(i -> i.name().equals("skeleton-skill")).findFirst().orElseThrow();
        assertTrue(item.instructionsPending());
        assertEquals("cat-x", item.categoryId());
        assertTrue(service.get("skeleton-skill", "u1", false).isInstructionsPending());

        SkillDtos.SaveSkillRequest fill = new SkillDtos.SaveSkillRequest();
        fill.setInstructions("这里是补全后的真实技能正文");
        fill.setDescription("骨架简介");
        service.update("skeleton-skill", fill, "u1", false);
        assertFalse(service.get("skeleton-skill", "u1", false).isInstructionsPending());
        SkillDtos.SkillItem after = service.list(true).items().stream()
                .filter(i -> i.name().equals("skeleton-skill")).findFirst().orElseThrow();
        assertTrue(!after.instructionsPending());
    }

    @Test
    @DisplayName("导出跳过符号链接文件；解压后总字节超上限拒绝导出")
    void exportSkipsSymlinkAndCapsTotalBytes() throws IOException {
        packageService.importZip(zip(Map.of("SKILL.md", skillMd("export-safe"),
                "references/a.md", "内容内容")), false, "u1");
        Path secret = Files.writeString(temp.resolve("secret.txt"), "TOP-SECRET", StandardCharsets.UTF_8);
        Path link = user.resolve("export-safe/references/link.md");
        try {
            Files.createSymbolicLink(link, secret);
        } catch (Exception e) {
            // 无软链权限则只测体积上限
        }
        byte[] exported = packageService.exportZip("export-safe", "u1", false);
        if (Files.isSymbolicLink(link)) {
            assertTrue(!entryNames(exported).contains("references/link.md"));
        }

        props.setMaxPackageTotalBytes(5);
        BusinessException e = assertThrows(BusinessException.class,
                () -> packageService.exportZip("export-safe", "u1", false));
        assertEquals(400, e.getCode());
    }
}
