package com.drwork.agent.workspace.git;

import com.drwork.agent.agent.session.SessionManager;
import com.drwork.agent.agent.session.SessionMode;
import com.drwork.agent.agent.session.SessionSource;
import com.drwork.agent.audit.AuditService;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SessionDTO;
import com.drwork.agent.entity.SessionWorktreeEntity;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.SessionWorktreeRepository;
import com.drwork.agent.repository.WorkspaceRepository;
import com.drwork.agent.workspace.GitConfig;
import com.drwork.agent.workspace.WorkspaceAccess;
import com.drwork.agent.workspace.WorkspaceProperties;
import com.drwork.agent.workspace.git.WorktreeDtos.CreateWorktreeCommand;
import com.drwork.agent.workspace.git.WorktreeDtos.WorktreeView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * Worktree 任务创建（V4.2，WorkBuddy「Worktree Task」口径）。
 * <p>
 * 核心隔离设计：每个 Worktree 任务有一条<b>内部空间记录</b>（workspaces.parent_workspace_id 非空，
 * rootPath 指向应用数据目录下的 worktree），会话 workspaceId 指向它。这样文件工具、命令 cwd、
 * journal/回收区/版本/产物/撤回全部自动落在 worktree 根，不需要在路径解析层加第二套根。
 * <p>
 * 失败必须整体回滚：git worktree / 内部空间 / 会话 / 元数据任一步失败都逆向清理，
 * 不留半成品资源；源空间当前分支与未提交改动完全不受影响（工作树基于 base branch 的 HEAD commit）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceWorktreeService {

    private static final String BRANCH_PREFIX = "drwork/";
    private static final int MAX_BRANCH_ATTEMPTS = 3;

    private final GitConfig gitConfig;
    private final GitProcessRunner runner;
    private final WorkspaceGitLocks locks;
    private final WorkspaceProperties properties;
    private final WorkspaceRepository workspaceRepository;
    private final SessionWorktreeRepository worktreeRepository;
    private final SessionManager sessionManager;
    private final AuditService auditService;

    public void requireEnabled() {
        if (gitConfig == null || !gitConfig.isEnabled()) {
            throw new BusinessException(503, "分支开发模式未启用(agent.workspace.git.enabled=false)");
        }
    }

    /**
     * 基于 parent 空间创建 Worktree 任务会话。
     * <p>调用方（Controller）必须先完成归属校验；这里只做开关/仓库/参数校验与创建/回滚。
     */
    public SessionDTO create(WorkspaceEntity parent, CreateWorktreeCommand cmd, String userId) {
        requireEnabled();
        Path root = Paths.get(parent.getRootPath()).toAbsolutePath().normalize();
        if (!Files.exists(root.resolve(".git"))) throw new BusinessException(400, "该空间不是 Git 仓库");
        if (cmd == null) throw new BusinessException(400, "缺少请求体");

        String baseType = normalizeBaseType(cmd.baseType());
        String baseName = requireNonBlank(cmd.baseName(), "基础分支名");
        validateBranchName(root, baseName);
        String baseRemote = null;
        if ("remote".equals(baseType)) {
            baseRemote = requireNonBlank(cmd.baseRemote(), "远程名");
            if (baseRemote.contains("/") || baseRemote.startsWith("-")) {
                throw new BusinessException(400, "非法的远程名: " + baseRemote);
            }
        }
        if (revParse(root, "HEAD") == null) {
            throw new BusinessException(400, "该仓库还没有提交，无法创建 Worktree");
        }
        String baseRef = "local".equals(baseType)
                ? "refs/heads/" + baseName
                : "refs/remotes/" + baseRemote + "/" + baseName;
        String baseLabel = "local".equals(baseType) ? baseName : baseRemote + "/" + baseName;
        if (!refExists(root, baseRef)) throw new BusinessException(400, "基础分支不存在: " + baseLabel);
        String baseCommit = revParse(root, baseRef + "^{commit}");
        if (baseCommit == null) throw new BusinessException(400, "基础分支不存在: " + baseLabel);

        ReentrantLock lock = locks.lockFor(parent.getId());
        lock.lock();
        try {
            return doCreate(parent, root, baseType, baseRemote, baseName, baseCommit, cmd, userId);
        } finally {
            lock.unlock();
        }
    }

    private SessionDTO doCreate(WorkspaceEntity parent, Path root, String baseType, String baseRemote,
                                String baseName, String baseCommit, CreateWorktreeCommand cmd, String userId) {
        // V4.2 finish: 每空间未清理任务上限（WorkBuddy 25 口径）——达到上限先引导清理，不静默降级为普通会话
        int max = gitConfig.getWorktreeMaxPerWorkspace();
        if (max > 0) {
            long activeCount = worktreeRepository.countByParentWorkspaceIdAndStatusNot(
                    parent.getId(), SessionWorktreeEntity.STATUS_CLEANED);
            if (activeCount >= max) {
                throw new BusinessException(409,
                        "该空间已有 " + activeCount + " 个未清理的 Worktree 任务，请先清理后再创建",
                        "WORKTREE_LIMIT");
            }
        }
        String wtId = "wt_" + System.currentTimeMillis() + "_" + hex(4);
        String internalWsId = "ws_wt_" + System.currentTimeMillis() + "_" + hex(4);
        String branch = generateBranchName(root, baseName);
        Path path = Paths.get(properties.getDataDir(), "worktrees", parent.getId(), wtId)
                .toAbsolutePath().normalize();
        try {
            Files.createDirectories(path.getParent());
        } catch (IOException e) {
            throw new BusinessException(500, "无法创建 Worktree 目录: " + e.getMessage());
        }
        if (Files.exists(path)) throw new BusinessException(500, "Worktree 目标目录已存在: " + path);

        // 1) git worktree add（在锁内，与分支切换串行）
        int timeout = gitConfig.getWorktreeTimeoutSeconds() > 0 ? gitConfig.getWorktreeTimeoutSeconds() : 120;
        GitProcessRunner.Result add = runner.run(root,
                List.of("worktree", "add", "-b", branch, path.toString(), baseCommit), timeout);
        if (add.timedOut()) {
            cleanupGit(root, path, branch);
            throw new BusinessException(500, "创建 Worktree 超时（" + timeout + " 秒），已清理");
        }
        if (!add.ok()) {
            String detail = sanitize(firstLine(add.output()));
            cleanupGit(root, path, branch);
            throw new BusinessException(500, "创建 Worktree 失败：" + detail);
        }

        // 2) DB：内部空间 → 会话绑定 → 元数据；任一步失败都清理 git + 已落库资源
        boolean internalSaved = false;
        String sessionId = null;
        String worktreeRowId = null;
        try {
            WorkspaceEntity internal = buildInternalWorkspace(parent, internalWsId, path, branch);
            workspaceRepository.save(internal);
            internalSaved = true;

            String title = cmd.title() == null || cmd.title().isBlank() ? "新工作" : cmd.title().trim();
            SessionDTO dto = sessionManager.createSession(title, cmd.model(), userId,
                    SessionSource.USER.code(), null, SessionMode.AGENT);
            sessionId = dto.getId();
            sessionManager.bindWorkspace(sessionId, internalWsId);
            dto.setWorkspaceId(internalWsId);

            SessionWorktreeEntity row = buildWorktreeRow(wtId, sessionId, parent.getId(), internalWsId,
                    path, branch, baseType, baseRemote, baseName, baseCommit);
            worktreeRepository.save(row);
            worktreeRowId = row.getId();

            WorktreeView view = WorktreeView.from(row);
            dto.setWorktree(view);
            audit(parent.getId(), userId, dto.getId(), view);
            log.info("创建 Worktree 任务: session={}, workspace={}, branch={}, base={}",
                    sessionId, internalWsId, branch, baseCommit);
            return dto;
        } catch (RuntimeException ex) {
            rollbackDb(sessionId, internalSaved ? internalWsId : null, worktreeRowId);
            cleanupGit(root, path, branch);
            if (ex instanceof BusinessException be) throw be;
            throw new BusinessException(500, "创建 Worktree 任务失败，已回滚："
                    + sanitize(ex.getMessage() == null ? "内部错误" : ex.getMessage()));
        }
    }

    private WorkspaceEntity buildInternalWorkspace(WorkspaceEntity parent, String id, Path path, String branch) {
        String realPath;
        try {
            realPath = path.toRealPath().toString();
        } catch (IOException e) {
            realPath = path.toString();
        }
        LocalDateTime now = LocalDateTime.now();
        WorkspaceEntity w = new WorkspaceEntity();
        w.setId(id);
        w.setUserId(parent.getUserId());
        w.setName(parent.getName() + " · " + branch);
        w.setRootPath(realPath);
        w.setParentWorkspaceId(parent.getId());
        w.setAccessLevel(parent.getAccessLevel() == null ? WorkspaceAccess.READ : parent.getAccessLevel());
        w.setExecEnabled(Boolean.TRUE.equals(parent.getExecEnabled()));
        w.setExecRequireApproval(!Boolean.FALSE.equals(parent.getExecRequireApproval()));
        w.setCreatedAt(now);
        w.setUpdatedAt(now);
        return w;
    }

    private SessionWorktreeEntity buildWorktreeRow(String id, String sessionId, String parentWorkspaceId,
                                                   String internalWsId, Path path, String branch,
                                                   String baseType, String baseRemote, String baseName,
                                                   String baseCommit) {
        LocalDateTime now = LocalDateTime.now();
        SessionWorktreeEntity row = new SessionWorktreeEntity();
        row.setId(id);
        row.setSessionId(sessionId);
        row.setParentWorkspaceId(parentWorkspaceId);
        row.setWorktreeWorkspaceId(internalWsId);
        row.setPath(path.toString());
        row.setBranch(branch);
        row.setBaseType(baseType);
        row.setBaseRemote(baseRemote);
        row.setBaseBranch(baseName);
        row.setBaseCommit(baseCommit);
        row.setStatus(SessionWorktreeEntity.STATUS_ACTIVE);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        return row;
    }

    private void rollbackDb(String sessionId, String internalWsId, String worktreeRowId) {
        if (worktreeRowId != null) {
            try {
                worktreeRepository.deleteById(worktreeRowId);
            } catch (Exception e) {
                log.warn("回滚删除 worktree 元数据失败: {}", worktreeRowId);
            }
        }
        if (sessionId != null) {
            try {
                sessionManager.deleteSession(sessionId);
            } catch (Exception e) {
                log.warn("回滚删除会话失败: {}", sessionId);
            }
        }
        if (internalWsId != null) {
            try {
                workspaceRepository.deleteById(internalWsId);
            } catch (Exception e) {
                log.warn("回滚删除内部空间失败: {}", internalWsId);
            }
        }
    }

    /** 失败清理：git worktree remove --force → prune → branch -D → 兜底删目录；每一步 best-effort */
    private void cleanupGit(Path root, Path path, String branch) {
        int timeout = gitConfig.getCheckoutTimeoutSeconds() > 0 ? gitConfig.getCheckoutTimeoutSeconds() : 30;
        try {
            runner.run(root, List.of("worktree", "remove", "--force", path.toString()), timeout);
            runner.run(root, List.of("worktree", "prune"), timeout);
            if (branch != null && branch.startsWith(BRANCH_PREFIX)) {
                runner.run(root, List.of("branch", "-D", branch), timeout);
            }
        } catch (Exception e) {
            log.warn("清理 Worktree git 资源失败: {}", sanitize(e.getMessage()));
        }
        try (Stream<Path> walk = Files.exists(path) ? Files.walk(path) : Stream.empty()) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 目录可能被占用（Windows/IDE），留给后续清理
                }
            });
        } catch (IOException e) {
            log.warn("清理 Worktree 目录失败: {}", path);
        }
    }

    private void audit(String parentWsId, String userId, String sessionId, WorktreeView view) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("sessionId", sessionId);
        detail.put("branch", view.branch());
        detail.put("baseType", view.baseType());
        detail.put("baseRemote", view.baseRemote());
        detail.put("baseBranch", view.baseBranch());
        detail.put("path", view.path());
        auditService.record("workspace_worktree_create", "workspace", parentWsId, detail, userId);
    }

    // ===== 参数 / 命名 / git 查询辅助 =====

    private static String normalizeBaseType(String raw) {
        String t = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!t.equals("local") && !t.equals("remote")) {
            throw new BusinessException(400, "baseType 只能是 local 或 remote");
        }
        return t;
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) throw new BusinessException(400, "缺少" + field);
        return value.trim();
    }

    private String generateBranchName(Path root, String baseName) {
        String part = sanitizeBranchPart(baseName);
        for (int i = 0; i < MAX_BRANCH_ATTEMPTS; i++) {
            String branch = BRANCH_PREFIX + part + "-" + hex(8);
            if (!refExists(root, "refs/heads/" + branch)) return branch;
        }
        throw new BusinessException(409, "无法生成唯一任务分支名，请重试");
    }

    /** base 名里的 / \ 空白替换为 - 并截断，避免嵌套命名/非法 ref；结果为空时回退 base */
    static String sanitizeBranchPart(String baseName) {
        String s = baseName == null ? "" : baseName.trim()
                .replaceAll("[\\s/\\\\]+", "-")
                .replaceAll("^-+|-+$", "");
        if (s.length() > 100) s = s.substring(0, 100);
        return s.isEmpty() ? "base" : s;
    }

    private static String hex(int len) {
        String full = String.format("%08x", ThreadLocalRandom.current().nextInt());
        return full.substring(0, Math.min(len, full.length()));
    }

    private void validateBranchName(Path root, String name) {
        if (name.startsWith("-") || name.contains("..") || name.contains(" ")) {
            throw new BusinessException(400, "非法的分支名: " + name);
        }
        GitProcessRunner.Result r = run(root, "check-ref-format", "--branch", name);
        if (!r.ok()) throw new BusinessException(400, "非法的分支名: " + name);
    }

    private boolean refExists(Path root, String ref) {
        return run(root, "show-ref", "--verify", "--quiet", ref).ok();
    }

    private String revParse(Path root, String ref) {
        GitProcessRunner.Result r = run(root, "rev-parse", "--verify", "--quiet", ref);
        if (!r.ok() || r.timedOut()) return null;
        String out = r.output().trim();
        return out.isEmpty() ? null : out.split("\\R")[0].trim();
    }

    private GitProcessRunner.Result run(Path root, String... args) {
        int timeout = gitConfig.getStatusTimeoutSeconds() > 0 ? gitConfig.getStatusTimeoutSeconds() : 10;
        GitProcessRunner.Result r = runner.run(root, List.of(args), timeout);
        if (r.timedOut()) throw new BusinessException(500, "git 操作超时");
        return r;
    }

    private static String sanitize(String text) {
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
