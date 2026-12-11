// 外部 URL 协议白名单: 凡是要进 href/srcdoc/HTML 属性的不可信 URL 都先过这一关。
//
// 为什么需要它: Vue 的 :href 绑定和手拼 HTML 属性都不做协议过滤 ——
// 上游(MCP 搜索结果、技能市场条目、模型输出)返回 javascript: 或带引号的载荷时,
// 点击即在本源执行脚本, 进而读走 localStorage 里的登录 Token。
// 只允许 http/https 绝对地址与站内相对路径(以单个 / 开头, // 开头是协议相对地址一并拒绝)。

export function safeHttpUrl(url) {
  if (typeof url !== 'string') return null
  const u = url.trim()
  if (!u) return null
  if (u.startsWith('/') && !u.startsWith('//')) return u
  try {
    const parsed = new URL(u)
    return (parsed.protocol === 'http:' || parsed.protocol === 'https:') ? u : null
  } catch {
    return null
  }
}

/** 属性值转义(手拼 HTML 属性时用): & 与引号、尖括号一并处理, 杜绝属性逃逸 */
export function escapeAttr(value) {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/"/g, '&quot;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
}
