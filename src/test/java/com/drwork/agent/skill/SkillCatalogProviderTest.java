package com.drwork.agent.skill;

import com.drwork.agent.config.SystemPromptProperties.PromptFragment;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.tool.ToolRegistry;
import com.drwork.agent.workspace.WorkspaceContextResolver;
import com.drwork.agent.workspace.WorkspacePathResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * SkillCatalogProvider 按 sessionId 注入工作区技能测试。
 */
class SkillCatalogProviderTest {

    @TempDir
    Path temp;

    @AfterEach
    void cleanup() {
        com.drwork.agent.workspace.WorkspaceContextHolder.clear();
    }

    @Test
    void manualWorkspaceSkillInjectedBySessionId() throws IOException {
        Path builtin = Files.createDirectories(temp.resolve("builtin"));
        Path userHome = Files.createDirectories(temp.resolve("home"));
        Path wsSkills = Files.createDirectories(temp.resolve("ws/.drworkl/skills"));
        Path skillDir = Files.createDirectories(wsSkills.resolve("ws-only-skill"));
        Files.writeString(skillDir.resolve("SKILL.md"),
                "---\nname: ws-only-skill\ndescription: 工作区技能\n---\n\n工作区专属步骤 ABC\n",
                StandardCharsets.UTF_8);

        String originalHome = System.getProperty("user.home");
        System.setProperty("user.home", userHome.toString());
        try {
            SkillProperties props = new SkillProperties();
            props.setBuiltinDir(builtin.toString());
            WorkspacePathResolver pathResolver = Mockito.mock(WorkspacePathResolver.class);
            WorkspaceContextResolver contextResolver = Mockito.mock(WorkspaceContextResolver.class);
            WorkspaceEntity ws = new WorkspaceEntity();
            when(contextResolver.resolveForSession("s-1")).thenReturn(ws);
            when(pathResolver.resolve(Mockito.eq(ws), anyString(), Mockito.any())).thenReturn(wsSkills);

            ToolRegistry registry = Mockito.mock(ToolRegistry.class);
            SkillDiscovery discovery = new SkillDiscovery(props, pathResolver, contextResolver, registry);
            SkillService service = new SkillService(props, discovery, registry);
            SkillCatalogProvider provider = new SkillCatalogProvider(service);

            // 三参版本：显式 sessionId 解析工作区，手动指定的工作区技能被判可用并注入正文
            List<PromptFragment> fragments = provider.skillPrompts("u1", "s-1", List.of("ws-only-skill"));
            String manual = fragments.stream()
                    .filter(f -> SkillCatalogProvider.MANUAL_PROMPT_NAME.equals(f.getName()))
                    .map(PromptFragment::getText).findFirst().orElse("");
            assertTrue(manual.contains("工作区专属步骤 ABC"), manual);
            assertFalse(manual.contains("不可用的技能"), manual);

            // 两参旧签名仍可用（无 ThreadLocal 上下文时不含工作区技能，但不报错）
            List<PromptFragment> legacy = provider.skillPrompts("u1", List.of("ws-only-skill"));
            assertFalse(legacy.isEmpty());
        } finally {
            System.setProperty("user.home", originalHome);
        }
    }
}
