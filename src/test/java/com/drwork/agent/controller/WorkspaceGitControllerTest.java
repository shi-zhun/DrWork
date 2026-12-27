package com.drwork.agent.controller;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.auth.ownership.AuthContext;
import com.drwork.agent.auth.ownership.OwnershipGuard;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.workspace.WorkspaceService;
import com.drwork.agent.workspace.git.GitDtos;
import com.drwork.agent.workspace.git.WorkspaceGitService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** git-branch 控制器：开关 503、归属 404、参数透传与 Result 包装。 */
class WorkspaceGitControllerTest {

    private WorkspaceGitService gitService;
    private WorkspaceService workspaceService;
    private OwnershipGuard guard;
    private WorkspaceGitController controller;
    private WorkspaceEntity ws;

    @BeforeEach
    void setUp() {
        gitService = mock(WorkspaceGitService.class);
        workspaceService = mock(WorkspaceService.class);
        guard = mock(OwnershipGuard.class);
        when(guard.currentContext()).thenReturn(Mono.just(new AuthContext("u1", false, true)));
        ws = new WorkspaceEntity();
        ws.setId("ws_1");
        ws.setUserId("u1");
        ws.setRootPath("/tmp/ws");
        when(workspaceService.requireOwned(eq("ws_1"), anyString(), anyBoolean())).thenReturn(ws);
        controller = new WorkspaceGitController(gitService, workspaceService, guard);
    }

    @Test
    void 状态端点透传并包装Result() {
        GitDtos.StatusView view = new GitDtos.StatusView(true, "main", false, "abc1234", true,
                0, 0, 0, 0, 0, 0, List.of(), false);
        when(gitService.status(ws)).thenReturn(view);

        StepVerifier.create(controller.status("ws_1"))
                .assertNext(r -> {
                    assertEquals(200, r.getCode());
                    assertEquals("main", r.getData().branch());
                })
                .verifyComplete();
        verify(gitService).requireEnabled();
        verify(workspaceService).requireOwned("ws_1", "u1", false);
    }

    @Test
    void 开关关闭返回503且不查归属() {
        doThrow(new BusinessException(503, "分支开发模式未启用(agent.workspace.git.enabled=false)"))
                .when(gitService).requireEnabled();

        StepVerifier.create(controller.status("ws_1"))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 503)
                .verify();
        verify(workspaceService, org.mockito.Mockito.never()).requireOwned(anyString(), anyString(), anyBoolean());
    }

    @Test
    void 越权或不存在返回404() {
        when(workspaceService.requireOwned(eq("ws_1"), anyString(), anyBoolean()))
                .thenThrow(new BusinessException(404, "工作区不存在: ws_1"));

        StepVerifier.create(controller.branches("ws_1", false))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 404)
                .verify();
    }

    @Test
    void 分支端点透传refresh参数() {
        GitDtos.BranchesView view = new GitDtos.BranchesView("main", false,
                List.of("main"), List.of(), false, true, null);
        when(gitService.branches(ws, true)).thenReturn(view);

        StepVerifier.create(controller.branches("ws_1", true))
                .assertNext(r -> assertEquals(true, r.getData().fetched()))
                .verifyComplete();
        verify(gitService).branches(ws, true);
    }

    @Test
    void 初始化仓库端点透传初始分支与当前用户ID() {
        GitDtos.InitResult res = new GitDtos.InitResult("master");
        when(gitService.initRepository(ws, "master", "u1")).thenReturn(res);

        StepVerifier.create(controller.initRepository("ws_1", new GitDtos.InitCommand("master")))
                .assertNext(r -> {
                    assertEquals(200, r.getCode());
                    assertEquals("master", r.getData().branch());
                })
                .verifyComplete();
        verify(gitService).requireEnabled();
        verify(gitService).initRepository(ws, "master", "u1");
    }

    @Test
    void 新建分支端点透传分支名与当前用户ID() {
        GitDtos.CreateBranchResult res = new GitDtos.CreateBranchResult("feature/x", "main");
        when(gitService.createBranch(ws, "feature/x", "u1")).thenReturn(res);

        StepVerifier.create(controller.createBranch("ws_1", new GitDtos.CreateBranchCommand("feature/x")))
                .assertNext(r -> {
                    assertEquals(200, r.getCode());
                    assertEquals("feature/x", r.getData().branch());
                    assertEquals("main", r.getData().previousBranch());
                })
                .verifyComplete();
        verify(gitService).requireEnabled();
        verify(gitService).createBranch(ws, "feature/x", "u1");
    }

    @Test
    void 切换端点透传请求体与当前用户ID() {
        GitDtos.CheckoutCommand cmd = new GitDtos.CheckoutCommand(
                "local", "feature", null, null, null, null, null);
        GitDtos.CheckoutResult result = new GitDtos.CheckoutResult("feature", "main", "NONE", false, false);
        when(gitService.checkout(eq(ws), any(), eq("u1"))).thenReturn(result);

        StepVerifier.create(controller.checkout("ws_1", cmd))
                .assertNext(r -> {
                    assertEquals("feature", r.getData().branch());
                    assertEquals("main", r.getData().previousBranch());
                })
                .verifyComplete();
        verify(gitService).checkout(ws, cmd, "u1");
    }
}
