package com.drwork.agent.tool.skill;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.config.ToolsProperties;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.skill.SkillProperties;
import com.drwork.agent.skill.SkillService;
import com.drwork.agent.workspace.ExecApprovalGate;
import com.drwork.agent.workspace.ExecApprovalHolder;
import com.drwork.agent.workspace.WorkspaceAccess;
import com.drwork.agent.workspace.WorkspaceContextHolder;
import com.drwork.agent.workspace.WorkspaceContextResolver;
import com.drwork.agent.workspace.WorkspacePathResolver;
import com.drwork.agent.workspace.WorkspaceProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SkillRunTool 安全闸与 OS 隔离执行单元测试 (V4.1)。
 */
class SkillRunToolTest {

    @TempDir
    Path temp;

    private SkillService skillService;
    private SkillScriptSandbox scriptSandbox;
    private ToolsProperties toolsProperties;
    private WorkspaceContextResolver contextResolver;
    private WorkspaceProperties workspaceProperties;
    private WorkspacePathResolver pathResolver;
    private SkillRunTool tool;

    @BeforeEach
    void setUp() {
        skillService = Mockito.mock(SkillService.class);
        scriptSandbox = Mockito.mock(SkillScriptSandbox.class);
        contextResolver = Mockito.mock(WorkspaceContextResolver.class);
        pathResolver = Mockito.mock(WorkspacePathResolver.class);
        workspaceProperties = new WorkspaceProperties();
        workspaceProperties.getExec().setEnabled(true);
        toolsProperties = new ToolsProperties();
        toolsProperties.getSandbox().setEnabled(true);
        AuditService auditService = Mockito.mock(AuditService.class);

        when(contextResolver.currentOrNull()).thenReturn(null);
        when(skillService.normalizeScriptPath(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(skillService.loadScript(anyString(), anyString())).thenReturn("print(1)");
        when(skillService.resourcesOf(anyString())).thenReturn(Map.of("scripts/run.py", "print(1)"));

        tool = new SkillRunTool(skillService, new SkillProperties(), toolsProperties, scriptSandbox,
                auditService, contextResolver, workspaceProperties, pathResolver);
    }

    @AfterEach
    void tearDown() {
        ExecApprovalHolder.clear();
        WorkspaceContextHolder.clear();
    }

    @Test
    @DisplayName("无空间 + 沙箱未启用时拒绝执行")
    void sandboxDisabled() {
        toolsProperties.getSandbox().setEnabled(false);
        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        assertEquals("代码执行沙箱未启用", out);
        verify(scriptSandbox, never()).executeIsolated(any(), anyString(), anyList(), anyList(), anyInt());
    }

    @Test
    @DisplayName("无空间：命中 CodeGuard 静态审查时拒绝且不调用沙箱")
    void codeGuardRejects() {
        when(skillService.loadScript(any(), any())).thenReturn("import os\nos.system('ls')\n");
        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        assertTrue(out.contains("安全策略拒绝"));
        verify(scriptSandbox, never()).executeIsolated(any(), anyString(), anyList(), anyList(), anyInt());
    }

    @Test
    @DisplayName("无空间：合法脚本在一次性隔离容器执行，参数按解释器 argv 传入")
    void isolatedHappyPath() {
        when(skillService.loadScript(eq("s"), eq("scripts/run.py"))).thenReturn("print('hi')");
        when(scriptSandbox.executeIsolated(any(), eq("scripts/run.py"), eq(List.of("python3", "-B")),
                eq(List.of("a", "b")), anyInt()))
                .thenReturn(new SkillScriptSandbox.ScriptResult("hi\n", 0, false, 12, true, null));

        String out = tool.execute(Map.of(
                "name", "s", "script", "scripts/run.py", "args", List.of("a", "b")));
        assertTrue(out.contains("hi"), out);
        verify(scriptSandbox).executeIsolated(Map.of("scripts/run.py", "print(1)"),
                "scripts/run.py", List.of("python3", "-B"), List.of("a", "b"), 60);
    }

    @Test
    @DisplayName("非 Python 后缀（如 .mjs）按配置解释器执行")
    void nonPythonSuffixUsesInterpreter() {
        when(skillService.normalizeScriptPath("scripts/run.mjs")).thenReturn("scripts/run.mjs");
        when(skillService.loadScript(eq("s"), eq("scripts/run.mjs"))).thenReturn("console.log(1)");
        when(scriptSandbox.executeIsolated(any(), eq("scripts/run.mjs"), eq(List.of("node")), anyList(), anyInt()))
                .thenReturn(new SkillScriptSandbox.ScriptResult("1\n", 0, false, 8, true, null));

        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.mjs"));
        assertTrue(out.contains("1"), out);
        verify(scriptSandbox).executeIsolated(any(), eq("scripts/run.mjs"), eq(List.of("node")), anyList(), anyInt());
    }

    @Test
    @DisplayName("未配置解释器的后缀明确拒绝且不执行")
    void unsupportedSuffixRejected() {
        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.txt"));
        assertTrue(out.contains("不支持的脚本后缀"), out);
        verify(scriptSandbox, never()).executeIsolated(any(), anyString(), anyList(), anyList(), anyInt());
    }

    @Test
    @DisplayName("参数过多被拒绝")
    void tooManyArgs() {
        List<String> args = new java.util.ArrayList<>();
        for (int i = 0; i < 21; i++) args.add("x");
        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py", "args", args));
        assertTrue(out.contains("args"));
        verify(scriptSandbox, never()).executeIsolated(any(), anyString(), anyList(), anyList(), anyInt());
    }

    @Test
    @DisplayName("绑定空间：脚本落空间临时目录，经隔离容器执行并清理临时目录")
    void workspaceModeRunsInIsolatedContainer() throws Exception {
        WorkspaceEntity ws = workspaceEntity(false);
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();
        when(pathResolver.resolve(eq(ws), anyString(), any()))
                .thenAnswer(inv -> temp.resolve((String) inv.getArgument(1)));
        when(skillService.loadScript(eq("s"), eq("scripts/run.py"))).thenReturn("print('hi')");
        when(skillService.resourcesOf("s")).thenReturn(Map.of("scripts/run.py", "print('hi')"));
        when(scriptSandbox.executeInWorkspace(eq(temp), startsWith("'python3' '-B' '.drworkl/skill-run/s/"), anyInt()))
                .thenReturn(new SkillScriptSandbox.ScriptResult("hi\n", 0, false, 5, true, null));

        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py", "args", List.of("a")));
        assertTrue(out.contains("hi"), out);
        verify(scriptSandbox).executeInWorkspace(eq(temp),
                startsWith("'python3' '-B' '.drworkl/skill-run/s/"), anyInt());
        try (var paths = Files.walk(temp)) {
            assertFalse(paths.anyMatch(p -> p.getFileName() != null
                    && "__runner__.py".equals(p.getFileName().toString())));
        }
    }

    @Test
    @DisplayName("绑定空间：审批门开启且未批准时返回待确认、不执行")
    void workspaceModeNeedsApproval() {
        WorkspaceEntity ws = workspaceEntity(true);
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();
        when(pathResolver.resolve(eq(ws), anyString(), any()))
                .thenAnswer(inv -> temp.resolve((String) inv.getArgument(1)));
        when(skillService.loadScript(eq("s"), eq("scripts/run.py"))).thenReturn("print('hi')");
        when(skillService.resourcesOf("s")).thenReturn(Map.of("scripts/run.py", "print('hi')"));
        ExecApprovalHolder.set(Set.of(), Set.of());

        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        assertTrue(out.startsWith("[[EXEC-APPROVAL-NEEDED]]"), out);
        verify(scriptSandbox, never()).executeInWorkspace(any(), anyString(), anyInt());
    }

    @Test
    @DisplayName("绑定空间：只读档拒绝执行脚本")
    void workspaceReadOnlyRejected() {
        WorkspaceEntity ws = workspaceEntity(false);
        ws.setAccessLevel(WorkspaceAccess.READ);
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();

        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        assertTrue(out.contains("可写档"), out);
        verify(scriptSandbox, never()).executeInWorkspace(any(), anyString(), anyInt());
    }

    @Test
    @DisplayName("绑定空间：隔离容器不可用时直接失败，不回退宿主")
    void workspaceContainerUnavailable() {
        WorkspaceEntity ws = workspaceEntity(false);
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();
        when(pathResolver.resolve(eq(ws), anyString(), any()))
                .thenAnswer(inv -> temp.resolve((String) inv.getArgument(1)));
        when(skillService.loadScript(eq("s"), eq("scripts/run.py"))).thenReturn("print('hi')");
        when(skillService.resourcesOf("s")).thenReturn(Map.of("scripts/run.py", "print('hi')"));
        when(scriptSandbox.executeInWorkspace(any(), anyString(), anyInt()))
                .thenReturn(SkillScriptSandbox.ScriptResult.failure("容器后端不可用"));

        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        assertTrue(out.contains("隔离容器") || out.contains("容器后端不可用"), out);
    }

    @Test
    @DisplayName("审批凭证一次性消费：首次批准后执行一次，同凭证再次调用被拒绝重放")
    void workspaceApprovalTokenConsumedOnce() {
        WorkspaceEntity ws = workspaceEntity(true);
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();
        when(pathResolver.resolve(eq(ws), anyString(), any()))
                .thenAnswer(inv -> temp.resolve((String) inv.getArgument(1)));
        when(scriptSandbox.executeInWorkspace(eq(temp), anyString(), anyInt()))
                .thenReturn(new SkillScriptSandbox.ScriptResult("hi\n", 0, false, 5, true, null));

        String first = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        Map<String, Object> payload = ExecApprovalGate.parsePending(first);
        assertTrue(payload != null && payload.get("hash") != null, first);
        String token = String.valueOf(payload.get("hash"));

        Set<String> approved = new HashSet<>(Set.of(token));
        ExecApprovalHolder.set(approved, Set.of());

        String second = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        assertTrue(second.contains("hi"), second);
        assertEquals(0, approved.size(), "批准后凭证必须被消费移除");

        String third = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        assertTrue(third.startsWith("[[EXEC-APPROVAL-NEEDED]]"), "同一凭证不能执行第二次: " + third);
        verify(scriptSandbox, org.mockito.Mockito.times(1))
                .executeInWorkspace(eq(temp), anyString(), anyInt());
    }

    @Test
    @DisplayName("空间模式：命中部署方黑名单不执行")
    void workspaceDenyPatternRejects() {
        workspaceProperties.getExec().setDenyPatterns(List.of("blocked-token"));
        WorkspaceEntity ws = workspaceEntity(false);
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();
        when(pathResolver.resolve(eq(ws), anyString(), any()))
                .thenAnswer(inv -> temp.resolve((String) inv.getArgument(1)));

        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py",
                "args", List.of("blocked-token")));
        assertTrue(out.contains("黑名单") || out.contains("拒绝"), out);
        verify(scriptSandbox, never()).executeInWorkspace(any(), anyString(), anyInt());
    }

