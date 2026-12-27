# Plan: worktree-finish — V1

对应规格：`SPEC-worktree-finish.md`（Status: approved）
Date: 2026-12-26

## 1. 技术路线

在 `worktree-task` 的基础上补齐收尾闭环：新建 `WorkspaceWorktreeFinishService` 负责详情/改动/diff/提交/合并/清理/批量清理，所有 git 操作复用 `GitProcessRunner` 且按**父空间 ID** 加 `WorkspaceGitLocks` 锁；`SessionWorktreeController` 暴露会话级端点，`WorkspaceWorktreeController` 增加批量清理端点；`WorkspaceWorktreeService` 创建前增加 25 上限检查（409 `WORKTREE_LIMIT`）。前端新增收尾弹窗、批量清理弹窗与上限引导，diff 复用 `TextDiff` + `ArtifactDiff`。

关键约束：
- 阻塞 git/DB 全部走 `onBlocking`；diff 路径先过 `WorkspacePathResolver`（内部空间 READ），不直接拼路径。
- merge 冲突/失败必须 `git merge --abort` 恢复父空间；cleanup 保留会话/内部空间/元数据（status=cleaned），只删 worktree 目录与任务分支。
- 清理安全判定统一一个 helper（`cleanable/skipReason`），单任务/候选/批量共用，避免三处漂移。
- 新增状态列带默认值 `active`，老记录无需迁移（DDL `ADD COLUMN IF NOT EXISTS ... DEFAULT 'active'`）。

## 2. 数据与配置

- `SessionWorktreeEntity` 增加：`status`（默认 `"active"`，取值 `active/merged/cleaned`）、`mergedAt`、`cleanedAt`；常量放 `WorktreeDtos` 或实体静态常量（`STATUS_ACTIVE/MERGED/CLEANED`）。
- `SessionWorktreeRepository` 增加：`List<SessionWorktreeEntity> findByParentWorkspaceIdAndStatusNot(String parentWorkspaceId, String status)`、`long countByParentWorkspaceIdAndStatusNot(String parentWorkspaceId, String status)`。
- `GitConfig` 增加 `worktreeMaxPerWorkspace = 25`；`application.yml` 的 git 段增加 `worktree-max-per-workspace: ${AGENT_WORKSPACE_GIT_WORKTREE_MAX_PER_WORKSPACE:25}`（注释：未清理任务达到上限时创建返回 409+清理引导；≤0 不限制；不影响已有任务）。
- `docs/sql/v4.0_schema.sql` 追加 V4.2 finish 段：
  ```sql
  ALTER TABLE session_worktrees ADD COLUMN IF NOT EXISTS status VARCHAR(16) NOT NULL DEFAULT 'active';
  ALTER TABLE session_worktrees ADD COLUMN IF NOT EXISTS merged_at TIMESTAMP;
  ALTER TABLE session_worktrees ADD COLUMN IF NOT EXISTS cleaned_at TIMESTAMP;
  -- COMMENT ...
  ```
- `WorktreeDtos.WorktreeView` 增加 `status/mergedAt/cleanedAt`（`from()` 带出；同步更新既有测试构造调用）。
- 新增 DTO records：`DetailView`、`ChangeItem`、`ChangesView`、`DiffView`、`CommitCommand`、`CleanupCommand`、`CleanupResult`、`CleanupItem`、`BatchCleanupResult`、`CleanupCandidate`、`CandidatesView`、`CleanupBatchCommand`（字段同 SPEC §5）。

## 3. 后端组件

### 3.1 `WorkspaceWorktreeFinishService`（`workspace/git/`）
依赖：`GitConfig`、`GitProcessRunner`、`WorkspaceGitLocks`、`WorkspaceRepository`、`SessionWorktreeRepository`、`SessionRepository`、`WorkspacePathResolver`、`AuditService`。

