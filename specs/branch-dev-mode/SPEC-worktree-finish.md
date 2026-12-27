# Spec: worktree-finish — V1

Status: approved（2026-12-26 人工批准）
Module id: `worktree-finish`（见 `capability-map.md`）
依赖：`git-branch`、`worktree-task`（均已实现）
Constitution: `specs/constitution.md`

---

## ASSUMPTIONS I'M MAKING

1. 只作用于已有 Worktree 任务会话（`session_worktrees` 记录存在）；非 Worktree 会话访问 `/api/sessions/{id}/worktree*` 返回 404；`agent.workspace.git.enabled=false` 时相关接口返回 503（关闭即行为回到上一版）。
2. 按 WorkBuddy「清理 Worktree」口径：批量清理支持**按时间（3/7/14/30/60 天）或全部**，先「查看清理详情」再手动勾选确认；**未提交改动、未推送提交、无法确认状态的默认跳过**；清理不可恢复需明确提示；每仓库未清理任务达到 **25** 个时创建新 Worktree 任务给出清理引导。单任务支持「丢弃并清理」（强制清理前二次确认）。
3. 收尾闭环：查看 worktree 相对 Base Branch HEAD 的**净改动**（含已提交 + 未提交）与单文件 diff → 提交（可选全部/勾选文件 + 必填提交信息）→ 合并回基础分支 → 清理/丢弃。
4. **合并规则**：合并目标 = 本地基础分支（`baseBranch`）；要求父空间当前检出该分支且无未提交改动、worktree 无未提交改动；执行 `git merge --no-ff -m "merge: <branch> into <base>" <taskBranch>`；冲突/失败自动 `git merge --abort` 恢复父空间并返回冲突文件清单；远程 base 任务合并到同名本地分支（不存在则 409 引导先建本地分支）。
5. **清理安全规则**：`cleanable`（非强制清理前提）= 状态未清理 且 worktree 无未提交/未跟踪改动 且（状态已合并 **或** 任务分支相对 `baseCommit` 的提交全部已被远端引用覆盖）；批量清理只清理 `cleanable` 项，其余跳过并给原因；单任务 `force=true` 可跳过上述检查（前端必须二次确认，提示将丢弃未提交改动与未推送提交）。无法确认状态（git 超时/异常）一律不可清理。**无远端仓库的活跃任务若已有提交，默认视为未推送 → 跳过**（可单任务强制清理，或先合并后清理）。
6. **清理结果状态**：新增 `session_worktrees.status`（`active` / `merged` / `cleaned`）、`merged_at`、`cleaned_at`；清理后**保留**会话、内部空间记录与 `session_worktrees` 记录（不删磁盘之外的引用），仅删除 worktree 目录并把任务分支从仓库删除；后续对 cleaned 任务的 commit/merge/changes/diff 返回 409（detail 仍可读），清理本身幂等。
7. 所有写操作（commit/merge/cleanup/batch）与已有 Git 操作共用 `WorkspaceGitLocks`，锁 key 为**父空间 ID**（任务分支与父仓库共享 refs/index 语义）；阻塞调用走 `onBlocking`；git 复用 `GitProcessRunner`。
8. diff 复用 `TextDiff`（不写第二套 diff 算法）：`before` = `git show <baseCommit>:<path>`（无则空），`after` = worktree 当前文件内容（已删则空）；路径校验走 `WorkspacePathResolver`（内部空间 READ 意图，拒 `..`/绝对路径/`.git`）；二进制/超大文件不返回伪造 diff，给 `binary`/`truncated`/`note`。
9. 新增 `agent.workspace.git.worktree-max-per-workspace`（默认 25）；达到上限时 `POST /api/workspaces/{id}/worktrees` 返回 409 + 机器可读 `error="WORKTREE_LIMIT"`，前端引导清理后再创建（不静默降级为普通会话）。
10. 审计：commit/merge/cleanup（单任务与批量）分别写 `workspace_worktree_commit` / `workspace_worktree_merge` / `workspace_worktree_cleanup`，detail 只记分支/结果/原因，不记凭据；错误文案脱敏。

以上任何一条不对请纠正——它们决定合并边界、清理判定与数据保留策略。

---

## 1. Objective

