# V4.2 BUG 与踩坑记录

> 新版本分卷（2026-12-30 起）。条目模板见根目录 `BUGS.md`。

### [前端/输入框] 长草稿里回改前文时，每次输入都会被强制滚到末尾（2026-12-31）

- **状态**：✅ 已修复（随本次提交）
- **现象**：输入框内容超过最大高度（约 240px）后，用户在输入框内向上滚动去修改前面的文字，每输入一个字（中文 IME 组合输入时更明显）视口就被拽回末尾，看不到正在改的那一行。
- **根因**：`frontend/src/components/ChatInputBox.vue` 的 `autoGrowInput()` 每次 `draft` 变化都会先 `height='auto'` 再按 `scrollHeight` 定高，最后无条件执行 `el.scrollTop = el.scrollHeight`；`watch(draft)` 让每次输入都触发整段逻辑，没有区分光标位置。
- **修复**：抽出 `frontend/src/utils/textareaScroll.js` 的 `nextTextareaScrollTop()`：仅当光标在全文末尾时贴底（末尾输入 / 首次粘贴长文仍能看到光标），光标不在末尾时保留原 `scrollTop`，编辑前文不再跳底；内容不再超高时统一回到顶部。`autoGrowInput()` 改用该函数并保存滚动前位置。
- **防复发**：新增 `frontend/src/utils/textareaScroll.test.js` 覆盖未超高、末尾贴底、中间编辑、缩短夹取、首次粘贴 5 种场景；真实 Edge 验证滚动到顶编辑时 `scrollTop` 保持 0、末尾输入仍贴底、清空后回到无内部滚动；同时验证在会话消息区滚到顶部后输入草稿，消息区 `scrollTop` 保持 0。

### [前端/审批] 命令审批卡混在消息流里且重复显示，位置与输入框不对齐（2026-12-31）

- **状态**：✅ 已修复（随本次提交）
- **现象**：resume 形态出现待确认命令时，同两条命令在消息流内显示一张审批卡，又在消息区底部再显示一张；卡片随历史内容滚动，宽度（577 / 720px）与输入框（960px）不对齐，窄屏下按钮文字被压成竖排。
- **根因**：`ChatView.vue` 同时在 `MessageBubble` 的 `#after-trace`（`row.type === 'approval'`）和 `.messages` 末尾（`pendingApprovals`）渲染 `ExecApprovalCard`，两处都在滚动容器内；且 resume 处理完后消息里的 `pendingApprovals` 未清理，会被消息推导再次显示。`ExecApprovalCard` 使用固定 `max-width: 720px`，与输入区不同几何。
- **修复**：审批请求统一改为输入框正上方的固定 `approval-dock`（在 `.messages-wrap` 之外），与输入区同宽同左边界；来源按「流式审批轮 > 后端挂起列表 > inline 消息回退」只取一处，resume 处理完不回退到消息，移除消息内和消息尾部的审批卡；命令列表超高时内部滚动；页脚按钮组不换行、窄屏整体换行。
- **防复发**：新增 `resolveApprovalDockItems()` 及 4 条单测（跨会话流式隔离、resume 不回退、inline 回退、挂起优先）；真实 Edge 用当前两条挂起命令验证仅 1 张卡、父容器为 `approval-dock`、不在 `.messages` 内、卡片与输入框同宽（960px）；消息区滚动时卡片位置不变；390px 窄屏无横向溢出；深色与浅色主题各检查一次。

### [审批门] 拒绝命令后模型仍被续跑，多条待确认合成一张卡且只处理第一条（2026-12-31）

