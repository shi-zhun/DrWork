/**
 * 多 Agent 面板与只读子对话的纯数据转换（V4.1 delta）。
 *
 * <p>分组规则：按父会话里的「用户轮次」归并——父消息 toolInvocations 里 task 调用的 id
 * 命中 taskCallId；实时流里尚未落库的子任务先归到最新一轮。最新一轮排前面，
 * 保证输入框上方的面板第一眼看到的是当前回合。
 */

function parseArgs(raw) {
  if (raw == null) return null
  if (typeof raw === 'object') return raw
  try { return JSON.parse(String(raw)) } catch { return null }
}

export function taskDescription(argsRaw) {
  const a = parseArgs(argsRaw)
  const d = a && typeof a === 'object' ? a.description : null
  const s = d == null ? '' : String(d).replace(/\s+/g, ' ').trim()
  return s || '子任务'
}

/**
 * 把一条父消息里的 task 调用整理成消息内「子任务」区块的展示项。
 *
 * <p>优先用持久化记录（拿到 runId 后可点击进只读详情）；没有记录时按工具结果判断失败，
 * 历史老消息缺 toolInvocations 时退回思考流里的轻量 subtask 标识，保证刷新前后不消失。
 *
 * @param {object} msg 父消息 DTO
 * @param {Object<string, object>} [runByCall] taskCallId → 持久化子任务记录
 * @param {Array} [traceSegments] 时间线片段（{kind:'subtask', id, description, status}）
 * @returns {Array<{id: string, description: string, status: string, runId: string}>}
 */
export function buildSubtaskDispatchItems(msg, runByCall = {}, traceSegments = []) {
  const runs = runByCall && typeof runByCall === 'object' ? runByCall : {}
  const fromInvocations = (Array.isArray(msg?.toolInvocations) ? msg.toolInvocations : [])
    .filter((t) => t && t.name === 'task')
    .map((t) => {
      const run = t.id ? runs[t.id] : null
      return {
        id: t.id || run?.taskCallId || run?.id || '',
        description: run?.description || taskDescription(t.arguments),
        status: run?.status || (isSubagentFailure(t.result) ? 'failed' : 'done'),
        runId: run?.id || '',
      }
    })
  if (fromInvocations.length) return fromInvocations
  return (Array.isArray(traceSegments) ? traceSegments : [])
    .filter((s) => s && s.kind === 'subtask')
    .map((s) => {
      const run = s.id ? runs[s.id] : null
      return {
        id: s.id || '',
        description: run?.description || s.description || '子任务',
        status: run?.status || s.status || 'done',
        runId: run?.id || '',
      }
    })
}

/** 子任务是否失败：只有工具执行失败 / 结论明确为失败 / 未执行 三类算失败 */
export function isSubagentFailure(result) {
  const text = String(result || '')
  if (!text) return false
  if (/^(task 未执行|未执行：)/m.test(text)) return true
  return /(^|\n)结论：失败/.test(text)
}

function previewText(text, max = 22) {
  const s = String(text || '').replace(/\s+/g, ' ').trim()
  return s.length > max ? s.slice(0, max) + '…' : s
}

function statusIcon(status) {
  if (status === 'running') return 'run'
  if (status === 'failed') return 'fail'
  if (status === 'cancelled') return 'cancel'
  return 'done'
}

function sectionOfTurns(messages) {
  const turns = []
  let current = null
  for (const msg of Array.isArray(messages) ? messages : []) {
    if (!msg) continue
    if (msg.role === 'user') {
      current = { key: `turn-${msg.id ?? msg.seq ?? turns.length}`, index: turns.length, text: previewText(msg.content), taskCallIds: new Set() }
      turns.push(current)
    } else if (msg.role === 'assistant' && Array.isArray(msg.toolInvocations)) {
      if (!current) {
        current = { key: `turn-${turns.length}`, index: turns.length, text: '', taskCallIds: new Set() }
        turns.push(current)
      }
      for (const inv of msg.toolInvocations) {
        if (inv && inv.name === 'task' && inv.id) current.taskCallIds.add(inv.id)
      }
    }
  }
  return turns
}

/**
 * 生成 BranchedMenu 的 sections/leaves。
 * @param {{runs?: Array, live?: Array, messages?: Array}} input
 *   runs=后端持久化记录（有 id、可点击）；live=当前流式中的 task（taskCallId/description/status/args）
 * @returns {Array<{key:string,label:string,children:Array}>}
 */
