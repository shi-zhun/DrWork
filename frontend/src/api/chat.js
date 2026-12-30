import { api, unwrap } from './http'
import { readSseStream, stopChat } from './stream'

// ===== 会话管理 =====
/**
 * 会话列表。
 * <p>
 * V4.0 起后端默认只返回用户自己开的对话(user) —— 定时任务 / 工作流自动执行产生的会话
 * 会被排除, 改由「自动化 → 任务对话」用 source=automation 单独拉取。
 *
 * @param {string} [source] user(默认) | schedule | workflow | automation | all
 * @param {string} [mode]   V4.0 会话用途: chat(对话) | agent(空间)。不传=不过滤
 *                          (「对话」与「空间」两个入口各自显式传, 列表才不会串)
 */
export const getSessions = (source, mode) => {
  const params = {}
  if (source) params.source = source
  if (mode) params.mode = mode
  return unwrap(api.get('/api/sessions', Object.keys(params).length ? { params } : undefined))
}
export const createSession = (data) => unwrap(api.post('/api/sessions', data))

/**
 * 会话任务清单(V4.0 批 2)。
 * 清单由模型用 todo_write 维护、落库在 todo_items；这里只读，用于进度条。
 * 没有清单时返回 { items: [], done: 0, total: 0 }。
 */
export const getTodos = (sessionId) => unwrap(api.get(`/api/sessions/${sessionId}/todos`))
export const deleteSession = (id) => api.delete(`/api/sessions/${id}`).then(r => r.data)
export const renameSession = (id, title) => api.put(`/api/sessions/${id}/title`, { title }).then(r => r.data)

/**
 * 设置会话挂载的知识库(空数组=清空)。
 * 知识库属于会话属性(与 model 同级), 存服务端而不是组件状态 —— 刷新/换设备/切会话都不丢。
 */
export const setSessionKnowledgeBases = (id, knowledgeBaseIds) =>
  unwrap(api.put(`/api/sessions/${id}/knowledge-bases`, { knowledgeBaseIds }))
export const getSession = (id) => unwrap(api.get(`/api/sessions/${id}`))

// ===== 消息历史 =====
export const getMessages = (id) => unwrap(api.get(`/api/sessions/${id}/messages`))
/**
 * 截断会话历史(seq >= fromSeq), 返回 { fromSeq, deleted }。
 * <p>
 * 必须走 unwrap: 删了 0 条与"删除失败"在业务语义上都不算成功。之前这里是裸
 * `then(r => r.data)`, 后端非 200 也不报错 —— 删除静默失效后前端照样重发,
 * 于是同一问题在库里越堆越多(见 BUGS.md)。
 */
export const deleteMessages = (id, fromSeq) =>
  unwrap(api.delete(`/api/sessions/${id}/messages`, { params: { fromSeq } }))

// ===== 上下文占用 (V3.4) =====
/**
 * 会话最近一轮的上下文占用快照。
 * <p>
 * 走会话接口而不是对话接口: 占用是"某个会话的历史累积", 没有会话就没有可展示的值。
 * 返回 available=false 表示该会话还没对话过(界面显示空态, 不要画成 0%)。
 */
export const getContextUsage = (sessionId, model, contextWindow) =>
  unwrap(api.get(`/api/sessions/${sessionId}/context-usage`, {
    params: {
      ...(model ? { model } : {}),
      ...(Number(contextWindow) > 0 ? { contextWindow: Number(contextWindow) } : {})
    }
  }))

/**
 * 总上下文设置(生效值 / 来源 / 模型窗口 / 用户设置值 / 部署默认 / 允许范围)。
 * <p>必须带当前模型: 上下文长度是模型层级, 该模型声明了 maxInputTokens 时 source=MODEL、limit 即模型窗口;
 * 不传就只能拿到用户设置/部署默认, 界面上会显示成一个"用户自己选的"数字。
 * <p>按模型做进程内缓存: 对话/空间两个入口各自挂载 ChatView 都会拉一次, 不缓存会在切页时重复请求;
 * 失败不写入缓存, 下次仍可重试; 更新总上下文时同步刷新缓存。
 */
const contextLimitCache = new Map()
function contextLimitKey(model) { return model || '' }
export const getContextLimit = (model) => {
  const key = contextLimitKey(model)
  if (!contextLimitCache.has(key)) {
    const req = unwrap(api.get('/api/chat/context-limit', { params: model ? { model } : {} }))
      .catch((e) => { contextLimitCache.delete(key); throw e })
    contextLimitCache.set(key, req)
  }
  return contextLimitCache.get(key)
}

/** 设置总上下文; limit 传 null 表示恢复默认(清除个人设置)。model 用于回传按模型解析后的视图 */
export const updateContextLimit = (limit, model) =>
  unwrap(api.put('/api/chat/context-limit', { limit }, { params: model ? { model } : {} }))
    .then((res) => {
      contextLimitCache.set(contextLimitKey(model), Promise.resolve(res))
      return res
    })

// ===== 历史摘要 (V3.4) =====
/**
 * 会话当前的上下文压缩摘要。
 * <p>摘要决定模型"记得什么", 因此必须可读可改: 模型漏记关键约束时, 用户直接补一句,
 * 比重新开一轮对话便宜得多。available=false 表示该会话还没压缩过。
 */