Worktree 任务已经能创建并在独立目录里工作，但还没有收尾：用户看不到任务相对基础分支改了什么，也无法在应用内提交/合并回基础分支或安全地丢弃/清理 worktree 与任务分支，长期使用会堆积目录和分支。本模块补齐「查看改动 → 提交 → 合并 → 清理 / 批量清理」的完整闭环。

用户故事：
- US1 我打开 Worktree 会话的「收尾」，能看到任务相对基础分支改了哪些文件、每个文件增删多少行，点文件看 diff（含未提交改动与未跟踪文件）。
- US2 我能填写提交信息把改动提交到任务分支（默认全选，可取消勾选部分文件）。
- US3 父空间在基础分支且干净时，我一键把任务分支合并回基础分支；冲突时自动中止、父空间恢复原状并告诉我冲突文件，worktree 毫发无损。
- US4 我能丢弃并清理一个 Worktree 任务；有未提交/未推送内容时默认拦截并提示，二次确认后强制清理。清理后任务会话仍可查看，但不再能提交/合并/查看改动。
- US5 我能从空间设置或达到上限提示入口打开「清理 Worktree」弹窗：按 3/7/14/30/60 天或全部查看清理详情，默认只勾选可安全清理的项、不安全项标明跳过原因；确认后批量清理并汇总结果。
- US6 某空间未清理的 Worktree 任务达到 25 个时，新建 Worktree 任务会提示先清理（并可直接打开清理弹窗），清理后可继续创建。

## 2. Tech Stack

沿用项目栈：Java 17 + Spring Boot 3.3.5 WebFlux + JPA，前端 Vue 3 + Vite 5 + Element Plus；新增 `session_worktrees` 列（DDL 追加到 `docs/sql/v4.0_schema.sql` 的 V4.2 段，全部 `IF NOT EXISTS`）；diff 复用 `TextDiff` 与前端 `ArtifactDiff`；不新增第三方依赖。

## 3. Commands

```powershell
$env:JAVA_HOME='D:\program\back-end\java\jdk\jdk17'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
mvn -q -o compile -DskipTests
mvn -q -o test -Dtest=WorkspaceWorktreeFinishServiceTest,SessionWorktreeControllerTest,WorkspaceWorktreeControllerTest,WorkspaceWorktreeServiceTest
cd frontend; npm run test; npm run lint; npm run build; npm run size
```

## 4. Project Structure

```
src/main/java/com/drwork/agent/
  entity/SessionWorktreeEntity.java           +status(active/merged/cleaned)/mergedAt/cleanedAt
  repository/SessionWorktreeRepository.java   +findByParentWorkspaceIdAndStatusNot / countByParentWorkspaceIdAndStatusNot
  workspace/GitConfig.java                    +worktreeMaxPerWorkspace（默认 25）
  workspace/git/WorktreeDtos.java             WorktreeView 增加 status/mergedAt/cleanedAt；DetailView/ChangeItem/ChangesView/DiffView/CommitCommand/CleanupCommand/CleanupItem/CleanupResult/CleanupCandidate
  workspace/git/WorkspaceWorktreeFinishService.java  detail/changes/diff/commit/merge/cleanup/candidates/batchCleanup
  workspace/git/WorkspaceWorktreeService.java       创建前检查上限（409 errorCode=WORKTREE_LIMIT）
  controller/SessionWorktreeController.java   /api/sessions/{id}/worktree/{,changes,diff,commit,merge,cleanup}
  controller/WorkspaceWorktreeController.java +GET /cleanup-candidates、POST /cleanup（同 /api/workspaces/{id}/worktrees 前缀）
src/main/resources/application.yml            agent.workspace.git.worktree-max-per-workspace（注释含上限/回退语义）
docs/sql/v4.0_schema.sql                      追加 V4.2 finish 段：session_worktrees.status/merged_at/cleaned_at + 默认值回填
src/test/java/com/drwork/agent/
  workspace/git/WorkspaceWorktreeFinishServiceTest.java  真实临时仓库：diff/commit/merge/冲突/cleanup/批量/上限
  controller/SessionWorktreeControllerTest.java
  controller/WorkspaceWorktreeControllerTest.java        补充 cleanup-candidates/cleanup 与上限错误码
frontend/src/
  api/worktrees.js                           新增 8 个接口函数；api/index.js barrel 导出
  api/http.js                                LONG_URL_PATTERNS 放行 merge/cleanup（可能耗时）
  utils/worktree.js                          扩展：状态文案、cleanable 判断展示、按天数过滤 scope、清理结果摘要 + worktree.test.js
  components/WorktreeFinishButton.vue        「收尾」入口按钮（仅 worktree 会话显示；cleaned 态隐藏）
  components/WorktreeFinishDialog.vue        收尾弹窗：详情/改动列表 + ArtifactDiff 预览 + 提交面板 + 合并 + 丢弃/清理（二次确认）
  components/WorktreeCleanupDialog.vue       批量清理弹窗：范围（全部/天数）+ 查看详情 + 勾选列表 + 结果汇总
  components/WorkspaceSettingsDialog.vue     gitAvailable 时显示「清理 Worktree…」入口
  components/WorktreeTaskDialog.vue          创建遇 WORKTREE_LIMIT 显示清理引导按钮
  components/WorktreeBranchBadge.vue         状态展示（merged/cleaned 文案/样式）
  components/ChatInputBox.vue                工具条挂 WorktreeFinishButton
  views/ChatView.vue                         收尾/清理弹窗状态；操作后刷新会话列表（worktree 状态同步）
```

