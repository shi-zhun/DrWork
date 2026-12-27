package com.drwork.agent.workspace.git;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.SessionWorktreeEntity;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.SessionWorktreeRepository;
import com.drwork.agent.repository.WorkspaceRepository;
import com.drwork.agent.workspace.GitConfig;
import com.drwork.agent.workspace.TextDiff;
import com.drwork.agent.workspace.WorkspaceIntent;
import com.drwork.agent.workspace.WorkspacePathResolver;
import com.drwork.agent.workspace.git.WorktreeDtos.ChangeItem;
import com.drwork.agent.workspace.git.WorktreeDtos.ChangesView;
import com.drwork.agent.workspace.git.WorktreeDtos.DetailView;
import com.drwork.agent.workspace.git.WorktreeDtos.DiffView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Worktree 任务只读视图（V4.2 worktree-finish）：详情、相对基础分支的改动清单、单文件 diff与安全判定。
 * <p>写操作（提交/合并/清理）在 {@link WorkspaceWorktreeFinishService}；两者共用本类里同包的
 * git 查询与 {@link #evaluate} 安全判定，避免"候选列表说能清、真正清理时判定不同"。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceWorktreeInspectService {

    private static final int MAX_TEXT_BYTES = 2 * 1024 * 1024;
    private static final int DIFF_CONTEXT = 3;
    private static final int DIFF_MAX_LINES = 2000;

    private final GitConfig gitConfig;
    private final GitProcessRunner runner;
    private final WorkspaceRepository workspaceRepository;
    private final SessionWorktreeRepository worktreeRepository;
    private final WorkspacePathResolver resolver;

    // ===== 详情 / 改动 / diff =====

    public DetailView detail(String sessionId, String userId) {
        SessionWorktreeEntity row = requireWorktree(sessionId);
        String st = statusOf(row);
        if (SessionWorktreeEntity.STATUS_CLEANED.equals(st)) return cleanedDetail(row);
        GitStatusParser.Parsed parsed = worktreeStatus(row);
        boolean dirty = parsed != null && isDirty(parsed);
        int staged = parsed == null ? 0 : parsed.staged();
        int unstaged = parsed == null ? 0 : parsed.unstaged();
        int untracked = parsed == null ? 0 : parsed.untracked();
        int conflicted = parsed == null ? 0 : parsed.conflicted();
        Eval eval = parsed == null ? Eval.unknown() : evaluateWithStatus(row, parsed);
        ChangesView changes = null;
        try {
            changes = buildChanges(row);
        } catch (BusinessException e) {
            log.debug("读取 Worktree 改动失败: session={}, {}", sessionId, e.getMessage());
        }
        int changedFiles = changes == null ? 0 : changes.fileCount();
        boolean truncated = changes != null && changes.truncated();
        int commitCount = commitCount(row);
        MergeCheck merge = checkMerge(row, st, parsed);
        return new DetailView(sessionId, st, row.getBranch(), row.getBaseType(), row.getBaseRemote(),
                row.getBaseBranch(), row.getBaseCommit(), row.getPath(), row.getMergedAt(), row.getCleanedAt(),
                dirty, staged, unstaged, untracked, conflicted, commitCount, changedFiles, truncated,
                eval.cleanable(), eval.skipReason(), merge.canMerge(), merge.reason());
    }

    private DetailView cleanedDetail(SessionWorktreeEntity row) {
        return new DetailView(row.getSessionId(), SessionWorktreeEntity.STATUS_CLEANED, row.getBranch(),
                row.getBaseType(), row.getBaseRemote(), row.getBaseBranch(), row.getBaseCommit(), row.getPath(),
                row.getMergedAt(), row.getCleanedAt(), false, 0, 0, 0, 0, 0, 0, false,
                false, "Worktree 已清理", false, "Worktree 已清理");
    }

    public ChangesView changes(String sessionId) {
        SessionWorktreeEntity row = requireWorktree(sessionId);
        requireNotCleaned(row);
        return buildChanges(row);
    }

    private ChangesView buildChanges(SessionWorktreeEntity row) {
        Path wt = worktreePath(row);
        int maxFiles = gitConfig.getMaxStatusFiles() > 0 ? gitConfig.getMaxStatusFiles() : 200;
        int timeout = statusTimeout();
        GitProcessRunner.Result ns = runner.run(wt,
                List.of("diff", "--no-renames", "--name-status", "-z", row.getBaseCommit()), timeout);
        if (!ns.ok()) throw new BusinessException(500, "读取 Worktree 改动失败：" + sanitize(firstLine(ns.output())));
        Map<String, String> types = new LinkedHashMap<>();
        String[] nsTokens = ns.output().split("\0", -1);
        for (int i = 0; i + 1 < nsTokens.length; i += 2) {
            String code = nsTokens[i];
            String p = nsTokens[i + 1];
            if (code.isEmpty() || p.isEmpty()) continue;
            types.put(p, changeType(code.charAt(0)));
        }
        Map<String, int[]> stats = new HashMap<>();
        Set<String> binaries = new HashSet<>();
        GitProcessRunner.Result num = runner.run(wt,
                List.of("diff", "--no-renames", "--numstat", "-z", row.getBaseCommit()), timeout);
        if (num.ok()) {
            for (String token : num.output().split("\0", -1)) {
                if (token.isEmpty()) continue;
                String[] parts = token.split("\t", 3);
                if (parts.length < 3 || parts[2].isEmpty()) continue;
                if ("-".equals(parts[0])) {
                    binaries.add(parts[2]);
                } else {
                    try {
                        stats.put(parts[2], new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])});
                    } catch (NumberFormatException ignored) {
                        // 单条统计坏掉不影响其余文件
                    }
                }
            }
        }
        List<ChangeItem> files = new ArrayList<>();
        for (Map.Entry<String, String> e : types.entrySet()) {
            int[] st = stats.getOrDefault(e.getKey(), new int[]{0, 0});
            files.add(new ChangeItem(e.getKey(), e.getValue(), st[0], st[1], binaries.contains(e.getKey()), false));
        }
        // 未跟踪文件不在 git diff 里，从 status --porcelain 补（忽略 .gitignore 忽略项）
        GitProcessRunner.Result st = runner.run(wt, List.of("status", "--porcelain=v1", "-z"), timeout);
        if (st.ok()) {
            for (String t : st.output().split("\0", -1)) {
                if (t.length() < 4 || !"??".equals(t.substring(0, 2))) continue;
                String p = t.substring(3);
                if (types.containsKey(p)) continue;
                UntrackedInfo info = untrackedInfo(wt.resolve(p));
                files.add(new ChangeItem(p, "added", info.added(), 0, info.binary(), true));
            }
        }
        files.sort(Comparator.comparing(ChangeItem::path));
        int total = files.size();
        boolean truncated = total > maxFiles;
        if (truncated) files = new ArrayList<>(files.subList(0, maxFiles));
        return new ChangesView(total, truncated, List.copyOf(files));
    }

    private UntrackedInfo untrackedInfo(Path file) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_TEXT_BYTES) return new UntrackedInfo(0, false);
            byte[] bytes = Files.readAllBytes(file);
            if (looksBinary(bytes)) return new UntrackedInfo(0, true);
            String text = new String(bytes, StandardCharsets.UTF_8);
            int lines = text.isEmpty() ? 0 : text.split("\n", -1).length;
            if (text.endsWith("\n")) lines--;
            return new UntrackedInfo(Math.max(lines, 0), false);
        } catch (IOException e) {
            return new UntrackedInfo(0, false);
        }
    }

    public DiffView diff(String sessionId, String rawPath) {
        SessionWorktreeEntity row = requireWorktree(sessionId);
        requireNotCleaned(row);
        if (rawPath == null || rawPath.isBlank()) throw new BusinessException(400, "请提供文件路径");
        String rel = String.valueOf(rawPath).replace('\\', '/').trim();
        for (String seg : rel.split("/")) {
            if (".git".equalsIgnoreCase(seg)) throw new BusinessException(403, "不允许访问 .git 内部路径");
        }
        WorkspaceEntity internal = workspaceRepository.findById(row.getWorktreeWorkspaceId())
                .orElseThrow(() -> new BusinessException(404, "Worktree 空间不存在"));
        Path target = resolver.resolve(internal, rel, WorkspaceIntent.READ);
        rel = resolver.relative(target, Paths.get(internal.getRootPath()));
        Path wt = worktreePath(row);
        int timeout = statusTimeout();

        long beforeSize = catFileSize(wt, row.getBaseCommit() + ":" + rel, timeout);
        String beforeText = "";
        boolean truncated = false;
        boolean binary = false;
        if (beforeSize > MAX_TEXT_BYTES) {
            truncated = true;
        } else if (beforeSize >= 0) {
            GitProcessRunner.Result show = runner.run(wt,
                    List.of("show", row.getBaseCommit() + ":" + rel), timeout);
            if (show.ok()) beforeText = show.output();
            binary = beforeText.indexOf('\0') >= 0;
        }
        String afterText = "";
        if (Files.exists(target)) {
            try {
                if (!Files.isRegularFile(target) || Files.size(target) > MAX_TEXT_BYTES) {
                    truncated = true;
                } else {
                    byte[] bytes = Files.readAllBytes(target);
                    binary = binary || looksBinary(bytes);
                    afterText = new String(bytes, StandardCharsets.UTF_8);
                }
            } catch (IOException e) {
                truncated = true;
            }
        }
        if (binary) {
            return new DiffView(rel, List.of(), 0, 0, true, false, false, "二进制文件, 不生成 diff");
        }
        if (truncated) {
            return new DiffView(rel, List.of(), 0, 0, false, true, false, "文件过大, 未生成 diff");
        }
        TextDiff.Result d = TextDiff.unified(beforeText, afterText, DIFF_CONTEXT, DIFF_MAX_LINES);
        return new DiffView(rel, d.lines(), d.added(), d.removed(), false, d.truncated(), d.coarse(),
                d.coarse() ? "改动过大, 已简化为整体替换" : null);
    }

    // ===== 安全判定与合并前置检查（写服务共用） =====

    Eval evaluate(SessionWorktreeEntity row) {
        GitStatusParser.Parsed parsed = worktreeStatus(row);
        if (parsed == null) return Eval.unknown();
        return evaluateWithStatus(row, parsed);
    }

    private Eval evaluateWithStatus(SessionWorktreeEntity row, GitStatusParser.Parsed parsed) {
        if (isDirty(parsed)) return new Eval(true, false, "有未提交改动");
        if (SessionWorktreeEntity.STATUS_MERGED.equals(statusOf(row))) return new Eval(false, true, null);
        WorkspaceEntity parent = parentOf(row);
        if (parent == null) return new Eval(false, false, "无法确认 Worktree 状态");
        Path parentRoot = repoRoot(parent);
        GitProcessRunner.Result r = runner.run(parentRoot, List.of("rev-list", "--count",
                row.getBaseCommit() + "..refs/heads/" + row.getBranch(), "--not", "--remotes"), statusTimeout());
        if (!r.ok()) return new Eval(false, false, "无法确认 Worktree 状态");
        try {
            long unpushed = Long.parseLong(r.output().trim().split("\\R")[0].trim());
            if (unpushed > 0) return new Eval(false, false, "任务分支有未推送的提交");
            return new Eval(false, true, null);
        } catch (RuntimeException e) {
            return new Eval(false, false, "无法确认 Worktree 状态");
        }
    }

    private MergeCheck checkMerge(SessionWorktreeEntity row, String st, GitStatusParser.Parsed parsed) {
        if (SessionWorktreeEntity.STATUS_CLEANED.equals(st)) return new MergeCheck(false, "Worktree 已清理");
        if (SessionWorktreeEntity.STATUS_MERGED.equals(st)) return new MergeCheck(false, "已合并回基础分支");
        if (parsed == null) return new MergeCheck(false, "无法确认 Worktree 状态");
        if (isDirty(parsed)) return new MergeCheck(false, "Worktree 有未提交的改动，请先提交或清理后再合并");
        WorkspaceEntity parent = parentOf(row);
        if (parent == null) return new MergeCheck(false, "父空间不存在");
        Path parentRoot = repoRoot(parent);
        if (!refExists(parentRoot, "refs/heads/" + row.getBaseBranch())) {
            return new MergeCheck(false, "本地不存在基础分支「" + row.getBaseBranch() + "」，请先创建本地分支后再合并");
        }
        if (!row.getBaseBranch().equals(currentBranch(parentRoot))) {
            return new MergeCheck(false, "请先在空间中切换到基础分支「" + row.getBaseBranch() + "」后再合并");
        }
        if (!isCleanRepo(parentRoot)) return new MergeCheck(false, "空间有未提交改动，请先处理后再合并");
        return new MergeCheck(true, null);
    }

    // ===== 同包共用辅助 =====

    SessionWorktreeEntity requireWorktree(String sessionId) {
        return worktreeRepository.findBySessionId(sessionId)
                .orElseThrow(() -> new BusinessException(404, "该会话不是 Worktree 任务"));
    }

    void requireNotCleaned(SessionWorktreeEntity row) {
        if (SessionWorktreeEntity.STATUS_CLEANED.equals(statusOf(row))) {
            throw new BusinessException(409, "Worktree 已清理");
        }
    }

    static String statusOf(SessionWorktreeEntity row) {
        return row.getStatus() == null || row.getStatus().isBlank()
                ? SessionWorktreeEntity.STATUS_ACTIVE : row.getStatus();
    }

    WorkspaceEntity parentOf(SessionWorktreeEntity row) {
        return workspaceRepository.findById(row.getParentWorkspaceId()).orElse(null);
    }

    static Path repoRoot(WorkspaceEntity ws) {
        return Paths.get(ws.getRootPath()).toAbsolutePath().normalize();
    }

    static Path worktreePath(SessionWorktreeEntity row) {
        return Paths.get(row.getPath()).toAbsolutePath().normalize();
    }

    GitStatusParser.Parsed worktreeStatus(SessionWorktreeEntity row) {
        Path wt = worktreePath(row);
        if (!Files.isDirectory(wt)) return null;
        int max = gitConfig.getMaxStatusFiles() > 0 ? gitConfig.getMaxStatusFiles() : 200;
        try {
            GitProcessRunner.Result r = runner.run(wt,
                    List.of("status", "--porcelain=v1", "-z", "--branch"), statusTimeout());
            if (!r.ok()) return null;
            return GitStatusParser.parse(r.output(), max);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private int commitCount(SessionWorktreeEntity row) {
        try {
            GitProcessRunner.Result r = runner.run(worktreePath(row),
                    List.of("rev-list", "--count", row.getBaseCommit() + "..HEAD"), statusTimeout());
            if (!r.ok()) return 0;
            return Integer.parseInt(r.output().trim().split("\\R")[0].trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    String currentBranch(Path repoRoot) {
        GitProcessRunner.Result r = runner.run(repoRoot,
                List.of("symbolic-ref", "--quiet", "--short", "HEAD"), statusTimeout());
        return r.ok() ? r.output().trim() : null;
    }

    boolean refExists(Path repoRoot, String ref) {
        return runner.run(repoRoot, List.of("show-ref", "--verify", "--quiet", ref), statusTimeout()).ok();
    }

    boolean isCleanRepo(Path repoRoot) {
        GitProcessRunner.Result r = runner.run(repoRoot,
                List.of("status", "--porcelain=v1", "-z"), statusTimeout());
        return r.ok() && r.output().isEmpty();
    }

    private long catFileSize(Path wt, String spec, int timeout) {
        GitProcessRunner.Result r = runner.run(wt, List.of("cat-file", "-s", spec), timeout);
        if (!r.ok()) return -1;
        try {
            return Long.parseLong(r.output().trim().split("\\R")[0].trim());
        } catch (RuntimeException e) {
            return -1;
        }
    }

    int statusTimeout() {
        return gitConfig.getStatusTimeoutSeconds() > 0 ? gitConfig.getStatusTimeoutSeconds() : 10;
    }

    int checkoutTimeout() {
        return gitConfig.getCheckoutTimeoutSeconds() > 0 ? gitConfig.getCheckoutTimeoutSeconds() : 30;
    }

    static boolean isDirty(GitStatusParser.Parsed p) {
        return !p.changes().isEmpty() || p.staged() > 0 || p.unstaged() > 0
                || p.untracked() > 0 || p.conflicted() > 0;
    }

    private static boolean looksBinary(byte[] bytes) {
        int probe = Math.min(bytes.length, 8192);
        for (int i = 0; i < probe; i++) if (bytes[i] == 0) return true;
        return false;
    }

    private static String changeType(char c) {
        return switch (c) {
            case 'A' -> "added";
            case 'D' -> "deleted";
            default -> "modified";
        };
    }

    static String sanitize(String text) {
        if (text == null) return "";
        String t = text
                .replaceAll("(?i)[a-z][a-z0-9+.-]*://\\S+", "<remote>")
                .replaceAll("\\S+@\\S+:\\S+", "<remote>");
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }

    static String firstLine(String output) {
        if (output == null) return "";
        for (String line : output.split("\\R")) {
            String t = line.trim();
            if (!t.isEmpty()) return sanitize(t);
        }
        return "";
    }

    record Eval(boolean dirty, boolean cleanable, String skipReason) {
        static Eval unknown() {
            return new Eval(false, false, "无法确认 Worktree 状态");
        }
    }

    private record MergeCheck(boolean canMerge, String reason) {
    }

    private record UntrackedInfo(int added, boolean binary) {
    }
}
