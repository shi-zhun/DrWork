package com.drwork.agent.skill;

import com.drwork.agent.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SKILL.md 解析/序列化单元测试 (V4.1 重构)。
 * <p>
 * 重点是「fail loud」：外部技能包会直接进入模型上下文, 静默跳过一个坏技能会让用户
 * 以为技能已生效, 所以每个拒绝分支都要有断言。
 */
class SkillFormatTest {

    private final SkillProperties limits = new SkillProperties();

    private static String skillMd(String frontmatter, String body) {
        return "---\n" + frontmatter + "\n---\n\n" + body + "\n";
    }

    @Test
    @DisplayName("标准 frontmatter + 中文正文解析")
    void parseStandard() {
        String md = skillMd("name: contract-review\ndescription: 合同审查技能，用于审稿",
                "# 合同审查\n\n逐条核对条款。");
        SkillFormat.Parsed p = SkillFormat.parse(md, Map.of(), limits);
        assertEquals("contract-review", p.name());
        assertEquals("合同审查技能，用于审稿", p.description());
        assertTrue(p.instructions().contains("逐条核对条款"));
    }

    @Test
    @DisplayName("中文 serialize → parse 往返无损")
    void chineseRoundTrip() {
        SkillFormat.Parsed src = new SkillFormat.Parsed(
                "contract-review", "合同审查", "用于审稿与风险识别", "第一步：读全文。\n第二步：标记风险点。",
                Map.of(), List.of("web_search"), "MIT", false, true);
        SkillFormat.Parsed legal = src;
        String md = SkillFormat.serialize(legal);
        SkillFormat.Parsed back = SkillFormat.parse(md, Map.of(), limits);
        assertEquals(legal.name(), back.name());
        assertEquals(legal.description(), back.description());
        assertEquals(legal.instructions().strip(), back.instructions());
        assertEquals(legal.allowedTools(), back.allowedTools());
        assertTrue(back.agentCreated());
    }

    @Test
    @DisplayName("缺 description 明确拒绝")
    void missingDescriptionRejected() {
        String md = skillMd("name: contract-review", "正文");
        BusinessException e = assertThrows(BusinessException.class,
                () -> SkillFormat.parse(md, Map.of(), limits));
        assertTrue(e.getMessage().contains("description"));
    }

