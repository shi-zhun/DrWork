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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * SkillService 文件生命周期单元测试 (V4.1 重构)。
 */
class SkillServiceTest {

    @TempDir
    Path temp;

    private Path builtin;
    private Path user;
    private Path workspaceRoot;
    private SkillProperties props;
    private SkillDiscovery discovery;
    private SkillService service;
    private String originalHome;

    @BeforeEach
    void setUp() throws IOException {
        builtin = Files.createDirectories(temp.resolve("builtin"));
        user = Files.createDirectories(temp.resolve("user"));
        workspaceRoot = Files.createDirectories(temp.resolve("workspace"));
        props = new SkillProperties();
        props.setBuiltinDir(builtin.toString());
        props.setUserRelDir("");
        originalHome = System.getProperty("user.home");
        System.setProperty("user.home", user.toString());

        WorkspacePathResolver pathResolver = Mockito.mock(WorkspacePathResolver.class);
        WorkspaceContextResolver contextResolver = Mockito.mock(WorkspaceContextResolver.class);
        WorkspaceEntity ws = new WorkspaceEntity();
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();
        when(pathResolver.resolve(any(), anyString(), any()))
                .thenAnswer(inv -> workspaceRoot.resolve((String) inv.getArgument(1)));

        ToolRegistry registry = Mockito.mock(ToolRegistry.class);
        discovery = new SkillDiscovery(props, pathResolver, contextResolver, registry);
        service = new SkillService(props, discovery, registry);
    }

    @AfterEach
    void tearDown() {
        if (originalHome != null) System.setProperty("user.home", originalHome);
    }

    private static SkillDtos.SaveSkillRequest req(String name, String desc, String instructions) {
        SkillDtos.SaveSkillRequest r = new SkillDtos.SaveSkillRequest();
        r.setName(name);
        r.setDescription(desc);
        r.setInstructions(instructions);
        return r;
    }

    @Test
    @DisplayName("创建技能默认写到用户级目录，详情能读回正文")
    void createAndGet() {
        SkillDtos.SkillView view = service.create(req("contract-review", "合同审查", "逐条核对条款"), "u1");
        assertEquals("contract-review", view.getName());
        assertTrue(Files.exists(user.resolve("contract-review/SKILL.md")));
        assertFalse(Files.exists(workspaceRoot.resolve(".drworkl/skills/contract-review/SKILL.md")));
        assertEquals("逐条核对条款", service.get("contract-review", "u1", false).getInstructions().strip());
    }

    @Test
    @DisplayName("同名创建 409；更新保留停用状态")
    void duplicateAndUpdate() {
        service.create(req("contract-review", "描述", "正文"), "u1");
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.create(req("contract-review", "描述", "正文"), "u1"));
        assertEquals(409, e.getCode());

