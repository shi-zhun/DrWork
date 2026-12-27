# Tasks: worktree-task — V1

对应规格/计划：`SPEC-worktree-task.md` / `plan-worktree-task.md`

- [x] W1 数据模型、配置与共享锁底座
  - Acceptance: `workspaces.parent_workspace_id` 列与 `session_worktrees` 表 DDL 追加到 `docs/sql/v4.0_schema.sql`（`IF NOT EXISTS`）；`WorkspaceEntity.parentWorkspaceId`；`SessionWorktreeEntity` + `SessionWorktreeRepository`；`SessionDTO.worktree` + `WorktreeDtos`；`GitConfig.worktreeTimeoutSeconds`（默认 120）+ `application.yml` 注释；`WorkspaceGitLocks` 抽出且 `WorkspaceGitService` 改用；`WorkspaceService.list` 过滤内部空间、`update` 同步子空间 `accessLevel/execEnabled/execRequireApproval`。
  - Verify: `mvn -q -o compile -DskipTests` + 既有工作区/Git 单测不回归（构造器同步更新）。
  - Files: `docs/sql/v4.0_schema.sql`, `entity/WorkspaceEntity.java`, `entity/SessionWorktreeEntity.java`, `repository/WorkspaceRepository.java`, `repository/SessionWorktreeRepository.java`, `workspace/git/WorktreeDtos.java`, `workspace/GitConfig.java`, `src/main/resources/application.yml`, `workspace/WorkspaceService.java`, `dto/SessionDTO.java`

- [x] W2 Worktree 创建服务（含失败回滚 + 审计）
  - Acceptance: `WorkspaceWorktreeService.create` 按 SPEC §5.1 校验（开关 503 / 非 Git 400 / 空仓库 400 / 基础分支不存在 400 / 非法参数 400），锁内 `git worktree add -b drwork/<sanitized>-<8hex> <dataDir>/worktrees/<parentId>/<wtId> <baseCommit>`；建内部空间（复制父能力字段，name=`<父名> · <branch>`）→ 建 agent 会话并绑定内部空间 → 保存 `session_worktrees` → `workspace_worktree_create` 审计；返回带 `worktree` 视图的 SessionDTO；任一失败清理 worktree/分支/目录/内部空间/会话/元数据；源空间未提交改动不带入、源分支不变。
  - Verify: `mvn -q -o test -Dtest=WorkspaceWorktreeServiceTest`（创建成功/本地与远程 base/命名/未提交改动隔离/回滚/并发）。
  - Files: `workspace/git/WorkspaceWorktreeService.java`, `workspace/git/WorkspaceGitLocks.java`, `workspace/git/WorkspaceGitService.java`, `src/test/java/com/drwork/agent/workspace/git/WorkspaceWorktreeServiceTest.java`

- [x] W3 会话视图、锁定与提示词改造
  - Acceptance: `SessionManager` 在 get/list 时一次批量查询补齐 `SessionDTO.worktree`（普通会话为 null），提供 `isWorktreeSession`；`SessionWorkspaceController.bind/unbind` 对 worktree 会话返回 409；`WorkspaceGitService.checkout` 对内部空间返回 409（status/branches 仍可读）；`WorkspacePromptProvider` 对 worktree 会话追加独立工作树提示；删除会话不删 worktree 记录与资源。
  - Verify: `WorkspaceWorktreeServiceTest`（锁定/同步）+ `WorkspaceGitServiceTest`/`WorkspaceGitControllerTest`/`WorkspacePromptProviderTest` 通过。
  - Files: `agent/session/SessionManager.java`, `controller/SessionWorkspaceController.java`, `workspace/git/WorkspaceGitService.java`, `workspace/WorkspacePromptProvider.java`, `src/test/java/com/drwork/agent/workspace/WorkspacePromptProviderTest.java`

- [x] W4 创建端点与控制器测试
  - Acceptance: `POST /api/workspaces/{id}/worktrees` 返回 `Result<SessionDTO>`；开关 503 → 归属 404 → 服务层；`onBlocking` 切线程；`WorkspaceWorktreeControllerTest` 覆盖开关/归属/透传/包装。
  - Verify: `mvn -q -o test -Dtest=WorkspaceWorktreeControllerTest,WorkspaceWorktreeServiceTest,WorkspaceGitServiceTest,WorkspaceGitControllerTest`。
  - Files: `controller/WorkspaceWorktreeController.java`, `src/test/java/com/drwork/agent/controller/WorkspaceWorktreeControllerTest.java`

- [x] W5 前端 API 与纯函数
  - Acceptance: `api/workspaces.js` 新增 `createWorktreeSession`；`api/http.js` `LONG_URL_PATTERNS` 放行 worktree 创建；`utils/worktree.js` 提供默认基础分支/分支名清理与预览/分组 key/徽标 tooltip 纯函数；`worktree.test.js` 覆盖 main/master/current/first/空仓库与分组回退。
  - Verify: `cd frontend && npm run test`。
  - Files: `frontend/src/api/workspaces.js`, `frontend/src/api/http.js`, `frontend/src/utils/worktree.js`, `frontend/src/utils/worktree.test.js`

- [x] W6 新建弹窗与只读徽标组件
  - Acceptance: `WorktreeTaskDialog.vue`：开关默认关；开启后加载分支并默认选主分支、可搜索/刷新远端（fetchError 不阻断）、空仓库禁用并提示；确认普通会话走 ordinary 事件，Worktree 走 API 并展示「正在创建 Worktree…」禁用态，成功 emit created，失败内联报错；`WorktreeBranchBadge.vue`：fork+分支只读徽标，hover 显示基础分支/路径，点击复制分支名；组件 ≤ 400 行、仅用 `--dcdr-*` 令牌。
  - Verify: `cd frontend && npm run lint && npm run build`。
  - Files: `frontend/src/components/WorktreeTaskDialog.vue`, `frontend/src/components/WorktreeBranchBadge.vue`

- [x] W7 前端接入与交付验证
  - Acceptance: `ChatSessionSidebar` 按父空间分组并显示 fork 标识；`WorkspaceBadge` 对 worktree 会话显示父空间只读；`ChatInputBox` worktree 时显示 `WorktreeBranchBadge` 替代 `GitBranchBadge`；`useSpaceHome` 拆分 `currentWorkspaceId`（父）与 `currentEffectiveWorkspaceId`（内部）；`ChatView` 组头 `+` 在 `gitAvailable` 时开弹窗、created 复用新会话落地（插入/选中/清消息/todo/contextUsage/继承知识库）、普通会话仍立即新建、`sessionCountOf` 按分组 key；文件侧栏/产物用有效 workspaceId；文档同步（代码地图/工作区设计 12.1 追加 Worktree）；按 SPEC §9 跑全部验证并写 `validation-worktree-task.md`。
  - Verify: `mvn -q -o compile -DskipTests`；`mvn -q -o test -Dtest=WorkspaceWorktreeServiceTest,WorkspaceWorktreeControllerTest,WorkspaceGitServiceTest,WorkspaceGitControllerTest,WorkspacePromptProviderTest`；`cd frontend && npm run lint && npm run test && npm run build && npm run size`。
  - Files: `frontend/src/views/ChatView.vue`, `frontend/src/components/ChatSessionSidebar.vue`, `frontend/src/components/WorkspaceBadge.vue`, `frontend/src/components/ChatInputBox.vue`, `frontend/src/composables/useSpaceHome.js`, `docs/03-设计与实现/02-代码地图.md`, `docs/03-设计与实现/03-工作区与本地文件操作设计.md`
