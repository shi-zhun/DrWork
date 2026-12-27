# Plan: worktree-task — V1

对应规格：`SPEC-worktree-task.md`（Status: approved）
Date: 2026-12-26

## 1. 技术路线

在 `git-branch` 基础上新增「Worktree 任务」创建链路：后端用 `git worktree add` 在应用数据目录建独立工作目录与 `drwork/<base>-<8hex>` 任务分支，并为其建一条**内部空间记录**（`workspaces.parent_workspace_id` 非空、不对外列出）；任务会话的 `workspaceId` 指向该内部空间，元数据落新表 `session_worktrees`。这样现有文件工具、命令 cwd、journal/回收区/版本/产物/撤回全部自动作用于 worktree 根，无需在路径解析层加第二套根。前端在空间组头 `+` 增加新建弹窗（Worktree 开关默认关 + Base Branch 选择/搜索/刷新），会话列表/标题/输入区展示只读 fork 标识与分支徽标。

关键约束沿用项目口径：
- 阻塞的 git/DB 操作在 Controller `onBlocking`（`boundedElastic`）；Git 调用复用 `GitProcessRunner`（参数数组、不经 shell、超时杀进程树）；与分支切换共用按 `parentWorkspaceId` 的进程内锁（抽出 `WorkspaceGitLocks`）。
- 创建失败整体回滚：清理 worktree 目录、任务分支、内部空间、会话与 `session_worktrees` 行。
- 内部空间不出现在 `GET /api/workspaces`、空间选择器、空间主页下拉；父空间 update 同步子空间 `accessLevel / execEnabled / execRequireApproval`。
- 开关仍由 `agent.workspace.git.enabled` 控制；新增 `agent.workspace.git.worktree-timeout-seconds`（默认 120，仓库 yml 用环境变量可覆盖）。

## 2. 数据模型

### 2.1 `workspaces` 增列
- `WorkspaceEntity.parentWorkspaceId`（`VARCHAR(64)`，可空，索引 `idx_workspace_parent`）。
- `WorkspaceRepository` 增：`findByParentWorkspaceId(String)`、`findByParentWorkspaceIdIsNullOrderByUpdatedAtDesc()`、`findByUserIdAndParentWorkspaceIdIsNullOrderByUpdatedAtDesc(String)`；`WorkspaceService.list` 改用过滤后的查询；`update` 保存父空间后同步所有子空间的三项能力字段。

### 2.2 新表 `session_worktrees`（实体 `SessionWorktreeEntity`）
| 列 | 类型 | 说明 |
|---|---|---|
| `id` | VARCHAR(64) PK | `wt_<时间戳>_<随机>` |
| `session_id` | VARCHAR(64) NOT NULL UNIQUE | 所属会话（不建外键；删会话保留记录供清理模块） |
| `parent_workspace_id` | VARCHAR(64) NOT NULL | 父空间（分组/列表/index） |
| `worktree_workspace_id` | VARCHAR(64) NOT NULL UNIQUE | 内部空间记录 ID（会话 `workspaceId` 指向它） |
| `path` | VARCHAR(1024) NOT NULL | worktree 绝对路径 |
| `branch` | VARCHAR(255) NOT NULL | 任务分支 `drwork/...` |
| `base_type` | VARCHAR(16) NOT NULL | `local` / `remote` |
| `base_remote` | VARCHAR(128) | 远程名（base_type=remote 时） |
| `base_branch` | VARCHAR(255) NOT NULL | 基础分支短名 |
| `base_commit` | VARCHAR(64) NOT NULL | 创建时解析的 commit SHA |
| `created_at` / `updated_at` | TIMESTAMP NOT NULL | |

DDL 追加到 `docs/sql/v4.0_schema.sql` 末尾（V4.2 段，全部 `IF NOT EXISTS`）。

## 3. 后端组件

```
WorkspaceWorktreeController (POST /api/workspaces/{id}/worktrees)
        │ 开关 503 → 归属 404 → onBlocking
        ▼
WorkspaceWorktreeService ──▶ GitProcessRunner / WorkspaceGitLocks
        │                  ├─ WorkspaceRepository（内部空间）
        │                  ├─ SessionManager（createSession + bindWorkspace）
        │                  ├─ SessionWorktreeRepository（元数据）
        │                  └─ AuditService（workspace_worktree_create）
        ▼
WorkspaceWorktreeService.cleanupOnFailure（git worktree remove --force / branch -D / prune / 删目录 / 删 DB）
```

