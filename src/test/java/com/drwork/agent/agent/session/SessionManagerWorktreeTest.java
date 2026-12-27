package com.drwork.agent.agent.session;

import com.drwork.agent.agent.feedback.FeedbackService;
import com.drwork.agent.agent.memory.ChatMemory;
import com.drwork.agent.config.AgentProperties;
import com.drwork.agent.dto.SessionDTO;
import com.drwork.agent.entity.SessionEntity;
import com.drwork.agent.entity.SessionWorktreeEntity;
import com.drwork.agent.model.registry.ModelRegistry;
import com.drwork.agent.repository.MessageRepository;
import com.drwork.agent.repository.SessionRepository;
import com.drwork.agent.repository.SessionWorktreeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

/** V4.2: 会话 DTO 批量补齐 Worktree 信息（不 N+1）与 isWorktreeSession。 */
class SessionManagerWorktreeTest {

    private SessionRepository sessionRepository;
    private MessageRepository messageRepository;
    private SessionWorktreeRepository worktreeRepository;
    private SessionManager manager;

    @BeforeEach
    void setUp() {
        sessionRepository = mock(SessionRepository.class);
        messageRepository = mock(MessageRepository.class);
        worktreeRepository = mock(SessionWorktreeRepository.class);
        manager = new SessionManager(sessionRepository, messageRepository, mock(ChatMemory.class),
                new AgentProperties(), mock(ModelRegistry.class), mock(FeedbackService.class),
                mock(SessionCleanupService.class), worktreeRepository);
    }

    private SessionEntity session(String id, String workspaceId) {
        SessionEntity e = new SessionEntity();
        e.setId(id);
        e.setTitle("t-" + id);
        e.setMode("agent");
        e.setUserId("u1");
        e.setWorkspaceId(workspaceId);
        e.setSource("user");
        e.setCreatedAt(LocalDateTime.now());
        e.setUpdatedAt(LocalDateTime.now());
        return e;
    }

    private SessionWorktreeEntity worktree(String sessionId, String parentWs, String wtWs) {
        SessionWorktreeEntity w = new SessionWorktreeEntity();
        w.setId("wt_" + sessionId);
        w.setSessionId(sessionId);
        w.setParentWorkspaceId(parentWs);
        w.setWorktreeWorkspaceId(wtWs);
        w.setPath("/data/worktrees/" + parentWs + "/wt_" + sessionId);
        w.setBranch("drwork/main-abcd1234");
        w.setBaseType("local");
        w.setBaseBranch("main");
        w.setBaseCommit("abc123");
        w.setCreatedAt(LocalDateTime.now());
        w.setUpdatedAt(LocalDateTime.now());
        return w;
    }

    @Test
    void 单会话查询补齐worktree视图() {
        when(sessionRepository.findById("s1")).thenReturn(Optional.of(session("s1", "ws_wt_1")));
        when(worktreeRepository.findBySessionId("s1")).thenReturn(Optional.of(worktree("s1", "ws_parent", "ws_wt_1")));

        SessionDTO dto = manager.getSession("s1");
        assertNotNull(dto.getWorktree());
        assertEquals("ws_parent", dto.getWorktree().parentWorkspaceId());
        assertEquals("ws_wt_1", dto.getWorkspaceId());
        assertEquals("drwork/main-abcd1234", dto.getWorktree().branch());
        assertTrue(manager.isWorktreeSession("s1"));
        assertFalse(manager.isWorktreeSession("nope"));
        assertFalse(manager.isWorktreeSession(null));
    }

    @Test
    void 列表一次批量查询补齐_普通会话为null() {
        SessionEntity s1 = session("s1", "ws_wt_1");
        SessionEntity s2 = session("s2", "ws_parent");
        when(sessionRepository.findByUserIdAndSourceInAndModeInOrderByUpdatedAtDesc(
                eq("u1"), anyList(), anyList())).thenReturn(List.of(s1, s2));
        when(messageRepository.findLatestDialogBySessionIds(anyList())).thenReturn(List.of());
        when(worktreeRepository.findBySessionIdIn(List.of("s1", "s2")))
                .thenReturn(List.of(worktree("s1", "ws_parent", "ws_wt_1")));

        List<SessionDTO> list = manager.listSessions("u1", false, List.of("user"), List.of("agent"));
        assertEquals(2, list.size());
        SessionDTO d1 = list.stream().filter(d -> d.getId().equals("s1")).findFirst().orElseThrow();
        SessionDTO d2 = list.stream().filter(d -> d.getId().equals("s2")).findFirst().orElseThrow();
        assertNotNull(d1.getWorktree());
        assertNull(d2.getWorktree());
        verify(worktreeRepository, times(1)).findBySessionIdIn(anyList());
        verify(worktreeRepository, never()).findBySessionId(anyString());
    }
}