## 5. API 契约

统一：会话端点先 `OwnershipGuard` + 归属校验（会话不存在/越权 404），非 Worktree 会话 404 `该会话不是 Worktree 任务`；开关关闭 503；全部 `Mono<Result<T>>` + `onBlocking`。

### 5.1 `GET /api/sessions/{id}/worktree` → `DetailView`
```json
{
  "sessionId": "sess_x", "status": "active | merged | cleaned",
  "branch": "drwork/main-abcd1234", "baseType": "local", "baseRemote": null,
  "baseBranch": "main", "baseCommit": "sha", "path": "...",
  "mergedAt": null, "cleanedAt": null,
  "dirty": false, "staged": 0, "unstaged": 0, "untracked": 0, "conflicted": 0,
  "commitCount": 2,
  "changedFiles": 3, "changedFilesTruncated": false,
  "cleanable": true, "skipReason": null,
  "canMerge": true, "mergeBlockReason": null
}
```
- `changedFiles` = worktree 相对 `baseCommit` 的净改动文件数（含未提交/未跟踪）。
- `canMerge/mergeBlockReason`：按假设 4 的合并前置条件实时计算（active 且 worktree 干净且父空间当前在本地 `baseBranch` 且父空间干净）；cleaned 时 `canMerge=false`，`mergeBlockReason="Worktree 已清理"`。
- cleaned 状态跳过 git worktree 状态查询（目录已删）：dirty=false、commitCount 等按 0 返回，避免报 500。

### 5.2 `GET /api/sessions/{id}/worktree/changes` → `ChangesView`
`{ fileCount, truncated, files: [{ path, changeType: "modified|added|deleted", added, removed, binary, untracked }] }`
- 以 `git diff --name-status <baseCommit>` + `git diff --numstat <baseCommit>` 统计已跟踪文件（工作树 vs baseCommit，含已提交+未提交）；未跟踪文件从 `git status --porcelain` 取，标记 `untracked=true`、`changeType="added"`；忽略 `.gitignore` 忽略文件。
- 上限 `agent.workspace.git.max-status-files`（默认 200），超出 `truncated=true`；cleaned → 409 `Worktree 已清理`；合并后仍可读。

### 5.3 `GET /api/sessions/{id}/worktree/diff?path=<rel>` → `DiffView`
`{ path, lines: [TextDiff.DiffLine], added, removed, binary, truncated, coarse, note }`
- `path` 必须为相对路径且经 `WorkspacePathResolver`（内部空间 READ）校验，越界/绝对路径/`.git` → 400。
- 非二进制文本（单侧 ≤ 2MB）：`before` 取 `git show <baseCommit>:<path>`（无则空），`after` 读 worktree 文件（已删则空），调 `TextDiff.diff(before, after, context=3)`；超限/二进制返回 `binary=true` 或 `truncated=true` + `note`，不伪造内容。
- cleaned → 409。

