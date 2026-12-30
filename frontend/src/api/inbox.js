import { api, unwrap } from './http'

/**
 * 「待我处理」收件箱：跨会话聚合挂起的命令审批与待确认计划。
 * 返回 { count, items: [{ type, id, sessionId, sessionMode, title, subtitle, createdAt }] }。
 */
export const getInbox = () => unwrap(api.get('/api/inbox'))
