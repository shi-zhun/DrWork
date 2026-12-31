/**
 * 命令审批卡片的数据推导（V4.0 批 2）。
 *
 * <p>为什么要在前端再解析一次工具结果：后端把「待确认」写在工具结果里（它同时是给模型读的说明），
 * 刷新后消息只剩 toolInvocations，没有独立的"待审批"字段。前端据同一段文本判断是否还有卡片要显示 ——
 * 不这么做的话，刷新一次审批卡片就消失，用户再也点不到"允许"。
 *
 * <p>标记与后端 {@code ExecApprovalGate.NEEDED_MARKER} 必须一致；解析失败一律当作"没有待审批"，
 * 宁可少显示一张卡片，也不要把一条已执行的结果误认成待审批（那会引出一次无意义的授权）。
 */

const NEEDED_MARKER = '[[EXEC-APPROVAL-NEEDED]]'

/** 会产出命令审批结果的工具：命令执行工具与技能脚本执行工具（V4.1） */
const APPROVAL_TOOL_NAMES = new Set(['workspace_exec', 'skill_run'])

function parsePayload(text) {
  if (typeof text !== 'string' || !text.startsWith(NEEDED_MARKER)) return null
  const rest = text.slice(NEEDED_MARKER.length)
  const line = rest.split('\n', 1)[0]
  try {
    const parsed = JSON.parse(line)
    return parsed && parsed.hash ? parsed : null
  } catch {
    return null
  }
}

/**
 * 从一条消息里取出待审批的命令。
 *
 * @param {object} msg 后端返回/本地拼装的消息（含 toolInvocations）
 * @returns {Array<{command:string, hash:string, cwd:string, timeoutSeconds:number, skill?:string, script?:string, args?:string[], scriptPreview?:string}>}
 */
export function pendingApprovalsOf(msg) {
  const list = msg?.toolInvocations
  if (!Array.isArray(list) || !list.length) return []
  const out = []
  for (const item of list) {
    // 工具名以真实调用为准; 老数据里可能只有 result
    if (item?.name && !APPROVAL_TOOL_NAMES.has(item.name)) continue
    const payload = parsePayload(item?.result)
    if (payload) out.push(payload)
  }
  return out
}

/**
 * 选出「输入框正上方」审批栏要显示的条目（V4.2 位置调整）。
 *
 * <p>审批请求不再混进消息流（那样会随历史滚走，还会与 resume 列表重复成两张卡），
 * 而是固定停在输入框上方。来源按优先级：
 * <ol>
 *   <li>正在流式且属于当前会话的审批轮（SSE 下发，最新）；</li>
 *   <li>resume 形态后端表里的挂起命令（刷新 / 重启后仍在）；</li>
 *   <li>inline 形态从消息推导出的最后一张待审批卡片（刷新后恢复）；</li>
 * </ol>
 * resume 形态处理完不能再从消息回退，否则用户点过允许后本地消息里的旧凭证会把卡片重新画出来。
 *
 * @param {object} ctx
 * @param {boolean} ctx.streaming 当前是否在流式生成
 * @param {Array|null} ctx.approvalRound 本轮 SSE 下发的审批条目
 * @param {string|null} ctx.streamSessionId 流归属会话
 * @param {string|null} ctx.currentSessionId 当前展示会话
 * @param {string} ctx.approvalMode 'inline' | 'resume'
 * @param {Array} ctx.pendingApprovals 后端挂起列表（resume）
 * @param {Array} ctx.rows 折叠后的回合（含 type=approval 的历史待审批）
 * @returns {Array} 要显示的审批条目（空数组表示不显示审批栏）
 */
export function resolveApprovalDockItems({
  streaming = false,
  approvalRound = null,
  streamSessionId = null,
  currentSessionId = null,
  approvalMode = 'inline',
  pendingApprovals = [],
  rows = []
} = {}) {
  if (streaming) {
    return approvalRound && streamSessionId === currentSessionId ? approvalRound : []
  }
  if (Array.isArray(pendingApprovals) && pendingApprovals.length) return pendingApprovals
  if (approvalMode !== 'inline') return []
  const list = Array.isArray(rows) ? rows : []
  for (let i = list.length - 1; i >= 0; i--) {
    const row = list[i]
    if (row?.type === 'approval' && row.approvals?.length) return row.approvals
  }
  return []
}

/**
 * 把审批栏条目分成卡片：resume 形态每条命令一张卡（后端一次决定只处理一条），
 * inline 形态仍把同一批凭证合成一张卡。
 *
 * @param {Array} items 审批条目
 * @param {'inline'|'resume'} mode 审批形态
 * @returns {Array<Array>} 卡片数组，每张卡对应 ExecApprovalCard 的 items
 */
export function groupApprovalDockCards(items, mode = 'inline') {
  const list = Array.isArray(items) ? items.filter(Boolean) : []
  if (!list.length) return []
  return mode === 'resume' ? list.map((item) => [item]) : [list]
}
