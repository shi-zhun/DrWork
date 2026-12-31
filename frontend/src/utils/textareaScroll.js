/**
 * 输入框自动长高后的 scrollTop 计算。
 *
 * <p>输入框每次内容变化都要先把高度归零再按 scrollHeight 撑开；这一步会让浏览器重置
 * textarea 的滚动位置。如果无条件滚到底，用户滚上去改前文时，每输入一个字（或 IME
 * 组合输入每触发一次 input）都会被拽回末尾。因此按光标位置决定：
 * <ul>
 *   <li>光标在末尾：贴底，正常在末尾输入 / 首次粘贴长文时不会看不到光标；</li>
 *   <li>光标不在末尾：保留原 scrollTop，编辑上面内容时视口不乱跳。</li>
 * </ul>
 * 内容不再超过上限时统一回到顶部。
 *
 * @param {object} metrics
 * @param {number} metrics.scrollTop 长高后的滚动位置（高度归零时会丢掉，传入可保留的原位置）
 * @param {number} metrics.maxScrollTop 长高后的最大可滚动距离
 * @param {boolean} metrics.overflows 长高后内容是否超过高度上限
 * @param {boolean} metrics.caretAtEnd 光标是否在全文末尾
 * @returns {number} 应当恢复到的 scrollTop
 */
export function nextTextareaScrollTop({
  scrollTop = 0,
  maxScrollTop = 0,
  overflows = false,
  caretAtEnd = false
} = {}) {
  if (!overflows) return 0
  const limit = Math.max(0, maxScrollTop)
  if (caretAtEnd) return limit
  return Math.max(0, Math.min(scrollTop, limit))
}
