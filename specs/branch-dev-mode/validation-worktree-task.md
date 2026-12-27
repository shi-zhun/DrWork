# Validation: worktree-task — V1

Date: 2026-12-26
Branch: `feature/v4.2.0`

## 交付物

后端：
- 数据/配置：`WorkspaceEntity.parentWorkspaceId`、`SessionWorktreeEntity` + `SessionWorktreeRepository`、`WorktreeDtos`、`GitConfig.worktreeTimeoutSeconds`（默认 120）、`application.yml` 的 `agent.workspace.git.worktree-timeout-seconds`；DDL 追加到 `docs/sql/v4.0_schema.sql`（V4.2 段）
- 共享锁：`WorkspaceGitLocks`（`WorkspaceGitService` 与 Worktree 创建共用）
- 创建与回滚：`workspace/git/WorkspaceWorktreeService.java`
- 接口：`controller/WorkspaceWorktreeController.java`（`POST /api/workspaces/{id}/worktrees`）
- 隔离与锁定：`WorkspaceService`（`list` 过滤内部空间、`update` 同步子空间能力）、`WorkspaceGitService`（内部空间 checkout 409）、`SessionManager`（`SessionDTO.worktree` 单会话/列表批量补齐、`isWorktreeSession`）、`SessionWorkspaceController`（worktree 会话改绑/解绑 409）、`WorkspacePromptProvider`（worktree 独立工作树提示）
- 测试：`WorkspaceWorktreeServiceTest`（11）、`WorkspaceWorktreeControllerTest`（3）、`SessionManagerWorktreeTest`（2）、`SessionWorkspaceControllerWorktreeTest`（2）

前端：
- `api/workspaces.js`：`createWorktreeSession`；`api/http.js` LONG_URL_PATTERNS 放行 worktree 创建（10 分钟）
- `utils/worktree.js` + `worktree.test.js`（默认基础分支、分支名清理/预览、分组 key、徽标 tooltip）
- `components/WorktreeTaskDialog.vue`（Worktree 开关默认关、Base Branch 选择/搜索/刷新、空仓库禁用、创建中禁用/进度、失败内联）
- `components/WorktreeBranchBadge.vue`（只读 fork+分支徽标，hover 基础分支/路径，点击复制分支名）
- 接入：`ChatSessionSidebar.vue`（按父空间分组 + fork 标识）、`WorkspaceBadge.vue`（worktree 会话显示父空间只读）、`ChatInputBox.vue`（worktree 徽标替代分支切换徽标）、`useSpaceHome.js`（父空间 ID / 有效 workspaceId 拆分）、`ChatView.vue`（组头 + 打开弹窗、创建成功落地、标题栏徽标、文件侧栏/产物用有效 workspaceId）

文档：
- `docs/03-设计与实现/02-代码地图.md`
- `docs/03-设计与实现/03-工作区与本地文件操作设计.md`（12.1.1 Worktree 任务隔离）

## 验证结果

| 检查 | 命令 | 结果 |
|---|---|---|
| 后端编译 | `mvn -q -o compile -DskipTests` | 通过 |
| worktree 模块定点单测 | `mvn -q -o test -Dtest=WorkspaceWorktreeServiceTest,WorkspaceWorktreeControllerTest,SessionManagerWorktreeTest,SessionWorkspaceControllerWorktreeTest,WorkspacePromptProviderTest` | exit 0（WorktreeService 11、Controller 3、SessionManagerWorktree 2、SessionWorkspaceControllerWorktree 2、PromptProvider 9 全通过） |
| Git/工作区回归单测 | `mvn -q -o test -Dtest=WorkspaceGitServiceTest,WorkspaceGitRollbackTest,WorkspaceGitControllerTest,WorkspaceServiceTest,WorkspaceBrowseTest,WorkspaceExecGrantTest,WorkspaceGuestModeTest` | exit 0（GitService 23、Rollback 3、GitController 5、Workspace 相关 22 全通过） |
| 前端单测 | `npm run test` | 150 通过，0 失败 |
| 前端 lint | `npm run lint` | 通过（eslint + stylelint） |
| 前端构建 | `npm run build` | exit 0，构建成功 |
| 前端体积预算 | `npm run size` | 全部在预算内（全部 JS 5652.1 / 6250 KB，CSS 136.2 / 148 KB） |

未做：浏览器 E2E（本机无 PG，沿用项目口径）；全量 `mvn test` 本轮未重跑（上一模块运行时已有 4 个与本模块无关的既有失败：`PermissionTest.guestOnlyHasChat`、`SkillDiscoveryTest.sessionWorkspaceResolutionAndBucketIsolation`、`SkillFormatTest.resourcePathHardening`、`SkillInstallToolTest.conflict409DistinguishedFromAlreadyInstalled`）；深浅色主题人工截图核对未做（组件仅用 `--dcdr-*` 令牌，stylelint 通过）。
