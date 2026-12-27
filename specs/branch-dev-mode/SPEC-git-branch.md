# Spec: git-branch — V1

Status: approved（2026-12-26 按 WorkBuddy 规则决议）
Module id: `git-branch`（见 `capability-map.md`）
依赖：无
Constitution: `specs/constitution.md`

---

## ASSUMPTIONS I'M MAKING

1. 能力只作用于「空间」工作会话（`mode=agent`）绑定的工作区；对话会话（`mode=chat`）没有任何 Git 入口。
2. 只支持 Git 仓库：空间根目录下存在 `.git`（文件或目录，兼容 worktree 的 `.git` 文件）即视为 Git 仓库；非 Git 目录**不报错**，状态接口返回 `gitRepo=false`，前端隐藏分支入口。
3. 功能是写操作能力，新增 `agent.workspace.git.enabled`，**代码默认 `false`**（仓库 `application.yml` 按需覆盖 `true`）；关闭时接口返回 503、`WorkspaceDTO.gitAvailable=false`、前端不展示入口，行为回到上一版。
4. Git 命令由后端新服务直接执行 `git` CLI（`ProcessBuilder` 参数数组，**不经 shell**，不走 `WorkspaceExecService`，不需要空间打开「允许执行命令」，也不进模型命令审批链）；环境变量沿用 `ProcessEnvAllowlist.filtered()`，超时与输出上限独立配置。
5. 分支切换是**空间目录级**操作：会影响同一空间下所有会话/工具后续看到的工作树。按 WorkBuddy 口径：**创建任务时即可看到当前分支并切换**（DrWork 对应新建工作会话后、首次发送前的输入区工具条），空间主页头部也提供入口；切换在选择/确认后立即执行（脏工作区先弹三选一，默认「提交到当前分支」），不看发送时机；切换成功后当前页刷新，不做事后推送其他已打开的浏览器页（续用前重新拉状态）。
6. 「提交」策略只提交工作区内的相对路径；路径校验沿用路径策略（拒绝绝对路径、盘符、`..`、`.git` 内部路径），传给 git 时统一放在 `--` 之后。
7. 并发边界遵循 constitution 第 0 条：进程内按 workspaceId 串行化 Git 写操作（`ConcurrentHashMap` 锁），不做跨进程锁/租约。
8. 越权与不存在统一 404（`OwnershipGuard` + `WorkspaceService.requireOwned`）；错误文案不泄露凭据、不原样输出带认证信息的 git remote URL。

以上任何一条不对请纠正——它们决定接口形状、开关默认值与失败边界。

---

## 1. Objective

工作会话绑定的空间可能是 Git 仓库，但今天用户要切分支只能切到终端或 IDE；DrWork 不知道当前在哪个分支，也不标注未提交改动。本模块让用户在 DrWork 里**看见当前分支、安全切换分支**，为后续 `worktree-task` 提供仓库识别与分支列表底座。

用户故事：
- US1 我在空间里工作时，输入区/空间主页能看到当前分支名（如 `feature/v4.1.0`），不是 Git 仓库则完全不显示。
- US2 我打开分支选择器能看到本地与远程分支列表，支持搜索，并可点「刷新」拉取远端最新分支（拉取失败仍可用本地缓存列表）。
- US3 工作区干净时选一个分支即可切换；切远程分支会自动建同名本地跟踪分支。
- US4 工作区有未提交改动时，切换前让我三选一：**提交到当前分支**（可选部分文件 + 填提交信息）/ **Stash 暂存** / **丢弃变更**（需二次确认）；任一步失败，工作区回到操作前状态，不残留中间态。
- US5 切换到本地已存在同名分支的远程分支时，明确提示冲突而不是覆盖本地分支。

## 2. Tech Stack

沿用项目栈：Java 17 + Spring Boot 3.3.5 WebFlux + Spring Data JPA，前端 Vue 3 + Vite 5 + Element Plus。
Git 能力只依赖宿主/容器里已有的 `git` CLI（启动时按需探测，缺失时接口返回明确错误而不是 500 堆栈）。

## 3. Commands

```powershell
$env:JAVA_HOME='D:\app\jdk17'
$env:PATH="D:\app\jdk17\bin;$env:PATH"
# 离线快编
mvn -q -o compile -DskipTests
# 定点单测（模块内全部用例，使用 @TempDir 真实 git 仓库，零外部服务）
mvn -q -o test -Dtest=WorkspaceGitServiceTest,WorkspaceGitControllerTest,GitProcessRunnerTest
# 前端
cd frontend; npm run test; npm run lint; npm run build
```

