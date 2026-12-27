# Tasks: worktree-finish — V1

对应规格/计划：`SPEC-worktree-finish.md` / `plan-worktree-finish.md`

- [x] F1 数据模型、配置与 DTO 扩展
  - Acceptance: `SessionWorktreeEntity` 新增 `status`(默认 active)/`mergedAt`/`cleanedAt`；`SessionWorktreeRepository` 新增 `findByParentWorkspaceIdAndStatusNot`/`countByParentWorkspaceIdAndStatusNot`；`GitConfig.worktreeMaxPerWorkspace=25` + yml 注释；`docs/sql/v4.0_schema.sql` 追加 V4.2 finish DDL（`IF NOT EXISTS`，默认 active + COMMENT）；`WorktreeView` 增加状态字段；新增 `DetailView/ChangeItem/ChangesView/DiffView/CommitCommand/CleanupCommand/CleanupResult/CleanupItem/BatchCleanupResult/CleanupCandidate/CandidatesView/CleanupBatchCommand`；同步更新旧测试构造。
  - Verify: `mvn -q -o compile -DskipTests`。
  - Files: `entity/SessionWorktreeEntity.java`, `repository/SessionWorktreeRepository.java`, `workspace/GitConfig.java`, `src/main/resources/application.yml`, `docs/sql/v4.0_schema.sql`, `workspace/git/WorktreeDtos.java`, `src/test/java/com/drwork/agent/controller/WorkspaceWorktreeControllerTest.java`, `src/test/java/com/drwork/agent/workspace/git/WorkspaceWorktreeServiceTest.java`

- [x] F2 详情、改动、diff 与提交
  - Acceptance: `WorkspaceWorktreeFinishService` 的 `detail/changes/diff/commit/evaluateCleanable` 按 SPEC §5.1–5.4：cleaned 时 detail 可读、changes/diff 409；changes 正确列出相对 baseCommit 的 committed+uncommitted+untracked 并按 max-status-files 截断；diff 路径经 `WorkspacePathResolver` 且复用 `TextDiff`，二进制/超大/越界按约定；commit 支持全量/勾选、空消息/无可提交校验、失败恢复 index、写审计；`cleanable/skipReason/canMerge/mergeBlockReason` 计算正确。
  - Verify: `mvn -q -o test -Dtest=WorkspaceWorktreeFinishServiceTest`（detail/changes/diff/commit/cleanable 用例）。
  - Files: `workspace/git/WorkspaceWorktreeFinishService.java`, `workspace/git/WorktreeDtos.java`, `src/test/java/com/drwork/agent/workspace/git/WorkspaceWorktreeFinishServiceTest.java`

- [x] F3 合并、单任务清理、批量清理与创建上限
  - Acceptance: `merge` 前置校验与 `--no-ff` 合并，冲突/失败 `merge --abort` 并返回冲突文件、父空间恢复、status 不变；`cleanup` 非强制按 cleanable 拦截（dirty/未推送/无法确认）、force 跳过检查、成功删 worktree 目录与任务分支并保留会话/内部空间/元数据、status=cleaned 幂等、写审计；`candidates` 按 days 过滤并带 title/cleanable/skipReason 升序；`batchCleanup` 只清安全项、跨空间/不可清理项跳过并汇总；`WorkspaceWorktreeService.create` 未清理数 ≥ 上限返回 409 errorCode=`WORKTREE_LIMIT` 且不创建 git 资源/DB。
  - Verify: `mvn -q -o test -Dtest=WorkspaceWorktreeFinishServiceTest,WorkspaceWorktreeServiceTest`。
  - Files: `workspace/git/WorkspaceWorktreeFinishService.java`, `workspace/git/WorkspaceWorktreeService.java`, `src/test/java/com/drwork/agent/workspace/git/WorkspaceWorktreeFinishServiceTest.java`, `src/test/java/com/drwork/agent/workspace/git/WorkspaceWorktreeServiceTest.java`

