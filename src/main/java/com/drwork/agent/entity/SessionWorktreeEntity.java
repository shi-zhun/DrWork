package com.drwork.agent.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Worktree 任务元数据 (V4.2)。
 * <p>
 * 为什么不塞进 sessions 表：worktree 是有独立生命周期的资源（路径/分支/基础分支/commit 以及后续
 * 清理与合并状态），会话只是引用它的载体；单独成表也避免把 sessions 的窄写路径（@DynamicUpdate）
 * 撑大。删除会话时本表记录**不级联删除**，留给 worktree-finish 的清理入口处理。
 */
@Data
@Entity
@Schema(description = "Worktree 任务元数据")
@Table(name = "session_worktrees", indexes = {
        @Index(name = "idx_session_worktree_parent", columnList = "parentWorkspaceId"),
        @Index(name = "idx_session_worktree_workspace", columnList = "worktreeWorkspaceId")
})
public class SessionWorktreeEntity {

    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_MERGED = "merged";
    public static final String STATUS_CLEANED = "cleaned";

    @Schema(description = "主键 ID")
    @Id
    @Column(length = 64)
    private String id;

    @Schema(description = "所属会话 ID（唯一；会话删除后记录保留供清理）")
    @Column(nullable = false, unique = true, length = 64)
    private String sessionId;

    @Schema(description = "父空间（用户原本选择的空间）ID")
    @Column(nullable = false, length = 64)
    private String parentWorkspaceId;

    @Schema(description = "内部空间记录 ID（会话 workspaceId 指向它）")
    @Column(nullable = false, unique = true, length = 64)
    private String worktreeWorkspaceId;

    @Schema(description = "worktree 绝对路径")
    @Column(nullable = false, length = 1024)
    private String path;

    @Schema(description = "任务分支名（drwork/<base>-<8hex>）")
    @Column(nullable = false, length = 255)
    private String branch;

    @Schema(description = "基础分支类型: local / remote")
    @Column(nullable = false, length = 16)
    private String baseType;

    @Schema(description = "基础分支远程名（baseType=remote 时）")
    @Column(length = 128)
    private String baseRemote;

    @Schema(description = "基础分支短名")
    @Column(nullable = false, length = 255)
    private String baseBranch;

    @Schema(description = "创建时解析的基础分支 commit SHA")
    @Column(nullable = false, length = 64)
    private String baseCommit;

    @Schema(description = "任务状态 (V4.2 finish): active=进行中, merged=已合并回基础分支, cleaned=已清理")
    @Column(nullable = false, length = 16, columnDefinition = "varchar(16) default 'active'")
    private String status = STATUS_ACTIVE;

    @Schema(description = "合并回基础分支的时间（status=merged 时）")
    private LocalDateTime mergedAt;

    @Schema(description = "清理 worktree 的时间（status=cleaned 时）")
    private LocalDateTime cleanedAt;

    @Schema(description = "创建时间")
    @Column(nullable = false)
    private LocalDateTime createdAt;

    @Schema(description = "更新时间")
    @Column(nullable = false)
    private LocalDateTime updatedAt;
}
