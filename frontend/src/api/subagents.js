import { api, unwrap } from './http'

// ===== V4.1 多 Agent：子任务列表 / 只读子对话 =====

export const getSessionSubagents = (sessionId) =>
  unwrap(api.get(`/api/sessions/${sessionId}/subagents`))

export const getSubagentDetail = (sessionId, runId) =>
  unwrap(api.get(`/api/sessions/${sessionId}/subagents/${runId}`))
