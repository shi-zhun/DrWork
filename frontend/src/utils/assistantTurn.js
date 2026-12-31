import { buildTraceSegments } from './toolTrace.js'

function sumNumbers(list, key) {
  return list.reduce((sum, item) => sum + (Number(item?.[key]) || 0), 0)
}

function uniqueBy(list, keyOf) {
  const seen = new Set()
  const out = []
  for (const item of list) {
    const key = keyOf(item)
    if (seen.has(key)) continue
    seen.add(key)
    out.push(item)
  }
  return out
}

function mergeTokenDetails(list) {
  const details = list.map((item) => item?.tokenDetail).filter(Boolean)
  if (!details.length) return null
  const merged = {
    total: 0, input: 0, output: 0, cacheRead: 0, cacheMiss: 0, cacheWrite: 0,
    reasoning: 0, answer: 0, calls: []
  }
  for (const detail of details) {
    for (const key of ['total', 'input', 'output', 'cacheRead', 'cacheMiss', 'cacheWrite', 'reasoning', 'answer']) {
      merged[key] += Number(detail[key]) || 0
    }
    if (Array.isArray(detail.calls)) merged.calls.push(...detail.calls)
  }
  // 与后端 TokenDetail.of 的口径保持一致：总/缓存/思考/回复都由底层字段重新推导，
  // 避免把多家供应商的显示字段直接相加后出现前后矛盾。
  merged.total = merged.input + merged.output
  merged.cacheRead = Math.min(merged.cacheRead, merged.input)
  merged.cacheWrite = Math.min(merged.cacheWrite, merged.input - merged.cacheRead)
  merged.cacheMiss = Math.max(0, merged.input - merged.cacheRead - merged.cacheWrite)
  merged.reasoning = Math.min(merged.reasoning, merged.output)
  merged.answer = Math.max(0, merged.output - merged.reasoning)
  return merged
}

/**
 * 把同一轮里连续的多条 assistant 消息合成一个展示用消息。
 *
 * <p>Agent 的一次提问常会按工具轮次落多条 assistant（思考 / 审批挂起 / 继续生成），
 * 它们是同一个用户回合，不是多轮对话。展示上只保留一条：
 * <ul>
 *   <li>正文取最后一段有内容的文本，避免进度旁白重复、引用编号跨段错位；</li>
 *   <li>思考流按顺序拼接（调用方用返回的 trace 作为 mergedTrace）；</li>
 *   <li>工具调用、图片、组件、耗时、Token 明细累加，便于一轮内连续阅读。</li>
 * </ul>
 * 原始消息留在 {@code mergedParts}，重新生成/定位时用得到。
 *
 * @param {Array} parts 连续的 assistant 消息
 * @returns {{msg: object|null, trace: Array}} 展示用消息与合并后的时间线
 */
export function mergeAssistantTurn(parts) {
  const list = (Array.isArray(parts) ? parts : []).filter((m) => m && m.role === 'assistant')
  if (!list.length) return { msg: null, trace: [] }
  const trace = list.flatMap((m) => buildTraceSegments(m))
  if (list.length === 1) return { msg: list[0], trace }

  const last = list[list.length - 1]
  const lastWithContent = [...list].reverse().find((m) => (m.content || '').trim())
  const images = uniqueBy(
    list.flatMap((m) => Array.isArray(m.images) ? m.images : []),
    (img) => img?.url || img
  )
  const widgets = [...new Set(list.flatMap((m) => Array.isArray(m.widgets) ? m.widgets : []))]
  const tokenDetail = mergeTokenDetails(list)
  const durationMs = sumNumbers(list, 'durationMs')
  const tokenUsage = tokenDetail
    ? tokenDetail.total
    : sumNumbers(list, 'tokenUsage')

  return {
    msg: {
      ...last,
      // 保留最后一段正文；它为空时回退到最近一段有内容的文本
      content: lastWithContent ? lastWithContent.content : (last.content || ''),
      reasoningContent: list.map((m) => m.reasoningContent || '').filter(Boolean).join('\n\n'),
      toolInvocations: list.flatMap((m) => Array.isArray(m.toolInvocations) ? m.toolInvocations : []),
      images: images.length ? images : undefined,
      widgets: widgets.length ? widgets : undefined,
      tokenUsage: tokenUsage || undefined,
      tokenDetail: tokenDetail || undefined,
      durationMs: durationMs > 0 ? durationMs : last.durationMs,
      createdAt: list[0].createdAt || last.createdAt,
      mergedParts: list
    },
    trace
  }
}
