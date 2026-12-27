# Spec: worktree-task — V1

Status: approved（2026-12-26 人工批准）
Module id: `worktree-task`（见 `capability-map.md`）
依赖：`git-branch`（已实现）
Constitution: `specs/constitution.md`

---

## ASSUMPTIONS I'M MAKING

1. 仅在「空间」工作会话（`mode=agent`）创建，且空间是 Git 仓库、`agent.workspace.git.enabled=true` 时可用；对话会话 / 非 Git 空间不显示 Worktree 入口。
2. 按 WorkBuddy「Worktree Task」口径：**新建工作会话时**选择「本次使用 Worktree」，**默认关闭**；开启后选择 Base Branch，默认本地主分支（`main` → `master` → 当前分支 → 第一个本地分支；空仓库无提交时不可创建并提示）。创建后 **Base Branch 与任务分支都锁定**，任务内不提供切换分支入口。
3. 任务工作目录 = `<agent.workspace.data-dir>/worktrees/<parentWorkspaceId>/<wtId>`（应用数据目录，不放进用户仓库）；任务分支 = `drwork/<base 名中的 / 等替换为 - 后的文本>-<8 位小写十六进制>`（例：`drwork/main-a3f8c2b1`、`drwork/feature-v4.2.0-1a2b3c4d`，不出现嵌套命名）。
4. 任务基于所选 Base Branch 的 **HEAD commit** 创建：`git worktree add -b <taskBranch> <path> <baseRef>`；源空间当前未提交改动**不影响**创建，也不会带入 worktree。远程 Base Branch 使用当前 `refs/remotes/<remote>/<name>`（不隐式 fetch，用户可点刷新）。
5. **会话与空间关系**：任务会话 `workspaceId` 指向「内部空间记录」（`workspaces.parent_workspace_id` 非空，不出现在空间列表/选择器，继承父空间档位与命令开关并在父空间更新时同步）。这样文件工具、命令 cwd、journal/回收区/版本/产物/撤回全部**自动落在 worktree 根**，无需在路径解析层加第二套根。`SessionDTO.worktree.parentWorkspaceId` 用于侧栏分组，`SessionDTO.workspaceId` 为内部空间 ID（有效工作目录）。
6. Worktree 会话创建后**锁定空间**：不可再通过 `PUT/DELETE /api/sessions/{id}/workspace` 绑定/解绑；亦不可对内部空间调用 `git/checkout`（409），分支切换与基础分支锁定一致。
7. 删除会话 / 删除父空间**不自动删除** worktree 目录与任务分支（避免误删未提交工作）；清理与合并归后续模块 `worktree-finish`。本次创建的元数据落库（新表 `session_worktrees`），供展示与后续模块使用。
8. 失败必须整体回滚：`git worktree add` 失败 / DB 落库失败时清理已创建的 worktree、分支、目录、内部空间、会话与元数据，不留下半成品资源。
9. Git 命令复用 `git-branch` 的 `GitProcessRunner`（参数数组、不经 shell、环境变量白名单、超时杀进程树），并与分支切换共用**按 workspaceId 的进程内锁**；新增配置 `agent.workspace.git.worktree-timeout-seconds`（默认 120 秒，大仓库检出可能数十秒到一分钟）。
10. 沿用 `OwnershipGuard` + `requireOwned`（越权/不存在 404）；写 `workspace_worktree_create` 审计；日志/错误不泄露凭据与完整 URI。

以上任何一条不对请纠正——它们决定数据模型、隔离方式与清理边界。

---

## 1. Objective

用户想在不污染当前工作目录的前提下让 Agent 并行开发一个任务：在 Git 空间新建工作会话时可开启 Worktree，系统自动基于基础分支建独立工作目录与任务分支，Agent 在 worktree 里读写/执行，主工作目录保持原样；任务列表与对话界面能明确识别这是 Worktree 任务并看到只读分支徽标。

用户故事：
- US1 我在 Git 空间点「+」新建工作会话，看到「使用 Worktree 隔离」开关（默认关）；不开启时与现在完全一样。
- US2 开启后我能看到并搜索 Base Branch（默认本地主分支），可点刷新拉取远端分支；确认后界面显示创建进度，完成后直接进入新会话。
- US3 新会话在独立 worktree 工作目录中工作：Agent 读写/命令/产物/撤回都落在该目录；我的主工作目录文件与当前分支完全不受影响。
- US4 会话列表里 Worktree 任务带 fork 标识并仍归在原空间分组下；会话标题栏与输入区显示只读分支徽标（如 `drwork/main-a3f8c2b1`），hover 显示基础分支，点击可复制分支名；没有切换分支入口。
- US5 创建失败（无提交/分支非法/超时/落库失败）时给出明确错误，且不会残留 worktree 目录、任务分支或半截会话。
- US6 父空间档位/命令开关变化自动作用于已有 Worktree 会话（仍受工作区安全规则约束）。

