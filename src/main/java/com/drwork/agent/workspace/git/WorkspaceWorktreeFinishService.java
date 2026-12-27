package com.drwork.agent.workspace.git;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.SessionEntity;
import com.drwork.agent.entity.SessionWorktreeEntity;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.SessionRepository;
import com.drwork.agent.repository.SessionWorktreeRepository;
import com.drwork.agent.workspace.GitConfig;
import com.drwork.agent.workspace.git.WorkspaceWorktreeInspectService.Eval;
import com.drwork.agent.workspace.git.WorktreeDtos.BatchCleanupResult;
import com.drwork.agent.workspace.git.WorktreeDtos.CandidatesView;
import com.drwork.agent.workspace.git.WorktreeDtos.ChangesView;
import com.drwork.agent.workspace.git.WorktreeDtos.CleanupCandidate;
import com.drwork.agent.workspace.git.WorktreeDtos.CleanupItem;
import com.drwork.agent.workspace.git.WorktreeDtos.CleanupResult;
import com.drwork.agent.workspace.git.WorktreeDtos.CommitCommand;
import com.drwork.agent.workspace.git.WorktreeDtos.DetailView;
import com.drwork.agent.workspace.git.WorktreeDtos.DiffView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * Worktree 收尾写操作（V4.2 worktree-finish）：提交/合并回基础分支/单任务清理/批量清理。
 * <p>
 * 所有写操作按**父空间 ID** 加 {@link WorkspaceGitLocks} 锁；只读详情/改动/diff 与安全判定在
 * {@link WorkspaceWorktreeInspectService}，本类复用同一个 {@link WorkspaceWorktreeInspectService#evaluate}
 * 保证候选、批量清理与单任务清理的判定一致。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceWorktreeFinishService {

    private static final int MAX_BATCH = 200;

    private final GitConfig gitConfig;
    private final GitProcessRunner runner;
    private final WorkspaceGitLocks locks;
    private final SessionWorktreeRepository worktreeRepository;
    private final SessionRepository sessionRepository;
    private final AuditService auditService;
    private final WorkspaceWorktreeInspectService inspectService;

    public void requireEnabled() {
        if (gitConfig == null || !gitConfig.isEnabled()) {
            throw new BusinessException(503, "分支开发模式未启用(agent.workspace.git.enabled=false)");
        }
    }

    // ===== 只读代理（Controller 统一走本服务入口） =====

    public DetailView detail(String sessionId, String userId) {
        return inspectService.detail(sessionId, userId);
    }

    public ChangesView changes(String sessionId) {
        return inspectService.changes(sessionId);
    }

    public DiffView diff(String sessionId, String path) {
        return inspectService.diff(sessionId, path);
    }

    // ===== 提交 =====

    public DetailView commit(String sessionId, CommitCommand cmd, String userId) {
        SessionWorktreeEntity row = inspectService.requireWorktree(sessionId);
        requireActive(row, "当前状态不可提交");
        if (cmd == null) throw new BusinessException(400, "缺少请求体");
        String message = cmd.message() == null ? "" : cmd.message().trim();
        if (message.isEmpty()) throw new BusinessException(400, "请填写提交信息");
        List<String> paths = validateCommitPaths(cmd.paths());
        ReentrantLock lock = locks.lockFor(row.getParentWorkspaceId());
        lock.lock();
        try {
            Path wt = WorkspaceWorktreeInspectService.worktreePath(row);
            int timeout = inspectService.checkoutTimeout();
            GitProcessRunner.Result tree = runner.run(wt, List.of("write-tree"), timeout);
            if (!tree.ok()) throw new BusinessException(500, "读取暂存区失败：" + sanitize(firstLine(tree.output())));
            String origTree = tree.output().trim();
            List<String> addArgs = new ArrayList<>(List.of("add", "-A", "--"));
            if (paths.isEmpty()) addArgs.add("."); else addArgs.addAll(paths);
            GitProcessRunner.Result add = runner.run(wt, addArgs, timeout);
            if (!add.ok()) {
                runner.run(wt, List.of("read-tree", origTree), timeout);
                throw new BusinessException(400, "暂存改动失败：" + sanitize(firstLine(add.output())));
            }
            GitProcessRunner.Result diff = runner.run(wt, List.of("diff", "--cached", "--quiet"), timeout);
            if (diff.timedOut() || diff.exitCode() == 0) {
                runner.run(wt, List.of("read-tree", origTree), timeout);
                throw new BusinessException(400, diff.timedOut() ? "检查暂存区超时" : "没有可提交的改动");
            }
            GitProcessRunner.Result commit = runner.run(wt, List.of("commit", "-m", message), timeout);
            if (!commit.ok()) {
                runner.run(wt, List.of("read-tree", origTree), timeout);
                throw new BusinessException(400, "提交失败：" + sanitize(firstLine(commit.output())));
            }
        } finally {
            lock.unlock();
        }
        audit("workspace_worktree_commit", row.getParentWorkspaceId(), userId,
                detailMap(row, "message", truncate(message, 200)));
        return inspectService.detail(sessionId, userId);
    }

    // ===== 合并回基础分支 =====

    public DetailView merge(String sessionId, String userId) {
        SessionWorktreeEntity row = inspectService.requireWorktree(sessionId);
        requireActive(row, "当前状态不可合并");
        ReentrantLock lock = locks.lockFor(row.getParentWorkspaceId());
        lock.lock();
        try {
            WorkspaceEntity parent = inspectService.parentOf(row);
            if (parent == null) throw new BusinessException(409, "父空间不存在，无法合并");
            Path parentRoot = WorkspaceWorktreeInspectService.repoRoot(parent);
            GitStatusParser.Parsed ws = inspectService.worktreeStatus(row);
            if (ws == null) throw new BusinessException(409, "无法确认 Worktree 状态");
            if (WorkspaceWorktreeInspectService.isDirty(ws)) {
                throw new BusinessException(409, "Worktree 有未提交的改动，请先提交或清理后再合并");
            }
            if (!inspectService.refExists(parentRoot, "refs/heads/" + row.getBaseBranch())) {
                throw new BusinessException(409, "本地不存在基础分支「" + row.getBaseBranch() + "」，请先创建本地分支后再合并");
            }
            if (!row.getBaseBranch().equals(inspectService.currentBranch(parentRoot))) {
                throw new BusinessException(409, "请先在空间中切换到基础分支「" + row.getBaseBranch() + "」后再合并");
            }
            if (!inspectService.isCleanRepo(parentRoot)) {
                throw new BusinessException(409, "空间有未提交改动，请先处理后再合并");
            }

            int timeout = gitConfig.getWorktreeTimeoutSeconds() > 0 ? gitConfig.getWorktreeTimeoutSeconds() : 120;
            GitProcessRunner.Result r = runner.run(parentRoot, List.of("merge", "--no-ff",
                    "-m", "merge: " + row.getBranch() + " into " + row.getBaseBranch(), row.getBranch()), timeout);
            if (!r.ok()) {
                String conflicts = conflictFiles(parentRoot);
                runner.run(parentRoot, List.of("merge", "--abort"), timeout);
                String detail = !conflicts.isEmpty() ? "存在合并冲突：" + conflicts
                        : sanitize(firstLine(r.output()));
                throw new BusinessException(r.timedOut() ? 500 : 409,
                        "合并失败，已中止并恢复原空间：" + detail);
            }
            LocalDateTime now = LocalDateTime.now();
            row.setStatus(SessionWorktreeEntity.STATUS_MERGED);
            row.setMergedAt(now);
            row.setUpdatedAt(now);
            worktreeRepository.save(row);
            audit("workspace_worktree_merge", row.getParentWorkspaceId(), userId, detailMap(row, "result", "merged"));
        } finally {
            lock.unlock();
        }
        return inspectService.detail(sessionId, userId);
    }

    // ===== 单任务清理 / 批量清理 =====

    public CleanupResult cleanup(String sessionId, boolean force, String userId) {
        SessionWorktreeEntity row = inspectService.requireWorktree(sessionId);
        if (SessionWorktreeEntity.STATUS_CLEANED.equals(WorkspaceWorktreeInspectService.statusOf(row))) {
            return new CleanupResult(true, null, SessionWorktreeEntity.STATUS_CLEANED);
        }
        ReentrantLock lock = locks.lockFor(row.getParentWorkspaceId());
        lock.lock();
        try {
            return doCleanup(row, force, userId);
        } finally {
            lock.unlock();
        }
    }

    /** 调用方必须已持有父空间锁 */
    private CleanupResult doCleanup(SessionWorktreeEntity row, boolean force, String userId) {
        if (!force) {
            Eval eval = inspectService.evaluate(row);
            if (!eval.cleanable()) throw new BusinessException(409, "无法清理：" + eval.skipReason());
        }
        WorkspaceEntity parent = inspectService.parentOf(row);
        if (parent == null) throw new BusinessException(409, "父空间不存在，无法清理 Worktree");
        Path parentRoot = WorkspaceWorktreeInspectService.repoRoot(parent);
        Path wt = WorkspaceWorktreeInspectService.worktreePath(row);
        int timeout = inspectService.checkoutTimeout();
        List<String> rmArgs = new ArrayList<>(List.of("worktree", "remove"));
        if (force) rmArgs.add("--force");
        rmArgs.add(wt.toString());
        GitProcessRunner.Result rm = runner.run(parentRoot, rmArgs, timeout);
        if (!rm.ok() && Files.exists(wt)) {
            throw new BusinessException(500, "清理 Worktree 失败：" + sanitize(firstLine(rm.output())));
        }
        String branchRef = "refs/heads/" + row.getBranch();
        if (inspectService.refExists(parentRoot, branchRef)) {
            GitProcessRunner.Result br = runner.run(parentRoot, List.of("branch", "-D", row.getBranch()), timeout);
            if (!br.ok() && inspectService.refExists(parentRoot, branchRef)) {
                throw new BusinessException(500, "删除任务分支失败：" + sanitize(firstLine(br.output())));
            }
        }
        runner.run(parentRoot, List.of("worktree", "prune"), timeout);
        deleteDirectory(wt);
        LocalDateTime now = LocalDateTime.now();
        row.setStatus(SessionWorktreeEntity.STATUS_CLEANED);
        row.setCleanedAt(now);
        row.setUpdatedAt(now);
        worktreeRepository.save(row);
        audit("workspace_worktree_cleanup", row.getParentWorkspaceId(), userId,
                detailMap(row, "mode", force ? "force" : "clean"));
        return new CleanupResult(true, null, SessionWorktreeEntity.STATUS_CLEANED);
    }

    public CandidatesView candidates(String parentWorkspaceId, Integer days) {
        if (days != null && days <= 0) throw new BusinessException(400, "days 必须是正整数");
        LocalDateTime cutoff = days == null ? null : LocalDateTime.now().minusDays(days);
        List<SessionWorktreeEntity> rows = worktreeRepository
                .findByParentWorkspaceIdAndStatusNot(parentWorkspaceId, SessionWorktreeEntity.STATUS_CLEANED);
        if (rows == null) rows = List.of();
        List<SessionWorktreeEntity> filtered = new ArrayList<>();
        for (SessionWorktreeEntity r : rows) {
            if (cutoff != null && (r.getCreatedAt() == null || !r.getCreatedAt().isBefore(cutoff))) continue;
            filtered.add(r);
        }
        Map<String, String> titles = new HashMap<>();
        if (!filtered.isEmpty()) {
            List<String> ids = filtered.stream().map(SessionWorktreeEntity::getSessionId).toList();
            for (SessionEntity s : sessionRepository.findAllById(ids)) titles.put(s.getId(), s.getTitle());
        }
        filtered.sort(Comparator.comparing(SessionWorktreeEntity::getCreatedAt,
                Comparator.nullsLast(Comparator.naturalOrder())));
        List<CleanupCandidate> items = new ArrayList<>();
        for (SessionWorktreeEntity r : filtered) {
            Eval eval = inspectService.evaluate(r);
            items.add(new CleanupCandidate(r.getSessionId(), titles.get(r.getSessionId()), r.getBranch(),
                    r.getBaseBranch(), r.getCreatedAt(), WorkspaceWorktreeInspectService.statusOf(r),
                    eval.dirty(), eval.cleanable(), eval.skipReason()));
        }
        return new CandidatesView(List.copyOf(items), items.size());
    }

    public BatchCleanupResult batchCleanup(String parentWorkspaceId, List<String> sessionIds, String userId) {
        if (sessionIds == null || sessionIds.isEmpty()) throw new BusinessException(400, "请选择要清理的 Worktree 任务");
        if (sessionIds.size() > MAX_BATCH) throw new BusinessException(400, "一次最多清理 " + MAX_BATCH + " 个任务");
        ReentrantLock lock = locks.lockFor(parentWorkspaceId);
        lock.lock();
        try {
            List<CleanupItem> items = new ArrayList<>();
            int cleaned = 0;
            for (String sid : sessionIds) {
                if (sid == null || sid.isBlank()) {
                    items.add(new CleanupItem(sid, false, "不属于该空间"));
                    continue;
                }
                SessionWorktreeEntity row = worktreeRepository.findBySessionId(sid).orElse(null);
                if (row == null || !parentWorkspaceId.equals(row.getParentWorkspaceId())) {
                    items.add(new CleanupItem(sid, false, "不属于该空间"));
                    continue;
                }
                if (SessionWorktreeEntity.STATUS_CLEANED.equals(WorkspaceWorktreeInspectService.statusOf(row))) {
                    items.add(new CleanupItem(sid, false, "Worktree 已清理"));
                    continue;
                }
                Eval eval = inspectService.evaluate(row);
                if (!eval.cleanable()) {
                    items.add(new CleanupItem(sid, false, eval.skipReason()));
                    continue;
                }
                try {
                    doCleanup(row, false, userId);
                    cleaned++;
                    items.add(new CleanupItem(sid, true, null));
                } catch (BusinessException e) {
                    items.add(new CleanupItem(sid, false, sanitize(e.getMessage())));
                }
            }
            return new BatchCleanupResult(cleaned, List.copyOf(items));
        } finally {
            lock.unlock();
        }
    }

    // ===== 辅助 =====

    private void requireActive(SessionWorktreeEntity row, String message) {
        String st = WorkspaceWorktreeInspectService.statusOf(row);
        if (!SessionWorktreeEntity.STATUS_ACTIVE.equals(st)) {
            throw new BusinessException(409,
                    SessionWorktreeEntity.STATUS_CLEANED.equals(st) ? "Worktree 已清理" : message);
        }
    }

    private String conflictFiles(Path parentRoot) {
        GitProcessRunner.Result r = runner.run(parentRoot,
                List.of("diff", "--name-only", "--diff-filter=UD", "-z"), inspectService.statusTimeout());
        if (!r.ok()) return "";
        List<String> out = new ArrayList<>();
        for (String token : r.output().split("\0", -1)) {
            if (!token.isBlank()) out.add(token);
            if (out.size() >= 10) break;
        }
        return String.join("、", out);
    }

    private void deleteDirectory(Path dir) {
        if (!Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 目录可能被占用（Windows/IDE），留给后续清理
                }
            });
        } catch (IOException e) {
            log.warn("兜底删除 Worktree 目录失败: {}", dir);
        }
    }

    private static List<String> validateCommitPaths(List<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        for (String p : raw) {
            if (p == null || p.isBlank()) continue;
            String s = p.trim().replace('\\', '/');
            if (s.startsWith("/") || s.matches("^[A-Za-z]:.*") || s.indexOf('\0') >= 0) {
                throw new BusinessException(400, "非法的提交路径: " + p);
            }
            for (String seg : s.split("/")) {
                if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg) || ".git".equals(seg)) {
                    throw new BusinessException(400, "非法的提交路径: " + p);
                }
            }
            out.add(s);
        }
        return out;
    }

    private void audit(String action, String wsId, String userId, Map<String, Object> detail) {
        auditService.record(action, "workspace", wsId, detail, userId);
    }

    private static Map<String, Object> detailMap(SessionWorktreeEntity row, String key, String value) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("sessionId", row.getSessionId());
        detail.put("branch", row.getBranch());
        detail.put(key, value);
        return detail;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    static String sanitize(String text) {
        if (text == null) return "";
        String t = text
                .replaceAll("(?i)[a-z][a-z0-9+.-]*://\\S+", "<remote>")
                .replaceAll("\\S+@\\S+:\\S+", "<remote>");
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }

    private static String firstLine(String output) {
        if (output == null) return "";
        for (String line : output.split("\\R")) {
            String t = line.trim();
            if (!t.isEmpty()) return sanitize(t);
        }
        return "";
    }
}
