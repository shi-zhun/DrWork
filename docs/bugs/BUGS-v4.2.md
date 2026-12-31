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