### 5.4 `POST /api/sessions/{id}/worktree/commit`
请求 `{ "message": "feat: xxx", "paths": ["src/A.java"] }`（`paths` 可选，空/缺省=全部改动）
- status 必须 active（否则 409）；message 空白 → 400；paths 校验同 git-branch（相对、无 `..`/`.git`）；`git add -A -- .` 或 `-- <paths>`；无暂存内容 → 400 `没有可提交的改动`；`git commit -m <message>` 失败恢复原 index 并 400；成功写审计 `workspace_worktree_commit`，返回最新 `DetailView`。

### 5.5 `POST /api/sessions/{id}/worktree/merge`
- 前置检查（任一不满足 409，且不修改仓库）：status=active；worktree 干净；本地存在基础分支 `baseBranch`；父空间当前分支 == `baseBranch`；父空间干净。
- 在父空间根执行 `git merge --no-ff -m "merge: <branch> into <baseBranch>" <branch>`；超时/失败：若处于合并中执行 `git merge --abort`，返回 409/500 + 冲突文件列表（`git diff --name-only --diff-filter=UD` 第一行起摘要，脱敏），父空间回到原 HEAD，worktree/status 不变。
- 成功：记录 `status='merged'`、`merged_at=now`，写审计 `workspace_worktree_merge`，返回 `DetailView`（`canMerge=false`）。

### 5.6 `POST /api/sessions/{id}/worktree/cleanup`
请求 `{ "force": false }`
- cleaned → 幂等成功返回 `{ cleaned: true, skippedReason: null }`（不重复删）。
- `force=false` 且判定不可清理 → 409，文案带原因（`skipReason`：未提交改动 / 任务分支有未推送提交 / 无法确认状态）。
- 执行（父空间锁内）：`git worktree remove <path>`（force 时追加 `--force`）→ `git branch -D <branch>` → 兜底删除目录；成功更新 `status='cleaned'`、`cleaned_at=now`，保留会话/内部空间/记录，写审计 `workspace_worktree_cleanup`（detail 含 mode=force|clean）；任一 git 步骤失败则抛出 500 且不改 status（已删目录兜底仍执行，错误如实说明）。
- 返回 `{ cleaned, skippedReason, status }`。

### 5.7 批量清理（`/api/workspaces/{id}/worktrees`）
- `GET .../cleanup-candidates?days=<n>`：
  - 归属校验 404；`days` 可选正整数（≤0 或非数字 400；前端选项 3/7/14/30/60），表示只返回 `createdAt < now - days` 的未清理（status ≠ cleaned）任务；不传=全部。
  - 返回 `{ items: [{ sessionId, title, branch, baseBranch, createdAt, status, dirty, cleanable, skipReason }], total }`，按 createdAt 升序；`cleanable` 规则见假设 5；`skipReason` 如 `有未提交改动`、`任务分支有未推送的提交`、`无法确认 Worktree 状态`。
- `POST .../cleanup` 请求 `{ "sessionIds": ["sess_a", ...] }`：
  - 列表为空/超过 200 → 400；仅处理属于该空间（`parentWorkspaceId` 匹配）且属于当前用户的会话，其他项列入跳过结果（不泄露存在性，原因`不属于该空间`）；执行前重新计算 cleanable，不可清理项跳过（原因同候选）；逐项清理（同 5.6 非强制，不复用 force），部分成功允许；返回 `{ cleaned: <n>, items: [{ sessionId, cleaned, skippedReason }] }`；每成功项写审计。

### 5.8 创建上限
- `POST /api/workspaces/{id}/worktrees` 在锁内、构建 worktree 前：`countByParentWorkspaceIdAndStatusNot(parentId, "cleaned") >= worktreeMaxPerWorkspace` → `BusinessException(409, "该空间已有 N 个未清理的 Worktree 任务，请先清理后再创建", "WORKTREE_LIMIT")`。
- 现有 `WorktreeView` 增加 `status/mergedAt/cleanedAt` 字段（普通构造调用点同步更新）；`SessionManager`/`WorktreeView.from` 自动带出，旧记录 DDL 默认 `active`。

