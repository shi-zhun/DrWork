package com.drwork.agent.controller;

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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * git-branch 控制器：开关 503、归属 404、守卫顺序（开关 → 归属 → 服务）。
 * <p>
 * 各写端点的参数透传由同一个守卫链保证，只保留一条代表性接线用例，避免把 mock 回显当测试。
 */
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
    void 状态端点先验开关再验归属并用鉴权用户() {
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
        verify(workspaceService, never()).requireOwned(anyString(), anyString(), anyBoolean());
    }

    @Test
    void 越权或不存在返回404() {
        when(workspaceService.requireOwned(eq("ws_1"), anyString(), anyBoolean()))
                .thenThrow(new BusinessException(404, "工作区不存在: ws_1"));

        StepVerifier.create(controller.branches("ws_1", false))
                .expectErrorMatches(e -> e instanceof BusinessException be && be.getCode() == 404)
                .verify();
        verify(gitService, never()).branches(any(), anyBoolean());
    }
}
