package com.drwork.agent.workspace.git;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * Git 分支能力对外契约（字段与 SPEC-git-branch §5 一致）。
 * <p>用 record 而不是可变 DTO：这些对象只读展示，构造即定型，避免前端拿到"半填"对象。
 */
public final class GitDtos {

    private GitDtos() {
    }

    @Schema(description = "一条未提交变更")
    public record ChangeView(
            @Schema(description = "相对空间根路径") String path,
            @Schema(description = "暂存区状态码（porcelain 第 1 列，空格=无，?=未跟踪）") String indexStatus,
            @Schema(description = "工作区状态码（porcelain 第 2 列，空格=无，?=未跟踪）") String workTreeStatus) {
    }

    @Schema(description = "空间 Git 状态")
    public record StatusView(
            boolean gitRepo,
            String branch,
            boolean detached,
            String head,
            boolean clean,
            int staged,
            int unstaged,
            int untracked,
            int conflicted,
            int ahead,
            int behind,
            List<ChangeView> changes,
            boolean changesTruncated) {

        public static StatusView notRepo() {
            return new StatusView(false, null, false, null, true,
                    0, 0, 0, 0, 0, 0, List.of(), false);
        }
    }

    @Schema(description = "一个远程分支")
    public record BranchView(
            @Schema(description = "完整引用短名，如 origin/develop") String fullName,
            @Schema(description = "远程名，如 origin") String remote,
            @Schema(description = "不含远程前缀的分支短名") String name) {
    }

    @Schema(description = "空间分支列表")
    public record BranchesView(
            String current,
            boolean detached,
            List<String> local,
            List<BranchView> remote,
            boolean truncated,
            boolean fetched,
            String fetchError) {
    }

    @Schema(description = "切换分支请求")
    public record CheckoutCommand(
            @Schema(description = "local | remote") String targetType,
            @Schema(description = "local=完整本地分支名；remote=不含 remote 前缀的分支短名") String name,
            @Schema(description = "targetType=remote 时必填") String remote,
            @Schema(description = "远程分支在本地重名时，新建本地分支使用的名称") String localName,
            @Schema(description = "COMMIT | STASH | DISCARD；工作区干净时可不传") String dirtyStrategy,
            @Schema(description = "COMMIT 必填的提交信息") String commitMessage,
            @Schema(description = "COMMIT 指定提交的文件（相对路径）；空=提交全部改动") List<String> commitPaths) {
    }

    @Schema(description = "切换分支结果")
    public record CheckoutResult(
            String branch,
            String previousBranch,
            String strategy,
            boolean committed,
            boolean stashed) {
    }

    @Schema(description = "新建分支请求（基于当前 HEAD 创建并切换）")
    public record CreateBranchCommand(String name) {
    }

    @Schema(description = "新建分支结果")
    public record CreateBranchResult(String branch, String previousBranch) {
    }

    @Schema(description = "初始化 Git 仓库请求（初始分支名，缺省 main）")
    public record InitCommand(String initialBranch) {
    }

    @Schema(description = "初始化 Git 仓库结果")
    public record InitResult(String branch) {
    }
}