export function buildSubagentGroups({ runs = [], live = [], messages = [] } = {}) {
  const persisted = Array.isArray(runs) ? runs : []
  const persistedCalls = new Set(persisted.map((r) => r && r.taskCallId).filter(Boolean))
  const liveRuns = (Array.isArray(live) ? live : [])
    .filter((l) => l && l.taskCallId && !persistedCalls.has(l.taskCallId))
    .map((l) => ({
      id: '',
      taskCallId: l.taskCallId,
      description: l.description || '子任务',
      status: l.status || 'running',
      live: true,
      createdAt: l.startedAt ? new Date(l.startedAt).toISOString() : '',
    }))
  const all = [...persisted, ...liveRuns]
  if (!all.length) return []

  const turns = sectionOfTurns(messages)
  const groups = new Map()
  const latest = turns.length ? turns[turns.length - 1] : null
  for (const run of all) {
    let turn = turns.find((t) => run.taskCallId && t.taskCallIds.has(run.taskCallId))
    if (!turn) turn = latest
    const key = turn ? turn.key : 'current'
    if (!groups.has(key)) {
      // 这里分组的是「父对话的用户提问」；「轮次」只留给子任务内部思考/工具循环，避免混淆
      const base = turn ? `第 ${turn.index + 1} 次提问` : '当前提问'
      groups.set(key, {
        key,
        label: turn && turn.text ? `${base} · ${turn.text}` : base,
        order: turn ? turn.index : Number.MAX_SAFE_INTEGER,
        children: [],
      })
    }
    groups.get(key).children.push({
      value: run.id || `live:${run.taskCallId}`,
      label: run.description || '子任务',
      taskCallId: run.taskCallId,
      status: run.status || 'done',
      live: !run.id,
      disabled: !run.id,
      icon: statusIcon(run.status),
    })
  }
  return [...groups.values()].sort((a, b) => b.order - a.order)
}

function extractOpId(text) {
  const m = /\[workspace-op:([^\]]+)\]/.exec(String(text || ''))
  return m ? m[1].trim() : ''
}

function durationOf(createdAt, finishedAt) {
  const s = Date.parse(createdAt || '')
  const e = Date.parse(finishedAt || '')
  return Number.isFinite(s) && Number.isFinite(e) && e >= s ? e - s : null
}

/**
 * 把后端子对话转录（原始 user/assistant/tool 消息）转成 MessageBubble 可渲染的消息。
 * 子任务内部多轮模型调用合并成一条 assistant 展示：思考内容走 reasoningContent，
 * 工具往返走 toolInvocations + trace，最终结论文本作为正文。
 */
export function buildSubagentViewMessages(detail, sessionId = '') {
  if (!detail) return []
  const out = []
  if (detail.prompt) out.push({ id: 'sub-user', role: 'user', type: 'text', content: detail.prompt })
  const raw = Array.isArray(detail.messages) ? detail.messages : []
  const results = new Map()
  for (const m of raw) {
    if (m && m.role === 'tool' && m.toolCallId) results.set(m.toolCallId, m.content || '')
  }
  let reasoning = ''
  const trace = []
  const invocations = []
  const texts = []
  for (const m of raw) {
    if (!m || m.role !== 'assistant') continue
    if (m.reasoningContent) {
      reasoning += m.reasoningContent
      trace.push({ t: 'reason', n: String(m.reasoningContent).length })
    }
    if (Array.isArray(m.toolCalls) && m.toolCalls.length) {
      for (const call of m.toolCalls) {
        const id = call?.id || ''
        const args = typeof call?.arguments === 'string' ? call.arguments : JSON.stringify(call?.arguments ?? {})
        const result = id ? (results.get(id) || '') : ''
        invocations.push({ id, name: call?.name || 'tool', arguments: args, result, opId: extractOpId(result) })
        trace.push({ t: 'tool', id })
      }
    }
    if (m.content && String(m.content).trim()) texts.push(String(m.content).trim())
  }
  const run = detail.run || {}
  if (texts.length || reasoning || invocations.length) {
    out.push({
      id: 'sub-assistant',
      role: 'assistant',
      type: 'text',
      model: run.model || '',
      content: texts.join('\n\n'),
      reasoningContent: reasoning || undefined,
      toolInvocations: invocations.length ? invocations : undefined,
      trace: trace.length ? trace : undefined,
      tokenUsage: run.tokens != null ? Number(run.tokens) : undefined,
      durationMs: durationOf(run.createdAt, run.finishedAt),
      sessionId: sessionId || run.parentSessionId || '',
    })
  }
  return out
}
