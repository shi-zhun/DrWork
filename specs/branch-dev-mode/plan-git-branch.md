# Plan: git-branch — V1

对应规格：`SPEC-git-branch.md`（Status: approved）
Date: 2026-12-26

## 1. 技术路线

在现有工作区体系旁新增一组只服务「空间」的 Git 能力：独立 `GitProcessRunner` 直接调用 `git` CLI（参数数组、不经 shell、环境变量白名单、超时杀进程树），`WorkspaceGitService` 负责解析与安全切换，`WorkspaceGitController` 暴露 3 个端点；前端在输入区与空间主页挂分支徽标和切换器。**不新增表/列，不改现有工作区工具行为**。

关键约束：
- 阻塞的 git 进程调用全部放在 Controller 的 `onBlocking(...)`（`boundedElastic`），不进 event loop。
- 所有 git 写操作按 `workspaceId` 加进程内锁（`ConcurrentHashMap<String, ReentrantLock>`），单实例部署口径。
- 开关 `agent.workspace.git.enabled`：Java 默认 `false`；仓库 `application.yml` 覆盖为 `${AGENT_WORKSPACE_GIT_ENABLED:true}`，并写清为什么/代价/关闭回退语义。

## 2. 组件与依赖

```
WorkspaceGitController ──▶ WorkspaceGitService ──▶ GitProcessRunner ──▶ git CLI
        │                        │
        ▼                        ├─ WorkspaceProperties.GitConfig
 OwnershipGuard /               ├─ AuditService（workspace_git_checkout）
 WorkspaceService.requireOwned  └─（纯解析工具在 Service 内部私有方法）
前端 GitBranchBadge ──▶ GitBranchSwitcher ──▶ api/workspaces.js（3 个新函数）
   ▲                        └─ utils/gitBranch.js（纯函数）
 ChatInputBox / SpaceHomePanel / ChatView
```

新增后端类：
- `workspace/git/GitProcessRunner.java`：`run(Path cwd, List<String> args, Duration timeout)` → `GitOutput(exitCode, text, timedOut)`；固定注入 `--no-pager -c core.quotepath=false`，Windows 下直接 `ProcessBuilder(List.of("git", ...))`（git.exe 由 PATH 解析，不经 cmd）；`GIT_TERMINAL_PROMPT=0`（保证 fetch 不会卡在交互认证）、`LC_ALL=C`；输出上限复用 `SandboxExecutor.MAX_OUTPUT_BYTES`；超时 kill 进程树。
- `workspace/git/WorkspaceGitService.java`：`status(WorkspaceEntity)`、`branches(WorkspaceEntity, boolean refresh)`、`checkout(WorkspaceEntity, CheckoutCommand, String userId)`；内含 porcelain 解析、分支列表解析、切换算法与回滚；单方法 ≤ 80 行，超出时抽 `GitStatusParser` / `GitCheckoutFlow` 同包类（预留在 `workspace/git/`）。
- `workspace/git/GitDtos.java`：`StatusView / ChangeView / BranchesView / BranchView / CheckoutCommand / CheckoutResult`（record，与 SPEC §5 字段一致）。
- `controller/WorkspaceGitController.java`：`/api/workspaces/{id}/git` 下 3 个端点，校验顺序：开关 → 归属 → 服务调用。

改动后端：
- `WorkspaceProperties` 增加 `GitConfig git`（`enabled=false`, `maxStatusFiles=200`, `maxBranches=500`, `statusTimeoutSeconds=10`, `checkoutTimeoutSeconds=30`, `fetchTimeoutSeconds=20`）。
- `WorkspaceDTO` 增加 `gitAvailable`，`WorkspaceService.view()` 从配置填充（口径同 `execAvailable`）。
- `application.yml` 的 `agent.workspace` 下新增 `git:` 段，逐项注释。

## 3. 关键实现设计

### 3.1 仓库识别与状态
- `gitRevParse`/`Files.exists(root.resolve(".git"))` 识别 Git 仓库（同时支持 `.git` 目录与 worktree 的 `.git` 文件）；非仓库直接返回 `gitRepo=false`。
- 状态解析：`git status --porcelain=v1 -z --branch`（`-z` 避免中文/空格路径被转义，字段以 NUL 分隔）。
  - `## branch...upstream [ahead N, behind M]`、`## HEAD (no branch)`（detached）、`## No commits yet on <branch>` 都要兼容；空仓库 `head=null`。
  - 记录 `indexStatus/workTreeStatus`，计数 staged/unstaged/untracked/conflicted；默认输出不含 ignored 文件（正好满足 DISCARD 不碰 ignored 的语义）。
  - 上限 `maxStatusFiles` 截断并置 `changesTruncated=true`。
