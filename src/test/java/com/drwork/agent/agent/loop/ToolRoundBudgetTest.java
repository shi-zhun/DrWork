package com.drwork.agent.agent.loop;

import com.drwork.agent.agent.session.SessionMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link ToolRoundBudget} 的取值规则。
 * <p>
 * 这里被锁住的是两件"配错了不报错"的事:
 * 默认值必须按模式区分(否则工作模式仍在 10 轮收尾), 非法配置必须回退(否则工具循环直接不工作)。
 */
class ToolRoundBudgetTest {

    @Test
    @DisplayName("未配置: chat / agent 均默认 500(对齐 WorkBuddy Code CLI 默认最大执行轮次)")
    void defaultsPerMode() {
        assertEquals(500, ToolRoundBudget.resolve(SessionMode.CHAT, 0, 0));
        assertEquals(500, ToolRoundBudget.resolve(SessionMode.AGENT, 0, 0));
    }

    @Test
    @DisplayName("配置值优先于默认值")
    void configuredWins() {
        assertEquals(4, ToolRoundBudget.resolve(SessionMode.CHAT, 4, 40));
        assertEquals(40, ToolRoundBudget.resolve(SessionMode.AGENT, 4, 40));
    }

    @Test
    @DisplayName("负数与 0 一并回退: 否则'上限=0'会让模型完全不动手, 界面上只表现为变傻")
    void invalidFallsBack() {
        assertEquals(500, ToolRoundBudget.resolve(SessionMode.CHAT, -3, 0));
        assertEquals(500, ToolRoundBudget.resolve(SessionMode.AGENT, 0, -1));
    }

    @Test
    @DisplayName("模式缺失按对话处理(收紧要安全的那一侧)")
    void nullModeTreatedAsChat() {
        assertEquals(500, ToolRoundBudget.resolve(null, 0, 0));
    }
}