## 4. Project Structure

```
src/main/java/com/drwork/agent/
  workspace/git/
    GitProcessRunner.java       git CLI 执行器：参数数组、不经 shell、超时/输出上限/终止进程树、环境变量白名单
    WorkspaceGitService.java    仓库识别、状态、分支列表、安全切换（锁 + 脏处理 + 失败回滚）
    GitDtos.java                StatusView / ChangeView / BranchView / BranchesView / CheckoutRequest / CheckoutResult
  controller/
    WorkspaceGitController.java  /api/workspaces/{id}/git/{status,branches,checkout}
  workspace/WorkspaceProperties.java   新增 GitConfig git（enabled / 超时 / 列表上限）
  dto/WorkspaceDTO.java                 新增 gitAvailable（部署级能力标记，口径同 execAvailable）
src/main/resources/application.yml      agent.workspace.git.* 每条写明为什么/代价/回退语义
src/test/java/com/drwork/agent/
  workspace/git/WorkspaceGitServiceTest.java      @TempDir 真实 git 仓库（本地 bare remote，不联网）
  workspace/git/GitProcessRunnerTest.java
  controller/WorkspaceGitControllerTest.java      mock 服务：归属、开关关闭 503、非 git 400/返回
frontend/src/
  api/workspaces.js                  新增 getGitStatus / getGitBranches / checkoutGitBranch
  components/GitBranchBadge.vue       分支徽标（只读展示 + 点击打开切换器）
  components/GitBranchSwitcher.vue    分支列表/搜索/刷新 + 脏工作区三选一/提交面板/丢弃二次确认
  components/ChatInputBox.vue         agent 工具条挂 GitBranchBadge（仅 gitAvailable 且有 workspaceId）
  views/ChatView.vue                  传 workspaceId / gitAvailable 给输入区，切换成功后刷新工作区状态
  components/SpaceHomePanel.vue       头部显示当前分支徽标 + 切换入口
  utils/gitBranch.js                  分支名/状态码/脏改动计数的纯函数 + gitBranch.test.js
```

不新增数据库表/列；不新增前端依赖（分支列表搜索用 Element Plus 输入框本地过滤）。

## 5. API 契约

所有端点挂在 `/api/workspaces/{id}` 下，返回 `Mono<Result<T>>`，阻塞逻辑经 `onBlocking`（`boundedElastic`）；统一走 `ownershipGuard.currentContext()` + `workspaceService.requireOwned(id, userId, admin)`，越权/不存在 404。功能开关关闭 → `BusinessException(503, "分支开发模式未启用(agent.workspace.git.enabled=false)")`。

### 5.1 `GET /api/workspaces/{id}/git/status`

`Result<GitStatusView>`：

```json
{
  "gitRepo": true,
  "branch": "feature/v4.1.0",
  "detached": false,
  "head": "95d67ba",
  "clean": false,
  "staged": 1, "unstaged": 2, "untracked": 1, "conflicted": 0,
  "ahead": 0, "behind": 2,
  "changes": [
    { "path": "src/A.java", "indexStatus": "M", "workTreeStatus": " " },
    { "path": "notes.md", "indexStatus": "?", "workTreeStatus": "?" }
  ],
  "changesTruncated": false
}
```

- 非 Git 仓库：`gitRepo=false`，其余字段为空/0/空列表（HTTP 200，不抛错）。
- `changes` 按 path 排序，上限 `git.max-status-files`（默认 200），超出 `changesTruncated=true`。
- 未跟踪目录只展示为目录项本身（不展开文件），列目录时忽略 `.git`。
- `ahead/behind` 基于当前分支 upstream；无 upstream 均为 0。

### 5.2 `GET /api/workspaces/{id}/git/branches?refresh=false`

`Result<GitBranchesView>`：

```json
{
  "current": "feature/v4.1.0",
  "detached": false,
  "local": ["feature/v4.1.0", "develop", "master"],
  "remote": [{ "fullName": "origin/develop", "remote": "origin", "name": "develop" }],
  "truncated": false,
  "fetched": true,
  "fetchError": null
}
```

