package com.drwork.agent.skill.market;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillDtos;
import com.drwork.agent.dto.SkillMarketDtos;
import com.drwork.agent.skill.SkillPackageService;
import com.drwork.agent.skill.SkillProperties;
import com.drwork.agent.skill.SkillService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 技能市场服务单元测试：发现层字段/排序/安全结论回归 + 整包优先与骨架降级引入路径。
 */
class SkillMarketServiceTest {

    /** 与 {@code SkillService} 的 NAME_PATTERN 完全一致 —— 归一化的唯一验收标准 */
    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}[a-z0-9]$");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SkillHubProperties props;
    private SkillHubClient client;
    private SkillService skillService;
    private SkillPackageService packageService;
    private SkillMarketService service;

    @BeforeEach
    void setUp() {
        props = enabledProps();
        client = mock(SkillHubClient.class);
        skillService = emptyLocalSkillService();
        packageService = mock(SkillPackageService.class);
        service = newService(props, client, skillService, packageService);
    }

    private static SkillHubProperties enabledProps() {
        SkillHubProperties p = new SkillHubProperties();
        p.setEnabled(true);
        p.setCacheTtlSeconds(0);
        return p;
    }

    private static SkillService emptyLocalSkillService() {
        SkillService s = mock(SkillService.class);
        when(s.list(false)).thenReturn(new SkillDtos.SkillList(List.of(), List.of()));
        return s;
    }

    private static SkillMarketService newService(SkillHubProperties props, SkillHubClient client,
                                                 SkillService skillService, SkillPackageService pkgSvc) {
        return new SkillMarketService(props, client, skillService, pkgSvc,
                new SkillMarketWholePackageImporter(props, client, skillService, new SkillProperties()));
    }

    private static SkillMarketService service(SkillHubClient client) {
        SkillHubProperties p = enabledProps();
        return newService(p, client, emptyLocalSkillService(), mock(SkillPackageService.class));
    }

    private static JsonNode json(String s) {
        try {
            return MAPPER.readTree(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static SkillHubClient emptyListStub() {
        SkillHubClient client = mock(SkillHubClient.class);
        when(client.list(anyInt(), anyInt(), any(), any(), any(), any()))
                .thenReturn(json("{\"data\":{\"total\":0,\"skills\":[]}}"));
        return client;
    }

    // ===== 1. 标识归一化（恢复 HEAD 测试） =====

    @Test
    @DisplayName("标识归一化: 任意上游标识都能产出合法标识")
    void sanitizeNameAlwaysProducesValidName() {
        List<String> raw = List.of(
                "browser-use", "A.Stock_Market", "browser_use", "ab", "a", "", "---",
                "Excel", "技能", "-foo-", "café", "a--b", "  Trim Me  ", "9-lives", "x".repeat(80));
        for (String r : raw) {
            String name = SkillMarketService.sanitizeName(r);
            assertTrue(NAME_PATTERN.matcher(name).matches(),
                    "sanitizeName(\"" + r + "\") = \"" + name + "\" 不满足技能标识规则");
        }
    }

    @Test
    @DisplayName("标识归一化: 合法标识保持原样, 非法标识按预期改写")
    void sanitizeNameMapsKnownCases() {
        assertEquals("browser-use", SkillMarketService.sanitizeName("browser-use"));
        assertEquals("a-stock-market", SkillMarketService.sanitizeName("A.Stock_Market"));
        assertEquals("browser-use", SkillMarketService.sanitizeName("browser_use"));
        assertEquals("excel", SkillMarketService.sanitizeName("Excel"));
        assertEquals("ab-skill", SkillMarketService.sanitizeName("ab"));
        assertEquals("mkt-skill", SkillMarketService.sanitizeName("技能"));
        assertEquals("mkt-skill", SkillMarketService.sanitizeName("---"));
        assertEquals("a-b", SkillMarketService.sanitizeName("a--b"));
        assertEquals(64, SkillMarketService.sanitizeName("x".repeat(80)).length());
    }

    // ===== 2. 未启用时必须拒绝且不触碰上游 =====

    @Test
    @DisplayName("未启用: 发现层接口直接拒绝(503), 不发起任何外部请求")
    void disabledMarketRejectsWithoutTouchingUpstream() {
        SkillHubClient client = mock(SkillHubClient.class);
        SkillHubProperties props = new SkillHubProperties();
        props.setEnabled(false);
        SkillMarketService svc = new SkillMarketService(props, client, mock(SkillService.class), null, null);

        BusinessException e = assertThrows(BusinessException.class, svc::categories);
        assertEquals(503, e.getCode());
        verifyNoInteractions(client);
    }

    // ===== 3. 字段容错映射 / 排序 / 推荐（恢复 HEAD 测试） =====

    @Test
    @DisplayName("列表映射: 吸收上游字段名差异并保留未知字段为空")
    void listMappingToleratesUpstreamFieldVariance() {
        SkillHubClient client = mock(SkillHubClient.class);
        when(client.list(anyInt(), anyInt(), any(), any(), any(), any())).thenReturn(json("""
                {"code":0,"message":"success","data":{"total":193600,"skills":[
                  {"slug":"browser-use","name":"Browser Use","description_zh":"浏览器自动化",
                   "downloads":124895,"stars":165,"version":"2.0.1","category":"ai-agent",
                   "namespace":{"canonicalName":"@ns/browser-use","handle":"ns"},
                   "subCategories":[{"key":"agent-task-automation","name":"任务自动化"}],
                   "labels":{"requires_api_key":"false"},
                   "upstream_url":"https://clawhub.ai/x/browser-use"}
                ]}}
                """));

        SkillMarketDtos.MarketPage p = service(client).list(0, 12, null, null, "downloads", "u1");

        assertEquals(193600L, p.getTotal());
        assertEquals(1, p.getItems().size());
        SkillMarketDtos.MarketSkillView v = p.getItems().get(0);
        assertEquals("browser-use", v.getSlug());
        assertEquals("浏览器自动化", v.getSummary());
        assertEquals("ns", v.getNamespace());
        assertEquals("@ns/browser-use", v.getCanonicalName());
        assertEquals(List.of("任务自动化"), v.getSubCategories());
        assertEquals("https://clawhub.ai/x/browser-use", v.getSourceUrl());
        assertEquals(124895L, v.getDownloads());
        assertFalse(v.isRequiresApiKey());
        assertFalse(v.isInstalled());
        assertNull(v.getSecurityStatus());
    }

    @Test
    @DisplayName("排序: 已知值映射为上游参数(对外 key 与上游字段名是两套命名)")
    void knownSortMapsToUpstreamParams() {
        SkillHubClient client = emptyListStub();
        SkillMarketService svc = service(client);

        assertEquals("downloads", svc.list(0, 12, null, null, "downloads", "u1").getSort());
        verify(client).list(anyInt(), anyInt(), any(), any(), eq("downloads"), eq("desc"));
        assertEquals("recent", svc.list(0, 12, null, null, "recent", "u1").getSort());
        verify(client).list(anyInt(), anyInt(), any(), any(), eq("updated_at"), eq("desc"));
    }

    @Test
    @DisplayName("排序: 未知值回落推荐, 上游会 400 的字段名绝不透传")
    void unknownSortNeverReachesUpstream() {
        SkillHubClient client = emptyListStub();
        SkillMarketDtos.MarketPage p = service(client).list(0, 12, null, null, "created_at", "u1");

        assertEquals("recommended", p.getSort());
        assertTrue(p.isRecommended());
        verify(client).list(anyInt(), anyInt(), any(), any(), eq("downloads"), eq("desc"));
        verify(client).list(anyInt(), anyInt(), any(), any(), eq("updated_at"), eq("desc"));
        verify(client, never()).list(anyInt(), anyInt(), any(), any(), eq("created_at"), any());
    }

    @Test
    @DisplayName("推荐: 复合评分不只看下载量; total 是候选池大小(池内分页)")
    void recommendedRanksByCompositeScoreWithinPool() {
        long now = System.currentTimeMillis();
        long fiveYearsAgo = now - 5L * 365 * 24 * 3600 * 1000;
        long yesterday = now - 24L * 3600 * 1000;

        SkillHubClient client = mock(SkillHubClient.class);
        when(client.list(anyInt(), anyInt(), any(), any(), eq("downloads"), any())).thenReturn(json("""
                {"data":{"total":2,"skills":[
                  {"slug":"old-huge","downloads":1000000,"stars":0,"installs":0,"updated_at":%d,
                   "namespace":{"canonicalName":"@a/old-huge"}},
                  {"slug":"new-hot","downloads":1,"stars":10000,"installs":10000,"updated_at":%d,
                   "namespace":{"canonicalName":"@b/new-hot"}}
                ]}}
                """.formatted(fiveYearsAgo, yesterday)));
        when(client.list(anyInt(), anyInt(), any(), any(), eq("updated_at"), any()))
                .thenReturn(json("{\"data\":{\"total\":0,\"skills\":[]}}"));
        SkillMarketService svc = service(client);

        SkillMarketDtos.MarketPage p = svc.list(0, 12, null, null, "recommended", "u1");

        assertEquals("recommended", p.getSort());
        assertTrue(p.isRecommended());
        assertEquals(2, p.getTotal(), "推荐模式下 total 应是候选池大小, 而不是全库总数");
        assertEquals("new-hot", p.getItems().get(0).getSlug());
        assertEquals("old-huge", p.getItems().get(1).getSlug());

        SkillMarketDtos.MarketPage p2 = svc.list(1, 1, null, null, "recommended", "u1");
        assertEquals(1, p2.getItems().size());
        assertEquals("old-huge", p2.getItems().get(0).getSlug());
        assertEquals(2, p2.getTotal());
    }

    @Test
    @DisplayName("搜索映射: 兼容 icon_url / publisher 等与列表不同的字段名")
    void searchMappingToleratesAlternateFieldNames() {
        SkillHubClient client = mock(SkillHubClient.class);
        when(client.search(any(), anyInt())).thenReturn(json("""
                {"results":[
                  {"slug":"excel","displayName":"Excel","summary":"表格自动化","category":"office-efficiency",
                   "icon_url":"https://cdn/x.png","source":"enterprise",
                   "publisher":{"name":"昆仑增长","verified":true},
                   "tags":["excel","办公提效"]}
                ]}
                """));

        List<SkillMarketDtos.MarketSkillView> list = service(client).search("excel", 20, "u1");

        assertEquals(1, list.size());
        SkillMarketDtos.MarketSkillView v = list.get(0);
        assertEquals("Excel", v.getName());
        assertEquals("https://cdn/x.png", v.getIconUrl());
        assertEquals("昆仑增长", v.getPublisher());
        assertTrue(v.isPublisherVerified());
        assertEquals(List.of("excel", "办公提效"), v.getTags());
    }

    @Test
    @DisplayName("来源页: 优先上游 GitHub 页, 否则拼可打开的 SkillHub 展示页")
    void sourceUrlPrefersUpstreamThenOpenableSkillhubPage() {
        SkillHubClient client = mock(SkillHubClient.class);
        when(client.list(anyInt(), anyInt(), any(), any(), any(), any())).thenReturn(json("""
                {"data":{"total":2,"skills":[
                  {"slug":"browser-use","name":"Browser Use",
                   "upstream_url":"https://clawhub.ai/ns/browser-use",
                   "homepage":"https://api.skillhub.cn/ns/browser-use",
                   "namespace":{"handle":"ns"}},
                  {"slug":"dev-expert","name":"Dev Expert",
                   "homepage":"https://api.skillhub.cn/indiv-ebandao/dev-expert",
                   "namespace":{"handle":"indiv-ebandao"}}
                ]}}
                """));

        List<SkillMarketDtos.MarketSkillView> items =
                service(client).list(0, 12, null, null, "downloads", "u1").getItems();

        assertEquals("https://clawhub.ai/ns/browser-use", items.get(0).getSourceUrl());
        assertEquals("https://skillhub.cn/skills/indiv-ebandao/dev-expert", items.get(1).getSourceUrl());
    }

    @Test
    @DisplayName("来源页: 详情的 namespace 只挂在 root 上, 也必须能拿到(社区/企业源就靠它)")
    void detailResolvesSourceUrlWhenNamespaceIsOnlyOnRoot() {
        SkillHubClient client = mock(SkillHubClient.class);
        when(client.detail(any(), any())).thenReturn(json("""
                {"slug":"dev-expert",
                 "namespace":{"canonicalName":"@indiv-ebandao/dev-expert","handle":"indiv-ebandao"},
                 "skill":{"slug":"dev-expert","displayName":"Dev Expert","source":"community"}}
                """));
        when(client.versions(any(), any())).thenReturn(json("{\"versions\":[]}"));

        SkillMarketDtos.MarketSkillDetail d = service(client).detail("dev-expert", "indiv-ebandao", "u1");

        assertEquals("indiv-ebandao", d.getNamespace(), "handle 必须能从 root 的 namespace 取到");
        assertEquals("https://skillhub.cn/skills/indiv-ebandao/dev-expert", d.getSourceUrl());
    }

    // ===== 4. 安全结论（恢复 HEAD 测试） =====

    @Test
    @DisplayName("安全结论: 取最需要提醒的那个结论, benign 不能盖掉 queued")
    void detailPicksMostNoteworthySecurityStatus() {
        SkillHubClient client = mock(SkillHubClient.class);
        when(client.detail(any(), any())).thenReturn(json("""
                {"slug":"browser-use",
                 "latestVersion":{"version":"2.0.1","changelog":"同步自上游"},
                 "namespace":{"canonicalName":"@ns/browser-use","handle":"ns"},
                 "securityReports":{
                   "keen":{"status":"benign","statusText":"安全，无风险","reportUrl":"https://a"},
                   "sanbu":{"status":"queued","statusText":"排队中","reportUrl":""}},
                 "skill":{"slug":"browser-use","displayName":"Browser Use","category":"ai-agent"}}
                """));
        when(client.versions(any(), any())).thenReturn(json("""
                {"slug":"browser-use","versions":[
                  {"version":"2.0.1","versionId":43146,"createdAt":1777498869307,"changelog":"c",
                   "securityReports":{"keen":{"status":"benign","statusText":"安全，无风险"}}}]}
                """));

        SkillMarketDtos.MarketSkillDetail d = service(client).detail("browser-use", "ns", "u1");

        assertEquals("queued", d.getSecurityStatus());
        assertEquals("排队中", d.getSecurityStatusText());
        assertEquals(2, d.getSecurityReports().size());
        assertEquals("同步自上游", d.getChangelog());
        assertEquals(1, d.getVersions().size());
        assertEquals("2.0.1", d.getVersions().get(0).getVersion());
    }

    @Test
    @DisplayName("安全结论: 未知结论按最需提醒处理, 不被静默忽略")
    void detailTreatsUnknownSecurityStatusAsNoteworthy() {
        SkillHubClient client = mock(SkillHubClient.class);
        when(client.detail(any(), any())).thenReturn(json("""
                {"slug":"x",
                 "securityReports":{"keen":{"status":"benign"},"new":{"status":"risk","statusText":"存在风险"}},
                 "skill":{"slug":"x","displayName":"X"}}
                """));
        when(client.versions(any(), any())).thenReturn(json("{\"versions\":[]}"));

        SkillMarketDtos.MarketSkillDetail d = service(client).detail("x", null, "u1");

        assertEquals("risk", d.getSecurityStatus());
        assertEquals("存在风险", d.getSecurityStatusText());
    }

    // ===== 5. 引入与整包路径 =====

    @Test
    @DisplayName("引入: 图标地址与血缘随骨架包带入(下载不可用降级骨架)")
    void installCarriesIconUrlIntoPackage() {
        SkillHubClient client = mock(SkillHubClient.class);
        when(client.detail(any(), any())).thenReturn(json("""
                {"slug":"browser-use",
                 "namespace":{"canonicalName":"@ns/browser-use","handle":"ns"},
                 "skill":{"slug":"browser-use","displayName":"Browser Use","category":"ai-agent",
                          "iconUrl":"https://cdn.example.com/icon.png",
                          "upstream_url":"https://clawhub.ai/x/browser-use"}}
                """));
        when(client.versions(any(), any())).thenReturn(json("{\"versions\":[]}"));
        // client.downloadZip 未 stub → 返回 null → 整包路径按空包降级骨架
        SkillPackageService pkgSvc = mock(SkillPackageService.class);
        SkillDtos.ImportResult imported = new SkillDtos.ImportResult();
        imported.setId("skill_1");
        imported.setName("browser-use");
        imported.setAction("created");
        when(pkgSvc.importPackage(any(), any(), anyBoolean())).thenReturn(imported);

        SkillHubProperties p = enabledProps();
        SkillMarketService svc = newService(p, client, emptyLocalSkillService(), pkgSvc);
        SkillMarketDtos.InstallRequest req = new SkillMarketDtos.InstallRequest();
        req.setSlug("browser-use");
        req.setNamespace("ns");

        SkillMarketDtos.InstallResult result = svc.install(req, "u1");

        ArgumentCaptor<SkillDtos.ImportRequest> cap = ArgumentCaptor.forClass(SkillDtos.ImportRequest.class);
        verify(pkgSvc).importPackage(cap.capture(), eq("u1"), eq(false));
        SkillDtos.SkillPackage pkg = cap.getValue().getSkill();
        assertEquals("https://cdn.example.com/icon.png", pkg.getIconUrl());
        assertEquals("https://clawhub.ai/x/browser-use", pkg.getSourceUrl());
        assertEquals("skillhub:@ns/browser-use", pkg.getSourceRef());
        assertEquals("browser-use", pkg.getName());
        assertFalse(Boolean.TRUE.equals(pkg.getHasExecutable()));
        assertFalse(result.isEnabled());
        assertTrue(result.isInstructionsPending());
    }

    @Test
    @DisplayName("引入: 血缘优先用 canonicalName, 缺失时回退 @handle/slug, 都没有则不写")
    void sourceRefFallsBackToHandleAndSlug() {
        assertEquals("skillhub:@ns/browser-use", installPackOf("""
                {"slug":"browser-use","canonicalName":"@ns/browser-use",
                 "namespace":{"handle":"ns","canonicalName":"@ns/browser-use"},
                 "skill":{"slug":"browser-use","displayName":"B","source":"community"}}
                """).getSourceRef());
        assertEquals("skillhub:@ns/browser-use", installPackOf("""
                {"slug":"browser-use","namespace":{"handle":"ns"},
                 "skill":{"slug":"browser-use","displayName":"B","source":"community"}}
                """).getSourceRef());
        assertNull(installPackOf("""
                {"slug":"browser-use","skill":{"slug":"browser-use","displayName":"B"}}
                """).getSourceRef());
    }

    private static SkillDtos.SkillPackage installPackOf(String detailJson) {
        SkillHubClient client = mock(SkillHubClient.class);
        when(client.detail(any(), any())).thenReturn(json(detailJson));
        when(client.versions(any(), any())).thenReturn(json("{\"versions\":[]}"));

        SkillDtos.ImportResult imported = new SkillDtos.ImportResult();
        imported.setId("skill_1");
        imported.setName("browser-use");
        imported.setAction("created");
        SkillPackageService pkgSvc = mock(SkillPackageService.class);
        when(pkgSvc.importPackage(any(), any(), anyBoolean())).thenReturn(imported);

        SkillMarketDtos.InstallRequest req = new SkillMarketDtos.InstallRequest();
        req.setSlug("browser-use");
        req.setNamespace("ns");
        newService(enabledProps(), client, emptyLocalSkillService(), pkgSvc).install(req, "u1");

        ArgumentCaptor<SkillDtos.ImportRequest> cap = ArgumentCaptor.forClass(SkillDtos.ImportRequest.class);
        verify(pkgSvc).importPackage(cap.capture(), eq("u1"), eq(false));
        return cap.getValue().getSkill();
    }

    @Test
    @DisplayName("isInstalled 按归一化本地标识查扫描列表")
    void isInstalledChecksLocalSkillList() {
        SkillDtos.SkillItem item = new SkillDtos.SkillItem(
                "demo-skill", "Demo", "desc", "USER", List.of(), List.of(), true, false);
        when(skillService.list(false)).thenReturn(new SkillDtos.SkillList(List.of(item), List.of()));
        assertTrue(service.isInstalled("demo-skill"));
        assertFalse(service.isInstalled("other-skill"));
        assertFalse(service.isInstalled("  "));
    }

    private void stubDetail(String securityStatus) throws Exception {
        String security = securityStatus == null ? "" : ",\"securityReports\":{\"keen\":{\"status\":\""
                + securityStatus + "\",\"statusText\":\"结论\"}}";
        JsonNode detail = json("{\"slug\":\"demo-skill\",\"name\":\"Demo\","
                + "\"description_zh\":\"演示技能\",\"version\":\"1.0.0\""
                + ",\"namespace\":{\"handle\":\"ns\",\"canonicalName\":\"@ns/demo-skill\"}" + security + "}");
        when(client.detail("demo-skill", "ns")).thenReturn(detail);
        when(client.versions("demo-skill", "ns")).thenReturn(json("{\"versions\":[]}"));
    }

    private static byte[] tinyZip(String innerName) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry("SKILL.md"));
            zos.write(("---\nname: " + innerName + "\ndescription: d\n---\n\n正文\n").getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return bos.toByteArray();
    }

    private static SkillDtos.ImportResult importResult(String name) {
        SkillDtos.ImportResult r = new SkillDtos.ImportResult();
        r.setId(name);
        r.setName(name);
        r.setAction("created");
        r.setWarnings(List.of());
        return r;
    }

    private static SkillMarketDtos.InstallRequest req() {
        SkillMarketDtos.InstallRequest r = new SkillMarketDtos.InstallRequest();
        r.setSlug("demo-skill");
        r.setNamespace("ns");
        return r;
    }

    private void stubImportedView(String name, boolean enabled) {
        SkillDtos.SkillView view = new SkillDtos.SkillView();
        view.setName(name);
        view.setEnabled(enabled);
        when(skillService.get(eq(name), eq("u1"), eq(false))).thenReturn(view);
    }

    @Test
    @DisplayName("下载成功：整包落盘并按归一化名保存，写入来源血缘，benign 时启用")
    void installWholePackage() throws Exception {
        stubDetail("benign");
        when(client.downloadZip("demo-skill", "ns", "1.0.0")).thenReturn(tinyZip("inner-other-name"));
        when(skillService.importExtracted(any(), eq(false), eq("u1"))).thenReturn(importResult("demo-skill"));
        stubImportedView("demo-skill", true);

        SkillMarketDtos.InstallResult result = service.install(req(), "u1");

        assertFalse(result.isInstructionsPending());
        assertTrue(result.isEnabled());
        assertTrue(result.getWarnings().stream().noneMatch(w -> w.contains("降级")));
        verify(skillService).importExtracted(any(), eq(false), eq("u1"));
        verify(skillService).markOrigin("demo-skill", "skillhub:@ns/demo-skill");
        verify(packageService, never()).importPackage(any(), anyString(), anyBoolean());
    }

    @Test
    @DisplayName("下载失败：降级为元数据骨架，自动停用，warnings 明示原因")
    void fallbackToSkeletonOnDownloadFailure() throws Exception {
        stubDetail("benign");
        when(client.downloadZip(anyString(), anyString(), anyString()))
                .thenThrow(new BusinessException(502, "技能包下载失败 (HTTP 405)", "SKILL_HUB_DOWNLOAD"));
        when(packageService.importPackage(any(), eq("u1"), eq(false))).thenReturn(importResult("demo-skill"));

        SkillMarketDtos.InstallResult result = service.install(req(), "u1");

        assertTrue(result.isInstructionsPending());
        assertFalse(result.isEnabled());
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("降级为元数据骨架")), result.getWarnings().toString());
        verify(skillService, never()).importExtracted(any(), anyBoolean(), anyString());
    }

    @Test
    @DisplayName("安全结论非 benign：整包导入后自动停用并告警")
    void disableWholePackageWhenSecurityNotBenign() throws Exception {
        stubDetail("queued");
        when(client.downloadZip("demo-skill", "ns", "1.0.0")).thenReturn(tinyZip("demo-skill"));
        when(skillService.importExtracted(any(), eq(false), eq("u1"))).thenReturn(importResult("demo-skill"));
        stubImportedView("demo-skill", false);

        SkillMarketDtos.InstallResult result = service.install(req(), "u1");

        assertFalse(result.isInstructionsPending());
        assertFalse(result.isEnabled());
        verify(skillService).setEnabled("demo-skill", false, "u1", false);
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("已以停用状态导入")), result.getWarnings().toString());
    }

    @Test
    @DisplayName("同名冲突(409)：直接抛出，不降级成骨架绕开冲突")
    void conflictPropagates() throws Exception {
        stubDetail("benign");
        when(client.downloadZip("demo-skill", "ns", "1.0.0")).thenReturn(tinyZip("demo-skill"));
        when(skillService.importExtracted(any(), eq(false), eq("u1")))
                .thenThrow(new BusinessException(409, "已存在同名技能: demo-skill", "SKILL_EXISTS"));

        BusinessException e = assertThrows(BusinessException.class, () -> service.install(req(), "u1"));
        assertEquals(409, e.getCode());
        verify(packageService, never()).importPackage(any(), anyString(), anyBoolean());
    }
}