## 2. Tech Stack

沿用项目栈：Java 17 + Spring Boot 3.3.5 WebFlux + JPA，前端 Vue 3 + Vite 5 + Element Plus；持久化新增一张表（PostgreSQL 16），DDL 段落追加到 `docs/sql/v4.0_schema.sql`（最新脚本，不单独开文件，全部 `IF NOT EXISTS`）。

## 3. Commands

```powershell
$env:JAVA_HOME='D:\program\back-end\java\jdk\jdk17'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
mvn -q -o compile -DskipTests
mvn -q -o test -Dtest=WorkspaceWorktreeServiceTest,WorkspaceWorktreeControllerTest,WorkspaceGitServiceTest
cd frontend; npm run test; npm run lint; npm run build; npm run size
```

## 4. Project Structure

```
src/main/java/com/drwork/agent/
  workspace/GitConfig.java                     新增 worktreeTimeoutSeconds（默认 120）
  workspace/WorkspaceProperties.java           不改（保持 508 行不增长）
  entity/WorkspaceEntity.java                  新增 parentWorkspaceId（可空，索引）
  entity/SessionWorktreeEntity.java            新表 session_worktrees 实体
  repository/SessionWorktreeRepository.java    findBySessionId / findBySessionIdIn / findByParentWorkspaceId / findByWorktreeWorkspaceId
  repository/WorkspaceRepository.java          新增 findByParentWorkspaceId / 列表排除内部空间查询
  workspace/WorkspaceService.java              list 过滤内部空间；update 同步子空间档位/命令开关；删除仅改记录语义不变
  workspace/WorkspaceDTO?                      （不新增字段；内部空间不对外列出）
  workspace/git/WorkspaceGitLocks.java         共享按 workspaceId 进程内锁（从 WorkspaceGitService 抽出复用）
  workspace/git/WorkspaceWorktreeService.java  创建流程 + 回滚 + 内部空间/会话/元数据落库 + 查询视图
  workspace/git/WorktreeDtos.java              WorktreeView（SessionDTO 内嵌）/ CreateWorktreeCommand
  controller/WorkspaceWorktreeController.java  POST /api/workspaces/{id}/worktrees
  dto/SessionDTO.java                          新增 worktree 字段（可空）
  agent/session/SessionManager.java            get/list 批量补齐 worktree 信息（避免 N+1）
  agent/session/SessionCleanupService.java     删除会话时保留 worktree 记录与资源（不删元数据，供清理模块处理）
  workspace/WorkspaceGitService.java           checkout 拒绝内部 worktree 空间（409）；锁改用 WorkspaceGitLocks
  controller/SessionWorkspaceController.java   worktree 会话 PUT/DELETE workspace 409
  workspace/WorkspacePromptProvider.java       注入 worktree 上下文一句（分支/基础分支/禁止切分支）
src/main/resources/application.yml             git.worktree-timeout-seconds（注释写清为什么/代价/回退）
docs/sql/v4.0_schema.sql                      追加 V4.2 段：workspaces.parent_workspace_id、session_worktrees 表

src/test/java/com/drwork/agent/
  workspace/git/WorkspaceWorktreeServiceTest.java   @TempDir 真实 git 仓库/裸远端 + 假仓库保存
  controller/WorkspaceWorktreeControllerTest.java   mock 服务：开关/归属/参数/包装
frontend/src/
  api/workspaces.js                 新增 createWorktreeSession(workspaceId, payload)
  utils/worktree.js                 默认基础分支选择、分支名展示、纯函数 + worktree.test.js
  components/WorktreeTaskDialog.vue 新建工作会话弹窗：Worktree 开关（默认关）+ Base Branch 选择/搜索/刷新 + 进度/错误
  components/WorktreeBranchBadge.vue 只读 fork+分支徽标（hover 显示基础分支/路径，点击复制分支名）
  components/ChatSessionSidebar.vue 分组按 worktree.parentWorkspaceId；会话项前加 fork 标识；组头 + 触发弹窗（由父组件决定）
  components/WorkspaceBadge.vue     worktree 会话显示父空间（按 parentWorkspaceId 匹配），不提供重新绑定
  components/ChatInputBox.vue       输入区：worktree 会话显示 WorktreeBranchBadge（替代 GitBranchBadge）
  views/ChatView.vue                打开 WorktreeTaskDialog；创建成功后插入并选中会话；有效 workspaceId 分流
  composables/useSpaceHome.js       currentWorkspaceId=父空间；新增 currentEffectiveWorkspaceId=session.workspaceId（文件/产物用）
```