新增文件：
- `workspace/git/WorkspaceGitLocks.java`：`ReentrantLock lock(String workspaceId)`（`ConcurrentHashMap` 懒创建）；`WorkspaceGitService` 改用该组件（测试构造同步更新）。
- `workspace/git/WorkspaceWorktreeService.java`：
  - `create(WorkspaceEntity parent, CreateWorktreeCommand cmd, String userId, boolean admin)`；
  - `worktreeOfSession(String sessionId)` / `viewsBySessionIds(Collection<String>)`（供 SessionManager 批量补齐）；
  - 创建流程（锁内）：校验开关/Git 仓库/空仓库/基础分支 ref → `rev-parse <ref>^{commit}` → 生成 `wtId`、分支（base 中 `/`、`\`、空白替换为 `-`，冲突重试 3 次）→ `git worktree add -b <branch> <path> <sha>`（`worktree-timeout-seconds`）→ 建内部空间（复制档位/命令/审批开关，name=`<父名> · <branch>`）→ `sessionManager.createSession(title, model, userId, USER, null, AGENT)` + `bindWorkspace(sessionId, internalWsId)` → 保存 `SessionWorktreeEntity` → 审计 → 返回填入 `worktree` 的 `SessionDTO`。
  - 失败清理：分阶段记录已创建资源，任一步异常都 best-effort 逆序清理（先删 DB 行/会话/内部空间，再 `git worktree remove --force`、`git worktree prune`、`git branch -D`、兜底删目录），原始异常文案脱敏后抛出（500/400）。
- `workspace/git/WorktreeDtos.java`：`WorktreeView`（record，字段同 SPEC §5.1）、`CreateWorktreeCommand`（record：baseType/baseName/baseRemote/title/model）。
- `controller/WorkspaceWorktreeController.java`：`@RequestMapping("/api/workspaces/{id}/worktrees")`；`POST` 创建；校验顺序开关 → 归属 → 服务。

改动：
- `entity/WorkspaceEntity.java`：+`parentWorkspaceId`；`entity/SessionWorktreeEntity.java` + `repository/SessionWorktreeRepository.java`（`findBySessionId`、`findBySessionIdIn`、`findByParentWorkspaceId`、`findByWorktreeWorkspaceId`）。
- `workspace/WorkspaceService.java`：`list` 过滤内部空间；`update` 同步子空间能力字段。
- `workspace/WorkspaceGitService.java`：`checkout` 遇到 `parentWorkspaceId != null` 抛 409；锁改用 `WorkspaceGitLocks`；`gitConfig` bean 增 `worktreeTimeoutSeconds`。
- `dto/SessionDTO.java`：+`WorktreeView worktree`；`SessionManager` 注入 `SessionWorktreeRepository`，`getSession`/`listSessions` 用一次 `findBySessionIdIn` 批量补齐（不 N+1），新增 `isWorktreeSession(String)`；`SessionCleanupService.deleteCascade` 不删 worktree 记录与资源。
- `controller/SessionWorkspaceController.java`：`bind`/`unbind` 对 `sessionManager.isWorktreeSession(id)` 抛 409。
- `workspace/WorkspacePromptProvider.java`：注入 `SessionWorktreeRepository`，worktree 会话在摘要中追加一行「独立 Git Worktree：分支 X，基于 Y；不要切换/合并分支，改动仅影响该工作树」。
- `application.yml`：`agent.workspace.git.worktree-timeout-seconds: ${AGENT_WORKSPACE_GIT_WORKTREE_TIMEOUT_SECONDS:120}`（注释：大仓库 `git worktree add` 检出可能数十秒；超时强杀并回滚；不改变其它超时）。
- `docs/sql/v4.0_schema.sql`：V4.2 段 DDL。

## 4. 前端组件

- `api/workspaces.js`：新增 `createWorktreeSession(workspaceId, payload)`（POST `/api/workspaces/{id}/worktrees`）；`api/http.js` 的 `LONG_URL_PATTERNS` 增加 `/\/api\/workspaces\/[^/]+\/worktrees\//`（worktree 检出可能超过默认 30s）。
- `utils/worktree.js`（≤ 300 行纯函数）：
  - `defaultBaseBranch(branches)`：`local` 含 `main` → `main`；否则 `master`；否则 `branches.current`（若在本地列表）；否则 `local[0]`；都没有 → `''`；
  - `sanitizeBranchPart(baseName)`（`/`、`\`、空白 → `-`，去首尾 `-`）与 `taskBranchPreview(baseName)`（`drwork/<sanitized>-xxxxxxxx` 展示预览，真实哈希由后端生成）；
  - `sessionGroupKey(session)`（`session.worktree?.parentWorkspaceId || session.workspaceId || 'unbound'`）；
  - `worktreeBranchTitle(worktree)`（`基于 <baseBranch> · <path>`）。
- `components/WorktreeTaskDialog.vue`（≤ 400 行）：props `visible/workspace/model`；emit `update:visible/created/ordinary`。
  - 打开时重置：开关 `useWorktree=false`；开启后调用 `getGitBranches(workspace.id, false)` 并默认选基础分支；支持搜索（`el-select filterable`，本地/远程分组 option）与「刷新远端」（`getGitBranches(id, true)`，`fetchError` 内联提示不阻断）；空仓库（无本地分支且无远程/或默认空）禁用确认并提示。
  - 确认：关闭 Worktree → `emit('ordinary', workspace)`（父组件走现有 `newSession(false, workspace.id)`）；开启 → 显示「正在创建 Worktree…」禁用态，调 `createWorktreeSession`；成功 `emit('created', session)` + 关闭；失败内联展示 `extractMessage(e)` 保留弹窗。
- `components/WorktreeBranchBadge.vue`（≤ 200 行）：props `worktree`；fork 图标 + 分支名只读徽标，`title` 使用 `worktreeBranchTitle`，点击 `navigator.clipboard.writeText(branch)` 并 toast「已复制分支名」（失败降级提示）；样式走 `--dcdr-*` 令牌。
- `components/ChatSessionSidebar.vue`：分组 key 改用 `sessionGroupKey`；Worktree 会话标题前加 fork 图标（`title` 含「Worktree 任务 · 分支」）。
- `components/WorkspaceBadge.vue`：加载 session 后 `boundId = session.worktree?.parentWorkspaceId || session.workspaceId`；worktree 会话只读展示父空间，不显示「选择空间/重新选择」入口（后端也会 409）。
- `components/ChatInputBox.vue`：新增 prop `worktree`（Object default null）；工具条中 `worktree` 非空时显示 `WorktreeBranchBadge`，否则保持 `GitBranchBadge`。
- `composables/useSpaceHome.js`：`currentWorkspaceId` = `session.worktree?.parentWorkspaceId || session.workspaceId || ''`（容器/分组/空间主页用），新增 `currentEffectiveWorkspaceId` = `session.workspaceId || ''`（文件侧栏/产物/输入区用）。
- `views/ChatView.vue`：
  - `newSessionInGroup(w)`：`w.gitAvailable` 时打开 `WorktreeTaskDialog`，否则保持立即新建；
  - 弹窗 `@ordinary` → `newSession(false, w.id)`；`@created` → 复用新会话落地逻辑（抽取 `adoptSession(s)`：插入列表首位、清搜索、选中、清空消息/todo/contextUsage、继承已选知识库）并关闭；
  - `sessionCountOf` 按 `sessionGroupKey` 统计；模板把 `currentEffectiveWorkspaceId` 传给 `useFileSidebar`、`ChatInputBox :workspace-id`、`WorkspaceFileSidebar :workspace-id`；`currentWorkspaceId` 用于 `SpaceHomePanel :initial-workspace-id` 与侧栏高亮；`ChatInputBox :worktree="currentSession?.worktree || null"` 且 worktree 会话不显示分支切换（`git-available=false` 或由 `worktree` 分支优先渲染）。

## 5. 风险与缓解

| 风险 | 缓解 |
|---|---|
| 创建中途失败残留 worktree/分支/DB | 分阶段资源句柄 + 逆序 best-effort 清理；测试模拟 DB 抛错后断言 `git worktree list`/`git branch`/目录/DB 均干净 |
| 内部空间泄漏到用户界面/选择器 | `WorkspaceService.list` 按 `parentWorkspaceId IS NULL` 过滤；前端分组/徽标/空间主页全部用父空间 ID |
| 会话级链路仍用父空间根（变更/撤回/产物/命令落在错目录） | 会话 `workspaceId` 直接指向内部空间记录（根=worktree），复用现有全部解析链路，不新增第二套 root 覆盖 |
| 父空间改档位/命令开关后 worktree 会话能力不同步 | `WorkspaceService.update` 同步子空间 `accessLevel/execEnabled/execRequireApproval`，并加单测 |
| 大仓库 `git worktree add` 超过 HTTP 30s 超时 | 新增 `worktree-timeout-seconds`（默认 120）+ 前端 API 加入 `LONG_URL_PATTERNS`（10 分钟），弹窗显示创建中禁用态 |
| Windows 路径/空格/中文路径 | 路径走 `Path.toAbsolutePath().normalize()` 字符串传参（数组不经 shell）；测试覆盖普通目录 |
| base 分支名含 `/` 导致分支嵌套或非法 | `sanitizeBranchPart` 把 `/ \ 空白` 换成 `-`；后端再校验 `check-ref-format` |
| Spring 构造器新增依赖破坏旧单测 | 同步更新 `WorkspaceGitServiceTest`/`WorkspacePromptProviderTest` 等手工构造处；`SessionManager` 无手工构造测试 |
| 删除会话/空间误删 worktree 工作 | V1 不自动清理；会话删除保留 `session_worktrees` 行与磁盘，清理归后续 `worktree-finish` |

## 6. 实施顺序与检查点

1. **数据层与底座**：`WorkspaceEntity.parentWorkspaceId`、`SessionWorktreeEntity`/Repository、DDL、`GitConfig.worktreeTimeoutSeconds` + yml、`WorkspaceGitLocks`、`WorktreeDtos`、`WorkspaceService` 过滤/同步、`SessionDTO.worktree` → 检查点：`mvn -q -o compile -DskipTests`。
2. **创建服务与回滚**：`WorkspaceWorktreeService` + `WorkspaceGitService` 锁/409 改造 + `SessionManager` 批量补齐/worktree 判断 → 检查点：`WorkspaceWorktreeServiceTest` 创建/分支/回滚/锁定/同步用例通过。
3. **Controller 与接入**：`WorkspaceWorktreeController`、`SessionWorkspaceController` 拒绝改绑、`WorkspacePromptProvider` worktree 提示 + 单测 → 检查点：后端模块定点单测全绿。
4. **前端基础设施**：`api/workspaces.js` + `http.js` 长超时、`utils/worktree.js` + `worktree.test.js` → 检查点：`npm run test`。
5. **前端组件与接入**：`WorktreeTaskDialog.vue`、`WorktreeBranchBadge.vue`、`ChatSessionSidebar.vue`、`WorkspaceBadge.vue`、`ChatInputBox.vue`、`useSpaceHome.js`、`ChatView.vue` → 检查点：`npm run lint && npm run test && npm run build && npm run size`。
6. **收尾**：更新代码地图/工作区设计文档（12.1 节追加 Worktree 任务）、交付自检（行数上限/调用方 grep/双主题样式）、按验证清单跑全量检查并记录 `validation-worktree-task.md`。

可并行：步骤 4 可在步骤 2/3 期间按 SPEC 字段并行；1→2→3 顺序；5 依赖 4 与接口字段冻结。

## 7. 验证清单（对应 SPEC §9）

- 后端：`mvn -q -o compile -DskipTests`；`mvn -q -o test -Dtest=WorkspaceWorktreeServiceTest,WorkspaceWorktreeControllerTest,WorkspaceGitServiceTest,WorkspaceGitControllerTest,WorkspacePromptProviderTest`。
- 前端：`cd frontend && npm run test && npm run lint && npm run build && npm run size`。
- 手工核对：弹窗默认关/开启选 base/空仓库禁用/失败内联错误/创建中禁用；侧栏 fork 标识与分组；标题栏与输入区只读分支徽标与复制；worktree 会话文件侧栏/产物指向 worktree 根；深浅主题样式。