### 5.9 前端交互（WorkBuddy 口径）
- **收尾入口**：输入区工具条 `WorktreeBranchBadge` 旁显示 `WorktreeFinishButton`（文字「收尾」，cleaned 状态不显示）；点击打开 `WorktreeFinishDialog`。
- **收尾弹窗**：展示分支/基础分支/状态/路径；「改动」列表（`changes`）点击条目在 `ArtifactDiff` 展示 diff（二进制/截断给明确提示）；active 状态展示：提交面板（默认全选变更文件、可取消、提交信息必填、提交后刷新）、「合并回基础分支」（`canMerge=false` 时禁用并显示 `mergeBlockReason`；点击二次确认，失败内联展示冲突/原因）、「丢弃并清理」（危险按钮，二次确认；无强制时若后端返回不可清理提示，再提供一次「强制清理」确认传 `force=true`）；merged 状态展示「清理 Worktree」（同样支持不可清理原因 + 强制确认）；cleaned 状态只读提示。操作成功 `emit('updated', detail)` 并刷新详情；`updated` 传父组件刷新会话列表。
- **批量清理弹窗**：入口 = `WorkspaceSettingsDialog` 的「清理 Worktree…」（`gitAvailable` 时）与新建弹窗上限错误里的「清理 Worktree…」。范围单选「清理全部」/「按时间」（`el-select` 选项 3/7/14/30/60 天）→「查看清理详情」调用 candidates；列表显示任务标题/分支/状态/跳过原因，默认只勾选 cleanable 项，不可清理项灰置不可选；确认按钮显示「清理选中 N 项」并有不可恢复警示；确认后调用 cleanup，展示清理/跳过汇总，emit `cleaned`。
- **上限引导**：`WorktreeTaskDialog` 捕获 `ApiError` 的 `payload.error === 'WORKTREE_LIMIT'`，内联显示后端文案 +「清理 Worktree…」按钮（emit `open-cleanup`）；清理完成后弹窗保留，可再次点击创建。
- **徽标**：`WorktreeBranchBadge` 对 merged 显示「已合并」小标签，cleaned 显示「已清理」并置灰；点击复制分支名行为不变。

## 6. Code Style

沿用项目口径：Controller 返回 `Mono<Result<T>>` + `onBlocking`；服务内 git 调用全走 `GitProcessRunner` 参数数组、由 `WorkspaceGitLocks.lockFor(parentWorkspaceId)` 串行；`BusinessException` 面向用户中文文案；路径访问经 `WorkspacePathResolver`；diff 复用 `TextDiff`；前端组件 ≤ 400 行、样式只用 `--dcdr-*` 令牌、下拉用 `el-select`、危险操作二次确认；Java 类 ≤ 500 行、单方法 ≤ 80 行（超出拆 helper/同包类）。

## 7. Testing Strategy

- 后端 `WorkspaceWorktreeFinishServiceTest`（`@TempDir` 真实 git 仓库 + bare remote，零网络；`assumeTrue` git 可用）：
  - detail/changes/diff：committed + uncommitted + untracked 文件相对 baseCommit 正确统计；单文件 diff 复用 TextDiff 行结构；删除文件 before 有内容/after 空；二进制/超大文件标记且不伪造；越界/绝对/`.git` path 400；非 Worktree 会话 404；cleaned 后 detail 可读、changes/diff 409。
  - commit：全量/指定 paths/空消息 400/无可提交恢复 index/cleaned 或 merged 409/审计。
  - merge：成功（父在 main 且干净）→ 父 main 前进包含任务提交、status=merged、mergedAt 非空、可重复读取；worktree 脏 409；父空间脏 409；父空间不在 baseBranch 409；远程 base 无同名本地分支 409；冲突（父 main 与任务分支改同一行）→ 返回冲突文件、父空间 HEAD 与工作树恢复原状、无 MERGE_HEAD、status 仍 active；已 merged 再 merge 409；审计。
  - cleanup：dirty 非强制 409；有本地提交且无远端（未推送）非强制 409；已推送到裸 remote 后可清理（目录与任务分支删除、记录 cleaned、会话/内部空间仍存在）；merged 后可直接清理；force 清理脏 worktree 成功；cleaned 幂等；重复清理；审计。
  - candidates/batch：按 days 过滤（构造 createdAt 直接落库或 mock 记录）；cleanable 与 skipReason（dirty/unpushed/merged/无法确认）；批量部分成功与跨空间/越权项跳过；空列表/超 200 400；每成功项审计。
  - 上限：`WorkspaceWorktreeService.create` 在 count >= max 时 409 且 errorCode=`WORKTREE_LIMIT`（不发生 git worktree add）；清理后 count < max 可创建。
