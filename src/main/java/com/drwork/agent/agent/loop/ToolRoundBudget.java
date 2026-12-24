package com.drwork.agent.agent.loop;

import com.drwork.agent.agent.session.SessionMode;

/**
 * 工具循环轮次预算(V4.0, 纯静态, 无状态)。
 *
 * <h2>默认值为什么是 500</h2>
 * 2026-12 对齐 WorkBuddy Code CLI 的默认最大执行轮次(主/子 Agent 均为 500)。此前 chat 10 / agent 25
 * 在"改多文件 + 跑构建 + 修错"这类任务上很快到顶, 到顶收尾交付的是半成品。
 * 轮次上限提高后, 失控保护由其它闸门分工: {@link ToolCallLoopDetector} 连续同签名拦截、
 * 每请求搜索上限、单任务 token 上限与单会话预算; 本类只负责"轮数到顶就收尾并明说未完成"。
 *
 * <h2>为什么仍按模式分开</h2>
 * 两个默认值现在相同, 但保留分模式配置是为了部署方能单独收紧某一侧(如对话模式调小以控成本),
 * 改配置即可, 不必动代码。
 *
 * <h2>为什么单独成类</h2>
 * 取值不只是"按模式选一个数", 还要处理配置写成 0 / 负数的情况 —— 直接比大小会让"上限=0"
 * 变成"一个工具都不准调", 而这种失效在界面上只表现为"模型不动手", 与提示词问题很难区分。
 * 判定规则收在这一处, 测试才锁得住; 放在编排层里就只能靠看代码。
 */
public final class ToolRoundBudget {

    /** 对话模式默认轮次上限(对齐 WorkBuddy Code CLI 默认 500) */
    public static final int DEFAULT_CHAT = 500;

    /** 工作模式默认轮次上限(对齐 WorkBuddy Code CLI 默认 500) */
    public static final int DEFAULT_AGENT = 500;

    private ToolRoundBudget() {
    }

    /**
     * 解析本轮的工具回灌轮数上限。
     *
     * @param mode           会话用途; {@code null} 按对话处理(收紧要安全的那一侧)
     * @param chatConfigured 配置值(chat), {@code <=0} 视为未配置
     * @param agentConfigured 配置值(agent), {@code <=0} 视为未配置
     * @return 一定为正数
     */
    public static int resolve(SessionMode mode, int chatConfigured, int agentConfigured) {
        if (mode == SessionMode.AGENT) {
            return agentConfigured > 0 ? agentConfigured : DEFAULT_AGENT;
        }
        return chatConfigured > 0 ? chatConfigured : DEFAULT_CHAT;
    }
}
