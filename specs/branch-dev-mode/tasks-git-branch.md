# Tasks: git-branch — V1

对应规格/计划：`SPEC-git-branch.md` / `plan-git-branch.md`

- [x] T1 后端 Git 执行底座与配置开关
  - Acceptance: `GitProcessRunner` 以参数数组执行 git（不经 shell、白名单环境、`GIT_TERMINAL_PROMPT=0`、超时杀进程树、输出上限）；`WorkspaceProperties.GitConfig`（enabled 默认 false、各超时/上限）与 `application.yml` `agent.workspace.git.*`（含回退注释）；`WorkspaceDTO.gitAvailable` + `WorkspaceService.view` 填充；`WorkspaceGitController` 骨架（3 端点 + 开关 503 + 归属 404 + `onBlocking`）。
  - Verify: `mvn -q -o compile -DskipTests` + `WorkspaceGitControllerTest` 基础用例。
  - Files: `workspace/git/GitProcessRunner.java`, `workspace/WorkspaceProperties.java`, `workspace/WorkspaceService.java`, `dto/WorkspaceDTO.java`, `controller/WorkspaceGitController.java`, `src/main/resources/application.yml`

- [x] T2 仓库识别、状态解析与分支列表
  - Acceptance: 非 Git 空间 `gitRepo=false`；支持 `.git` 文件/空仓库/detached/无 upstream；`status` 返回分支、head、四类计数、变更列表（porcelain 解析、截断）；`branches` 返回本地+远程（排除符号引用、拆 remote/name、截断），`refresh=true` 执行 fetch 失败时降级带脱敏 `fetchError`；对应纯函数/解析器拆到独立类不超 80 行方法。
  - Verify: `mvn -q -o test -Dtest=WorkspaceGitServiceTest`（状态/列表用例）。
  - Files: `workspace/git/WorkspaceGitService.java`, `workspace/git/GitStatusParser.java`, `workspace/git/GitDtos.java`, `src/test/java/com/drwork/agent/workspace/git/WorkspaceGitServiceTest.java`

- [x] T3 安全切换分支（三策略 + 回滚 + 锁 + 审计）
  - Acceptance: 校验顺序与 409/400 文案符合 SPEC §5.3；同分支 no-op；本地/远程切换与 `localName` 规则；COMMIT（全量/部分路径/空消息/路径越界/无可提交）、STASH（含未跟踪）、DISCARD（内部 stash 后 drop，ignored 文件不动）；任一步失败回到原分支/HEAD 且改动不丢；按 workspaceId 锁；写 `workspace_git_checkout` 审计。
  - Verify: `mvn -q -o test -Dtest=WorkspaceGitServiceTest,WorkspaceGitControllerTest`。
  - Files: `workspace/git/WorkspaceGitService.java`, `workspace/git/GitCheckoutFlow.java`, `workspace/git/GitDtos.java`, `src/test/java/com/drwork/agent/workspace/git/WorkspaceGitServiceTest.java`, `src/test/java/com/drwork/agent/controller/WorkspaceGitControllerTest.java`

- [x] T4 前端 API 与纯函数工具
  - Acceptance: `api/workspaces.js` 新增 `getGitStatus/getGitBranches/checkoutGitBranch`；`utils/gitBranch.js` 提供脏计数、状态码标签、分支过滤、策略默认值（COMMIT）、提交默认全选、远程同名检测；补 `gitBranch.test.js` 全部分支覆盖。
  - Verify: `cd frontend && npm run test`。
  - Files: `frontend/src/api/workspaces.js`, `frontend/src/utils/gitBranch.js`, `frontend/src/utils/gitBranch.test.js`

- [x] T5 分支徽标与切换器组件
  - Acceptance: `GitBranchBadge`（自动刷新时机：挂载/切空间/`refreshKey`/streaming 结束/focus；非 Git 或不可用不渲染；展示分支名与脏标记）；`GitBranchSwitcher`（本地/远程列表、搜索、刷新、当前分支不可选、触发确认）；`GitCheckoutConfirm`（脏三选一默认提交、提交面板默认全选可取消+消息必填、丢弃二次确认、远程同名 `localName` 输入、失败透传后端文案）；组件均 ≤ 400 行、样式只用 `--dcdr-*` 令牌。
  - Verify: `cd frontend && npm run lint && npm run build`。
  - Files: `frontend/src/components/GitBranchBadge.vue`, `frontend/src/components/GitBranchSwitcher.vue`, `frontend/src/components/GitCheckoutConfirm.vue`

- [x] T6 接入输入区/空间主页/会话页并完成交付校验
  - Acceptance: `ChatInputBox` 在 agent 工具条 `WorkspaceBadge` 旁挂 `GitBranchBadge`（新增 `gitAvailable` prop）；`ChatView` 从 `workspaces` 派生 `currentWorkspaceGitAvailable` 传入并在切换成功后刷新；`SpaceHomePanel` 头部挂同一徽标；文档同步（代码地图/工作区设计文档补充 Git 分支能力）；行数上限与调用方 grep 自检；按交付要求跑通后端编译/定点单测与前端 lint/test/build。
  - Verify: `mvn -q -o compile -DskipTests`；`mvn -q -o test -Dtest=WorkspaceGitServiceTest,GitProcessRunnerTest,WorkspaceGitControllerTest`；`cd frontend && npm run lint && npm run test && npm run build`。
  - Files: `frontend/src/components/ChatInputBox.vue`, `frontend/src/views/ChatView.vue`, `frontend/src/components/SpaceHomePanel.vue`, `docs/03-设计与实现/02-代码地图.md`, `docs/03-设计与实现/03-工作区与本地文件操作设计.md`
