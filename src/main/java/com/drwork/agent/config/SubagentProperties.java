package com.drwork.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 子智能体配置（V4.0 批 4，前缀 {@code agent.subagent}）。
 *
 * <p><b>为什么默认关</b>：它是"派分身去翻文件"的能力，会显著放大一次对话的 token 消耗
 * （子任务默认 500 轮工具循环，与 WorkBuddy 子代理默认轮次对齐）。按 §15.6「每个能力自带开关」，默认关 = 关掉后行为等于批 3：
 * 工具不注册、编排层不特判、`TaskTool` 一个 bean 都不存在。
 *
 * <p><b>为什么轮次上限单列</b>：父回合的 {@code agent.loop.max-tool-rounds}（默认均为 500）
 * 统计的是"父自己发起几次工具循环"。子任务的轮次发生在父轮次<b>内部</b>，共用一个计数器会让
 * 两边互相挤占：要么父被一次子任务吃光配额，要么子任务跑到一半被父的历史轮次掐断。
 * 两者语义不同，必须分开。
 */
@Data
@ConfigurationProperties(prefix = "agent.subagent")
public class SubagentProperties {

    /** 总开关。false = 工具不注册，行为等于批 3 */
    private boolean enabled = false;

    /**
     * 同一父会话内并行执行的子任务上限（默认 1，即保持 V4.0 批 4 的串行）。
     * <p>{@code >1} 时同一回合的多个 {@code task} 调用才并发执行；超出上限的调用排队等待空位。
     * 默认 1 是为了让"并发"由部署方显式开启：并行 N 个子任务时单回合 token 消耗可达串行的 N 倍，
     * 且写工具并发能力依赖同一份工作区写锁，宁可让用户先确认代价。
     */
    private int maxParallel = 1;

    /**
     * 子任务自己的轮次上限（默认 500，对齐 WorkBuddy 子代理默认最大执行轮次）。
     * <p>原先 12 轮是为了让子任务只干"一件说得清的事"；对齐后由子任务自身的上下文隔离、
     * 结论报告上限与父级预算共同控成本，轮次上限只防极端情况。
     */
    private int maxRounds = 500;

    /**
     * 结案报告的总长上限（字符，默认 2000）。
     * <p>报告是父上下文的<b>新增</b>内容 —— 省下的上下文就靠这一条，报告越长隔离收益越小。
     */
    private int reportMaxChars = 2000;

    /**
     * 单条工具结果回灌子任务的字符上限（默认 8000）。
     * <p>为什么不做父会话那套"落盘 + 分页读取"：那套是为了让用户能回看、让父能在压缩后取回；
     * 子任务的上下文用完即弃，落盘只会留下没人读的垃圾文件。这里只做头尾保留的硬截断。
     */
    private int toolResultMaxChars = 8000;

    /**
     * 子智能体可用的工具白名单（{@code null}/空 = 用默认值）。
     * <p>默认值是 {@code WorkspaceAccess.WRITE.toolNames()}（list/read/search/write/edit），
     * 理由见 {@code SubagentToolSet#DEFAULT_ALLOWED}。无论这里怎么写，
     * {@code task}（禁止嵌套）与 {@code workspace_exec}（审批门不在子链路里）都<b>永远不给</b>。
     */
    private List<String> allowedTools;
}
