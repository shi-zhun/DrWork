package com.drwork.agent.agent.subagent;

import com.drwork.agent.agent.memory.Message;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.SessionEntity;
import com.drwork.agent.entity.SubagentRunEntity;
import com.drwork.agent.entity.WorkspaceArtifactEntity;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.SessionRepository;
import com.drwork.agent.repository.SubagentRunRepository;
import com.drwork.agent.repository.WorkspaceRepository;
import com.drwork.agent.workspace.ArtifactPathPolicy;
import com.drwork.agent.workspace.ArtifactRegistryService;
import com.drwork.agent.workspace.WorkspaceIntent;
import com.drwork.agent.workspace.WorkspacePathResolver;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 子智能体执行记录（V4.1 多 Agent 面板 / 只读子对话 / 子任务产物自动登记）。
 *
 * <p>放入口只有 {@link SubagentService}：子任务结束时写下转录与结案报告，随后按
 * {@code changes} 把子任务新建/修改成功的文件补登记为父会话产物（已通过 present_files
 * 声明过的路径不重复覆盖说明）。查询入口供只读子对话接口使用，按父会话归属校验。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubagentRunService {

    private final SubagentRunRepository repository;
    private final SessionRepository sessionRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspacePathResolver pathResolver;
    private final ArtifactRegistryService artifactRegistry;
    private final ObjectMapper mapper = new ObjectMapper();

    /** 面板列表项 */
    public record RunSummary(String id, String taskCallId, String parentSessionId, String description,
                             String status, String model, int rounds, int toolCalls, long tokens,
                             LocalDateTime createdAt, LocalDateTime finishedAt) {
    }

    /** 子对话里的单条消息（system 契约不入库也不展示） */
    public record TranscriptMessage(String role, String content, String reasoningContent, String model,
                                    List<Map<String, Object>> toolCalls, String toolCallId, String name) {
    }

    /** 只读子对话详情 */
    public record RunDetail(RunSummary run, String prompt, String report, List<TranscriptMessage> messages) {
    }

    public List<RunSummary> list(String parentSessionId) {
        if (parentSessionId == null || parentSessionId.isBlank()) return List.of();
        return repository.findByParentSessionIdOrderByCreatedAtAsc(parentSessionId)
                .stream().map(SubagentRunService::summary).toList();
    }

    public RunDetail detail(String parentSessionId, String runId) {
        SubagentRunEntity e = repository.findById(runId)
                .filter(x -> parentSessionId != null && parentSessionId.equals(x.getParentSessionId()))
                .orElseThrow(() -> new BusinessException(404, "子任务不存在: " + runId));
        return new RunDetail(summary(e), e.getPrompt(), e.getReportText(), parseTranscript(e.getTranscriptJson()));
    }

    /**
     * 记录一次子任务并补登记产物。任何持久化/产物失败都不能打断主对话回报
     * （报告已经算出来了，面板少一条记录比整轮对话失败更可接受）。
     */
    public void record(SubagentTaskRequest task, SubagentRun run, String status, SubagentReport report,
                       String reportText, List<Message> messages, Map<String, String> changes,
                       int rounds, int toolCalls) {
        try {
            SubagentRunEntity e = new SubagentRunEntity();
            e.setId(run != null ? run.runId() : "sub_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
            e.setParentSessionId(task.parentSessionId());
            e.setTaskCallId(task.taskCallId());
            e.setDescription(task.description());
            e.setPrompt(task.prompt());
            e.setStatus(status);
            e.setModel(task.modelName());
            e.setRounds(rounds);
            e.setToolCalls(toolCalls);
            e.setTokens(report == null ? 0 : report.tokens());
            e.setTranscriptJson(mapper.writeValueAsString(toTranscript(messages)));
            e.setReportText(reportText);
            e.setCreatedAt(run != null ? run.startedAt() : LocalDateTime.now());
            e.setFinishedAt(LocalDateTime.now());
            repository.save(e);
        } catch (Exception ex) {
            log.warn("子任务记录保存失败: session={}, err={}", task.parentSessionId(), ex.getMessage());
        }
        registerChangedFiles(task.parentSessionId(), task.description(), changes);
    }

    // ===== 子任务产物自动登记 =====

    private void registerChangedFiles(String sessionId, String description, Map<String, String> changes) {
        if (changes == null || changes.isEmpty()) return;
        synchronized (this) {
            try {
                SessionEntity session = sessionRepository.findById(sessionId).orElse(null);
                if (session == null || session.getWorkspaceId() == null || session.getWorkspaceId().isBlank()) return;
                WorkspaceEntity workspace = workspaceRepository.findById(session.getWorkspaceId()).orElse(null);
                if (workspace == null) return;

                Set<String> existing = new HashSet<>();
                for (WorkspaceArtifactEntity row : artifactRegistry.listSession(sessionId)) {
                    existing.add(row.getPathKey());
                }
                List<String> toPresent = new ArrayList<>();
                for (Map.Entry<String, String> item : changes.entrySet()) {
                    if (item.getValue() == null || item.getValue().contains("删除")) continue;
                    try {
                        String path = ArtifactPathPolicy.sanitize(item.getKey());
                        String key = ArtifactPathPolicy.keyOf(path);
                        if (existing.contains(key)) continue;
                        if (!Files.isRegularFile(pathResolver.resolve(workspace, path, WorkspaceIntent.READ))) continue;
                        existing.add(key);
                        toPresent.add(path);
                    } catch (Exception ignored) {
                        // 单条路径不可交付（越界/已删除/敏感目录）不拖垮其它路径
                    }
                }
                if (toPresent.isEmpty()) return;
                String note = "来自子任务：" + (description == null ? "" : description.trim());
                if (note.length() > 512) note = note.substring(0, 512);
                artifactRegistry.present(workspace, sessionId, toPresent, note);
            } catch (Exception ex) {
                log.warn("子任务产物自动登记失败: session={}, err={}", sessionId, ex.getMessage());
            }
        }
    }

    // ===== 转录转换 =====

    private static List<TranscriptMessage> toTranscript(List<Message> messages) {
        List<TranscriptMessage> out = new ArrayList<>();
        if (messages == null) return out;
        for (Message m : messages) {
            if (m == null || "system".equals(m.getRole())) continue;
            out.add(new TranscriptMessage(m.getRole(), m.getContent(), m.getReasoningContent(), m.getModel(),
                    m.getToolCalls(), m.getToolCallId(), m.getName()));
        }
        return out;
    }

    private List<TranscriptMessage> parseTranscript(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return mapper.readValue(json, new TypeReference<List<TranscriptMessage>>() { });
        } catch (Exception e) {
            log.warn("子任务转录解析失败: {}", e.getMessage());
            return List.of();
        }
    }

    private static RunSummary summary(SubagentRunEntity e) {
        return new RunSummary(e.getId(), e.getTaskCallId(), e.getParentSessionId(), e.getDescription(),
                e.getStatus(), e.getModel(), e.getRounds(), e.getToolCalls(), e.getTokens(),
                e.getCreatedAt(), e.getFinishedAt());
    }
}
