package com.drwork.agent.controller;

import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.Result;
import com.drwork.agent.dto.SessionDTO;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.workspace.WorkspaceService;
import com.drwork.agent.workspace.git.WorkspaceWorktreeFinishService;
import com.drwork.agent.workspace.git.WorkspaceWorktreeService;
import com.drwork.agent.workspace.git.WorktreeDtos;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.concurrent.Callable;

/**
 * Worktree 任务创建接口（V4.2）。
 * <p>
 * 校验顺序：功能开关（503）→ 归属（越权/不存在 404）→ 服务层（非 Git/空仓库/基础分支校验）。
 * 创建过程包含 git worktree add（大仓库可能数十秒）与落库，必须经 {@link #onBlocking} 切到 boundedElastic。
 */
@RestController
@RequestMapping("/api/workspaces/{id}/worktrees")
@RequiredArgsConstructor
@Tag(name = "Worktree 任务", description = "基于空间 Git 仓库创建隔离 Worktree 工作会话")
public class WorkspaceWorktreeController {

    private final WorkspaceWorktreeService worktreeService;
    private final WorkspaceWorktreeFinishService finishService;
    private final WorkspaceService workspaceService;
    private final OwnershipGuard ownershipGuard;

    private <T> Mono<T> onBlocking(Callable<T> body) {
        return Mono.fromCallable(body).subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "创建 Worktree 任务会话",
            description = "基于所选基础分支的 HEAD 在应用数据目录创建独立 worktree 与任务分支 drwork/<base>-<8hex>，"
                    + "返回绑定内部空间的 agent 会话（SessionDTO.worktree 非空）。失败整体回滚，不残留 worktree/分支/会话")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SessionDTO.class)))
    @ApiResponse(responseCode = "400", description = "非 Git 空间 / 仓库无提交 / 基础分支不存在 / 参数非法")
    @ApiResponse(responseCode = "404", description = "空间不存在或无权访问")
    @ApiResponse(responseCode = "503", description = "分支开发模式未启用")
    @PostMapping
    public Mono<Result<SessionDTO>> create(
            @Parameter(description = "父空间 ID", required = true) @PathVariable String id,
            @RequestBody WorktreeDtos.CreateWorktreeCommand body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            worktreeService.requireEnabled();
            WorkspaceEntity parent = workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            return Result.success(worktreeService.create(parent, body, ctx.userId()));
        }));
    }

    @Operation(summary = "批量清理候选任务",
            description = "列出该空间未清理的 Worktree 任务（可按创建时间天数过滤），带 cleanable 与跳过原因；按创建时间升序")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorktreeDtos.CandidatesView.class)))
    @GetMapping("/cleanup-candidates")
    public Mono<Result<WorktreeDtos.CandidatesView>> cleanupCandidates(
            @Parameter(description = "父空间 ID", required = true) @PathVariable String id,
            @Parameter(description = "只返回创建时间早于 N 天的任务（正整数；不传=全部）")
            @RequestParam(required = false) Integer days) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            finishService.requireEnabled();
            workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            return Result.success(finishService.candidates(id, days));
        }));
    }

    @Operation(summary = "批量清理 Worktree 任务",
            description = "只清理 cleanable 项（未提交改动/未推送提交/无法确认状态默认跳过），跨空间/不可清理项跳过并在结果中说明")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorktreeDtos.BatchCleanupResult.class)))
    @PostMapping("/cleanup")
    public Mono<Result<WorktreeDtos.BatchCleanupResult>> cleanup(
            @Parameter(description = "父空间 ID", required = true) @PathVariable String id,
            @RequestBody WorktreeDtos.CleanupBatchCommand body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            finishService.requireEnabled();
            workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            return Result.success(finishService.batchCleanup(id,
                    body == null ? null : body.sessionIds(), ctx.userId()));
        }));
    }
}
