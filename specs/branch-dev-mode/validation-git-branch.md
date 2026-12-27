# Validation: git-branch — V1

Date: 2026-12-26
Branch: `feature/v4.2.0`

## 交付物

后端：
- `src/main/java/com/drwork/agent/workspace/git/GitProcessRunner.java`
- `src/main/java/com/drwork/agent/workspace/git/WorkspaceGitService.java`
- `src/main/java/com/drwork/agent/workspace/git/GitStatusParser.java`
- `src/main/java/com/drwork/agent/workspace/git/GitDtos.java`
- `src/main/java/com/drwork/agent/workspace/GitConfig.java`（`@ConfigurationProperties("agent.workspace.git")`）
- `src/main/java/com/drwork/agent/controller/WorkspaceGitController.java`
- `WorkspaceDTO.gitAvailable` + `WorkspaceService.view` 填充；`application.yml` 新增 `agent.workspace.git.*`（注释含回退语义）
- 测试：`src/test/java/com/drwork/agent/workspace/git/{WorkspaceGitServiceTest,WorkspaceGitRollbackTest,GitProcessRunnerTest,GitTestSupport}.java`、`src/test/java/com/drwork/agent/controller/WorkspaceGitControllerTest.java`

前端：
- `frontend/src/api/workspaces.js`：`getGitStatus / getGitBranches / checkoutGitBranch`
- `frontend/src/utils/gitBranch.js` + `gitBranch.test.js`
- `frontend/src/components/GitBranchBadge.vue`、`GitBranchSwitcher.vue`、`GitCheckoutConfirm.vue`
- 接入：`ChatInputBox.vue`（分支徽标，仅 `gitAvailable` + 已绑空间）、`ChatView.vue`（`currentWorkspaceGitAvailable` + 切换后刷新）、`SpaceHomePanel.vue`（头部徽标）

文档：
- `docs/03-设计与实现/02-代码地图.md`
- `docs/03-设计与实现/03-工作区与本地文件操作设计.md`（新增 12.1 节，并注明撤回链路仍不碰 git）

## 验证结果

| 检查 | 命令 | 结果 |
|---|---|---|
| 后端编译 | `mvn -q -o compile -DskipTests` | 通过 |
| 后端定点单测 | `mvn -q -o test -Dtest=WorkspaceGitServiceTest,WorkspaceGitRollbackTest,GitProcessRunnerTest,WorkspaceGitControllerTest` | 33 用例通过（0 失败/0 跳过） |
| 后端全量单测 | `mvn -q -o test` | 1410 用例：4 个既有失败与本次改动无关（`PermissionTest.guestOnlyHasChat`、`SkillDiscoveryTest.sessionWorkspaceResolutionAndBucketIsolation`、`SkillFormatTest.resourcePathHardening`、`SkillInstallToolTest.conflict409DistinguishedFromAlreadyInstalled`）；工作区/Git 相关用例全部通过 |
| 前端单测 | `npm run test` | 146 通过，0 失败 |
| 前端 lint | `npm run lint` | 通过（eslint + stylelint） |
| 前端构建 | `npm run build` | exit 0，构建成功 |
| 前端体积预算 | `npm run size` | 全部在预算内 |

未做：浏览器 E2E（本机无 PG，沿用项目口径）；深浅色主题人工截图核对（样式全部使用 `--dcdr-*` 令牌，lint 通过）。