- `refresh=true` 时先执行 `git fetch --prune`（超时 `git.fetch-timeout-seconds`，默认 20s）；失败不整体报错，仍返回已有 refs，并带 `fetched=false` + 面向用户的 `fetchError`（脱敏后）。
- 列表各上限 `git.max-branches`（默认 500），超出 `truncated=true`；本地分支按名称排序，远程分支排除 `HEAD` 符号引用。
- 非 Git 仓库 → 400 `该空间不是 Git 仓库`。
- 分支名原样返回（不做大小写归一/编码改写）。

### 5.3 `POST /api/workspaces/{id}/git/checkout`

请求体：

```json
{
  "targetType": "local | remote",
  "name": "feature/x",
  "remote": "origin",
  "localName": "feat/xxx",
  "dirtyStrategy": "COMMIT | STASH | DISCARD",
  "commitMessage": "feat: xxx",
  "commitPaths": ["src/A.java"]
}
```

- `targetType=local`：`name` 为完整本地分支名；`targetType=remote`：`name` 为不含 remote 前缀的分支短名，`remote` 必填；`localName` 可选，仅用于远程分支在本地已有同名分支时指定新建的本地分支名（校验为合法分支名且本地不存在）。
- 校验顺序：功能开关 → 归属 → 是否 Git 仓库 → 参数（targetType、name 合法且分支存在、remote 存在）→ 脏状态 → 执行。
- 目标已是当前分支：直接成功（`strategy="NONE"`，不建提交/stash/丢弃）。
- 工作区有未提交改动且未传 `dirtyStrategy` → 409 `工作区有未提交的改动，请选择处理方式（提交 / 暂存 / 丢弃）`。
- 脏处理语义：
  - `COMMIT`：`commitMessage` 非空必填（空白 → 400）；`commitPaths` 为空=提交全部改动（含未跟踪、忽略 `.gitignore` 的文件）；给了 `commitPaths` 则只 `git add -- <paths>` 并提交这些路径，未勾选改动保留在工作区。提交完成后切分支。
  - `STASH`：`git stash push -u -m "drwork: auto stash before checkout to <target>"`，然后切分支；不删除 stash 记录。
  - `DISCARD`：丢弃已跟踪文件的未提交改动 + 未跟踪且非忽略文件；**被 `.gitignore` 忽略的文件（如 `.env.local`）一律不动**。前端必须二次确认（后端按显式请求执行）。
- 切远程分支（WorkBuddy 口径）：本地不存在同名分支时自动 `git checkout -b <name> --track <remote>/<name>`；本地已存在同名分支时，若请求带了 `localName` 则新建 `localName` 跟踪该远程分支，未带则 409 `本地已存在同名分支「<name>」，请手动指定新的本地分支名`（前端据此展示命名输入框，提交 `localName` 重试）。
- 失败回滚（必须可验证）：
  - 切换失败（分支被占用/冲突/命令失败）时，工作区回到操作前分支与 HEAD；
  - `STASH` / `DISCARD` 不得丢改动：内部以 stash 暂存改动，切换成功后 `DISCARD` 丢弃该条 stash；失败则切回原分支并恢复改动，stash 条目不丢；
  - `COMMIT` 已产生提交但切换失败时，撤回该提交（保留改动内容不丢），回到原分支；
  - 回滚本身失败 → 500，文案说明当前分支与如何恢复（不伪造成功）。
- 响应 `GitCheckoutResult`：`{ branch, previousBranch, strategy, committed: bool, stashed: bool }`。
- 写一条审计：`auditService.record("workspace_git_checkout", "workspace", wsId, {from,to,strategy}, userId)`，不记录命令原文里的任何凭据。

### 5.4 前端交互（WorkBuddy 口径）

- **入口**：`ChatInputBox` 的 agent 工具条在 `WorkspaceBadge` 旁展示 `GitBranchBadge`（仅 `gitAvailable=true` 且已绑定空间；非 Git 空间由组件自行隐藏，不显示禁用控件）；`SpaceHomePanel` 头部同样展示。
- **展示**：默认显示当前本地分支名；detached 显示短 commit 或 `detached`；hover 显示工作区路径/分支/脏计数；徽标只读展示，点击打开切换器。
- **切换器**：列出本地与远程分支，支持搜索与「刷新」按钮（调用 `refresh=true`）；当前分支高亮不可选；切换时先调 status，若脏则弹三选一确认框——**默认选中「提交到当前分支」**（轻量提交面板：默认勾选全部变更文件，可取消勾选，提交信息必填）、「Stash 变更（含未跟踪文件）」、「丢弃变更」（需二次确认，文案提醒不可恢复；忽略文件不受影响）。切远程分支遇本地同名时弹输入框收集 `localName` 再重试。
- **自动刷新**：挂载/切会话时拉一次；每轮对话结束（`streaming` 由 true→false）、切换成功后、窗口重新获得焦点（`focus` 事件）时重新拉取状态，保证任务执行期间徽标与真实分支一致。
- **失败提示**：切换失败用 `ElMessage.error(e.message)` 展示后端文案；成功提示含 from→to 与策略结果（如已提交/已 stash）。

