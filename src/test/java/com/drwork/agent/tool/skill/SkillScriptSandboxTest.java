package com.drwork.agent.tool.skill;

import com.drwork.agent.config.ToolsProperties;
import com.drwork.agent.skill.SkillProperties;
import com.drwork.agent.tool.sandbox.OpenSandboxService;
import com.drwork.agent.workspace.WorkspaceProperties;
import com.drwork.agent.workspace.sandbox.SandboxSessionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * SkillScriptSandbox 结果透传单测：timedOut / ok / exitCode 必须如实来自沙箱执行结果。
 */
class SkillScriptSandboxTest {

    private final OpenSandboxService sandboxService = Mockito.mock(OpenSandboxService.class);
    private final ToolsProperties toolsProperties = new ToolsProperties();

    private SkillScriptSandbox newSandbox() {
        toolsProperties.getSandbox().setEnabled(true);
        return new SkillScriptSandbox(sandboxService, toolsProperties, new SkillProperties(),
                new WorkspaceProperties(), Mockito.mock(SandboxSessionFactory.class));
    }

    @Test
    @DisplayName("一次性容器超时：timedOut 透传为 true，ok=false，缺省 exitCode 归一化为 -1")
    void isolatedTimeoutPropagated() {
        when(sandboxService.executeSkill(any(), anyString(), any(), any(), any(), anyInt()))
                .thenReturn(new OpenSandboxService.SandboxExecResult("partial", null, 60005L,
                        false, false, true, null));

        SkillScriptSandbox.ScriptResult r = newSandbox().executeIsolated(
                Map.of("scripts/run.py", "print(1)"), "scripts/run.py", List.of("python3"), List.of(), 60);

        assertTrue(r.timedOut());
        assertFalse(r.ok());
        assertEquals(-1, r.exitCode());
        assertEquals("partial", r.output());
    }

    @Test
    @DisplayName("一次性容器正常结束：timedOut=false，ok 与 exitCode 透传")
    void isolatedSuccessPropagated() {
        when(sandboxService.executeSkill(any(), anyString(), any(), any(), any(), anyInt()))
                .thenReturn(new OpenSandboxService.SandboxExecResult("done", 0, 120L,
                        true, false, false, null));

        SkillScriptSandbox.ScriptResult r = newSandbox().executeIsolated(
                Map.of("scripts/run.py", "print(1)"), "scripts/run.py", List.of("python3"), List.of(), 60);

        assertFalse(r.timedOut());
        assertTrue(r.ok());
        assertEquals(0, r.exitCode());
        assertEquals("done", r.output());
    }
}