        service.setEnabled("contract-review", false, "u1", false);
        assertFalse(service.get("contract-review", "u1", false).isEnabled());
        SkillDtos.SaveSkillRequest update = req("contract-review", "新描述", "新正文");
        service.update("contract-review", update, "u1", false);
        assertFalse(service.get("contract-review", "u1", false).isEnabled()); // 停用状态保留
        assertEquals("新正文", service.get("contract-review", "u1", false).getInstructions().strip());
    }

    @Test
    @DisplayName("内置技能不可改不可删")
    void builtinImmutable() throws IOException {
        Path dir = Files.createDirectories(builtin.resolve("builtin-skill"));
        Files.writeString(dir.resolve("SKILL.md"),
                "---\nname: builtin-skill\ndescription: 内置\n---\n\n内置正文\n", StandardCharsets.UTF_8);
        discovery.list(true);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.delete("builtin-skill", "u1", true));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("内置"));
        assertTrue(Files.exists(dir.resolve("SKILL.md")));
    }

    @Test
    @DisplayName("依赖工具缺失告警不阻断")
    void missingToolsWarnOnly() {
        SkillDtos.SaveSkillRequest r = req("with-tool", "描述", "正文");
        r.setRequiredTools(List.of("not-registered-tool"));
        SkillDtos.SkillView view = service.create(r, "u1");
        assertEquals(List.of("not-registered-tool"), view.getMissingTools());
    }

    @Test
    @DisplayName("导入导出中文无损往返")
    void chineseRoundTrip() {
        SkillDtos.SaveSkillRequest r = req("chinese-skill", "中文描述", "第一步：读全文。\n第二步：标记风险。");
        r.setResources(Map.of("references/clause.md", "条款内容"));
        service.create(r, "u1");
        SkillDtos.SkillView view = service.get("chinese-skill", "u1", false);
        assertTrue(view.getInstructions().contains("第一步：读全文"));
        assertEquals("条款内容", view.getResources().get("references/clause.md"));
        assertEquals(List.of("references/clause.md"), view.getResourcePaths());
    }

    @Test
    @DisplayName("loadContent 加载正文与资源，缺失名返回可读提示")
    void loadContent() {
        service.create(req("load-skill", "描述", "技能正文"), "u1");
        assertTrue(service.loadContent("u1", "load-skill", null).contains("技能正文"));
        assertTrue(service.loadContent("u1", "not-exist", null).contains("未找到可用技能"));
    }

    @Test
    @DisplayName("旧 schema 导入直接拒绝")
    void legacySchemaRejected() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> SkillFormat.rejectLegacySchema("dcdr-skill/v1"));
        assertEquals(400, e.getCode());
    }

    @Test
    @DisplayName("loadScript 读取 scripts/ 下脚本原文；路径与停用校验")
    void loadScript() {
        SkillDtos.SaveSkillRequest r = req("with-script", "含脚本", "正文");
        r.setResources(Map.of("scripts/run.py", "print('hi')"));
        service.create(r, "u1");

        assertEquals("print('hi')", service.loadScript("with-script", "scripts/run.py"));
        // 非 scripts/ 路径被拒绝
        BusinessException e1 = assertThrows(BusinessException.class,
                () -> service.loadScript("with-script", "scripts/../secret.py"));
        assertEquals(400, e1.getCode());
        // 停用后拒绝执行脚本
        service.setEnabled("with-script", false, "u1", false);
        assertThrows(BusinessException.class, () -> service.loadScript("with-script", "scripts/run.py"));
    }

    @Test
    @DisplayName("创建前完整校验：非法资源路径/空正文/超限均不留脏目录，修复后重试不撞 409")
    void createValidationBeforeWriteNoDirtyDir() {
        SkillDtos.SaveSkillRequest badPath = req("no-dirty", "描述", "正文");
        badPath.setResources(Map.of("../outside.txt", "evil"));
        BusinessException e1 = assertThrows(BusinessException.class, () -> service.create(badPath, "u1"));
        assertEquals(400, e1.getCode());
        assertFalse(Files.exists(user.resolve("no-dirty")));
        assertFalse(Files.exists(temp.resolve("outside.txt")));

        SkillDtos.SaveSkillRequest emptyBody = req("no-dirty-2", "描述", "   ");
        BusinessException e2 = assertThrows(BusinessException.class, () -> service.create(emptyBody, "u1"));
        assertEquals(400, e2.getCode());
        assertFalse(Files.exists(user.resolve("no-dirty-2")));

        props.setMaxResourceCount(1);
        SkillDtos.SaveSkillRequest tooMany = req("no-dirty", "描述", "正文");
        tooMany.setResources(Map.of("references/a.md", "a", "references/b.md", "b"));
        assertEquals(400, assertThrows(BusinessException.class, () -> service.create(tooMany, "u1")).getCode());
        props.setMaxResourceCount(50);

        // 修复同一 name 后直接创建成功（不撞 409）
        SkillDtos.SkillView ok = service.create(req("no-dirty", "描述", "正文"), "u1");
        assertEquals("no-dirty", ok.getName());
        assertTrue(Files.exists(user.resolve("no-dirty/SKILL.md")));
    }

    @Test
    @DisplayName("创建可与内置同名覆盖内置；用户级数量上限只统计用户目录")
    void createOverridesBuiltinAndUserLimitCountsOnlyUser() throws IOException {
        Path bDir = Files.createDirectories(builtin.resolve("builtin-twin"));
        Files.writeString(bDir.resolve("SKILL.md"),
                "---\nname: builtin-twin\ndescription: 内置\n---\n\n内置正文\n", StandardCharsets.UTF_8);
        props.setMaxSkillsPerUser(1);
        SkillDtos.SkillView created = service.create(req("builtin-twin", "用户描述", "用户正文"), "u1");
        assertEquals("用户描述", created.getDescription());
        assertTrue(Files.exists(bDir.resolve("SKILL.md"))); // 内置原目录未动

        BusinessException limit = assertThrows(BusinessException.class,
                () -> service.create(req("second-user", "描述", "正文"), "u1"));
        assertEquals(400, limit.getCode());
        assertFalse(Files.exists(user.resolve("second-user")));
    }

    @Test
    @DisplayName("update 名称不一致拒绝；name 强制取路径 id；resources 传值清理旧资源、不传保留")
    void updateNameConsistencyAndResourceCleanup() {
        SkillDtos.SaveSkillRequest r = req("res-skill", "描述", "正文");
        r.setResources(Map.of("references/a.md", "A", "references/sub/b.md", "B"));
        service.create(r, "u1");
        assertTrue(Files.exists(user.resolve("res-skill/references/sub/b.md")));

        // 串名拒绝且磁盘不变
        SkillDtos.SaveSkillRequest mismatch = req("other-name", "描述", "新正文");
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.update("res-skill", mismatch, "u1", false));
        assertEquals(400, e.getCode());
        assertEquals("正文", service.get("res-skill", "u1", false).getInstructions());

        // resources == null 保留现有磁盘资源
        service.update("res-skill", req(null, "描述2", "正文2"), "u1", false);
        assertEquals("A", service.get("res-skill", "u1", false).getResources().get("references/a.md"));
        assertEquals("B", service.get("res-skill", "u1", false).getResources().get("references/sub/b.md"));

        // resources 非 null：删除本次未包含的旧资源与空子目录，但保留 SKILL.md
        SkillDtos.SaveSkillRequest replace = req("res-skill", "描述3", "正文3");
        replace.setResources(Map.of("references/a.md", "A2"));
        service.update("res-skill", replace, "u1", false);
        assertFalse(Files.exists(user.resolve("res-skill/references/sub")));
        assertTrue(Files.exists(user.resolve("res-skill/references/a.md")));
        assertEquals("A2", service.get("res-skill", "u1", false).getResources().get("references/a.md"));

        // update 含非法资源 key：原 SKILL.md 与旧资源原样保留（先内存校验后落盘）
        SkillDtos.SaveSkillRequest evil = req("res-skill", "描述4", "正文4");
        evil.setResources(Map.of("references/ok.md", "ok", "../../escape.md", "bad"));
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.update("res-skill", evil, "u1", false)).getCode());
        assertEquals("正文3", service.get("res-skill", "u1", false).getInstructions());
        assertFalse(Files.exists(temp.resolve("escape.md")));
    }

    @Test
    @DisplayName("符号链接技能目录拒绝写入/删除，不写穿外部目录")
    void writableDirRejectsSymlink() throws IOException {
        Path outside = Files.createDirectories(temp.resolve("outside-link"));
        Files.writeString(outside.resolve("SKILL.md"),
                "---\nname: linked-skill\ndescription: 外部\n---\n\n外部正文\n", StandardCharsets.UTF_8);
        Path link = user.resolve("linked-skill");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (Exception e) {
            return; // 无符号链接权限环境跳过
        }
        discovery.invalidate();
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.update("linked-skill", req("linked-skill", "x", "改"), "u1", false)).getCode());
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.delete("linked-skill", "u1", false)).getCode());
        assertEquals("外部正文", Files.readString(outside.resolve("SKILL.md"), StandardCharsets.UTF_8).split("\n\n")[1].trim());
    }
}
