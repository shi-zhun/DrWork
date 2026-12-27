package com.drwork.agent.workspace.git;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.workspace.GitConfig;
import com.drwork.agent.workspace.git.GitDtos.BranchView;
import com.drwork.agent.workspace.git.GitDtos.BranchesView;
import com.drwork.agent.workspace.git.GitDtos.ChangeView;
import com.drwork.agent.workspace.git.GitDtos.CheckoutCommand;
import com.drwork.agent.workspace.git.GitDtos.CheckoutResult;
import com.drwork.agent.workspace.git.GitDtos.StatusView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 空间 Git 分支能力（V4.2）：识别仓库、读取状态/分支列表、安全切换分支。
 * <p>
 * 三条硬约束：
 * <ol>
 *   <li>写操作按 workspaceId 加进程内锁（单实例部署口径），两个切分支请求不交错；</li>
 *   <li>任何切换失败必须回到原分支/HEAD 且不丢改动 —— DISCARD 也不直接 reset --hard，
 *       而是内部 stash → 切换成功后再 drop，失败时可原样 apply 回来；</li>
 *   <li>错误文案面向用户且脱敏，不透传含 remote 地址/凭据的原始 git 输出。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceGitService {

    private final GitConfig gitConfig;
    private final GitProcessRunner runner;
    private final AuditService auditService;
    /** 与 Worktree 创建共用的按空间进程内锁（git-branch + worktree-task 串行同一仓库写操作） */
    private final WorkspaceGitLocks locks;

    // ===== 对外入口 =====

    public void requireEnabled() {
        if (gitConfig == null || !gitConfig.isEnabled()) {
            throw new BusinessException(503, "分支开发模式未启用(agent.workspace.git.enabled=false)");
        }
    }

    public StatusView status(WorkspaceEntity workspace) {
        requireEnabled();
        Path root = root(workspace);
        if (!isRepo(root)) return StatusView.notRepo();
        GitConfig cfg = gitConfig();
        GitStatusParser.Parsed p = rawStatus(root, cfg);
        String branch = p.branch();
        boolean detached = p.detached();
        if (branch == null && !detached) {
            Current cur = currentBranch(root, cfg);
            branch = cur.branch();
            detached = cur.detached();
        }
        String head = revParse(root, cfg, "HEAD");
        boolean clean = !isDirty(p);
        return new StatusView(true, branch, detached, head, clean,
                p.staged(), p.unstaged(), p.untracked(), p.conflicted(),
                p.ahead(), p.behind(), p.changes(), p.truncated());
    }

    public BranchesView branches(WorkspaceEntity workspace, boolean refresh) {
        requireEnabled();
        Path root = root(workspace);
        requireRepo(root);
        GitConfig cfg = gitConfig();
        boolean fetched = false;
        String fetchError = null;
        if (refresh) {
            GitProcessRunner.Result fr = runner.run(root, List.of("fetch", "--prune"), cfg.getFetchTimeoutSeconds());
            if (fr.timedOut()) {
                fetchError = "拉取远端超时（" + cfg.getFetchTimeoutSeconds() + " 秒）";
            } else if (!fr.ok()) {
                fetchError = "拉取远端失败：" + sanitize(firstLine(fr.output()));
            } else {
                fetched = true;
            }
        }
        Current cur = currentBranch(root, cfg);
        List<String> local = listLocal(root, cfg);
        // 空仓库（git init 后尚无提交）refs/heads 为空，但 HEAD 指向未出生分支：
        // 把当前分支补进列表，切换器里才能看到「当前 master」而不是一片空白。
        if (cur.branch() != null && !local.contains(cur.branch())) {
            local = new ArrayList<>(local);
            local.add(0, cur.branch());
        }
        List<BranchView> remote = listRemote(root, cfg);
        int limit = cfg.getMaxBranches() > 0 ? cfg.getMaxBranches() : Integer.MAX_VALUE;
        boolean truncated = local.size() + remote.size() > limit;
        if (local.size() > limit) {
            local = new ArrayList<>(local.subList(0, limit));
            remote = List.of();
        } else if (local.size() + remote.size() > limit) {
            remote = new ArrayList<>(remote.subList(0, limit - local.size()));
        }
        return new BranchesView(cur.branch(), cur.detached(), local, remote, truncated, fetched, fetchError);
    }

    /**
     * 在非 Git 空间里初始化仓库（OpenCode「创建 Git 仓库」口径）：显式用户操作，创建指定初始分支。
     * <p>只建 {@code .git} 与未出生 HEAD，不提交、不暂存、不改工作区文件。
     */
    public GitDtos.InitResult initRepository(WorkspaceEntity workspace, String rawBranch, String userId) {
        requireEnabled();
        Path root = root(workspace);
        if (workspace.getParentWorkspaceId() != null) {
            throw new BusinessException(409, "Worktree 内部空间不可初始化 Git");
        }
        if (!Files.isDirectory(root)) {
            throw new BusinessException(400, "空间目录不存在");
        }
        String branch = rawBranch == null || rawBranch.isBlank() ? "main" : rawBranch.trim();
        GitConfig cfg = gitConfig();
        validateBranchName(root, cfg, branch);
        ReentrantLock lock = locks.lockFor(workspace.getId());
        lock.lock();
        try {
            if (isRepo(root)) throw new BusinessException(409, "该空间已经是 Git 仓库");
            GitProcessRunner.Result init = runner.run(root, List.of("init"),
                    cfg.getCheckoutTimeoutSeconds());
            if (init.timedOut()) throw new BusinessException(500, "初始化 Git 仓库超时");
            if (!init.ok()) {
                throw new BusinessException(500, "初始化 Git 仓库失败：" + sanitize(firstLine(init.output())));
            }
            // 兼容旧版 git（不支持 git init -b）：新仓库尚无提交，直接改 HEAD 指向未出生分支
            GitProcessRunner.Result head = runner.run(root,
                    List.of("symbolic-ref", "HEAD", "refs/heads/" + branch), cfg.getStatusTimeoutSeconds());
            if (!head.ok()) {
                throw new BusinessException(500, "设置初始分支失败：" + sanitize(firstLine(head.output())));
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("branch", branch);
            auditService.record("workspace_git_init", "workspace", workspace.getId(), detail, userId);
            return new GitDtos.InitResult(branch);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 基于当前 HEAD 新建分支并立即切换（用户选/建分支开发；dirty 工作区随分支保留，不丢改动）。
     */
    public GitDtos.CreateBranchResult createBranch(WorkspaceEntity workspace, String rawName, String userId) {
        requireEnabled();
        Path root = root(workspace);
        requireRepo(root);
        if (workspace.getParentWorkspaceId() != null) {
            throw new BusinessException(409, "Worktree 任务分支创建后不可切换");
        }
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty()) throw new BusinessException(400, "请提供分支名");
        GitConfig cfg = gitConfig();
        validateBranchName(root, cfg, name);
        ReentrantLock lock = locks.lockFor(workspace.getId());
        lock.lock();
        try {
            Current cur = currentBranch(root, cfg);
            if (name.equals(cur.branch()) || refExists(root, cfg, "refs/heads/" + name)) {
                throw new BusinessException(409, "分支已存在: " + name);
            }
            GitProcessRunner.Result r = runner.run(root, List.of("checkout", "-b", name),
                    cfg.getCheckoutTimeoutSeconds());
            if (r.timedOut()) throw new BusinessException(500, "创建分支超时");
            if (!r.ok()) {
                throw new BusinessException(400, "创建分支失败：" + sanitize(firstLine(r.output())));
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("from", cur.branch());
            detail.put("to", name);
            auditService.record("workspace_git_branch_create", "workspace", workspace.getId(), detail, userId);
            return new GitDtos.CreateBranchResult(name, cur.branch());
        } finally {
            lock.unlock();
        }
    }

    public CheckoutResult checkout(WorkspaceEntity workspace, CheckoutCommand cmd, String userId) {
        requireEnabled();
        Path root = root(workspace);
        requireRepo(root);
        if (cmd == null) throw new BusinessException(400, "缺少请求体");
        // V4.2: Worktree 任务分支创建后锁定（WorkBuddy 口径），只允许只读查看状态/分支列表
        if (workspace.getParentWorkspaceId() != null) {
            throw new BusinessException(409, "Worktree 任务分支创建后不可切换");
        }
        ReentrantLock lock = locks.lockFor(workspace.getId());
        lock.lock();
        try {
            return doCheckout(root, workspace.getId(), cmd, userId);
        } finally {
            lock.unlock();
        }
    }

    // ===== 切换分支（锁内执行） =====

    private CheckoutResult doCheckout(Path root, String wsId, CheckoutCommand cmd, String userId) {
        GitConfig cfg = gitConfig();
        String type = normalizeTargetType(cmd.targetType());
        String name = requireNonBlank(cmd.name(), "分支名");
        validateBranchName(root, cfg, name);
        Snapshot before = snapshot(root, cfg);
        Target target = resolveTarget(root, cfg, type, name, cmd);
        // 目标已是当前分支：直接成功，不碰工作区（也不要求 dirtyStrategy）
        if ("local".equals(type) && target.branchToUse().equals(before.branch())) {
            return new CheckoutResult(target.branchToUse(), before.branch(), "NONE", false, false);
        }
        GitStatusParser.Parsed st = rawStatus(root, cfg);
        boolean dirty = isDirty(st);
        String strategy = dirty ? parseStrategy(cmd.dirtyStrategy()) : "NONE";
        DirtyOutcome outcome = dirty ? prepareDirty(root, cfg, strategy, cmd, target) : DirtyOutcome.clean();

        GitProcessRunner.Result sw = switchTo(root, cfg, target);
        if (!sw.ok()) {
            String detail = sw.timedOut() ? "git 操作超时" : sanitize(firstLine(sw.output()));
            String rollbackNote = rollback(root, cfg, before, outcome);
            if (rollbackNote != null) {
                throw new BusinessException(500,
                        "切换分支失败（" + detail + "），且回滚未完全成功：" + rollbackNote);
            }
            throw new BusinessException(500, "切换分支失败，已回滚到原分支：" + detail);
        }
        finishDirty(root, cfg, strategy, outcome);
        audit(wsId, userId, before, target, strategy, outcome);
        return new CheckoutResult(target.branchToUse(), before.branch(), strategy,
                outcome.committed(), "STASH".equals(strategy));
    }

    private Target resolveTarget(Path root, GitConfig cfg, String type, String name, CheckoutCommand cmd) {
        if ("local".equals(type)) {
            if (!refExists(root, cfg, "refs/heads/" + name)) {
                throw new BusinessException(400, "分支不存在: " + name);
            }
            return new Target("local", null, name, name);
        }
        String remote = cmd.remote() == null ? "" : cmd.remote().trim();
        if (remote.isEmpty()) throw new BusinessException(400, "选择远程分支时必须提供 remote");
        if (remote.contains("/") || remote.startsWith("-")) {
            throw new BusinessException(400, "非法的远程名: " + remote);
        }
        if (!refExists(root, cfg, "refs/remotes/" + remote + "/" + name)) {
            throw new BusinessException(400, "远程分支不存在: " + remote + "/" + name);
        }
        String requested = cmd.localName() == null ? "" : cmd.localName().trim();
        boolean sameNameExists = refExists(root, cfg, "refs/heads/" + name);
        if (sameNameExists && requested.isEmpty()) {
            throw new BusinessException(409, "本地已存在同名分支「" + name + "」，请手动指定新的本地分支名");
        }
        String localName = name;
        if (!requested.isEmpty()) {
            validateBranchName(root, cfg, requested);
            if (refExists(root, cfg, "refs/heads/" + requested)) {
                throw new BusinessException(409, "本地分支已存在「" + requested + "」，请换一个名称");
            }
            localName = requested;
        }
        return new Target("remote", remote, name, localName);
    }

    private DirtyOutcome prepareDirty(Path root, GitConfig cfg, String strategy, CheckoutCommand cmd, Target target) {
        if ("COMMIT".equals(strategy)) {
            String message = cmd.commitMessage() == null ? "" : cmd.commitMessage().trim();
            if (message.isEmpty()) throw new BusinessException(400, "提交到当前分支时必须填写提交信息");
            List<String> paths = validateCommitPaths(cmd.commitPaths());
            // 记录操作前的 index 树：提交失败时 read-tree 还原暂存状态（工作区文件从未被动过）
            GitProcessRunner.Result tree = runner.run(root, List.of("write-tree"), cfg.getCheckoutTimeoutSeconds());
            if (!tree.ok()) throw new BusinessException(500, "读取暂存区失败：" + sanitize(firstLine(tree.output())));
            String origTree = tree.output().trim();
            List<String> addArgs = new ArrayList<>(List.of("add", "-A", "--"));
            if (paths.isEmpty()) addArgs.add("."); else addArgs.addAll(paths);
            GitProcessRunner.Result add = runner.run(root, addArgs, cfg.getCheckoutTimeoutSeconds());
            if (!add.ok()) {
                restoreIndex(root, cfg, origTree);
                throw new BusinessException(400, "暂存改动失败：" + sanitize(firstLine(add.output())));
            }
            GitProcessRunner.Result diff = runner.run(root,
                    List.of("diff", "--cached", "--quiet"), cfg.getCheckoutTimeoutSeconds());
            if (diff.timedOut() || diff.exitCode() == 0) {
                restoreIndex(root, cfg, origTree);
                throw new BusinessException(400, diff.timedOut() ? "检查暂存区超时" : "所选文件没有可提交的改动");
            }
            GitProcessRunner.Result commit = runner.run(root,
                    List.of("commit", "-m", message), cfg.getCheckoutTimeoutSeconds());
            if (!commit.ok()) {
                restoreIndex(root, cfg, origTree);
                throw new BusinessException(400, "提交失败：" + sanitize(firstLine(commit.output())));
            }
            return new DirtyOutcome(true, null, false);
        }
        if ("STASH".equals(strategy) || "DISCARD".equals(strategy)) {
            String msg = "drwork: auto stash before checkout to " + target.branchToUse();
            GitProcessRunner.Result stash = runner.run(root,
                    List.of("stash", "push", "-u", "-m", msg), cfg.getCheckoutTimeoutSeconds());
            if (!stash.ok()) {
                throw new BusinessException(500, "暂存改动失败：" + sanitize(firstLine(stash.output())));
            }
            String sha = revParse(root, cfg, "refs/stash");
            if (sha == null) throw new BusinessException(400, "没有可暂存的改动");
            // DISCARD 也要先 stash 再切换：切换失败时能原样恢复，避免 reset --hard 把改动直接抹掉
            return new DirtyOutcome(false, sha, "DISCARD".equals(strategy));
        }
        throw new BusinessException(400, "dirtyStrategy 只能是 COMMIT / STASH / DISCARD");
    }

    private GitProcessRunner.Result switchTo(Path root, GitConfig cfg, Target target) {
        if ("local".equals(target.type())) {
            return runner.run(root, List.of("checkout", target.name()), cfg.getCheckoutTimeoutSeconds());
        }
        return runner.run(root,
                List.of("checkout", "-b", target.branchToUse(), "--track", target.remote() + "/" + target.name()),
                cfg.getCheckoutTimeoutSeconds());
    }

    private void finishDirty(Path root, GitConfig cfg, String strategy, DirtyOutcome outcome) {
        if ("DISCARD".equals(strategy) && outcome.stashSha() != null) {
            dropOwnStash(root, cfg, outcome.stashSha());
        }
    }

    /**
     * 切换失败后的回滚；返回 null 表示回滚完成，否则返回未解决项提示（不伪造成功）。
     */
    private String rollback(Path root, GitConfig cfg, Snapshot before, DirtyOutcome outcome) {
        List<String> problems = new ArrayList<>();
        if (outcome.committed()) {
            if (before.head() == null) {
                problems.add("仓库尚无提交，无法自动撤回临时提交，请手动检查 git log");
            } else {
                GitProcessRunner.Result undo = runner.run(root,
                        List.of("reset", "--soft", before.head()), cfg.getCheckoutTimeoutSeconds());
                if (!undo.ok()) problems.add("撤回临时提交失败");
            }
        }
        GitProcessRunner.Result restore = restoreBranch(root, cfg, before);
        if (!restore.ok()) problems.add("恢复原分支失败");
        if (outcome.stashSha() != null) {
            GitProcessRunner.Result apply = runner.run(root,
                    List.of("stash", "apply", outcome.stashSha()), cfg.getCheckoutTimeoutSeconds());
            if (!apply.ok()) {
                problems.add("改动保留在 stash " + outcome.stashSha()
                        + "，请手动执行 git stash apply " + outcome.stashSha());
            } else if (outcome.dropStash()) {
                dropOwnStash(root, cfg, outcome.stashSha());
            }
        }
        return problems.isEmpty() ? null : String.join("；", problems);
    }

    private GitProcessRunner.Result restoreBranch(Path root, GitConfig cfg, Snapshot before) {
        if (before.branch() != null) {
            return runner.run(root, List.of("checkout", before.branch()), cfg.getCheckoutTimeoutSeconds());
        }
        if (before.head() != null) {
            return runner.run(root, List.of("checkout", "--detach", before.head()), cfg.getCheckoutTimeoutSeconds());
        }
        return new GitProcessRunner.Result(0, "", false);
    }

    /** 仅 drop 自己创建的那条 stash：并发被锁保护，仍校验 sha 防误删用户已有 stash */
    private void dropOwnStash(Path root, GitConfig cfg, String sha) {
        String top = revParse(root, cfg, "refs/stash");
        if (!sha.equals(top)) {
            log.warn("stash 顶部已变化，不自动 drop: expected={}, top={}", sha, top);
            return;
        }
        GitProcessRunner.Result drop = runner.run(root,
                List.of("stash", "drop", "--quiet", "stash@{0}"), cfg.getCheckoutTimeoutSeconds());
        if (!drop.ok()) {
            log.warn("drop 临时 stash 失败: {}", sanitize(firstLine(drop.output())));
        }
    }

    private void restoreIndex(Path root, GitConfig cfg, String tree) {
        runner.run(root, List.of("read-tree", tree), cfg.getCheckoutTimeoutSeconds());
    }

    private void audit(String wsId, String userId, Snapshot before, Target target,
                       String strategy, DirtyOutcome outcome) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("from", before.branch() == null ? "(detached " + before.head() + ")" : before.branch());
        detail.put("to", target.branchToUse());
        detail.put("strategy", strategy);
        detail.put("committed", outcome.committed());
        auditService.record("workspace_git_checkout", "workspace", wsId, detail, userId);
    }

    // ===== 查询辅助 =====

    private GitConfig gitConfig() {
        return gitConfig;
    }

    private GitProcessRunner.Result run(Path root, int timeout, String... args) {
        return runner.run(root, List.of(args), timeout);
    }

    private GitStatusParser.Parsed rawStatus(Path root, GitConfig cfg) {
        GitProcessRunner.Result r = run(root, cfg.getStatusTimeoutSeconds(),
                "status", "--porcelain=v1", "-z", "--branch");
        if (r.timedOut()) throw new BusinessException(500, "读取 Git 状态超时");
        if (!r.ok()) throw new BusinessException(500, "读取 Git 状态失败：" + sanitize(firstLine(r.output())));
        return GitStatusParser.parse(r.output(), cfg.getMaxStatusFiles());
    }

    private Snapshot snapshot(Path root, GitConfig cfg) {
        Current cur = currentBranch(root, cfg);
        return new Snapshot(cur.branch(), revParse(root, cfg, "HEAD"));
    }

    private Current currentBranch(Path root, GitConfig cfg) {
        GitProcessRunner.Result r = run(root, cfg.getStatusTimeoutSeconds(), "symbolic-ref", "--quiet", "--short", "HEAD");
        if (r.ok()) {
            String b = r.output().trim();
            if (!b.isEmpty()) return new Current(b, false);
        }
        return new Current(null, true);
    }

    private String revParse(Path root, GitConfig cfg, String ref) {
        GitProcessRunner.Result r = run(root, cfg.getStatusTimeoutSeconds(), "rev-parse", "--verify", "--quiet", ref);
        if (!r.ok() || r.timedOut()) return null;
        String out = r.output().trim();
        return out.isEmpty() ? null : out.split("\\R")[0].trim();
    }

    private boolean refExists(Path root, GitConfig cfg, String ref) {
        GitProcessRunner.Result r = run(root, cfg.getStatusTimeoutSeconds(), "show-ref", "--verify", "--quiet", ref);
        return r.ok();
    }

    private void validateBranchName(Path root, GitConfig cfg, String name) {
        if (name.startsWith("-") || name.contains("..") || name.contains(" ")) {
            throw new BusinessException(400, "非法的分支名: " + name);
        }
        GitProcessRunner.Result r = run(root, cfg.getStatusTimeoutSeconds(), "check-ref-format", "--branch", name);
        if (!r.ok()) throw new BusinessException(400, "非法的分支名: " + name);
    }

    private List<String> listLocal(Path root, GitConfig cfg) {
        GitProcessRunner.Result r = run(root, cfg.getStatusTimeoutSeconds(),
                "for-each-ref", "--format=%(refname)", "refs/heads");
        if (!r.ok()) throw new BusinessException(500, "读取本地分支失败：" + sanitize(firstLine(r.output())));
        List<String> out = new ArrayList<>();
        for (String line : r.output().split("\\R")) {
            String t = line.trim();
            if (t.startsWith("refs/heads/")) out.add(t.substring("refs/heads/".length()));
        }
        out.sort(String::compareTo);
        return out;
    }

    private List<BranchView> listRemote(Path root, GitConfig cfg) {
        GitProcessRunner.Result r = run(root, cfg.getStatusTimeoutSeconds(),
                "for-each-ref", "--format=%(refname)%00%(symref)", "refs/remotes");
        if (!r.ok()) throw new BusinessException(500, "读取远程分支失败：" + sanitize(firstLine(r.output())));
        List<BranchView> out = new ArrayList<>();
        for (String line : r.output().split("\\R")) {
            if (line.isBlank()) continue;
            String[] parts = line.split("\0", -1);
            String ref = parts[0].trim();
            String symref = parts.length > 1 ? parts[1].trim() : "";
            if (!symref.isEmpty()) continue; // 排除 origin/HEAD 这类符号引用
            if (!ref.startsWith("refs/remotes/")) continue;
            String full = ref.substring("refs/remotes/".length());
            int slash = full.indexOf('/');
            if (slash <= 0 || slash == full.length() - 1) continue;
            out.add(new BranchView(full, full.substring(0, slash), full.substring(slash + 1)));
        }
        out.sort((a, b) -> a.fullName().compareTo(b.fullName()));
        return out;
    }

    private static boolean isDirty(GitStatusParser.Parsed p) {
        return !p.changes().isEmpty() || p.staged() > 0 || p.unstaged() > 0
                || p.untracked() > 0 || p.conflicted() > 0;
    }

    // ===== 参数与路径校验 =====

    private static String normalizeTargetType(String raw) {
        String t = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!t.equals("local") && !t.equals("remote")) {
            throw new BusinessException(400, "targetType 只能是 local 或 remote");
        }
        return t;
    }

    private static String parseStrategy(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (s.isEmpty()) {
            throw new BusinessException(409, "工作区有未提交的改动，请选择处理方式（提交 / 暂存 / 丢弃）");
        }
        if (!s.equals("COMMIT") && !s.equals("STASH") && !s.equals("DISCARD")) {
            throw new BusinessException(400, "dirtyStrategy 只能是 COMMIT / STASH / DISCARD");
        }
        return s;
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) throw new BusinessException(400, "缺少" + field);
        return value.trim();
    }

    /** 提交路径只允许空间内相对路径；拒绝绝对路径/盘符/..\/.git，传给 git 时放在 -- 之后 */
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

    private static boolean isRepo(Path root) {
        return Files.exists(root.resolve(".git"));
    }

    private static void requireRepo(Path root) {
        if (!isRepo(root)) throw new BusinessException(400, "该空间不是 Git 仓库");
    }

    private static Path root(WorkspaceEntity workspace) {
        return Paths.get(workspace.getRootPath()).toAbsolutePath().normalize();
    }

    /** 用户可见的错误摘要：只取第一行、URL 整段替换，避免把 remote 地址/凭据带回前端 */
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

    // ===== 内部记录 =====

    private record Current(String branch, boolean detached) {
    }

    private record Snapshot(String branch, String head) {
    }

    private record Target(String type, String remote, String name, String branchToUse) {
    }

    private record DirtyOutcome(boolean committed, String stashSha, boolean dropStash) {
        static DirtyOutcome clean() {
            return new DirtyOutcome(false, null, false);
        }
    }
}