- 控制器：`SessionWorktreeControllerTest`（503/404/非 worktree 404/透传）；`WorkspaceWorktreeControllerTest` 补 cleanup 端点与 errorCode。
- 前端：`worktree.test.js` 扩展状态文案、scope 过滤、cleanup 汇总；`npm run lint && npm run test && npm run build && npm run size`。
- 不做浏览器 E2E（本机无 PG，沿用项目口径）。

## 8. Boundaries

- **Always**：所有会话端点先归属校验；写操作共用父空间锁；merge 冲突/失败自动 abort 恢复父空间；清理前重算 cleanable、批量默认跳过不安全项；cleaned 记录幂等且保留会话/内部空间/元数据；错误文案脱敏；危险操作前端二次确认。
- **Ask first**：新增表列/状态枚举值；改变合并策略（例如 fast-forward / rebase / push 远端）；自动 push；引入新依赖。
- **Never**：把未提交改动自动提交后再 merge；在父空间有未提交改动时直接 merge；清理时删除会话、内部空间或父空间文件；批量清理中自动 force；对无法确认状态的任务强行清理；调用 `git push` / `git reset --hard` / 改远端历史；在 event loop 线程做 git/DB 阻塞操作；把 diff 内容拼进日志/审计。

## 9. Success Criteria

- SC1 开关关闭返回 503；非 Worktree 会话访问 worktree 端点 404；越权与不存在统一 404。
- SC2 `GET /worktree` 返回完整 `DetailView`（status/dirty/commitCount/changedFiles/cleanable/mergeBlockReason）；merged/cleaned 状态正确持久化；cleaned 后 detail 可读、changes/diff 409。
- SC3 `GET /changes` 正确列出相对 baseCommit 的 committed + uncommitted + untracked 改动并受 max-status-files 截断；`GET /diff` 复用 TextDiff 返回行级 diff，二进制/超大/越界路径处理符合约定。
- SC4 `POST /commit` 支持全量/勾选文件与空消息校验，无可提交恢复暂存区，写审计。
- SC5 `POST /merge` 仅在全部前置满足时执行；成功后基础分支包含任务提交且 status=merged；冲突/失败自动 abort 且父空间与 worktree 均恢复、返回冲突文件；写审计。
- SC6 单任务 cleanup：非强制按 cleanable 拦截（dirty/未推送/无法确认），force 二次确认后可清理；成功删除 worktree 目录与任务分支、status=cleaned、保留会话/内部空间/元数据；幂等；写审计。
- SC7 批量 cleanup：candidates 按 days/全部列出并带 cleanable/skipReason；确认后只清理安全项，不安全/跨空间项跳过并汇总；写审计。
- SC8 达到 25 个未清理任务时创建返回 409 `WORKTREE_LIMIT` 且前端有清理引导。
- SC9 前端收尾弹窗、批量清理弹窗、上限引导、状态徽标、空间设置入口按 5.9 工作；`npm run lint && npm run test && npm run build && npm run size` 通过，后端定点单测通过（交付时如实记录）。

## 10. Out of Scope (Deferred)

- 自动 push 任务分支/创建 PR/MR；冲突自动解决或三方编辑器。
- 服务端补丁 `git apply`、按提交拆分/挑选 cherry-pick。
- 跨仓库批量清理（当前只按单个父空间）；云端/定时自动清理策略（仅手动触发）。
- 清理后恢复 worktree（不可逆，丢弃前有确认和强制门）。
- 把 worktree 产物聚合进空间主页。

## 11. Resolved Decisions（参考 WorkBuddy 规则，2026-12-26）

1. 清理入口与范围：单任务「丢弃并清理」+ 空间级批量清理（全部 / 3·7·14·30·60 天），先看清理详情再勾选确认，不可恢复提示。
2. 默认跳过规则：未提交改动、未推送提交、无法确认状态一律默认跳过；批量只清理安全项；单任务可强制清理需二次确认。
3. 上限提示：每仓库 25 个未清理 Worktree 任务时创建新任务提示先清理（409 `WORKTREE_LIMIT` + 前端引导打开清理弹窗）。
4. 任务标识与锁定：Worktree 任务创建后基础分支/任务分支锁定；收尾合并必须父空间切回基础分支且干净，不静默替用户切分支或暂存其改动。
5. 清理保留：会话与元数据保留（status=cleaned），只删 worktree 目录与任务分支，历史对话可追溯。