export const getSessionSummary = (sessionId) =>
  unwrap(api.get(`/api/sessions/${sessionId}/summary`))

/** 改写摘要正文(不动"已压缩到第几条"的边界, 那是压缩策略的职责) */
export const updateSessionSummary = (sessionId, text) =>
  unwrap(api.put(`/api/sessions/${sessionId}/summary`, { text }))

/** 清除摘要: 下一轮若仍超预算, 会从完整原文重新压缩 */
export const clearSessionSummary = (sessionId) =>
  api.delete(`/api/sessions/${sessionId}/summary`).then(r => r.data)

// ===== 对话流式接口 =====
/** 对话流式 (SSE): /api/chat/stream。onIdleTimeout 见 readSseStream 的同名参数 */
export const streamChat = (request, onChunk, onDone, onError, onIdleTimeout) =>
  readSseStream('/api/chat/stream', request, onChunk, onDone, onError, onIdleTimeout)

/** 对话内文生图 (SSE): /api/chat/image */
export const streamChatImage = (request, onChunk, onDone, onError, onIdleTimeout) =>
  readSseStream('/api/chat/image', request, onChunk, onDone, onError, onIdleTimeout)

// ===== 追问建议 =====
/**
 * 一轮回答结束后异步取「用户接下来可能想问的问题」。
 * <p>
 * 独立接口而不是流里多一种块：建议不是回答的一部分，慢了就该干脆不显示，
 * 塞进 done 之前会把"回答结束"的体感拖后一个小模型往返。
 * 后端开关关闭或生成失败都返回空数组，前端按"不渲染"处理即可。
 */
export const getFollowUps = (sessionId) => unwrap(api.post('/api/chat/follow-ups', { sessionId }))

/** 中断当前会话(停止生成) */
export { stopChat }

// ===== V4.0 批 5: 长任务中途插话 =====
/**
 * 本部署是否启用「中途插话」。关着时不显示插话入口 ——
 * 否则用户会看到一个点了就 400 的按钮。
 */
let interjectCapabilityReq = null
export const getInterjectCapability = () => {
  if (!interjectCapabilityReq) {
    interjectCapabilityReq = unwrap(api.get('/api/chat/interject-capability'))
      .catch((e) => { interjectCapabilityReq = null; throw e })
  }
  return interjectCapabilityReq
}

/**
 * 流式中途插话: 把这句话排进当前回合的队列，**不中断**模型调用。
 * @returns {Promise<{accepted:boolean}>} accepted=false 表示这一轮刚好已经收尾，
 *          调用方应退化为普通发送（用户那句话不能丢）
 */
export const interjectChat = (sessionId, message) =>
  unwrap(api.post('/api/chat/interject', { sessionId, message }))

// ===== Plan 模式 (V4.0 批 3) =====

/**
 * 本部署是否启用 Plan 模式。
 * <p>前端不能自己猜：按钮显示出来却每次创建都被 400，用户只会以为坏了；
 * 而隐藏起来由部署方开关决定，语义才和「部署方未启用命令执行」一致。
 */
// 部署开关在运行期不变: 缓存成功结果, 失败不缓存以便下次重试
let planCapabilityReq = null
export const getPlanCapability = () => {
  if (!planCapabilityReq) {
    planCapabilityReq = unwrap(api.get('/api/sessions/plan-capability'))
      .catch((e) => { planCapabilityReq = null; throw e })
  }
  return planCapabilityReq
}

/**
 * 确认计划并开始执行(SSE)。
 * <p>返回与对话同一种块协议，渲染复用；这一轮同样没有新的用户消息。
 */
export const approvePlanStream = (sessionId, plan, onChunk, onDone, onError, onIdleTimeout) =>
  readSseStream(
    `/api/sessions/${sessionId}/plan/approve`,
    { sessionId, plan },
    onChunk,
    onDone,
    onError,
    onIdleTimeout
  )

/**
 * 将会话沉淀为技能草稿：一次模型调用，只返回 { name, displayName, description, instructions, tags }，
 * 不落盘。用户确认后由 POST /api/skills 保存。
 */
export const getSkillDraft = (sessionId) => unwrap(api.post(`/api/sessions/${sessionId}/skill-draft`))

/**
 * 本轮长期记忆注入预览：返回召回候选及各自的 将注入/本轮排除/超出预算 状态。
 * 只读，不写命中统计。
 */
export const getMemoryPreview = (data) => unwrap(api.post('/api/chat/memory-preview', data))

/**
 * 双模型并排对比：同一个问题并行问两个模型。
 * 返回两条结果 [{ model, content, latencyMs, promptTokens, completionTokens, error }]，不写会话历史。
 */
export const compareModels = (data) => unwrap(api.post('/api/chat/compare', data))

/**
 * 将会话沉淀为顺序工作流草稿：一次模型调用，只返回 { name, description, mode, steps:[{name,input}] }，
 * 不落盘。用户选好专家后由 POST /api/workflows 保存。
 */
export const getWorkflowDraft = (sessionId) => unwrap(api.post(`/api/sessions/${sessionId}/workflow-draft`))
