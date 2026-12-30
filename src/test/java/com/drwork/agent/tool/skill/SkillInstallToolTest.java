package com.drwork.agent.tool.skill;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillMarketDtos;
import com.drwork.agent.entity.MessageEntity;
import com.drwork.agent.repository.MessageRepository;
import com.drwork.agent.skill.market.SkillMarketService;
import com.drwork.agent.tool.sandbox.SandboxContextHolder;
import com.drwork.agent.workspace.WorkspaceContextHolder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 对话内技能搜索/安装工具单元测试 (V4.1)：先搜后装、用户新消息确认、一次性确认凭证、冲突与 Plan 闸。
 */
class SkillInstallToolTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private SkillMarketService marketService;
    private AuditService auditService;
    private MessageRepository messageRepository;
    private SkillInstallTool tool;
    private final long[] userSeq = {10L};

    @BeforeEach
    void setUp() {
        marketService = Mockito.mock(SkillMarketService.class);
        auditService = Mockito.mock(AuditService.class);
        messageRepository = Mockito.mock(MessageRepository.class);
        tool = new SkillInstallTool(marketService, auditService, messageRepository);
        Mockito.lenient().when(messageRepository.findFirstBySessionIdAndRoleOrderBySeqDesc("sess-1", "user"))
                .thenAnswer(inv -> {
                    MessageEntity m = new MessageEntity();
                    m.setSeq((int) userSeq[0]);
                    return Optional.of(m);
                });
        SandboxContextHolder.set("u1", "sess-1");
    }

    @AfterEach
    void tearDown() {
        SandboxContextHolder.clear();
        WorkspaceContextHolder.clear();
    }

    private static SkillMarketDtos.MarketSkillView view(String slug, String canonical, String name) {
        SkillMarketDtos.MarketSkillView v = new SkillMarketDtos.MarketSkillView();
        v.setSlug(slug);
        v.setNamespace("ns");
        v.setCanonicalName(canonical);
        v.setName(name);
        v.setSummary("演示技能");
        v.setVersion("1.0.0");
        return v;
    }

    private JsonNode search() throws Exception {
        when(marketService.search(eq("code review"), anyInt(), eq("u1")))
                .thenReturn(List.of(view("demo-skill", "@ns/demo-skill", "Demo Skill")));
        return mapper.readTree(tool.execute(Map.of("action", "search", "keywords", List.of("code review"))));
    }

    private static Map<String, Object> installParams(List<String> names, String confirmToken) {
        Map<String, Object> p = new java.util.LinkedHashMap<>();
        p.put("action", "install");
        p.put("skill_names", names);
        if (confirmToken != null) p.put("confirm_token", confirmToken);
        return p;
    }

    /** 完整走一遍「首次拿 token → 模拟用户新回复 → 携凭证重试」 */
    private JsonNode installConfirmed(List<String> names) throws Exception {
        JsonNode first = mapper.readTree(tool.execute(installParams(names, null)));
        List<String> tokens = new ArrayList<>();
        for (JsonNode item : first.path("results")) {
            if (item.path("confirm_token").asText(null) != null) {
                tokens.add(item.path("confirm_token").asText());
            }
        }
        userSeq[0] += 10L;
        return mapper.readTree(tool.execute(installParams(names, String.join(",", tokens))));
    }

    @Test
    @DisplayName("search 返回候选并缓存；已安装技能被过滤")
    void searchReturnsCandidates() throws Exception {
        JsonNode out = search();
        assertEquals(1, out.path("skills").size());
        assertEquals("@ns/demo-skill", out.path("skills").get(0).path("name").asText());
        assertEquals("Demo Skill", out.path("skills").get(0).path("display_name").asText());
        assertEquals("演示技能", out.path("skills").get(0).path("description").asText());
    }

    @Test
    @DisplayName("install 经用户确认后只安装本会话 search 的 name，并透传 slug/namespace")
    void installFromLatestSearch() throws Exception {
        search();
        when(marketService.isInstalled("demo-skill")).thenReturn(false);
        SkillMarketDtos.InstallResult r = new SkillMarketDtos.InstallResult();
        r.setId("demo-skill");
        r.setName("demo-skill");
        r.setAction("created");
        r.setEnabled(true);
        r.setInstructionsPending(false);
        r.setWarnings(List.of());
        when(marketService.install(any(), eq("u1"))).thenReturn(r);

        JsonNode out = installConfirmed(List.of("@ns/demo-skill"));
        JsonNode item = out.path("results").get(0);
        assertEquals("installed", item.path("status").asText());
        assertEquals("demo-skill", item.path("local_name").asText());
        assertEquals(true, item.path("enabled").asBoolean());

        ArgumentCaptor<SkillMarketDtos.InstallRequest> captor = ArgumentCaptor.forClass(SkillMarketDtos.InstallRequest.class);
        verify(marketService).install(captor.capture(), eq("u1"));
        assertEquals("demo-skill", captor.getValue().getSlug());
        assertEquals("ns", captor.getValue().getNamespace());
        verify(auditService, Mockito.atLeastOnce()).record(eq("skill_install"), eq("session"), eq("sess-1"), any(), eq("u1"));
    }

    @Test
    @DisplayName("同轮 search→install 及模型自连调两次 install 均不落盘")
    void sameTurnDoubleInstallNeverWritesDisk() throws Exception {
        search();
        when(marketService.isInstalled("demo-skill")).thenReturn(false);

        JsonNode first = mapper.readTree(tool.execute(installParams(List.of("@ns/demo-skill"), null)));
        JsonNode firstItem = first.path("results").get(0);
        assertEquals("confirm_required", firstItem.path("status").asText());
        String token = firstItem.path("confirm_token").asText();
        verify(marketService, never()).install(any(), anyString());

        // 模型在同一用户轮次内自己携带凭证再调一次：没有新的用户消息，拒绝且不落盘
        JsonNode second = mapper.readTree(tool.execute(installParams(List.of("@ns/demo-skill"), token)));
        assertEquals("refused", second.path("results").get(0).path("status").asText());
        assertTrue(second.path("results").get(0).path("reason").asText().contains("新的用户消息"));
        verify(marketService, never()).install(any(), anyString());

        // 凭证一次性：用户确认执行一次后，再用同一 token 调用不会重复落盘
        when(marketService.install(any(), eq("u1"))).thenReturn(new SkillMarketDtos.InstallResult());
        userSeq[0] += 10L;
        JsonNode third = mapper.readTree(tool.execute(installParams(List.of("@ns/demo-skill"), token)));
        assertEquals("installed", third.path("results").get(0).path("status").asText());
        verify(marketService, org.mockito.Mockito.times(1)).install(any(), eq("u1"));
    }

    @Test
    @DisplayName("未搜索直接 install：refused，不调用安装")
    void installWithoutSearchRefused() throws Exception {
        JsonNode out = mapper.readTree(tool.execute(installParams(List.of("@ns/demo-skill"), null)));
        JsonNode item = out.path("results").get(0);
        assertEquals("refused", item.path("status").asText());
        assertTrue(item.path("reason").asText().contains("search"));
        verify(marketService, never()).install(any(), anyString());
    }

    @Test
    @DisplayName("已安装技能返回 already_installed，不重复安装")
    void alreadyInstalled() throws Exception {
        search();
        when(marketService.isInstalled("demo-skill")).thenReturn(true);
        JsonNode out = installConfirmed(List.of("@ns/demo-skill"));
        assertEquals("already_installed", out.path("results").get(0).path("status").asText());
        verify(marketService, never()).install(any(), anyString());
    }

    @Test
    @DisplayName("409 且同 slug 已装：already_installed；409 同名冲突但非本来源：conflict")
    void conflict409DistinguishedFromAlreadyInstalled() throws Exception {
        search();
        // 竞态：预检未装，install 撞 409 后复查同 slug 已装
        when(marketService.isInstalled("demo-skill")).thenReturn(false, true);
        when(marketService.install(any(), eq("u1")))
                .thenThrow(new BusinessException(409, "技能已存在: demo-skill", "SKILL_EXISTS"));
        JsonNode sameSource = installConfirmed(List.of("@ns/demo-skill"));
        assertEquals("already_installed", sameSource.path("results").get(0).path("status").asText());

        // 重新搜索后：本地其它技能占了包内 name，但 slug 本身未安装 → conflict
        // 必须先恢复未安装，否则 search() 会把候选过滤掉，install 只会得到 refused
        when(marketService.isInstalled("demo-skill")).thenReturn(false);
        search();
        org.mockito.Mockito.doThrow(new BusinessException(409, "已存在同名技能: inner-name", "SKILL_EXISTS"))
                .when(marketService).install(any(), eq("u1"));
        JsonNode conflict = installConfirmed(List.of("@ns/demo-skill"));
        assertEquals("conflict", conflict.path("results").get(0).path("status").asText());
        assertTrue(conflict.path("results").get(0).path("reason").asText().contains("同名"));
    }

    @Test
    @DisplayName("Plan 模式下 install 拒绝且不写磁盘")
    void planModeBlocksInstall() throws Exception {
        search();
        WorkspaceContextHolder.set("u1", "sess-1", true);
        JsonNode out = mapper.readTree(tool.execute(installParams(List.of("@ns/demo-skill"), null)));
        assertTrue(out.path("error").asText().contains("计划模式"), out.toString());
        verify(marketService, never()).install(any(), anyString());
    }

    @Test
    @DisplayName("同一次调用重复 name：第二项 refused(duplicate)")
    void duplicateNameRefused() throws Exception {
        search();
        when(marketService.isInstalled("demo-skill")).thenReturn(false);
        SkillMarketDtos.InstallResult r = new SkillMarketDtos.InstallResult();
        r.setName("demo-skill");
        r.setAction("created");
        r.setEnabled(true);
        when(marketService.install(any(), eq("u1"))).thenReturn(r);

        JsonNode out = installConfirmed(List.of("@ns/demo-skill", "@ns/demo-skill"));
        assertEquals("installed", out.path("results").get(0).path("status").asText());
        assertEquals("refused", out.path("results").get(1).path("status").asText());
        assertTrue(out.path("results").get(1).path("reason").asText().contains("duplicate"));
    }

    @Test
    @DisplayName("缺少会话上下文：返回 error")
    void missingSession() throws Exception {
        SandboxContextHolder.clear();
        JsonNode out = mapper.readTree(tool.execute(Map.of("action", "search", "keywords", List.of("x"))));
        assertTrue(out.path("error").asText().contains("会话"));
        verify(marketService, never()).search(anyString(), anyInt(), any());
    }
}
