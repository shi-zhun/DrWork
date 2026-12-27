package com.drwork.agent.controller;

import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.Result;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.SessionEntity;
import com.drwork.agent.repository.SessionRepository;
import com.drwork.agent.workspace.git.WorkspaceWorktreeFinishService;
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
 * Worktree 收尾接口（V4.2 worktree-finish）。
 * <p>
 * 只服务 Worktree 任务会话：详情/改动/diff 只读；commit/merge/cleanup 写操作在服务层按父空间加锁。
 * 校验顺序：功能开关 503 → 会话归属（越权/不存在 404）→ 非 Worktree 会话由服务层 404。
 */
@RestController
@RequestMapping("/api/sessions/{id}/worktree")
@RequiredArgsConstructor
@Tag(name = "Worktree 收尾", description = "Worktree 任务改动查看、提交、合并回基础分支与清理")
public class SessionWorktreeController {

    private final SessionRepository sessionRepository;
    private final WorkspaceWorktreeFinishService finishService;
    private final OwnershipGuard ownershipGuard;

    private <T> Mono<T> onBlocking(Callable<T> body) {
        return Mono.fromCallable(body).subscribeOn(Schedulers.boundedElastic());
    }

    private SessionEntity requireSession(String id, String userId, boolean isAdmin) {
        SessionEntity session = sessionRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "会话不存在: " + id));
        if (!isAdmin && userId != null && !userId.equals(session.getUserId())) {
            throw new BusinessException(404, "会话不存在: " + id);
        }
        return session;
    }

    @Operation(summary = "Worktree 收尾详情",
            description = "状态/分支/脏计数/提交数/改动文件数/是否可清理/是否可合并及原因；cleaned 时跳过 git 查询")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorktreeDtos.DetailView.class)))
    @ApiResponse(responseCode = "404", description = "会话不存在/无权访问，或该会话不是 Worktree 任务")
    @GetMapping
    public Mono<Result<WorktreeDtos.DetailView>> detail(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            finishService.requireEnabled();
            requireSession(id, ctx.userId(), ctx.admin());
            return Result.success(finishService.detail(id, ctx.userId()));
        }));
    }

    @Operation(summary = "相对基础分支的改动清单", description = "committed + uncommitted + untracked；cleaned 返回 409")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorktreeDtos.ChangesView.class)))
    @ApiResponse(responseCode = "409", description = "Worktree 已清理")
    @GetMapping("/changes")
    public Mono<Result<WorktreeDtos.ChangesView>> changes(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            finishService.requireEnabled();
            requireSession(id, ctx.userId(), ctx.admin());
            return Result.success(finishService.changes(id));
        }));
    }

    @Operation(summary = "单文件 diff", description = "复用 TextDiff 行级 diff；路径经 WorkspacePathResolver 校验")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorktreeDtos.DiffView.class)))
    @GetMapping("/diff")
    public Mono<Result<WorktreeDtos.DiffView>> diff(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @Parameter(description = "worktree 内相对路径", required = true) @RequestParam String path) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            finishService.requireEnabled();
            requireSession(id, ctx.userId(), ctx.admin());
            return Result.success(finishService.diff(id, path));
        }));
    }

    @Operation(summary = "提交 Worktree 改动", description = "支持全量或指定 paths；空消息/无可提交 400；写审计")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorktreeDtos.DetailView.class)))
    @PostMapping("/commit")
    public Mono<Result<WorktreeDtos.DetailView>> commit(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @RequestBody WorktreeDtos.CommitCommand body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            finishService.requireEnabled();
            requireSession(id, ctx.userId(), ctx.admin());
            return Result.success(finishService.commit(id, body, ctx.userId()));
        }));
    }

    @Operation(summary = "合并回基础分支",
            description = "要求 worktree 干净、父空间当前在本地基础分支且无未提交改动；冲突/失败自动 abort 恢复父空间")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorktreeDtos.DetailView.class)))
    @PostMapping("/merge")
    public Mono<Result<WorktreeDtos.DetailView>> merge(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            finishService.requireEnabled();
            requireSession(id, ctx.userId(), ctx.admin());
            return Result.success(finishService.merge(id, ctx.userId()));
        }));
    }

    @Operation(summary = "清理/丢弃 Worktree",
            description = "默认按安全判定（无未提交改动且已合并或已推送）拦截；force=true 跳过（前端二次确认）")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorktreeDtos.CleanupResult.class)))
    @PostMapping("/cleanup")
    public Mono<Result<WorktreeDtos.CleanupResult>> cleanup(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @RequestBody(required = false) WorktreeDtos.CleanupCommand body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            finishService.requireEnabled();
            requireSession(id, ctx.userId(), ctx.admin());
            boolean force = body != null && Boolean.TRUE.equals(body.force());
            return Result.success(finishService.cleanup(id, force, ctx.userId()));
        }));
    }
}