    @Test
    @DisplayName("缺起始 --- 明确拒绝")
    void missingFrontmatterRejected() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> SkillFormat.parse("name: x\n正文", Map.of(), limits));
        assertTrue(e.getMessage().contains("frontmatter"));
    }

    @Test
    @DisplayName("scripts/ 下的 Python 脚本允许携带（由沙箱执行）")
    void scriptsPythonAllowed() {
        String md = skillMd("name: contract-review\ndescription: 测试", "正文");
        Map<String, String> res = new LinkedHashMap<>();
        res.put("scripts/run.py", "print(1)");
        SkillFormat.Parsed p = SkillFormat.parse(md, res, limits);
        assertTrue(p.resources().containsKey("scripts/run.py"));
    }

    @Test
    @DisplayName("scripts/ 下允许其它后缀（js/mjs/sh 等，执行时按解释器映射）")
    void scriptsOtherSuffixAllowed() {
        String md = skillMd("name: contract-review\ndescription: 测试", "正文");
        Map<String, String> res = new LinkedHashMap<>();
        res.put("scripts/run.sh", "echo 1");
        res.put("scripts/tool.mjs", "console.log(1)");
        SkillFormat.Parsed p = SkillFormat.parse(md, res, limits);
        assertTrue(p.resources().containsKey("scripts/run.sh"));
        assertTrue(p.resources().containsKey("scripts/tool.mjs"));
    }

    @Test
    @DisplayName("参考资源不按后缀白名单过滤（html/xml 等文本也可）")
    void resourceOtherSuffixAllowed() {
        String md = skillMd("name: contract-review\ndescription: 测试", "正文");
        Map<String, String> res = Map.of("references/guide.html", "<p>hi</p>");
        SkillFormat.Parsed p = SkillFormat.parse(md, res, limits);
        assertTrue(p.resources().containsKey("references/guide.html"));
    }

    @Test
    @DisplayName("资源路径越界被拒绝")
    void pathTraversalRejected() {
        String md = skillMd("name: contract-review\ndescription: 测试", "正文");
        for (String bad : List.of("../secret.md", "/etc/passwd", "C:/secret.md")) {
            Map<String, String> res = Map.of(bad, "content");
            assertThrows(BusinessException.class, () -> SkillFormat.parse(md, res, limits), bad);
        }
    }

    @Test
    @DisplayName("资源路径保留原目录前缀")
    void resourcePrefixPreserved() {
        String md = skillMd("name: contract-review\ndescription: 测试", "正文");
        Map<String, String> res = Map.of("references/clause.md", "条款");
        SkillFormat.Parsed p = SkillFormat.parse(md, res, limits);
        assertTrue(p.resources().containsKey("references/clause.md"));
    }

    @Test
    @DisplayName("旧 schema 直接拒绝，不做兼容转换")
    void legacySchemaRejected() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> SkillFormat.rejectLegacySchema("dcdr-skill/v1"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("drwork-skill/v1"));
        SkillFormat.rejectLegacySchema(SkillFormat.SCHEMA); // 新 schema 应放行
    }

    @Test
    @DisplayName("allowed-tools 支持 YAML 列表与逗号字符串")
    void allowedToolsBothShapes() {
        String listMd = skillMd("name: contract-review\ndescription: 测试\nallowed-tools:\n  - web_search\n  - calc", "正文");
        assertEquals(List.of("web_search", "calc"), SkillFormat.parse(listMd, Map.of(), limits).allowedTools());
        String csvMd = skillMd("name: contract-review\ndescription: 测试\nallowed-tools: web_search, calc", "正文");
        assertEquals(List.of("web_search", "calc"), SkillFormat.parse(csvMd, Map.of(), limits).allowedTools());
    }

    @Test
    @DisplayName("disable / agent_created 布尔解析")
    void boolFields() {
        String md = skillMd("name: contract-review\ndescription: 测试\ndisable: true\nagent_created: true", "正文");
        SkillFormat.Parsed p = SkillFormat.parse(md, Map.of(), limits);
        assertTrue(p.disable());
        assertTrue(p.agentCreated());
        assertFalse(SkillFormat.parse(skillMd("name: contract-review\ndescription: x", "正文"), Map.of(), limits).disable());
    }

    @Test
    @DisplayName("扩展元数据 category/sourceUrl/sourceRef/instructionsPending 序列化与解析对称")
    void extendedMetadataRoundTrip() {
        SkillFormat.Parsed src = new SkillFormat.Parsed(
                "meta-skill", "元数据", "描述", "真实指令正文",
                Map.of("references/a.md", "参考"), List.of("calc"), "MIT", false, true,
                "office", "https://example.com/doc", "skillhub:demo/meta", true);
        String md = SkillFormat.serialize(src);
        SkillFormat.Parsed back = SkillFormat.parse(md, src.resources(), limits);
        assertEquals("office", back.categoryId());
        assertEquals("https://example.com/doc", back.sourceUrl());
        assertEquals("skillhub:demo/meta", back.sourceRef());
        assertTrue(back.instructionsPending());
        // 老 10 参构造兼容
        SkillFormat.Parsed legacy = new SkillFormat.Parsed("meta-skill", null, "d", "body", Map.of(), List.of(), null, false, false);
        assertFalse(SkillFormat.parse(SkillFormat.serialize(legacy), Map.of(), limits).instructionsPending());
    }

    @Test
    @DisplayName("资源路径归一化拒绝尾部点/空格段、SKILL.md 覆盖与 NUL")
    void resourcePathHardening() {
        String md = skillMd("name: contract-review\ndescription: 测试", "正文");
        for (String bad : List.of("references/.. /x.md", "references/a./x.md", "references/trail. ",
                "SKILL.md", "references/SKILL.md", "ref\0.txt", "references//double.md")) {
            BusinessException e = assertThrows(BusinessException.class,
                    () -> SkillFormat.parse(md, Map.of(bad, "x"), limits), bad);
            assertEquals(400, e.getCode());
        }
    }
}
