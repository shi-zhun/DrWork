import { ref, watch } from 'vue'
import { getContextLimit, getContextUsage } from '@/api'
import { useModelStore } from '@/stores/model'

/**
 * 上下文占用（从 ChatView 抽出，第 2 批）。
 *
 * <p>分母 = 当前模型的上下文设置（模型下拉的「上下文大小」本机覆盖 > 模型声明的 max-input-tokens
 * > 部署默认）。模型下拉、占用圆环、后端压缩/告警都按这一个值走 —— 不再有圆环内的用户级设置，
 * 否则会出现"模型选 300K、圆环/压缩按 1M 算"的错位。
 *
 * @param {import('vue').Ref<string|null>} currentSessionId 当前会话
 * @param {() => string} currentModel 当前模型名（getter：换模型要触发重算分母）
 */
export function useContextUsage(currentSessionId, currentModel) {
  /** 最近一轮的分段占用(后端算, 结构见 dto.ContextUsage) */
  const contextUsage = ref(null)
  /** 模型没声明窗口时的后端兜底值(部署默认/兼容旧设置) */
  const contextLimitView = ref(null)
  const modelStore = useModelStore()

  /**
   * 本轮模型上下文窗口的本机覆盖值；只在用户改过模型下拉的「上下文大小」时返回。
   * <p>传给后端用于统一压缩阈值、告警与占用快照的分母。
   */
  function contextWindowOverride() {
    const name = currentModel()
    if (!name) return undefined
    const override = modelStore.contextWindowOf(name)
    if (!(override > 0)) return undefined
    return modelStore.effectiveContextWindow(name) || override
  }

  /** 当前生效分母: 模型设置(本机覆盖/模型声明)优先, 都没有时用后端兜底值 */
  function effectiveLimit() {
    const fromModel = modelStore.effectiveContextWindow(currentModel())
    if (fromModel > 0) return fromModel
    return Number(contextLimitView.value?.limit) || 0
  }

  /**
   * 读某个会话的占用快照。
   * <p>
   * 切会话必须重读: 圆环展示的是"这个会话上一轮用了多少", 不重读就会把上一个会话的数字带过来,
   * 用户会以为"我刚开的新会话就已经用了 60%"。
   * <p>回填前校验归属: 快速连点两个会话时, 先发的请求可能后到, 把 A 的数字写到 B 的圆环上。
   * <p>带上当前模型与上下文覆盖值: 后端按同一口径算分母, 换过模型后切回旧会话不会还原成旧窗口。
   */
  async function loadContextUsage(sessionId) {
    if (!sessionId) { contextUsage.value = null; return }
    try {
      const usage = await getContextUsage(sessionId, currentModel(), contextWindowOverride())
      if (currentSessionId.value !== sessionId) return
      contextUsage.value = usage
      applyLimitToUsage()
    } catch (e) {
      console.error('加载上下文占用失败', e)
      if (currentSessionId.value === sessionId) contextUsage.value = null
    }
  }

  /**
   * 拉取模型未声明窗口时的兜底上限。带上当前模型: 后端按"模型声明 → 部署默认"解析;
   * 拿到后立刻重算百分比, 换模型/改设置只影响分母, 等下一轮对话才更新会让人以为没生效。
   */
  async function loadContextLimit() {
    try {
      contextLimitView.value = await getContextLimit(currentModel())
      applyLimitToUsage()
    } catch (e) {
      console.error('加载总上下文设置失败', e)
    }
  }

  /** 换模型 = 换窗口: 分母立刻跟着变, 同时补拉新模型的兜底值 */
  watch(currentModel, () => {
    applyLimitToUsage()
    loadContextLimit()
  })

  /** 模型下拉「上下文大小」滑块变更: 同一模型不换 key, 必须单独监听本机覆盖值 */
  watch(
    () => modelStore.effectiveContextWindow(currentModel()),
    () => applyLimitToUsage()
  )

  /** 分母变了 → 重算总百分比; 各分段的占比以"已用总量"为分母, 不受影响 */
  function applyLimitToUsage() {
    const u = contextUsage.value
    const limit = effectiveLimit()
    if (!u || !limit) return
    u.limitTokens = limit
    u.percent = Math.round((u.totalTokens * 100 / limit) * 10) / 10
  }

  return {
    contextUsage, loadContextUsage, loadContextLimit, contextWindowOverride
  }
}