- **状态**：✅ 已修复（随本次提交）
- **现象**：用户在审批卡上点“拒绝”后，会话仍继续调用模型，模型可继续发起工具/命令；两条挂起命令只显示一张带一组按钮的卡片，点允许/拒绝实际只处理第一条，另一条仍未批准。根本诉求：未批准或拒绝时不能往下执行。
- **根因**：`SessionWorkspaceController.resumeExecApproval` 在 `decide(...)` 返回 `allowed=false` 后仍调用 `orchestrator.resumeChat(id, userId)`；前端 `submitApproval` 对 resume 只取 `list[0].id`，但 `approvalDockItems` 把多条挂起命令合成一张卡；轮询入口没有拦截“会话仍有 pending 审批”，用户可发新消息/重新生成触发新的模型调用。实测会话里已出现“第一条被拒绝，后续模型继续写入脚本并发起另一条命令执行”的链路。
- **修复**：① 拒绝后 controller 只返回 `status` + `done`，不调用 `resumeChat`，并在 `ExecApprovalRequestService.decide` 补写“已拒绝执行该命令，本轮已停止。”助手说明；② 允许时查询剩余 pending，只有全部处理完才续跑模型，否则只执行本条并结束；③ resume 形态每条待确认命令各渲染一张审批卡（`groupApprovalDockCards`），inline 形态保持同批合卡；④ 前端有待确认命令时拦截发送并提示；⑤ `AgentOrchestrator.ensureNoPendingApproval` 在会话入口统一拦截，有 pending 时新消息/重新生成/计划续跑均返回 409。
- **防复发**：新增 `AgentOrchestratorApprovalGuardTest`（pending 409、空列表放行、空输入兼容）、`SessionWorkspaceApprovalResumeTest`（拒绝不续跑、允许但仍有 pending 不续跑、最后一条允许才续跑）、`ExecApprovalRequestServiceTest.denyDoesNotExecute` 检查拒绝说明落库；关键集成实测：有待确认命令时新消息被 409 拒绝；拒绝 `echo approval-gate-check-2` 的恢复流只有 status/done，无模型正文/工具调用，pending 清零并新增“本轮已停止”说明。

### [前端/回合展示] 一次提问被渲染成多条 assistant 气泡，审批挂起/恢复看起来像多轮对话（2026-12-31）

- **状态**：✅ 已修复（随本次提交）
- **现象**：同一条用户提问下连续出现多条 `Dr` 气泡（各自带头像、耗时、操作栏与反馈），例如“我先看看工作区里的 md 文件”→“收到…现在缺最后一步…”→“PPT 生成脚本还在等一条命令的确认”。审批只是这一轮的挂起态，却被拆成多轮对话；审批恢复后还会再追加一条新气泡。实测 `根据md文件给我做一个ppt` 会话中 1 条 user 消息对应 3 条 assistant 行。
- **根因**：后端按工具轮次各落一条可见 assistant 消息（审批挂起再恢复后还会新增）；`ChatView.rows` 之前只合并 ask_user 的“提问+回答+续写”，普通 assistant 消息原样一条 row，因而每次模型工具轮次/审批恢复都成为独立气泡。
- **修复**：新增 `frontend/src/utils/assistantTurn.js` 的 `mergeAssistantTurn()`：同一用户回合内连续 assistant 消息合并为一条展示消息，只保留一个头像/一份操作；正文取最后一段有内容的文本，避免进度旁白重复与引用编号跨段错位；思考流按顺序拼接，工具调用/图片/组件/耗时/Token 明细累加。`rows` 按连续 assistant 分组（ask 轮的续写也收拢全部后续片段）；审批栏仍固定在输入框上方；重新生成按合并前的原始 last 消息定位并回到第一段之前的 user 消息。历史/模型上下文与 seq 结构不变。
- **防复发**：新增 `frontend/src/utils/assistantTurn.test.js`（多段合成、末段空正文回退、单条/空输入保持）；真实 Edge 打开待审批的 PPT 会话验证 `userRows=1, assistantRows=1, cards=1`，仅 1 个 `Dr` 头像、1 份操作栏，合并 trace 显示 8 轮 / 6 个工具，Token 明细按整轮汇总。
