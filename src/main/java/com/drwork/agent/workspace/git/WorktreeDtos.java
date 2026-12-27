package com.drwork.agent.workspace.git;

import com.drwork.agent.entity.SessionWorktreeEntity;
import com.drwork.agent.workspace.TextDiff;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

/** Worktree 任务对外契约 (V4.2 worktree-task + worktree-finish)。 */
public final class WorktreeDtos {

    private WorktreeDtos() {
    }

    @Schema(description = "Worktree 任务信息（SessionDTO.worktree；普通会话为 null）")
    public record WorktreeView(
            String id,
            @Schema(description = "父空间 ID（侧栏分组/用户原选空间）") String parentWorkspaceId,
            @Schema(description = "内部空间 ID（会话有效工作目录）") String workspaceId,
            @Schema(description = "任务分支名") String branch,
            @Schema(description = "base 类型 local/remote") String baseType,
            String baseRemote,
            @Schema(description = "基础分支短名") String baseBranch,
            String baseCommit,
            @Schema(description = "worktree 绝对路径") String path,
            LocalDateTime createdAt,
            @Schema(description = "任务状态 active/merged/cleaned") String status,
            LocalDateTime mergedAt,
            LocalDateTime cleanedAt) {

        public static WorktreeView from(SessionWorktreeEntity e) {
            if (e == null) return null;
            String st = e.getStatus() == null || e.getStatus().isBlank()
                    ? SessionWorktreeEntity.STATUS_ACTIVE : e.getStatus();
            return new WorktreeView(e.getId(), e.getParentWorkspaceId(), e.getWorktreeWorkspaceId(),
                    e.getBranch(), e.getBaseType(), e.getBaseRemote(), e.getBaseBranch(),
                    e.getBaseCommit(), e.getPath(), e.getCreatedAt(), st, e.getMergedAt(), e.getCleanedAt());
        }
    }

    @Schema(description = "创建 Worktree 任务请求（POST /api/workspaces/{id}/worktrees）")
    public record CreateWorktreeCommand(
            @Schema(description = "local | remote") String baseType,
            @Schema(description = "基础分支短名") String baseName,
            @Schema(description = "baseType=remote 时的远程名") String baseRemote,
            String title,
            String model) {
    }

    @Schema(description = "Worktree 收尾详情（GET /api/sessions/{id}/worktree）")
    public record DetailView(
            String sessionId,
            String status,
            String branch,
            String baseType,
            String baseRemote,
            String baseBranch,
            String baseCommit,
            String path,
            LocalDateTime mergedAt,
            LocalDateTime cleanedAt,
            boolean dirty,
            int staged,
            int unstaged,
            int untracked,
            int conflicted,
            int commitCount,
            int changedFiles,
            boolean changedFilesTruncated,
            boolean cleanable,
            String skipReason,
            boolean canMerge,
            String mergeBlockReason) {
    }

    @Schema(description = "相对基础分支的一个改动文件")
    public record ChangeItem(
            String path,
            @Schema(description = "modified / added / deleted") String changeType,
            int added,
            int removed,
            boolean binary,
            boolean untracked) {
    }

    @Schema(description = "相对基础分支的改动文件清单")
    public record ChangesView(int fileCount, boolean truncated, List<ChangeItem> files) {
    }

    @Schema(description = "单文件 diff（复用 TextDiff.DiffLine）")
    public record DiffView(
            String path,
            List<TextDiff.DiffLine> lines,
            int added,
            int removed,
            boolean binary,
            boolean truncated,
            boolean coarse,
            String note) {
    }

    @Schema(description = "提交 Worktree 改动请求")
    public record CommitCommand(String message, List<String> paths) {
    }

    @Schema(description = "清理 Worktree 请求；force=true 跳过安全判定（前端需二次确认）")
    public record CleanupCommand(Boolean force) {
    }

    @Schema(description = "单任务清理结果")
    public record CleanupResult(boolean cleaned, String skippedReason, String status) {
    }

    @Schema(description = "批量清理单项结果")
    public record CleanupItem(String sessionId, boolean cleaned, String skippedReason) {
    }

    @Schema(description = "批量清理结果")
    public record BatchCleanupResult(int cleaned, List<CleanupItem> items) {
    }

    @Schema(description = "批量清理候选任务")
    public record CleanupCandidate(
            String sessionId,
            String title,
            String branch,
            String baseBranch,
            LocalDateTime createdAt,
            String status,
            boolean dirty,
            boolean cleanable,
            String skipReason) {
    }

    @Schema(description = "批量清理候选列表")
    public record CandidatesView(List<CleanupCandidate> items, int total) {
    }

    @Schema(description = "批量清理确认请求")
    public record CleanupBatchCommand(List<String> sessionIds) {
    }
}
