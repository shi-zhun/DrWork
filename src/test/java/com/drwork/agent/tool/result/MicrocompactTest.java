package com.drwork.agent.tool.result;

import com.drwork.agent.agent.memory.Message;
import com.drwork.agent.agent.memory.TokenEstimator;
import com.drwork.agent.config.AgentProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旧工具结果微压缩测试。
 *
 * <p><b>要锁住的核心收益</b>: 回灌窗口内工具结果超过 {@code window-token-budget} 时,
 * 清理旧的只读结果释放窗口, 而不是把本轮新结果压到很短 —— 对齐 WorkBuddy「清旧不砍新」。
 * 上下文压力下即使 cache-first 仍在缓存窗口内也要清理, 否则旧结果霸占预算、模型越读越少。
 */
class MicrocompactTest {

    private AgentProperties properties;
    private ToolResultCompressor compressor;

    @BeforeEach
    void setUp() {
        properties = new AgentProperties();
        AgentProperties.ResultConfig cfg = properties.getTools().getResult();
        cfg.setWindowTokenBudget(1_000);
        cfg.getMicrocompact().setEnabled(true);
        cfg.getMicrocompact().setKeepRecent(2);
        compressor = new ToolResultCompressor(properties, new TokenEstimator(properties), null, null, null);
    }

    @Test
    @DisplayName("超过保留条数的只读工具结果被清理, 保留最近的几条")
    void clearsOldReadonlyResults() {
        List<Message> history = new ArrayList<>();
        // 上一轮: 旧结果 3 条
        history.add(roundStart());
        for (int i = 1; i <= 3; i++) {
            history.add(toolMessage("web_search", "旧结果" + i));
        }
        // 本轮: 2 条, 必须原样保留
        history.add(roundStart());
        history.add(toolMessage("web_search", "本轮结果1"));
        history.add(toolMessage("web_search", "本轮结果2"));

        int cleared = compressor.microcompact(history);

        assertEquals(3, cleared, "总 5 条、保留最近一轮 2 条 → 清掉更早的 3 条");
        assertEquals("[旧工具结果已清理以释放上下文，内容不再回灌。需要时重新调用该工具即可。]",
                history.get(1).getContent(), "最旧的应被替换成占位文本");
        assertEquals("本轮结果1", history.get(5).getContent(), "最近一轮必须保持原样");
        assertEquals("本轮结果2", history.get(6).getContent());
    }

    @Test
    @DisplayName("带副作用的工具结果永不清: 生图/写文件重放一次就是另一份结果")
    void neverClearsIrreversibleTools() {
        List<Message> history = new ArrayList<>();
        history.add(roundStart());
        history.add(toolMessage("image_generation", "已生成图片：/img/a.png"));
        history.add(roundStart());
        for (int i = 1; i <= 4; i++) {
            history.add(toolMessage("web_search", "结果" + i));
        }
        history.add(roundStart());
        history.add(toolMessage("web_search", "本轮"));

        compressor.microcompact(history);

        assertEquals("已生成图片：/img/a.png", history.get(1).getContent(),
                "生图结果不可复现, 清掉模型就再也拿不到那个地址");
    }

    @Test
    @DisplayName("条数不足保留量时什么都不动")
    void doesNothingBelowKeepRecent() {
        List<Message> history = new ArrayList<>();
        history.add(toolMessage("web_search", "a"));
        history.add(toolMessage("web_extract", "b"));

        assertEquals(0, compressor.microcompact(history));
        assertEquals("a", history.get(0).getContent());
    }

    @Test
    @DisplayName("缓存窗口内但工具结果总量超预算: 仍然清理旧只读结果释放上下文")
    void pressureClearsEvenWhileCacheAlive() {
        List<Message> history = new ArrayList<>();
        // 8 条各约 500 token 的英文结果, 足以撑爆 1000 token 的窗口预算;
        // 最近 2 条(keep-recent)保留
        for (int round = 1; round <= 3; round++) {
            history.add(roundStart());
            for (int i = 0; i < 3; i++) {
                if (round == 3 && i == 2) break;
                history.add(toolMessage("web_search", "content ".repeat(250)));
            }
        }
        int before = compressor.toolTokensInHistory(history);
        assertTrue(before >= 1_000, "前置条件: 工具结果总量应超窗口预算, 实际=" + before);

        // 默认 cache-first 且首次调用(缓存正热): 没有压力时会跳过, 有压力时必须清理
        int cleared = compressor.microcompact("s1", history);

        assertTrue(cleared > 0, "上下文压力应优先于缓存窗口, 清理旧只读结果");
        assertTrue(compressor.toolTokensInHistory(history) < before, "清理后回灌 token 应下降");
        assertEquals("content ".repeat(250), history.get(history.size() - 1).getContent(),
                "最近一轮结果不得被清");
    }

    @Test
    @DisplayName("关闭开关时完全不介入")
    void respectsEnabledSwitch() {
        properties.getTools().getResult().getMicrocompact().setEnabled(false);
        List<Message> history = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            history.add(toolMessage("web_search", "结果" + i));
        }

        assertEquals(0, compressor.microcompact(history));
        assertEquals("结果0", history.get(0).getContent());
    }

    /** 真实 history 里每一轮工具结果前都有一条 assistant(tool_calls), 微压缩靠它判断"最近一轮"的边界 */
    private static Message roundStart() {
        Message m = new Message();
        m.setRole("assistant");
        m.setToolCalls(List.of(java.util.Map.of("id", java.util.UUID.randomUUID().toString(),
                "name", "web_search", "arguments", "{}")));
        return m;
    }

    private static Message toolMessage(String toolName, String content) {
        Message m = new Message();
        m.setRole("tool");
        m.setName(toolName);
        m.setContent(content);
        return m;
    }
}
