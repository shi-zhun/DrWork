# Capability Map: 分支开发模式（Git 分支 + Worktree 并行任务）

Status: completed（2026-12-27：git-branch / worktree-task / worktree-finish 三个模块均已实现并验证）
Date: 2026-12-26
参考口径：WorkBuddy「Git 集成和并行开发 / Worktree Task」、CodeBuddy/OpenCode 的 git worktree 会话隔离。
本仓库现状：空间（工作区）只做文件读写与命令执行，**没有任何 git 状态/分支/工作树能力**；
工作区路径一律经 `WorkspacePathResolver`，会话经 `sessions.workspace_id` 绑定空间，工具在空间根下工作。

## 模块表

| Module id | 职责 | Depends on |
|---|---|---|
| `git-branch` | 空间 Git 仓库识别；当前分支与工作树状态（脏/干净、ahead/behind）；本地/远程分支列表；安全切换分支（未提交改动三选一：提交到当前分支 / stash / 丢弃，失败整体回滚）；会话内分支徽标 | — |
| `worktree-task` | 基于选定基础分支为工作会话创建独立 git worktree + 任务分支（`drwork/<基础分支>-<8位随机>`），工作目录/文件工具/命令/产物全部落在 worktree；创建失败自动回滚 worktree 与分支；基础分支与任务分支创建后锁定；会话与列表展示任务标识与分支徽标 | `git-branch` |
| `worktree-finish` | 收尾闭环：查看 worktree 相对基础分支的改动；一键提交 / 合并回基础分支（冲突与失败可恢复）；丢弃并清理 worktree + 任务分支；批量清理（按时间/全部，未提交或未推送变更默认跳过）；每仓库上限提示（默认 25） | `worktree-task` |

Build order：`git-branch` → `worktree-task` → `worktree-finish`

## 全局假设（批准前请一并确认）

1. **只在「空间」工作会话（`mode=agent`）生效**；对话会话（`mode=chat`）不显示任何 Git/分支入口。
2. **只支持 Git 仓库**；非 Git 目录的分支选择器/worktree 开关置灰（沿用 WorkBuddy 口径，不做 hook 扩展）。
3. 功能为写操作能力，新增部署级开关默认 `false`（仓库 `application.yml` 按需覆盖 `true`）；关闭后界面与行为回到上一版。
4. Git 操作走独立后端服务直接调 `git` CLI（参数数组、不经 shell），**不放开**用户空间「允许执行命令」开关、不经过 `WorkspaceExecGuard` 的模型命令审批链；但仍受空间归属校验约束。
5. worktree 目录放应用数据目录（如 `<agent.workspace.data-dir>/worktrees/<workspaceId>/...`），**不放进用户仓库**（与回收区默认 `app-data` 同一取舍：不污染 `git status`）。
6. 模型工具无感知：Agent 仍用现有 `workspace_*` / `workspace_exec` 工具，只是会话的有效工作目录被解析到 worktree；现有撤回/版本历史/journal（按 sessionId 落盘）继续可用。
7. 沿用 `OwnershipGuard` + `requireOwned`，越权与不存在统一 404；错误信息不泄露凭据与完整 URI。
8. 路径一致性遵循 constitution 第 12 条：worktree 会话仍不得绕过 `WorkspacePathResolver` 直接拼路径读写。

## 待各模块 spec 解决的问题（不在 Phase 0 拍板）

- worktree 会话如何落到现有空间体系：优先评估「为 worktree 建内部空间记录（不出现在空间列表，继承父空间档位/命令开关）」还是「会话级根路径覆盖」；两者都要保证所有现有消费者（浏览器/产物/版本/命令 cwd/工具）一致。
- 切换分支时「提交到当前分支」的轻量提交面板，以及合并回基础分支的冲突处理与恢复边界。
- 任务会话删除 / 空间删除时 worktree 与任务分支的联动清理策略。

## 文件落点（预计）

- `specs/branch-dev-mode/SPEC-git-branch.md` + `plan-git-branch.md` + `tasks-git-branch.md`
- `specs/branch-dev-mode/SPEC-worktree-task.md` + `plan-worktree-task.md` + `tasks-worktree-task.md`
- `specs/branch-dev-mode/SPEC-worktree-finish.md` + `plan-worktree-finish.md` + `tasks-worktree-finish.md`
- 实现落点：`src/main/java/com/drwork/agent/workspace/`（Git/Worktree 服务）、`controller/`（工作区/会话端点）、`frontend/src/api/workspaces.js`、`WorkspaceBadge.vue`、`ChatView.vue`、`SpaceHomePanel.vue` 等；DDL 追加到 `docs/sql/v4.1_schema.sql`（或当前最新版本脚本）。