- `requireEnabled()`：开关关闭 503。
- `detail(sessionId, userId)`：查 worktree 行（无 → 404 `该会话不是 Worktree 任务`）；`status=cleaned` 跳 git 查询返回空状态；否则读 worktree `git status --porcelain=v1 -z --branch`（复用 `GitStatusParser` 口径或直接解析计数）+ `git rev-list --count <baseCommit>..HEAD` + `changes` 大小；计算 `cleanable/skipReason` 与 `canMerge/mergeBlockReason`（父空间当前分支/干净状态）。
- `changes(sessionId)`：`cleaned` → 409；用 `git diff --no-renames --name-status -z <baseCommit>` 与 `--numstat -z <baseCommit>` 得已跟踪净改动（工作树 vs base，含已提交+未提交），`git status --porcelain=v1 -z` 取未跟踪文件（`??`，忽略 `.gitignore`）；合并排序，按 `max-status-files` 截断；numstat 为 `-` 或文件含 NUL 探测 → `binary=true`。
- `diff(sessionId, path)`：`cleaned` → 409；`WorkspacePathResolver.resolve(internalWs, path, READ)` 校验；before 用 `git show <baseCommit>:<path>`（失败=空），after 读 worktree 文件（不存在=空）；单侧 >2MB 或二进制给 `binary/truncated/note`，否则 `TextDiff` 生成行级 diff（复用与变更面板相同的 context/上限口径；复用现有 `TextDiff` 公共方法与常量，不另写算法）。
- `commit(sessionId, cmd, userId)`：status 必须 active（否则 409）；校验 message/paths（与 `git-branch` 同口径：相对路径、无 `..`/`.git`，传给 git 放 `--` 后）；父空间锁内 `write-tree` 记录原 index → `git add -A -- .` 或 `-- paths` → `git diff --cached --quiet` 空则 `read-tree` 还原并 400 → `git commit -m`，失败 `read-tree` 还原并 400；审计 `workspace_worktree_commit`；返回 detail。
- `merge(sessionId, userId)`：status 必须 active（否则 409）；校验 worktree 干净、`refs/heads/<baseBranch>` 存在、父空间 symbolic-ref == `baseBranch`、父空间干净（各给明确 409 文案）；父空间锁内 `git merge --no-ff -m "merge: <branch> into <baseBranch>" <branch>`；超时/失败：先收集 `git diff --name-only --diff-filter=UD` 冲突文件（取前若干行）→ 执行 `git merge --abort`（忽略"无合并进行中"）→ 抛 409/500 带冲突摘要（脱敏），status 不变；成功更新 `status=merged, mergedAt=now`，审计 `workspace_worktree_merge`，返回 detail。
- `cleanup(sessionId, boolean force, userId)`：
  - 行不存在 404；cleaned → 幂等返回 `{cleaned:true, skippedReason:null, status:"cleaned"}`。
  - `!force`：`evaluateCleanable(row)` → 不可清理抛 409（文案含 skipReason）；`force` 跳过（前端二次确认）。
  - 父空间锁内：`git worktree remove [--force] <path>` → `git branch -D <branch>`（先 `show-ref` 判断分支是否已不存在，不存在则跳过；已存在则执行并检查结果）→ 目录兜底递归删除（同 WorktreeService 清理逻辑）；成功更新 `status=cleaned, cleanedAt=now`、审计 `workspace_worktree_cleanup`（detail 含 mode=force|clean）、返回 `{cleaned:true, status:"cleaned"}`；git 删除失败 → 500 且不改 status（目录兜底仍尽力）。
- `evaluateCleanable(row)`（统一 helper）：
  1. 若 git 查询失败/超时 → `{cleanable:false, skipReason:"无法确认 Worktree 状态"}`；
  2. worktree 有未提交/未跟踪改动 → `"有未提交改动"`；
  3. `status == merged` → 可清理；
  4. 计算 `git rev-list --count <baseCommit>..refs/heads/<branch> --not --remotes`；>0 → `"任务分支有未推送的提交"`；命令失败 → 无法确认；
  5. 否则可清理。
- `candidates(parentWsId, days)`：`findByParentWorkspaceIdAndStatusNot(parentWsId, "cleaned")`；`days != null` 过滤 `createdAt < now - days`；title 从 `SessionRepository.findAllById` 批量取；逐项 `evaluateCleanable`；按 createdAt 升序返回 `{items,total}`。
- `batchCleanup(parentWsId, sessionIds, userId)`：校验 1..200；父空间锁内逐项：按 sessionId 查行（不存在或 `parentWorkspaceId` 不匹配 → 跳过 `"不属于该空间"`）；cleaned → 跳过 `"Worktree 已清理"`；`evaluateCleanable` 不可清理 → 跳过原因；否则执行单任务清理（force=false 内部方法）；每成功项审计；返回 `{cleaned, items}`。

### 3.2 创建上限（`WorkspaceWorktreeService`）
- 在 `doCreate` 进入父空间锁后、生成/执行 `git worktree add` 之前：`max = gitConfig.getWorktreeMaxPerWorkspace(); if (max > 0 && worktreeRepository.countByParentWorkspaceIdAndStatusNot(parent.getId(), "cleaned") >= max) throw new BusinessException(409, "该空间已有 N 个未清理的 Worktree 任务，请先清理后再创建", "WORKTREE_LIMIT")`。
- 现有 `create` 返回值/流程不变；`buildWorktreeRow` 显式 `status="active"`。

