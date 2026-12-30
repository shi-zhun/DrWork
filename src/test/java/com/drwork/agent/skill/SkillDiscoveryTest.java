package com.drwork.agent.skill;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillDtos;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.tool.ToolRegistry;
import com.drwork.agent.workspace.WorkspaceContextHolder;
import com.drwork.agent.workspace.WorkspaceContextResolver;
import com.drwork.agent.workspace.WorkspacePathResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 三级技能发现单元测试 (V4.1 重构)。
 */
class SkillDiscoveryTest {

    @TempDir
    Path temp;

    private Path builtin;
    private Path user;
    private Path workspace;
    private SkillProperties props;
    private WorkspacePathResolver pathResolver;
    private WorkspaceContextResolver contextResolver;
    private ToolRegistry toolRegistry;
    private String originalHome;

    private static final String MD_TEMPLATE = "---\nname: %s\ndescription: %s\n---\n\n正文 %s\n";

    @BeforeEach
    void setUp() throws IOException {
        builtin = Files.createDirectories(temp.resolve("builtin"));
        user = Files.createDirectories(temp.resolve("user"));
        workspace = Files.createDirectories(temp.resolve("workspace"));
        props = new SkillProperties();
        props.setBuiltinDir(builtin.toString());
        props.setUserRelDir("");  // user.home 直接指到 temp/user
        originalHome = System.getProperty("user.home");
        System.setProperty("user.home", user.toString());
        pathResolver = Mockito.mock(WorkspacePathResolver.class);
        contextResolver = Mockito.mock(WorkspaceContextResolver.class);
        toolRegistry = Mockito.mock(ToolRegistry.class);
        // 默认无工作区; 需要工作区的测试单独 stub
        lenient().when(contextResolver.currentOrNull()).thenReturn(null);
    }

    @AfterEach
    void tearDown() {
        WorkspaceContextHolder.clear();
        if (originalHome != null) System.setProperty("user.home", originalHome);
    }

    private SkillDiscovery discovery() {
        return new SkillDiscovery(props, pathResolver, contextResolver, toolRegistry);
    }