- 超时/`git` 缺失返回 `BusinessException(500/503)` 带明确文案（"git 命令不可用/超时"），不透传原始堆栈。

### 3.2 分支列表
- 本地：`git for-each-ref --format=%(refname) refs/heads`（剥 `refs/heads/` 前缀）。
- 远程：`git for-each-ref --format=%(refname)%00%(symref) refs/remotes`，过滤 `%(symref)` 非空的符号引用（排除 `origin/HEAD`），按首个 `/` 拆 `remote` 与 `name`。
- `refresh=true` 先跑 `git fetch --prune`（超时 `fetchTimeoutSeconds`）；失败不抛整体错误，返回 `fetched=false` + 脱敏 `fetchError`（去掉 `scheme://userinfo@host` 形式 URL）。
- 总数超 `maxBranches` 置 `truncated=true`。

### 3.3 安全切换与回滚
统一流程（锁内执行）：
1. 取原状态：`symbolic-ref --quiet --short HEAD`（失败即 detached，记录 `rev-parse HEAD` 可能为空）与 `rev-parse HEAD`（空仓库为 null）。
2. 目标解析：本地分支需存在；远程分支要求本地无同名（或已给 `localName` 且合法不存在）；分支名用 `git check-ref-format --branch` 校验。
3. 同分支 no-op（`strategy=NONE`）。
4. 脏检测（复用 3.1）：脏且无策略 → 409；策略执行：
   - **COMMIT**：`commitMessage` 非空；`commitPaths` 逐个校验（非空、非绝对、无 `..`、不以 `.git` 开头）并放 `--` 后；无路径则 `git add -A -- .`，有路径则 `git add -A -- <paths>`；`git diff --cached --quiet` 为真（无可提交内容）→ 400 且恢复 index；提交前 `git write-tree` 记录原 index 树；`git commit -m <msg>` 失败 → `git read-tree <原树>` 恢复暂存态并抛错；成功后切分支。
   - **STASH**：`git stash push -u -m "drwork: auto stash before checkout to <target>"`，记录 `refs/stash` sha。
   - **DISCARD**：**不直接 reset --hard**：走与 STASH 相同的内推 stash 流程，切分支成功后再 `git stash drop stash@{0}`（仅当 `refs/stash` sha 仍是本次记录值时），因此切换失败时改动可原样恢复，且 ignored 文件从未被 stash/clean 触碰。
5. 切分支：本地 `git checkout <name>`；远程新建 `git checkout -b <localName> --track <remote>/<name>`。
6. 失败回滚：
   - STASH / DISCARD：尝试切回原分支（或 `checkout --detach <origHead>`）；`git stash apply <sha>` 恢复改动；恢复成功且是 DISCARD/STASH 内部暂存时按策略决定是否 drop（STASH 保留条目，DISCARD 恢复后 drop 自己那条）；冲突则保留 stash 条目并在 500 文案里给出 sha。
   - COMMIT：若提交已创建但切换失败，切回原分支后 `git reset --soft <origHead>`（把改动退回暂存态，不丢内容）；原为 detached 则 `checkout --detach <origHead>` 后同理。
   - 回滚自身失败：文案说明当前分支/HEAD 与恢复线索，不报成功。
7. 成功：写审计 `workspace_git_checkout`（from/to/strategy，不含任何命令原文凭据），返回 `CheckoutResult`。

