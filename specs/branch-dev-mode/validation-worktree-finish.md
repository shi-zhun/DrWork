# Validation: worktree-finish — V1

Date: 2026-12-27
Branch: `feature/v4.2.0`

## 交付物

后端：
- 数据/配置：`SessionWorktreeEntity` 新增 `status/mergedAt/cleanedAt`（默认 `active`）；`SessionWorktreeRepository` 新增 `findByParentWorkspaceIdAndStatusNot`/`countByParentWorkspaceIdAndStatusNot`；`GitConfig.worktreeMaxPerWorkspace=25` + `application.yml`；`docs/sql/v4.0_schema.sql` 追加 V4.2 finish DDL（`IF NOT EXISTS` + COMMENT）
- DTO：`WorktreeDtos.WorktreeView` 增加状态字段；新增 `DetailView/ChangeItem/ChangesView/DiffView/CommitCommand/CleanupCommand/CleanupResult/CleanupItem/BatchCleanupResult/CleanupCandidate/CandidatesView/CleanupBatchCommand`
- 只读服务：`workspace/git/WorkspaceWorktreeInspectService.java`（详情/改动/单文件 diff/`evaluate` 安全判定/合并前置检查；diff 经 `WorkspacePathResolver` 并复用 `TextDiff`）
- 写服务：`workspace/git/WorkspaceWorktreeFinishService.java`（提交/合并回基础分支/单任务清理/批量清理；合并冲突自动 abort 恢复父空间；清理保留会话/内部空间/元数据并标 cleaned；统一审计）
- 创建上限：`WorkspaceWorktreeService` 未清理任务达上限返回 409 `errorCode=WORKTREE_LIMIT`
- 接口：`controller/SessionWorktreeController.java`（`/api/sessions/{id}/worktree/{,changes,diff,commit,merge,cleanup}`）；`controller/WorkspaceWorktreeController.java` 新增 `GET /cleanup-candidates` 与 `POST /cleanup`
- 测试：`WorkspaceWorktreeInspectTest`(7)、`WorkspaceWorktreeFinishServiceTest`(4)、`WorkspaceWorktreeCleanupTest`(5)、`SessionWorktreeControllerTest`(6)、`WorkspaceWorktreeControllerTest`(6) + `WorkspaceWorktreeServiceTest` 补充上限用例(13)

前端：
- `api/worktrees.js`（8 个收尾接口）+ `api/index.js` 导出 + `api/http.js` 长超时放行 merge/cleanup/批量清理
- `utils/worktree.js` 扩展状态文案/`isWorktreeLimitError`/`defaultCleanupSelection`/`cleanupResultSummary` 等 + 单测（154 个前端测试全通过）
- 组件：`WorktreeFinishButton.vue`、`WorktreeFinishDialog.vue`（含 `WorktreeDiffPanel.vue`）、`WorktreeCleanupDialog.vue`；`WorktreeBranchBadge.vue` 状态标签；`WorktreeTaskDialog.vue` 25 上限清理引导；`WorkspaceSettingsDialog.vue`「清理 Worktree…」入口；`ChatInputBox.vue` 收尾按钮；`ChatView.vue` 弹窗状态与操作后刷新

文档：
- `docs/03-设计与实现/02-代码地图.md`
- `docs/03-设计与实现/03-工作区与本地文件操作设计.md`（12.1.2 节）

## 验证结果

| 检查 | 命令 | 结果 |
|---|---|---|
| 后端编译 | `mvn -q -o compile -DskipTests` | 通过 |
| worktree-finish 定点单测 | `mvn -q -o test -Dtest=WorkspaceWorktreeInspectTest,WorkspaceWorktreeFinishServiceTest,WorkspaceWorktreeCleanupTest,SessionWorktreeControllerTest,WorkspaceWorktreeControllerTest,WorkspaceWorktreeServiceTest` | 全部通过（Inspect 7、Finish 4、Cleanup 5、SessionWorktreeController 6、WorkspaceWorktreeController 6、WorktreeService 13） |
| 前序模块回归单测 | `mvn -q -o test -Dtest=SessionManagerWorktreeTest,SessionWorkspaceControllerWorktreeTest,WorkspaceGitServiceTest,WorkspaceGitRollbackTest,WorkspaceGitControllerTest,WorkspacePromptProviderTest` | 全部通过（2 + 2 + 23 + 3 + 5 + 9） |
| 前端单测 | `npm run test` | 154 通过，0 失败 |
| 前端 lint | `npm run lint` | 通过（eslint + stylelint） |
| 前端构建 | `npm run build` | 构建成功（built in 4m 29s，`WorktreeFinishDialog`/`WorktreeCleanupDialog` 已拆为独立分包） |
| 前端体积预算 | `npm run size` | 全部在预算内（全部 JS 5659.9/6250 KB，CSS 138.6/148 KB） |

未做：浏览器 E2E（本机无 PG，沿用项目口径）；全量 `mvn test` 本轮未重跑（前序已知 4 个与本系列改动无关的既有失败）；深浅色主题人工截图核对未做（新增组件仅用 `--dcdr-*` 令牌，stylelint 通过）。
