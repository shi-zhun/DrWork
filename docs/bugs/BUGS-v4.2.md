# V4.2 BUG 与踩坑记录

> 新版本分卷（2026-12-30 起）。条目模板见根目录 `BUGS.md`。

### [前端/输入框] 长草稿里回改前文时，每次输入都会被强制滚到末尾（2026-12-31）

- **状态**：✅ 已修复（随本次提交）
- **现象**：输入框内容超过最大高度（约 240px）后，用户在输入框内向上滚动去修改前面的文字，每输入一个字（中文 IME 组合输入时更明显）视口就被拽回末尾，看不到正在改的那一行。
- **根因**：`frontend/src/components/ChatInputBox.vue` 的 `autoGrowInput()` 每次 `draft` 变化都会先 `height='auto'` 再按 `scrollHeight` 定高，最后无条件执行 `el.scrollTop = el.scrollHeight`；`watch(draft)` 让每次输入都触发整段逻辑，没有区分光标位置。
- **修复**：抽出 `frontend/src/utils/textareaScroll.js` 的 `nextTextareaScrollTop()`：仅当光标在全文末尾时贴底（末尾输入 / 首次粘贴长文仍能看到光标），光标不在末尾时保留原 `scrollTop`，编辑前文不再跳底；内容不再超高时统一回到顶部。`autoGrowInput()` 改用该函数并保存滚动前位置。
- **防复发**：新增 `frontend/src/utils/textareaScroll.test.js` 覆盖未超高、末尾贴底、中间编辑、缩短夹取、首次粘贴 5 种场景；真实 Edge 验证滚动到顶编辑时 `scrollTop` 保持 0、末尾输入仍贴底、清空后回到无内部滚动；同时验证在会话消息区滚到顶部后输入草稿，消息区 `scrollTop` 保持 0。