- [x] F4 会话收尾端点与批量清理端点
  - Acceptance: 新增 `SessionWorktreeController`（`GET /api/sessions/{id}/worktree`、`/changes`、`/diff`、`POST /commit`、`/merge`、`/cleanup`）；`WorkspaceWorktreeController` 新增 `GET /cleanup-candidates?days=`、`POST /cleanup`；校验顺序开关 503 → 归属 404 → 非 worktree 404 / 参数 400；全部 `onBlocking`；控制器测试覆盖开关/归属/透传/错误码；`api` 文档注释清晰。
  - Verify: `mvn -q -o test -Dtest=SessionWorktreeControllerTest,WorkspaceWorktreeControllerTest,WorkspaceWorktreeFinishServiceTest`。
  - Files: `controller/SessionWorktreeController.java`, `controller/WorkspaceWorktreeController.java`, `src/test/java/com/drwork/agent/controller/SessionWorktreeControllerTest.java`, `src/test/java/com/drwork/agent/controller/WorkspaceWorktreeControllerTest.java`

- [x] F5 前端 API 与纯函数
  - Acceptance: 新增 `frontend/src/api/worktrees.js`（8 个函数）并在 `api/index.js` 导出；`api/http.js` 长超时放行 merge/cleanup；`utils/worktree.js` 增加 `worktreeStatusLabel/isWorktreeLimitError/cleanupScopeOptions/cleanupResultSummary/isWorktreeCleaned` 等纯函数；`worktree.test.js` 覆盖。
  - Verify: `cd frontend && npm run test`。
  - Files: `frontend/src/api/worktrees.js`, `frontend/src/api/index.js`, `frontend/src/api/http.js`, `frontend/src/utils/worktree.js`, `frontend/src/utils/worktree.test.js`

- [x] F6 收尾弹窗与批量清理弹窗
  - Acceptance: `WorktreeFinishButton.vue`（cleaned 隐藏）；`WorktreeFinishDialog.vue`（详情/改动列表/`ArtifactDiff` 预览/提交面板/合并二次确认与禁用原因/丢弃清理二次确认+强制清理兜底/merged 清理/cleaned 只读、失败内联、updated 事件）；`WorktreeCleanupDialog.vue`（全部/天数范围、查看详情、默认只勾 cleanable、跳过原因、不可恢复警示、汇总结果）；组件 ≤ 400 行、样式仅 `--dcdr-*` 令牌、下拉用 `el-select`。
  - Verify: `cd frontend && npm run lint && npm run build`。
  - Files: `frontend/src/components/WorktreeFinishButton.vue`, `frontend/src/components/WorktreeFinishDialog.vue`, `frontend/src/components/WorktreeCleanupDialog.vue`（必要时拆 `WorktreeDiffView.vue`）

- [x] F7 前端接入、文档与交付验证
  - Acceptance: `WorktreeBranchBadge` 显示 merged/cleaned 标签；`ChatInputBox` 挂收尾按钮并 emit；`WorkspaceSettingsDialog` 在 gitAvailable 时提供「清理 Worktree…」入口；`WorktreeTaskDialog` 捕获 `WORKTREE_LIMIT` 显示清理引导按钮；`ChatView` 管理收尾/清理弹窗状态，操作后 `loadSessions()` 刷新；文档同步（代码地图、工作区设计 12.1.2）；行数上限/调用方 grep/双主题样式自检；输出 `validation-worktree-finish.md` 并如实记录命令结果。
  - Verify: `mvn -q -o compile -DskipTests`；`mvn -q -o test -Dtest=WorkspaceWorktreeFinishServiceTest,SessionWorktreeControllerTest,WorkspaceWorktreeControllerTest,WorkspaceWorktreeServiceTest,SessionManagerWorktreeTest,WorkspaceGitServiceTest,WorkspacePromptProviderTest`；`cd frontend && npm run lint && npm run test && npm run build && npm run size`。
  - Files: `frontend/src/views/ChatView.vue`, `frontend/src/components/ChatInputBox.vue`, `frontend/src/components/WorktreeBranchBadge.vue`, `frontend/src/components/WorkspaceSettingsDialog.vue`, `frontend/src/components/WorktreeTaskDialog.vue`, `docs/03-设计与实现/02-代码地图.md`, `docs/03-设计与实现/03-工作区与本地文件操作设计.md`
