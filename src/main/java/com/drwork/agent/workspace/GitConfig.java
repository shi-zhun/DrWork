package com.drwork.agent.workspace;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 空间 Git 分支能力(V4.2)：查看当前分支/状态、列分支、安全切换分支。
 * <p>
 * <b>{@link #enabled} 代码默认 false</b>：切换分支是写操作（会改动用户工作区），
 * 必须由部署方显式开启；关闭时 {@code /api/workspaces/{id}/git/*} 返回 503、
 * {@code WorkspaceDTO.gitAvailable=false}、前端不展示分支入口 —— 行为回到上一版。
 * 独立成顶层 {@code @ConfigurationProperties} bean：不往已超 500 行的 WorkspaceProperties 继续堆字段，
 * 配置键仍是 {@code agent.workspace.git.*}。
 */
@Data
@ConfigurationProperties(prefix = "agent.workspace.git")
public class GitConfig {

    /** 部署级总闸：false 时 Git 接口全部 503、前端不显示分支入口 */
    private boolean enabled = false;

    /**
     * 状态接口返回的变更文件条数上限。
     * <p>只服务于「切换前确认」的提交勾选面板；整仓几万个变更全返回会拖垮首屏与 JSON 体积，
     * 超出只给截断标记（不影响分支名/脏计数判断）。
     */
    private int maxStatusFiles = 200;

    /** 分支列表条目上限（本地优先，剩余额度给远程）；超出置 truncated=true */
    private int maxBranches = 500;

    /** 只读 git 子命令超时（秒）：大仓库 status/for-each-ref 可能较慢，但不应无限等待 */
    private int statusTimeoutSeconds = 10;

    /** 写 git 子命令超时（秒）：add/commit/checkout/stash */
    private int checkoutTimeoutSeconds = 30;

    /**
     * fetch 超时（秒）。fetch 要连远端，网络差时可能几十秒；
     * 失败/超时不整体报错，降级返回已有本地分支引用并带 fetchError。
     */
    private int fetchTimeoutSeconds = 20;

    /**
     * Worktree 创建超时（秒，V4.2 worktree-task）。
     * <p>`git worktree add` 要把基础分支 commit 的文件检出到新目录，大仓库可能数十秒到一分钟；
     * 超时强杀进程树并整体回滚（清理目录/分支/DB），不残留半成品。默认 120 秒。
     */
    private int worktreeTimeoutSeconds = 120;

    /**
     * 每个父空间允许的未清理 Worktree 任务上限（默认 25，V4.2 worktree-finish）。
     * <p>达到上限时创建新 Worktree 任务返回 409（errorCode=WORKTREE_LIMIT），前端引导先清理；
     * ≤0 表示不限制。已达上限的存量任务不受影响，只拦新建。
     */
    private int worktreeMaxPerWorkspace = 25;
}