## 5. API 契约

### 5.1 `POST /api/workspaces/{id}/worktrees`

创建 Worktree 任务会话。校验顺序：开关 503（"分支开发模式未启用"）→ 归属 404 → 参数/仓库校验 → 加锁执行。

请求体：
```json
{
  "baseType": "local | remote",
  "baseName": "main",
  "baseRemote": "origin",
  "title": "可选，缺省 新工作",
  "model": "可选，缺省走 SessionManager.resolveModel"
}
```

响应 `Result<SessionDTO>`：新会话，`worktree` 字段非空：
```json
{
  "id": "sess_xxx",
  "title": "新工作",
  "mode": "agent",
  "workspaceId": "ws_wt_xxx",
  "worktree": {
    "id": "wt_xxx",
    "parentWorkspaceId": "ws_parent",
    "workspaceId": "ws_wt_xxx",
    "branch": "drwork/main-a3f8c2b1",
    "baseType": "local",
    "baseRemote": null,
    "baseBranch": "main",
    "baseCommit": "95d67ba...",
    "path": "<abs data-dir>/worktrees/ws_parent/wt_xxx",
    "createdAt": "2026-12-26T..."
  }
}
```

- `baseType=local` 校验 `refs/heads/<baseName>` 存在；`remote` 要求 `baseRemote` 合法且 `refs/remotes/<remote>/<baseName>` 存在；解析 `git rev-parse <ref>^{commit}` 失败或空仓库（无提交）→ 400 `该仓库还没有提交，无法创建 Worktree` / `基础分支不存在: ...`。
- 分支名生成：base 中的 `/`、`\`、空白等替换为 `-`，拼 `drwork/<sanitized>-<8位随机小写hex>`；若已存在同名 ref 则重试（最多 3 次）后 409。
- 目录：`<data-dir>/worktrees/<parentWorkspaceId>/<wtId>`（`Files.createDirectories` 父目录，确保不存在的目标）；`git worktree add -b <branch> <path> <commitSha>`，超时 `worktree-timeout-seconds`。
- 落库顺序与回滚（必须可验证）：git worktree 成功 → 建内部空间（`parentWorkspaceId`=父、rootPath=worktree 路径、档位/命令/审批开关复制父空间、name=`<父名> · <branch>`）→ 建会话（`mode=agent`、`workspaceId`=内部空间、userId=父归属）→ 写 `session_worktrees`。任一步失败：删除已建会话/内部空间/元数据，执行 `git worktree remove --force <path>`、`git branch -D <branch>`、目录兜底删除、`git worktree prune`；返回 500 + 明确原因，不残留半成品。
- 创建过程不读取/不复制源空间未提交改动；源空间当前分支不受影响。
- 写审计 `workspace_worktree_create`（detail: sessionId/branch/baseBranch/baseType/path，不含凭据）。
- 非 Git 空间 → 400 `该空间不是 Git 仓库`；非法 baseType/baseName/remote → 400；与分支切换共用按 workspaceId 锁串行。

### 5.2 既有接口变化

- `SessionDTO` 新增 `worktree`（可空）；`GET /api/sessions`、`GET /api/sessions/{id}`、创建/计划返回在需要时补齐；列表用一次批量查询，禁止按会话逐条查。
- `PUT /api/sessions/{id}/workspace`、`DELETE /api/sessions/{id}/workspace`：worktree 会话 → 409 `Worktree 会话的空间在创建时锁定，不能更换`。
- `POST /api/workspaces/{internalId}/git/checkout`：内部空间（`parentWorkspaceId != null`）→ 409 `Worktree 任务分支创建后不可切换`；`/git/status`、`/git/branches` 仍可读。
- `GET /api/workspaces`：不返回内部空间；`WorkspaceService.update` 更新父空间时同步子空间的 `accessLevel / execEnabled / execRequireApproval`。
- 父空间删除后：内部空间保留（会话仍可用），行为与普通空间删除一致（只删记录不动磁盘）。
- 现有会话级接口（changes / versions / artifacts / exec-outputs / rewind / 文件工具 / 命令 cwd / 产物 preview/export）继续按 `session.workspaceId`（内部空间）解析，自动落在 worktree 根，无需逐个改路径。

### 5.3 前端交互（WorkBuddy 口径）

- **创建入口**：空间组头 `+`。当 `workspace.gitAvailable === true` 时打开 `WorktreeTaskDialog`；否则保持现有立即新建行为。
- **弹窗**：标题「新建工作会话」+ 空间名；「使用 Worktree 隔离」开关默认关；关闭时点确认走现有普通建会话；开启后展示 Base Branch 选择器（默认 `main`→`master`→当前分支→第一个本地分支；空仓库禁用并提示「仓库还没有提交，无法创建 Worktree」）、本地/远程分支搜索与「刷新远端」（复用 `getGitBranches(workspaceId, refresh)`，fetch 失败显示 `fetchError` 不阻断选择）；确认后按钮/界面进入「正在创建 Worktree…」禁用态，成功插入并选中会话、清空消息与 todo/上下文状态、关闭弹窗；失败内联展示后端文案并保留弹窗。
- **列表与分组**：`ChatSessionSidebar` 分组 key 用 `s.worktree?.parentWorkspaceId || s.workspaceId || 'unbound'`；Worktree 会话标题前显示 fork 图标（`title` 含分支名）；组头 `+` 仍按父空间触发。
- **会话内展示**：标题栏（`.chead`）与输入区工具条显示只读 `WorktreeBranchBadge`（fork 图标 + 分支名；hover 显示 `基于 <baseBranch> · <path>`；点击复制分支名并 toast「已复制分支名」）；不显示 `GitBranchBadge` / 切换入口。`WorkspaceBadge` 用 `worktree.parentWorkspaceId` 匹配父空间并只读展示；worktree 会话不提供重新选择空间入口。
- **目录与产物**：文件侧栏、产物导出/预览等使用 `session.workspaceId`（内部空间 / worktree 根）作为有效 workspaceId；空间主页与侧栏分组使用父空间 id。worktree 会话产物不在空间主页聚合中展示（V1 边界）。
- **工作提示词**：`WorkspacePromptProvider` 对 worktree 会话追加一行：在独立 Worktree 工作（分支 `<branch>`，基于 `<baseBranch>`），不要尝试切换/合并分支，改动仅影响该工作树。

## 6. Code Style

沿用项目口径：Controller 返回 `Mono<Result<T>>` + `onBlocking`；`BusinessException` 面向用户的中文文案；Git 调用必须走 `GitProcessRunner` 参数数组；新表实体沿用 `@Schema` 注释风格；前端组件样式只用 `--dcdr-*` 令牌、深/浅主题成对可用；组件 ≤ 400 行、纯函数 ≤ 300 行、Java 类 ≤ 500 行、单方法 ≤ 80 行。

## 7. Testing Strategy

- 后端 `WorkspaceWorktreeServiceTest`（`@TempDir` 真实 git 仓库 + bare remote，零网络；`assumeTrue` git 可用）：
  - 创建成功：worktree 目录存在且 `.git` 为文件、`git -C <path> branch --show-current` = 任务分支、HEAD == 基础分支 commit；分支名符合 `drwork/<sanitized>-<8hex>`；源空间未提交改动不进入 worktree 且源分支/工作区不变；内部空间 `parentWorkspaceId` 指向父且不在 `WorkspaceService.list`；档位/命令开关复制父空间；会话 `workspaceId`=内部空间且 `worktree` 视图字段完整；审计 `workspace_worktree_create`。
  - Base Branch：local main/master/feature；remote `origin/develop`；默认分支选择纯函数；空仓库 400；不存在的分支 400；非 Git 400；开关关闭 503。
  - 锁定与同步：worktree 会话绑定/解绑 workspace 409；对内部空间 `git/checkout` 409；父空间 update 后子空间档位/命令/审批同步；`git/status` 在内部空间仍可读。
  - 回滚：模拟落库失败（如 SessionManager/内部空间保存抛异常）后目录、任务分支、内部空间、会话、元数据均不存在（`git worktree list` 无残留、`git branch` 无任务分支）；git 创建失败（如 base 不存在/超时配置）不落 DB。
  - 并发：与分支切换/另一次创建并发调用不交错（共用锁）。
- `WorkspaceWorktreeControllerTest`：开关关闭 503；归属 404；参数透传与 `Result` 包装；`worktree` 视图序列化字段。
- 会话侧：`SessionManager` 列表批量补齐 `worktree`（验证无 N+1——可断言 repository 只查一次）；普通会话 `worktree=null`。
- 前端 `worktree.test.js`：默认基础分支选择（main/master/current/first/empty）、branch 文案/复制提示、分组 key 回退逻辑；`npm run lint && npm run test && npm run build && npm run size`。
- 不做浏览器 E2E（本机无 PG，沿用项目口径）。

## 8. Boundaries

- **Always**：创建先归属校验；Git 写操作走共享 workspace 锁；失败整体回滚并清理 worktree/分支/DB；内部空间不出现在空间列表；worktree 会话空间与分支锁定；父空间更新同步子空间能力；删除会话不自动删 worktree 资源；错误文案脱敏。
- **Ask first**：`WorkspaceEntity` 新增字段/新表结构；修改 `SessionDTO` 既有字段语义；引入复制本地忽略文件（`.worktreeinclude`）或目录符号链接；自动 fetch 基础分支。
- **Never**：把 worktree 放进用户仓库目录；复用父空间 `rootPath` 承载 worktree 文件读写；在 event loop 线程做 git/DB 阻塞操作；忽略失败回滚；修改/删除源空间未提交改动；任务内提供切换/合并分支入口（合并归 `worktree-finish`）；把内部空间暴露给空间选择器/空间主页下拉。

## 9. Success Criteria

- SC1 开关／非 Git／非 agent 场景不出现 Worktree 入口；`gitAvailable=false` 时前端不显示弹窗入口。
- SC2 弹窗默认不开启 Worktree；开启后 Base Branch 默认规则与搜索/刷新符合 5.3；空仓库不可创建并有提示。
- SC3 `POST /api/workspaces/{id}/worktrees` 创建成功：返回 `SessionDTO.worktree` 字段完整；worktree 目录、任务分支、HEAD commit 正确；源空间未提交改动不受影响、源当前分支不变。
- SC4 任务会话的所有文件/命令/变更/产物/撤回都作用于 worktree 根；主工作目录文件不被改动。
- SC5 内部空间不出现在 `GET /api/workspaces`；父空间 update 后子空间访问档位与命令/审批开关同步；worktree 会话无法改绑空间（409）；内部空间 checkout 409。
- SC6 创建失败（非 Git/空仓库/分支不存在/git 失败/DB 失败/超时）返回明确错误且不残留 worktree 目录、任务分支、内部空间、会话或元数据。
- SC7 会话列表按父空间分组，Worktree 任务有 fork 标识；会话标题栏/输入区显示只读分支徽标，hover 显示基础分支，点击可复制；无切换入口。
- SC8 后端定点单测、全量编译通过；前端 `npm run lint && npm run test && npm run build && npm run size` 通过（交付时如实记录）。

## 10. Out of Scope (Deferred)

- 收尾闭环：查看 worktree 相对基础分支的 diff、提交/合并回基础分支、丢弃并清理 worktree+分支、批量清理、每仓库 25 个上限提示（模块 `worktree-finish`）。
- 删除会话/删除父空间时的自动清理联动（由 `worktree-finish` 的清理入口处理）。
- Worktree 内切换分支、从已有 Worktree 任务 fork 新任务、多仓库/跨仓库 Worktree。
- `.worktreeinclude` 复制忽略文件、`node_modules` 等目录符号链接、子代理独立 Worktree、hook-based 非 Git 支持。
- 与 Plan 模式组合同次创建、自动 fetch 基础分支。
- Worktree 产物在空间主页聚合展示。

## 11. Resolved Decisions（参考 WorkBuddy 规则，2026-12-26）

1. 入口与默认值：新建任务时可选 Worktree，默认关；Base Branch 默认本地主分支，可切本地/远程并搜索/刷新；创建后 Base Branch 与任务分支锁定。
2. 命名与目录：任务分支前缀 `drwork/` + 8 位随机十六进制；worktree 放应用数据目录（不污染仓库，遵循本项目 `app-data` 取舍）。
3. 隔离：基于基础分支 HEAD 创建，源空间未提交改动不影响新任务。
4. 展示：任务列表 fork 标识 + 分组归属原空间；分支徽标只读、hover 详情、点击复制；任务内无切换入口。
5. 清理：删除任务不自动删 worktree/分支，统一交给批量清理模块（未提交/未推送变更默认跳过，后续模块实现）。