## 6. Code Style

沿用项目口径：WebFlux Controller 返回 `Mono<Result<T>>`，阻塞调用下列 `onBlocking`；`BusinessException` 直接给面向用户的中文文案；不写第二套 shell 执行器。

Git 进程调用一律参数数组、不经 shell：

```java
// GitProcessRunner：每个参数一个元素，天然免疫空格/引号/中文路径注入
ProcessBuilder pb = new ProcessBuilder(List.of("git", "-C", workDir.toString(), "--no-optional-locks", ...args));
pb.environment().clear();
pb.environment().putAll(ProcessEnvAllowlist.filtered());
pb.redirectErrorStream(true);
// 超时 killTree；输出上限 SandboxExecutor.MAX_OUTPUT_BYTES
```

前端分支徽标/切换器拆成两个组件（各自 ≤ 400 行），逻辑进 `utils/gitBranch.js`（纯函数 ≤ 300 行）；样式只用 `theme.css` 的 `--dcdr-*` 令牌，深浅两套主题都要检查；下拉复用 `el-select`（若用下拉）。

## 7. Testing Strategy

- 后端 `WorkspaceGitServiceTest`（`@TempDir` 真实 `git init`，git 不在 PATH 时 `assumeTrue` 跳过并明确输出；不联网）：
  - 识别：非 Git 目录 `gitRepo=false`；普通仓库/`.git` 文件（worktree 形态）识别成功；空仓库（无提交）状态不炸。
  - 状态：干净、staged/unstaged/untracked 计数、detached HEAD（`branch=null`）、忽略文件不出现在 changes、ahead/behind（本地 bare remote 提交后用 `git fetch` 对齐）。
  - 列表：本地+远程分支、排除 `origin/HEAD`、上限截断、`refresh=true` 在无网络远端时返回 `fetched=false` + `fetchError` 而列表仍可用。
  - 切换：干净切换；同分支 no-op；脏且无策略 409；COMMIT（全量/指定文件/空消息 400/路径越界 400）；STASH（改动进 stash、stash list 多一条、工作树干净）；DISCARD（已跟踪与未跟踪非忽略文件清空，`.env.local` 这类 ignored 文件保留）；远程分支建本地跟踪分支；同名本地分支 409。
  - 回滚：构造 checkout 失败（目标分支与工作区未跟踪文件冲突）→ 分支/HEAD/改动保持操作前状态（STASH/DISCARD 恢复改动，COMMIT 撤回提交保留改动）。
  - 并发：同 workspace 两个切换请求按锁串行（不交错产生中间态）。
- `WorkspaceGitControllerTest`：开关关闭 503；归属 404；非 Git 400（branches/checkout）与 200+false（status）；参数透传与 `Result` 包装。
- 前端 `gitBranch.test.js`：脏改动计数/状态码标签/分支过滤与远程同名冲突提示文案纯函数。
- 不做浏览器 E2E（本机无 PG，沿用项目口径）；交付前跑 `mvn -q -o compile -DskipTests`、定点单测、`npm run lint && npm run test && npm run build`。

## 8. Boundaries

- **Always**：每次 Git 端点先归属校验再碰路径；Git 写操作按 workspaceId 加进程内锁；失败回滚不留中间态；`.gitignore` 忽略文件不被 DISCARD 删除；开关关闭时行为回到上一版；错误文案面向用户且脱敏。
- **Ask first**：修改 `WorkspaceDTO` 既有字段语义；新增数据库表/列；引入新的 Git 库/依赖；把分支切换做成跨空间批量操作。
- **Never**：不经 shell 直接拼命令字符串；删除/重写用户未要求的分支或远端分支；`git push --force` / `git reset --hard` 之后不回滚；把 `.git` 内部路径当普通 commitPath；直接把 git 原始报错（可能含 remote URL）透传给前端；在 Controller event loop 线程做阻塞 IO。

## 9. Success Criteria