### 3.3 Controller
- 新增 `SessionWorktreeController`（`@RequestMapping("/api/sessions/{id}/worktree")`，构造：`SessionRepository`、`WorkspaceWorktreeFinishService`、`OwnershipGuard`）：
  - `GET ""`、`GET "/changes"`、`GET "/diff?path="`、`POST "/commit"`、`POST "/merge"`、`POST "/cleanup"`；
  - 每个端点 `guard.currentContext().flatMap(ctx -> onBlocking(() -> { finishService.requireEnabled(); requireSession(id, ctx.userId(), ctx.admin()); ... }))`，`requireSession` 与 `SessionWorkspaceController` 同口径（owner/admin，否则 404）。
- `WorkspaceWorktreeController` 增加依赖 `WorkspaceWorktreeFinishService`（构造变化，更新 `WorkspaceWorktreeControllerTest`）：
  - `GET /api/workspaces/{id}/worktrees/cleanup-candidates?days=`（days 可选；≤0 或解析失败由参数类型/服务校验 400）；
  - `POST /api/workspaces/{id}/worktrees/cleanup` body `CleanupBatchCommand { sessionIds }`；
  - 校验顺序同创建：开关 503 → 归属 404 → 服务。

## 4. 前端组件

- `api/worktrees.js`（新文件）：`getWorktreeDetail / getWorktreeChanges / getWorktreeDiff / commitWorktree / mergeWorktree / cleanupWorktree / getWorktreeCleanupCandidates / cleanupWorktrees`；`api/index.js` 增加 `export * from './worktrees'`；`api/http.js` `LONG_URL_PATTERNS` 增加 `/\/api\/sessions\/[^/]+\/worktree\/(merge|cleanup)/` 与 `/\/api\/workspaces\/[^/]+\/worktrees\/cleanup/`。
- `utils/worktree.js` 扩展（≤ 300 行）：`worktreeStatusLabel(status)`、`isWorktreeLimitError(e)`（`e?.payload?.error === 'WORKTREE_LIMIT'`）、`cleanupScopeOptions`（3/7/14/30/60）、`cleanupResultSummary(result)`、`isWorktreeCleaned(worktree)`；补 `worktree.test.js`。
- `components/WorktreeFinishButton.vue`：轻量按钮「收尾」（`worktree.status !== 'cleaned'` 时由父组件渲染），emit `click`。
- `components/WorktreeFinishDialog.vue`（≤ 400 行；文件过大时把 diff 预览拆到 `WorktreeDiffView.vue`）：
  - props `visible/sessionId/worktree`；打开时加载 detail + changes；
  - 头部：分支、基础分支、状态标签、路径；「改动」列表（每项标签/增删行数/未跟踪/二进制）点击加载 diff 并用 `ArtifactDiff` 展示（loading/错误/截断提示）；
  - active 操作区：提交面板（默认全选变更文件、可取消、提交信息必填、提交后刷新 detail/changes）、合并按钮（`canMerge=false` 禁用并显示 `mergeBlockReason`，点击二次确认，失败内联展示后端文案）、丢弃并清理（危险按钮二次确认 → `cleanupWorktree(sessionId,false)`；若 409 展示 skipReason 并提供「强制清理」二次确认 → `cleanupWorktree(sessionId,true)`）；
  - merged 操作区：清理 Worktree（同上非强制 → 强制兜底）；
  - cleaned：只读提示，无操作；
  - 任何成功操作 emit `updated`（携带 detail）并刷新详情。
- `components/WorktreeCleanupDialog.vue`（≤ 400 行）：
  - props `visible/workspace`；emit `update:visible/cleaned`；
  - 范围：单选按钮组「清理全部」/「按时间」，按时间时用 `el-select` 选 3/7/14/30/60 天；「查看清理详情」调 candidates；
  - 列表：勾选框（默认只勾 cleanable，不可清理项禁用并显示 skipReason），显示标题/分支/状态/创建时间；底部不可恢复警示 +「清理选中 N 项」；
  - 确认调 `cleanupWorktrees(workspace.id, selectedIds)`，展示后端 `cleaned/items/skippedReason` 汇总，emit `cleaned`。
- 接入：
  - `WorkspaceSettingsDialog.vue`：`workspace.gitAvailable` 时显示「清理 Worktree…」按钮，emit `open-worktree-cleanup(workspace)`；
  - `WorktreeTaskDialog.vue`：捕获 `isWorktreeLimitError(e)` 时设置 `limitHit` 并显示后端文案 +「清理 Worktree…」按钮，emit `open-cleanup(workspace)`；
  - `WorktreeBranchBadge.vue`：展示 merged（「已合并」）/cleaned（「已清理」置灰）状态标签；hover/复制行为不变；
  - `ChatInputBox.vue`：`worktree` 存在时在徽标旁挂 `WorktreeFinishButton`（cleaned 隐藏），emit `open-worktree-finish`；
  - `ChatView.vue`：管理 `finishDialogVisible` 与 `cleanupDialogWorkspace/cleanupDialogVisible`；`@open-worktree-finish` 打开收尾弹窗；收尾 `updated` 后 `loadSessions()` 刷新会话 worktree 状态；设置弹窗 `@open-worktree-cleanup` 与新建弹窗 `@open-cleanup` 打开批量清理弹窗；清理完成后 `loadSessions()`/`loadWorkspaces()` 刷新（保留新建弹窗让用户重试）。

