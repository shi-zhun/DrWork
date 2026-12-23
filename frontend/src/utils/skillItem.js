/**
 * 技能目录项（SkillItem）前端归一化与展示纯逻辑。
 * 抽成零依赖模块以便 node --test 直接单测，避免视图里各写一套来源/错误口径。
 */

/** 兼容后端 SkillItem 的 disabled → enabled，source 统一小写（BUILTIN → builtin） */
export function normalizeSkillRow(it = {}) {
  return {
    ...it,
    id: it.id || it.name,
    enabled: it.disabled === undefined ? !!it.enabled : !it.disabled,
    source: String(it.source || '').toLowerCase()
  }
}

/** 血缘标识去掉来源前缀 —— 'skillhub:@ns/slug' → '@ns/slug' */
export function originRefText(ref) {
  return String(ref || '').replace(/^skillhub:/, '')
}

/**
 * 来源展示与筛选同源（三类互斥：内置 > 市场引入 > 本地）。
 * 内置看 source=BUILTIN；市场优先看血缘 sourceRef，同时兼容 source 直接为 market/skillhub 的旧/新口径。
 */
export function skillOriginOf(row = {}) {
  const src = String(row.source || '').toLowerCase()
  if (src === 'builtin') return { key: 'builtin', label: '内置', type: 'info', ref: '' }
  const ref = originRefText(row.sourceRef)
  if (ref || src === 'market' || src === 'skillhub') {
    return { key: 'market', label: '市场引入', type: 'warning', ref }
  }
  return { key: 'local', label: '本地', type: '', ref: '' }
}

/** 技能扫描错误（SkillError{source, path, message}）→ 告警正文，最多展开前 3 条 */
export function formatSkillErrors(errors) {
  if (!Array.isArray(errors) || !errors.length) return ''
  const lines = errors.slice(0, 3).map((e) => `${e?.path || e?.source || '未知路径'}：${e?.message || '解析失败'}`)
  return errors.length > 3 ? `${lines.join('；')}；等共 ${errors.length} 条` : lines.join('；')
}