    @Test
    @DisplayName("空间模式：内建破坏性命令守卫拦截且不执行")
    void workspaceBuiltinGuardRejects() {
        WorkspaceEntity ws = workspaceEntity(false);
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();
        when(pathResolver.resolve(eq(ws), anyString(), any()))
                .thenAnswer(inv -> temp.resolve((String) inv.getArgument(1)));

        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py",
                "args", List.of("x;shutdown")));
        assertTrue(out.contains("安全策略拒绝"), out);
        verify(scriptSandbox, never()).executeInWorkspace(any(), anyString(), anyInt());
    }

    @Test
    @DisplayName("空间模式：命令总长度超过 maxCommandChars 直接报错且不执行")
    void workspaceCommandLengthCap() {
        workspaceProperties.getExec().setMaxCommandChars(40);
        WorkspaceEntity ws = workspaceEntity(false);
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();
        when(pathResolver.resolve(eq(ws), anyString(), any()))
                .thenAnswer(inv -> temp.resolve((String) inv.getArgument(1)));

        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        assertTrue(out.contains("命令过长"), out);
        verify(scriptSandbox, never()).executeInWorkspace(any(), anyString(), anyInt());
    }

    @Test
    @DisplayName("空间模式：脚本超时按 maxTimeoutSeconds 封顶并在结果文案体现生效值")
    void workspaceTimeoutCapped() {
        workspaceProperties.getExec().setMaxTimeoutSeconds(10);
        WorkspaceEntity ws = workspaceEntity(false);
        Mockito.doReturn(ws).when(contextResolver).currentOrNull();
        when(pathResolver.resolve(eq(ws), anyString(), any()))
                .thenAnswer(inv -> temp.resolve((String) inv.getArgument(1)));
        when(scriptSandbox.executeInWorkspace(eq(temp), anyString(), eq(10)))
                .thenReturn(new SkillScriptSandbox.ScriptResult("partial", -1, true, 10000, false, null));

        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        assertTrue(out.contains("超时(10 秒)"), out);
        verify(scriptSandbox).executeInWorkspace(eq(temp), anyString(), eq(10));
    }

    @Test
    @DisplayName("无空间一次性容器：Plan 模式下拒绝执行脚本")
    void isolatedPlanModeRejected() {
        WorkspaceContextHolder.set("u1", "s1", true);
        String out = tool.execute(Map.of("name", "s", "script", "scripts/run.py"));
        assertTrue(out.contains("计划模式"), out);
        verify(scriptSandbox, never()).executeIsolated(any(), anyString(), anyList(), anyList(), anyInt());
    }

    private WorkspaceEntity workspaceEntity(boolean requireApproval) {
        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setRootPath(temp.toString());
        ws.setAccessLevel(WorkspaceAccess.WRITE);
        ws.setExecEnabled(true);
        ws.setExecRequireApproval(requireApproval);
        workspaceProperties.getExec().setRequireApproval(requireApproval);
        return ws;
    }
}