## 5. 风险与缓解

| 风险 | 缓解 |
|---|---|
| merge 冲突残留半合并状态 | 失败统一收集冲突文件 → `git merge --abort`；测试构造真实冲突断言 HEAD/工作树/MERGE_HEAD 恢复 |
| 清理误删未提交/未推送工作 | 统一 `evaluateCleanable`；批量只清安全项；单任务强制需二次确认；测试覆盖 dirty/unpushed/merged/force/幂等 |
| cleaned 后目录已删导致 detail 报错 | detail 对 cleaned 跳过 git 查询；changes/diff/commit/merge 返回 409；前端 cleaned 态隐藏操作 |
| 旧数据 status 为空 | DDL `DEFAULT 'active'` + 实体默认值 `"active"`；`WorktreeView` 新增字段同步更新旧测试构造 |
| diff 路径越界/二进制/超大 | `WorkspacePathResolver` READ 校验 + NUL/2MB 探测 + 复用 `TextDiff`；越界 400，不伪造 diff |
| 无远端仓库全部被判定未推送导致无法批量清理 | 符合 WorkBuddy 安全默认；单任务合并后（merged）可直接清理或强制清理，并在 skipReason/文案说明 |
| 候选/批量逐项 git 查询耗时 | 任务数受 25 上限约束；`onBlocking` 执行；单次 git 命令设超时，失败归入"无法确认状态"跳过 |
| 构造器变化破坏单测 | 同步更新 `WorkspaceWorktreeControllerTest`、`WorkspaceWorktreeServiceTest`、`SessionManagerWorktreeTest`/`WorktreeView` 构造调用 |

## 6. 实施顺序与检查点

1. **F1 数据与契约**：`SessionWorktreeEntity` 状态列、Repository 查询、`GitConfig.worktreeMaxPerWorkspace` + yml、DTO 扩展/新增、DDL、更新既有 WorktreeView 构造 → 检查点：`mvn -q -o compile -DskipTests`。
2. **F2 详情/改动/diff/提交**：`WorkspaceWorktreeFinishService` 前半（detail/changes/diff/commit/evaluateCleanable）→ 检查点：新增 `WorkspaceWorktreeFinishServiceTest` 相关用例通过。
3. **F3 合并/清理/批量/上限**：merge、cleanup、candidates、batchCleanup；`WorkspaceWorktreeService` 上限检查 → 检查点：`WorkspaceWorktreeFinishServiceTest`、`WorkspaceWorktreeServiceTest` 全绿。
4. **F4 控制器**：`SessionWorktreeController`、`WorkspaceWorktreeController` 扩展 + 控制器测试 → 检查点：后端定点单测全绿。
5. **F5 前端基础设施**：`api/worktrees.js` + barrel + http 超时、`utils/worktree.js` 扩展 + 测试 → 检查点：`npm run test`。
6. **F6 前端组件与接入**：收尾按钮/弹窗/diff 预览、批量清理弹窗、状态徽标、空间设置/新建弹窗/ChatInputBox/ChatView 接入 → 检查点：`npm run lint && npm run test && npm run build && npm run size`。
7. **F7 收尾**：文档同步（代码地图/工作区设计 12.1.2）、交付自检、验证清单与 `validation-worktree-finish.md`。

可并行：F5 可在 F3/F4 期间按 SPEC 字段并行；1→2→3→4 顺序；6 依赖 5 与接口字段冻结。

## 7. 验证清单（对应 SPEC §9）

- 后端：`mvn -q -o compile -DskipTests`；`mvn -q -o test -Dtest=WorkspaceWorktreeFinishServiceTest,SessionWorktreeControllerTest,WorkspaceWorktreeControllerTest,WorkspaceWorktreeServiceTest,SessionManagerWorktreeTest,WorkspaceGitServiceTest,WorkspacePromptProviderTest`。
- 前端：`cd frontend && npm run test && npm run lint && npm run build && npm run size`。
- 手工核对：收尾弹窗改动/diff/提交/合并/强制清理二次确认/状态变化；批量清理范围与跳过原因、不可恢复提示；25 上限引导；深浅主题样式；行数上限与旧测试无回归。
