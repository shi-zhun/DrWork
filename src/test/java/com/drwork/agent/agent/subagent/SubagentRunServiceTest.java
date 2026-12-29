package com.drwork.agent.agent.subagent;

import com.drwork.agent.agent.memory.Message;
import com.drwork.agent.entity.SessionEntity;
import com.drwork.agent.entity.SubagentRunEntity;
import com.drwork.agent.entity.WorkspaceArtifactEntity;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.SessionRepository;
import com.drwork.agent.repository.SubagentRunRepository;
import com.drwork.agent.repository.WorkspaceRepository;
import com.drwork.agent.workspace.ArtifactRegistryService;
import com.drwork.agent.workspace.WorkspaceIntent;
import com.drwork.agent.workspace.WorkspacePathResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SubagentRunServiceTest {

    @TempDir
    Path tempDir;

    private static SubagentTaskRequest task() {
        SubagentTaskRequest req = SubagentTaskRequest.of("s1", "call_x", "u1", "改文件", "把 A 改成 B",
                null, new com.drwork.agent.dto.ChatRequest(), List.of(), List.of(), null,
                new AtomicLong(), 0, 0, 0);
        return req;
    }

    @Test
    @DisplayName("record: 保存子对话转录(不含 system)、状态/统计，并自动登记多个子任务产物")
    void recordPersistsTranscriptAndAutoRegistersArtifacts() throws Exception {
        Files.writeString(tempDir.resolve("new1.txt"), "a");
        Files.writeString(tempDir.resolve("new2.txt"), "b");
        Files.writeString(tempDir.resolve("keep.txt"), "c");

        SubagentRunRepository repo = mock(SubagentRunRepository.class);
        SessionRepository sessionRepo = mock(SessionRepository.class);
        WorkspaceRepository workspaceRepo = mock(WorkspaceRepository.class);
        WorkspacePathResolver resolver = mock(WorkspacePathResolver.class);
        ArtifactRegistryService registry = mock(ArtifactRegistryService.class);

        SessionEntity session = new SessionEntity();
        session.setId("s1");
        session.setWorkspaceId("w1");
        when(sessionRepo.findById("s1")).thenReturn(Optional.of(session));
        WorkspaceEntity workspace = new WorkspaceEntity();
        workspace.setId("w1");
        when(workspaceRepo.findById("w1")).thenReturn(Optional.of(workspace));
        WorkspaceArtifactEntity existing = new WorkspaceArtifactEntity();
        existing.setPathKey("keep.txt");
        when(registry.listSession("s1")).thenReturn(List.of(existing));
        when(resolver.resolve(eq(workspace), anyString(), eq(WorkspaceIntent.READ)))
                .thenAnswer(inv -> tempDir.resolve(inv.getArgument(1, String.class)));

        SubagentRunService service = new SubagentRunService(repo, sessionRepo, workspaceRepo, resolver, registry);
        SubagentRun run = new SubagentRun("sub_test1234", "s1");
        SubagentReport report = new SubagentReport("改文件", "完成", List.of("new1.txt（修改）"), "", 1,
                List.of(), 2, 30, false);
        Message assistant = new Message();
        assistant.setRole("assistant");
        assistant.setContent("先读文件");
        assistant.setReasoningContent("思考中");
        assistant.setModel("m1");
        assistant.setToolCalls(List.of(Map.of("id", "c1", "name", "workspace_read", "arguments", "{}")));
        Message tool = new Message();
        tool.setRole("tool");
        tool.setToolCallId("c1");
        tool.setName("workspace_read");
        tool.setContent("文件内容");
        List<Message> messages = List.of(Message.system("系统契约"), Message.user("把 A 改成 B"),
                assistant, tool, Message.assistant("完成", "最后思考", "m1"));

        service.record(task(), run, "done", report, "结案报告原文", messages,
                Map.of("new1.txt", "修改", "new2.txt", "新增", "delete.txt", "删除", "keep.txt", "修改"), 2, 1);

        ArgumentCaptor<SubagentRunEntity> captor = ArgumentCaptor.forClass(SubagentRunEntity.class);
        verify(repo).save(captor.capture());
        SubagentRunEntity saved = captor.getValue();
        assertEquals("sub_test1234", saved.getId());
        assertEquals("call_x", saved.getTaskCallId());
        assertEquals("done", saved.getStatus());
        assertEquals(2, saved.getRounds());
        assertEquals(1, saved.getToolCalls());
        assertEquals(30, saved.getTokens());
        assertEquals("结案报告原文", saved.getReportText());
        assertTrue(saved.getTranscriptJson().contains("把 A 改成 B"));
        assertTrue(saved.getTranscriptJson().contains("思考中"));
        assertTrue(saved.getTranscriptJson().contains("workspace_read"));
        assertFalse(saved.getTranscriptJson().contains("系统契约"), "system 契约不进入子对话转录");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> paths = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<String> note = ArgumentCaptor.forClass(String.class);
        verify(registry).present(eq(workspace), eq("s1"), paths.capture(), note.capture());
        assertEquals(java.util.Set.of("new1.txt", "new2.txt"), new java.util.HashSet<>(paths.getValue()),
                "只登记存在且非删除、未被 present_files 声明过的文件，且多个文件全部登记");
        assertTrue(note.getValue().startsWith("来自子任务：改文件"));
    }

    @Test
    @DisplayName("list/detail: 按父会话返回摘要；不存在或不属于该会话的子任务统一 404")
    void listAndDetail() {
        SubagentRunRepository repo = mock(SubagentRunRepository.class);
        SubagentRunService service = new SubagentRunService(repo, mock(SessionRepository.class),
                mock(WorkspaceRepository.class), mock(WorkspacePathResolver.class),
                mock(ArtifactRegistryService.class));
        SubagentRunEntity e = new SubagentRunEntity();
        e.setId("sub_1");
        e.setParentSessionId("s1");
        e.setTaskCallId("call_1");
        e.setDescription("改 A");
        e.setStatus("done");
        e.setRounds(2);
        e.setToolCalls(3);
        e.setTokens(45);
        e.setPrompt("请改 A");
        e.setReportText("## 子任务结案报告：改 A");
        e.setTranscriptJson("[{\"role\":\"user\",\"content\":\"请改 A\"}]");
        when(repo.findByParentSessionIdOrderByCreatedAtAsc("s1")).thenReturn(List.of(e));
        when(repo.findById("sub_1")).thenReturn(Optional.of(e));

        var list = service.list("s1");
        assertEquals(1, list.size());
        assertEquals("sub_1", list.get(0).id());
        assertEquals("call_1", list.get(0).taskCallId());
        assertEquals(45, list.get(0).tokens());

        var detail = service.detail("s1", "sub_1");
        assertEquals("请改 A", detail.prompt());
        assertEquals(1, detail.messages().size());
        assertEquals("user", detail.messages().get(0).role());

        org.junit.jupiter.api.Assertions.assertThrows(com.drwork.agent.common.exception.BusinessException.class,
                () -> service.detail("other-session", "sub_1"));
    }
}