### 3.4 前端
- `api/workspaces.js`：`getGitStatus(id)`、`getGitBranches(id, refresh)`、`checkoutGitBranch(id, payload)`。
- `utils/gitBranch.js`（≤ 300 行纯函数 + `gitBranch.test.js`）：脏计数、变更状态码中文标签、按关键字过滤本地/远程分支、远端同名冲突检测、策略默认值（COMMIT）、提交路径默认全选。
- `GitBranchBadge.vue`（≤ 250 行）：`props { workspaceId, gitAvailable, refreshKey, streaming }`；加载状态、展示分支名/detached/脏点；挂载/切换 `workspaceId`/`refreshKey` 变化/`streaming` true→false/`window focus` 时重拉；点击打开 `GitBranchSwitcher`；`@switched` 后重拉并 `$emit('changed')`。
- `GitBranchSwitcher.vue`（列表 + 搜索 + 刷新 + 触发确认，≤ 300 行）与 `GitCheckoutConfirm.vue`（脏三选一 + 提交面板 + 丢弃二次确认 + 远程同名输入 `localName`，≤ 400 行）：默认策略 COMMIT；提交面板默认全选变更、可取消、消息必填；丢弃二次确认；成功 toast 含 from→to。
- `ChatInputBox.vue`：`isAgent` 工具条里 `WorkspaceBadge` 后挂 `GitBranchBadge`（传 `workspaceId`、`gitAvailable`、`workspaceRev`、`streaming`；新增 `gitAvailable` prop）。
- `ChatView.vue`：从 `workspaces` 计算 `currentWorkspaceGitAvailable` 传给 `ChatInputBox`；监听分支切换成功后刷新相关状态。
- `SpaceHomePanel.vue`：头部空间选择器旁挂 `GitBranchBadge`（复用同一组件）。

## 4. 风险与缓解

| 风险 | 缓解 |
|---|---|
| 不同平台/语言 git status 输出差异 | 只用 `--porcelain=v1 -z` 与 `for-each-ref --format`；进程环境 `LC_ALL=C`；解析器覆盖空仓库、detached、无 upstream |
| Windows 下 git 是 `.cmd`/PATH 问题 | 直接 `ProcessBuilder("git", ...)`（真实 git 可执行文件，不经 cmd）；测试在 Windows 实测；git 缺失给明确错误 |
| 远程 fetch 卡认证或网络 | `GIT_TERMINAL_PROMPT=0` + 独立超时；失败降级返回已有分支列表 |
| 切换失败写坏用户工作区 | 所有策略先记状态/内部 stash、失败回滚；`DISCARD` 不直接 `reset --hard`；回滚失败明确报错带恢复线索 |
| 用户 commit hooks 失败/耗时 | 正常跑 `git commit`；失败恢复 index（`read-tree`），超时按失败处理 |
| 多请求并发切分支 | 按 workspaceId 进程内锁串行 |
| 错误泄露 remote 凭据 | fetchError/异常文案脱敏 URL userinfo |
| 事件循环阻塞 | Controller 统一 `onBlocking` |
| 单测依赖本机 git | 测试类 `assumeTrue` 探测 git，缺失时明确跳过；本机已验证 `git 2.31.1` 可用 |

## 5. 实施顺序与检查点

1. **后端底座**：`GitProcessRunner` + `GitConfig` + yml + `WorkspaceDTO.gitAvailable` + `WorkspaceGitController` 骨架 → 检查点：`mvn -q -o compile -DskipTests`。
2. **状态与分支列表**：`WorkspaceGitService` 的 `status` / `branches` + 解析测试 → 检查点：`WorkspaceGitServiceTest` 状态/列表用例通过。
3. **安全切换**：checkout 全流程（三策略 + 回滚 + 锁 + 审计）+ 测试 + `WorkspaceGitControllerTest` → 检查点：模块后端单测全绿。
4. **前端底座**：`api/workspaces.js` 三函数 + `utils/gitBranch.js` + 单测 → 检查点：`npm run test`。
5. **前端组件与接入**：`GitBranchBadge` / `GitBranchSwitcher` / `GitCheckoutConfirm` + `ChatInputBox` / `ChatView` / `SpaceHomePanel` 接入 → 检查点：`npm run lint && npm run test && npm run build`。
6. **收尾**：代码地图/设计文档同步、`docs/sql` 无需变更确认、交付自检（行数上限、调用方 grep、双主题视觉检查）。

可并行：步骤 4 可在步骤 2/3 期间按 SPEC 字段并行开发；1→2→3 必须顺序；5 依赖 4 与 3 的接口字段冻结。

## 6. 验证清单（对应 SPEC §9）

- 后端：`mvn -q -o compile -DskipTests`；`mvn -q -o test -Dtest=WorkspaceGitServiceTest,GitProcessRunnerTest,WorkspaceGitControllerTest`。
- 前端：`cd frontend && npm run test && npm run lint && npm run build`。
- 手工核对：深/浅主题下徽标与弹窗样式（`--dcdr-*` 令牌）、非 Git 空间不显示入口、开关关闭 503/不显示、行数上限。
