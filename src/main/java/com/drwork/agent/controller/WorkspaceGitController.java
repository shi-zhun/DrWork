package com.drwork.agent.controller;

import com.drwork.agent.auth.ownership.AuthContext;
import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.Result;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.workspace.WorkspaceService;
import com.drwork.agent.workspace.git.GitDtos;
import com.drwork.agent.workspace.git.WorkspaceGitService;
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
 * 空间 Git 分支接口（V4.2）。
 * <p>
 * 校验顺序：功能开关（503）→ 归属（越权与不存在统一 404）→ 服务层（非 Git 400 / 参数校验 / 切换）。
 * 所有方法经 {@link #onBlocking} 切到 boundedElastic：git 是同步子进程调用，不能占死 Netty event loop。
 */
@RestController
@RequestMapping("/api/workspaces/{id}/git")
@RequiredArgsConstructor
@Tag(name = "空间 Git", description = "空间 Git 仓库识别、分支状态与安全切换")
public class WorkspaceGitController {

    private final WorkspaceGitService gitService;
    private final WorkspaceService workspaceService;
    private final OwnershipGuard ownershipGuard;

    private <T> Mono<T> onBlocking(Callable<T> body) {
        return Mono.fromCallable(body).subscribeOn(Schedulers.boundedElastic());
    }

    private WorkspaceEntity owned(String id, AuthContext ctx) {
        return workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
    }

    @Operation(summary = "空间 Git 状态",
            description = "返回当前分支、detached、脏计数与变更列表；非 Git 空间返回 gitRepo=false（不报错）")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = GitDtos.StatusView.class)))
    @ApiResponse(responseCode = "404", description = "空间不存在或无权访问")
    @ApiResponse(responseCode = "503", description = "分支开发模式未启用")
    @GetMapping("/status")
    public Mono<Result<GitDtos.StatusView>> status(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            gitService.requireEnabled();
            WorkspaceEntity ws = owned(id, ctx);
            return Result.success(gitService.status(ws));
        }));
    }

    @Operation(summary = "空间分支列表",
            description = "本地 + 远程分支；refresh=true 先 fetch（失败降级返回缓存分支并带 fetchError）；非 Git 空间 400")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = GitDtos.BranchesView.class)))
    @ApiResponse(responseCode = "400", description = "该空间不是 Git 仓库")
    @ApiResponse(responseCode = "404", description = "空间不存在或无权访问")
    @GetMapping("/branches")
    public Mono<Result<GitDtos.BranchesView>> branches(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @Parameter(description = "是否先执行 git fetch --prune 刷新远端引用") @RequestParam(required = false, defaultValue = "false") boolean refresh) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            gitService.requireEnabled();
            WorkspaceEntity ws = owned(id, ctx);
            return Result.success(gitService.branches(ws, refresh));
        }));
    }

    @Operation(summary = "初始化 Git 仓库",
            description = "在非 Git 空间创建 .git 并指定初始分支（不提交、不改工作区文件）；已是 Git 仓库 409")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = GitDtos.InitResult.class)))
    @PostMapping("/init")
    public Mono<Result<GitDtos.InitResult>> initRepository(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @RequestBody(required = false) GitDtos.InitCommand body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            gitService.requireEnabled();
            WorkspaceEntity ws = owned(id, ctx);
            return Result.success(gitService.initRepository(ws, body == null ? null : body.initialBranch(), ctx.userId()));
        }));
    }

    @Operation(summary = "新建分支并切换",
            description = "基于当前分支 HEAD 创建新本地分支并 checkout -b；dirty 工作区保留改动；已存在/非法名称 409/400")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = GitDtos.CreateBranchResult.class)))
    @PostMapping("/branches")
    public Mono<Result<GitDtos.CreateBranchResult>> createBranch(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @RequestBody(required = false) GitDtos.CreateBranchCommand body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            gitService.requireEnabled();
            WorkspaceEntity ws = owned(id, ctx);
            return Result.success(gitService.createBranch(ws, body == null ? null : body.name(), ctx.userId()));
        }));
    }

    @Operation(summary = "切换分支",
            description = "支持本地/远程分支；工作区有未提交改动时必须选择 COMMIT（可部分文件+提交信息）/ STASH / DISCARD；"
                    + "失败整体回滚到原分支且不丢改动")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = GitDtos.CheckoutResult.class)))
    @ApiResponse(responseCode = "400", description = "非法参数 / 分支不存在 / 非 Git 空间")
    @ApiResponse(responseCode = "404", description = "空间不存在或无权访问")
    @ApiResponse(responseCode = "409", description = "脏工作区未选择处理方式 / 本地同名分支冲突")
    @PostMapping("/checkout")
    public Mono<Result<GitDtos.CheckoutResult>> checkout(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @RequestBody GitDtos.CheckoutCommand body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            gitService.requireEnabled();
            WorkspaceEntity ws = owned(id, ctx);
            return Result.success(gitService.checkout(ws, body, ctx.userId()));
        }));
    }
}