    private static void writeSkill(Path root, String name, String description) throws IOException {
        Path dir = Files.createDirectories(root.resolve(name));
        Files.writeString(dir.resolve("SKILL.md"), String.format(MD_TEMPLATE, name, description, name),
                StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("内置级 + 用户级都能扫到，用户级同名覆盖内置级")
    void twoLevelsAndOverride() throws IOException {
        writeSkill(builtin, "contract-review", "内置描述");
        writeSkill(builtin, "builtin-only", "仅内置");
        writeSkill(user, "contract-review", "用户描述");

        SkillDtos.SkillList result = discovery().list(false);
        assertEquals(2, result.items().size());
        SkillDtos.SkillItem merged = result.items().stream()
                .filter(i -> i.name().equals("contract-review")).findFirst().orElseThrow();
        assertEquals("用户描述", merged.description());
        assertEquals(SkillDiscovery.SRC_USER, merged.source());
        assertTrue(merged.editable()); // 用户级可编辑
        SkillDtos.SkillItem only = result.items().stream()
                .filter(i -> i.name().equals("builtin-only")).findFirst().orElseThrow();
        assertEquals(SkillDiscovery.SRC_BUILTIN, only.source());
        assertFalse(only.editable()); // 内置级只读
        assertTrue(result.errors().isEmpty());
    }

    @Test
    @DisplayName("三级合并：工作区级介于用户级与内置级之间")
    void threeLevelPriority() throws IOException {
        WorkspaceEntity ws = new WorkspaceEntity();
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();
        Path wsSkills = Files.createDirectories(workspace.resolve("skills"));
        when(pathResolver.resolve(any(), anyString(), any())).thenReturn(wsSkills);

        writeSkill(builtin, "x-skill", "内置");
        writeSkill(wsSkills, "x-skill", "工作区");
        writeSkill(wsSkills, "ws-only", "仅工作区");
        writeSkill(user, "x-skill", "用户");

        SkillDtos.SkillList result = discovery().list(false);
        assertEquals(2, result.items().size());
        assertEquals("用户", result.items().stream().filter(i -> i.name().equals("x-skill"))
                .findFirst().orElseThrow().description());
        assertEquals(SkillDiscovery.SRC_WORKSPACE, result.items().stream().filter(i -> i.name().equals("ws-only"))
                .findFirst().orElseThrow().source());
    }

    @Test
    @DisplayName("mtime 变化后 TTL 内自动失效；forceReload 立即生效")
    void mtimeInvalidationAndForceReload() throws IOException {
        writeSkill(user, "evolving", "旧描述");
        SkillDiscovery d = discovery();
        assertEquals("旧描述", d.list(false).items().get(0).description());

        // 修改文件 mtime 到未来，确保指纹变化
        Path skillMd = user.resolve("evolving").resolve("SKILL.md");
        Files.writeString(skillMd, String.format(MD_TEMPLATE, "evolving", "新描述", "新"), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(skillMd, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 10_000));

        assertEquals("新描述", d.list(false).items().get(0).description());
        // forceReload 即使缓存有效也重扫
        assertEquals("新描述", d.list(true).items().get(0).description());
    }

    @Test
    @DisplayName("畸形技能进 errors 清单，不影响其他技能")
    void malformedSkillDoesNotBlockOthers() throws IOException {
        writeSkill(user, "good-skill", "正常");
        Path bad = Files.createDirectories(user.resolve("bad-skill"));
        Files.writeString(bad.resolve("SKILL.md"), "name: bad-skill\n正文没有 frontmatter 起止\n", StandardCharsets.UTF_8);

        SkillDtos.SkillList result = discovery().list(false);
        assertEquals(1, result.items().size());
        assertEquals("good-skill", result.items().get(0).name());
        assertEquals(1, result.errors().size());
        assertEquals("bad-skill", result.errors().get(0).path());
    }

    @Test
    @DisplayName("scripts/ 下的 Python 脚本被读入资源（供 skill_run 沙箱执行）")
    void scriptsDirectoryAllowed() throws IOException {
        writeSkill(user, "with-script", "含脚本");
        Path scripts = Files.createDirectories(user.resolve("with-script").resolve("scripts"));
        Files.writeString(scripts.resolve("run.py"), "print(1)", StandardCharsets.UTF_8);

        SkillDtos.SkillList result = discovery().list(false);
        assertEquals(1, result.items().size());
        assertTrue(result.items().get(0).resourcePaths().contains("scripts/run.py"));
        assertTrue(result.errors().isEmpty());
    }

    @Test
    @DisplayName("scripts/ 下其它后缀脚本允许进入技能资源")
    void scriptsOtherSuffixAllowed() throws IOException {
        writeSkill(user, "with-shell", "含 shell 脚本");
        Path scripts = Files.createDirectories(user.resolve("with-shell").resolve("scripts"));
        Files.writeString(scripts.resolve("run.sh"), "echo 1", StandardCharsets.UTF_8);
        Files.writeString(scripts.resolve("run.mjs"), "console.log(1)", StandardCharsets.UTF_8);

        SkillDtos.SkillList result = discovery().list(false);
        assertEquals(1, result.items().size());
        assertTrue(result.errors().isEmpty());
        assertTrue(result.items().get(0).resourcePaths().contains("scripts/run.sh"));
        assertTrue(result.items().get(0).resourcePaths().contains("scripts/run.mjs"));
    }

    @Test
    @DisplayName("二进制资产保留在磁盘但不进文本资源表")
    void binaryAssetSkipped() throws IOException {
        writeSkill(user, "with-binary", "含图片");
        Path assets = Files.createDirectories(user.resolve("with-binary").resolve("assets"));
        Files.write(assets.resolve("logo.png"), new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, (byte) 0xFF});

        SkillDtos.SkillList result = discovery().list(false);
        assertEquals(1, result.items().size());
        assertTrue(result.errors().isEmpty());
        assertFalse(result.items().get(0).resourcePaths().contains("assets/logo.png"));
        assertTrue(Files.exists(assets.resolve("logo.png")));
    }

    @Test
    @DisplayName("随包发布的内置技能目录能被解析（4 个内置技能）")
    void builtinSkillsParse() {
        Path repoBuiltin = Path.of("skills-builtin").toAbsolutePath();
        if (!Files.isDirectory(repoBuiltin)) return; // 测试从其它工作目录启动时跳过
        props.setBuiltinDir(repoBuiltin.toString());
        SkillDtos.SkillList result = discovery().list(true);
        long builtinCount = result.items().stream()
                .filter(i -> SkillDiscovery.SRC_BUILTIN.equals(i.source())).count();
        assertEquals(4, builtinCount);
        assertTrue(result.errors().isEmpty());
        assertTrue(result.items().stream().anyMatch(i -> i.name().equals("contract-review") == false
                && i.displayName().contains("周报")));
    }

    @Test
    @DisplayName("资源路径保留 references/ 前缀")
    void resourcePrefixInItem() throws IOException {
        writeSkill(user, "with-ref", "含参考");
        Path refs = Files.createDirectories(user.resolve("with-ref").resolve("references"));
        Files.writeString(refs.resolve("clause.md"), "条款", StandardCharsets.UTF_8);

        SkillDtos.SkillList result = discovery().list(false);
        assertEquals(List.of("references/clause.md"), result.items().get(0).resourcePaths());
    }

    @Test
    @DisplayName("SkillItem 新增 5 字段填真实值且非 null")
    void skillItemExtendedFieldsPopulated() throws IOException {
        Path dir = Files.createDirectories(user.resolve("rich-skill"));
        Files.writeString(dir.resolve("SKILL.md"),
                "---\nname: rich-skill\ndescription: 完整字段\ncategory: doc\nsource_ref: skillhub:demo\nallowed-tools:\n  - missing-tool\n  - present-tool\n---\n\n正文\n",
                StandardCharsets.UTF_8);
        Mockito.when(toolRegistry.getTool("present-tool")).thenReturn(Mockito.mock(com.drwork.agent.tool.Tool.class));
        Mockito.when(toolRegistry.getTool("missing-tool")).thenReturn(null);

        SkillDtos.SkillItem item = discovery().list(false).items().get(0);
        assertEquals("doc", item.categoryId());
        assertEquals("skillhub:demo", item.sourceRef());
        assertEquals(List.of("missing-tool"), item.missingTools());
        assertFalse(item.instructionsPending());
        assertNotNull(item.updatedAt());
        assertTrue(item.updatedAt().contains("T"));
    }

    @Test
    @DisplayName("按 sessionId 解析工作区并按工作区根分桶隔离缓存与 dirOf")
    void sessionWorkspaceResolutionAndBucketIsolation() throws IOException {
        Path ws1 = Files.createDirectories(temp.resolve("ws1"));
        Path ws2 = Files.createDirectories(temp.resolve("ws2"));
        WorkspaceEntity w1 = new WorkspaceEntity();
        WorkspaceEntity w2 = new WorkspaceEntity();
        // @Data 实体按字段判等: 不给不同 id 时 w1.equals(w2), Mockito 的两次 stub 会互相覆盖
        w1.setId("ws_1");
        w2.setId("ws_2");
        when(contextResolver.resolveForSession("s1")).thenReturn(w1);
        when(contextResolver.resolveForSession("s2")).thenReturn(w2);
        when(pathResolver.resolve(Mockito.eq(w1), anyString(), any())).thenReturn(ws1.resolve("skills"));
        when(pathResolver.resolve(Mockito.eq(w2), anyString(), any())).thenReturn(ws2.resolve("skills"));
        writeSkill(Files.createDirectories(ws1.resolve("skills")), "ws-skill", "工作区1");
        writeSkill(Files.createDirectories(ws2.resolve("skills")), "ws-skill", "工作区2");
        writeSkill(builtin, "builtin-skill", "内置");

        SkillDiscovery d = discovery();
        SkillDtos.SkillList l1 = d.list(false, "s1");
        SkillDtos.SkillList l2 = d.list(false, "s2");
        assertEquals("工作区1", l1.items().stream().filter(i -> i.name().equals("ws-skill")).findFirst().orElseThrow().description());
        assertEquals("工作区2", l2.items().stream().filter(i -> i.name().equals("ws-skill")).findFirst().orElseThrow().description());
        // 无工作区视角不含任何工作区技能
        assertTrue(d.list(false, null).items().stream().noneMatch(i -> i.name().equals("ws-skill")));
        // dirOf 直接按分桶解析，不依赖先 list 的顺序
        assertEquals("ws-skill", d.dirOf("ws-skill", "s1").getFileName().toString());
        assertEquals(ws2.resolve("skills/ws-skill").toRealPath(), d.dirOf("ws-skill", "s2").toRealPath());
    }

    @Test
    @DisplayName("工作区路径越界抛 BusinessException 只跳过工作区级，不拖垮内置与用户级")
    void workspaceEscapeDoesNotBreakOtherLevels() {
        WorkspaceEntity ws = new WorkspaceEntity();
        when(contextResolver.resolveForSession("s-bad")).thenReturn(ws);
        when(pathResolver.resolve(Mockito.eq(ws), anyString(), any()))
                .thenThrow(new BusinessException(403, "路径越界"));
        SkillDiscovery d = discovery();
        SkillDtos.SkillList result = d.list(true, "s-bad");
        assertNotNull(result);
        assertTrue(result.items().stream().noneMatch(i -> SkillDiscovery.SRC_WORKSPACE.equals(i.source())));
    }

    @Test
    @DisplayName("符号链接子目录与链接资源被跳过，根目录自身是软链时正常解析")
    void symlinkSkippedAndSymlinkRootSupported() throws IOException {
        Path outside = Files.createDirectories(temp.resolve("outside"));
        writeSkill(outside, "escaped-skill", "外部技能");
        Path linkDir = user.resolve("linked-skill");
        Path rootLink = temp.resolve("user-root-link");
        try {
            Files.createSymbolicLink(linkDir, outside.resolve("escaped-skill"));
            Files.createSymbolicLink(rootLink, user);
        } catch (Exception e) {
            // Windows 无开发者模式/权限创建符号链接时跳过软链断言
            return;
        }
        writeSkill(user, "normal-skill", "正常");
        SkillDtos.SkillList list = discovery().list(true);
        assertTrue(list.items().stream().anyMatch(i -> i.name().equals("normal-skill")));
        assertTrue(list.items().stream().noneMatch(i -> i.name().equals("escaped-skill")));

        // 根本身是软链：toRealPath 作为规范根，内置技能仍可被扫到
        props.setBuiltinDir(rootLink.toString());
        writeSkill(user, "under-link", "经根软链");
        SkillDtos.SkillList viaLink = discovery().list(true);
        assertTrue(viaLink.items().stream().anyMatch(i -> i.name().equals("under-link")));
    }
}