- SC1 开关默认 `false`：关闭时 `GET /git/status` 等返回 503，`WorkspaceDTO.gitAvailable=false`，前端不显示任何分支入口。
- SC2 Git 空间 `GET /git/status` 返回当前分支、detached、脏计数与变更列表（截断标记正确）；非 Git 空间返回 `gitRepo=false` 且前端隐藏入口。
- SC3 `GET /git/branches` 返回本地/远程分支、当前分支、`refresh=true` 拉取远端（失败时降级返回缓存 + `fetchError`）。
- SC4 脏工作区无策略切分支返回 409；三种策略（COMMIT 支持全量/部分文件与消息校验、STASH 含未跟踪、DISCARD 保留 ignored 文件）语义与上文一致。
- SC5 切远程分支自动建同名本地跟踪分支；本地同名分支已存在时返回 409 且不改动仓库，携带 `localName` 时按新名称建跟踪分支。
- SC6 任一切换失败后：当前分支/HEAD 回到操作前，未提交改动（或 COMMIT 内容）不丢失；不残留半切换状态。
- SC7 越权访问返回 404；非法路径 / 非法分支名 / 空提交信息返回 400 且含明确文案。
- SC8 前端：空间主页头部与工作会话输入区显示分支徽标，切换器可搜索、可刷新、脏状态弹三选一（默认提交、丢弃需二次确认、提交面板默认全选可取消+消息必填），远程同名分支可输入新本地名，切换成功/每轮对话结束/窗口聚焦后徽标自动刷新；非 Git / 开关关闭时都不显示。
- SC9 后端定点单测、前端 `npm run lint && npm run test && npm run build` 通过（交付时如实记录命令与结果）。

## 10. Out of Scope (Deferred)

- Worktree 创建与会话级隔离 → 模块 `worktree-task`。
- 合并回基础分支、丢弃 worktree、批量清理 → 模块 `worktree-finish`。
- 子代理隔离 worktree、hook-based 非 Git VCS 支持（WorkBuddy/CodeBuddy 的扩展能力）→ 本版本不做，非 Git 置灰即可。
- PR/MR 创建、push 到远端、分支删除/重命名 UI → 本版本不做（用户可在终端完成）。
- 切换分支时自动 fetch 或自动 pull 远端更新 → 仅提供显式刷新按钮。

## 11. Resolved Decisions（参考 WorkBuddy 规则，2026-12-26）

1. **入口**：创建任务时即可选分支（DrWork 对应新建工作会话后的输入区工具条，首次发送前可见可选）+ 任务执行中状态栏只读展示并自动刷新 + 空间主页头部入口；非 Git 项目置灰/隐藏。
2. **切换确认**：有未提交改动时三选一，默认「提交到当前分支」；提交面板勾选变更文件 + 填提交信息；丢弃需二次确认；切换失败整体回滚。
3. **远程分支**：自动建同名本地跟踪分支；本地同名已存在时提示手动命名（`localName`）。
4. **刷新**：保留 `refresh=true` 执行 fetch；失败降级返回已有 refs。
5. 不引入 Worktree Task 相关内容（归 `worktree-task` / `worktree-finish` 模块）。

## 12. Amendment（2026-12-27，对齐 OpenCode 分支心智）

- **新建分支**：`POST /api/workspaces/{id}/git/branches`（body `{name}`）基于当前 HEAD `git checkout -b <name>` 并切换；dirty 工作区保留改动；空仓库未出生分支亦可；已存在 409、空名/非法名 400；写 `workspace_git_branch_create` 审计。切换器顶部提供「新分支名 + 新建分支」。
- **初始化 Git**：`POST /api/workspaces/{id}/git/init`（body `{initialBranch?}`，缺省 main）在非 Git 空间执行 `git init` + `symbolic-ref HEAD refs/heads/<branch>`（兼容旧版 git），不提交、不暂存、不改现有文件；已是仓库 409；写 `workspace_git_init` 审计。
- **非 Git 空间入口**：不再隐藏整块——`GitBranchBadge` 在非 Git 空间显示「初始化 Git」入口（`GitInitDialog`），初始化后自动变为当前分支徽标；开关关闭（`gitAvailable=false`）仍不渲染。
- **用户侧只暴露分支**：Worktree 相关 UI（开关、fork 标识、收尾/清理弹窗）不挂到界面，用户只在空间里选择/新建/切换分支；后端 Worktree 能力保留为内部实现。
- **打开后自动刷新**：每轮对话结束（streaming true→false）、切会话、切换/初始化成功后重拉状态，agent 在终端建的 git 仓库/分支无需手刷即可显示。
