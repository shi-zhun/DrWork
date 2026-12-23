/**
 * 工具步骤的「效果层」摘要。
 *
 * <p>为什么另起一层而不是继续展示参数: 入参是模型<b>想做什么</b>(可能被截断、可能失败、可能
 * 只说了页大小), 结果才是<b>实际做了什么</b>。读文件的行区间只能用工具结果里写明的
 * "第 a-b 行 / 共 N 行", 不能用入参 offset/limit 去推 —— 字符预算与自然边界回退会让实际行数更少,
 * 推出来的数字与事实不符, 而这一列的全部价值就是可信。
 *
 * <p>只解析展示需要的字段, 解析不出返回 null, 界面退回原始参数/结果面板即可, 不让措辞变化弄坏页面。
 */

function readItem(path, start, end, total) {
  const s = Number(start)
  const e = Number(end)
  const t = Number(total)
  return { path: String(path).trim(), start: s, end: e, total: t, lines: e >= s ? e - s + 1 : 0 }
}

/** 读文件结果里每个文件头部都写着 `(第 a-b 行 / 共 N 行)`; 单文件与批量(带 [i/N] 前缀)分别解析。
 *  只认行首: 被读文件正文的每一行都带行号前缀, 不会冒充文件头, 避免把正文里的示例文字当结果。 */
function parseReads(text) {
  const reSingle = /(?:^|\n)\[workspace_read\]\s+(.+?)\s+\(第\s*(\d+)-(\d+)\s*行\s*\/\s*共\s*(\d+)\s*行\)/g
  const reBatch = /(?:^|\n)\[(\d+)\/(\d+)\]\s+(.+?)\s+\(第\s*(\d+)-(\d+)\s*行\s*\/\s*共\s*(\d+)\s*行\)/g
  const reads = []
  let m
  while ((m = reSingle.exec(text))) reads.push(readItem(m[1], m[2], m[3], m[4]))
  if (reads.length) return reads
  while ((m = reBatch.exec(text))) reads.push(readItem(m[3], m[4], m[5], m[6]))
  return reads
}

function readEffect(reads) {
  if (!reads.length) return null
  if (reads.length === 1) {
    const r = reads[0]
    return { kind: 'read', reads, locator: `L${r.start}-${r.end} / 共${r.total}行` }
  }
  const totalLines = reads.reduce((n, r) => n + r.lines, 0)
  return { kind: 'read', reads, locator: `共读 ${totalLines} 行` }
}

/**
 * 把工具名 + 结果翻译成一步的效果摘要。
 *
 * @param {string} name   后端工具名
 * @param {string} result 工具结果原文
 * @return {object|null} `{kind, locator, ...}`; 非工作区工具或解析不出时返回 null
 */
export function describeEffect(name, result) {
  if (!name || typeof result !== 'string' || !result) return null
  const text = result
  const firstLine = text.split('\n', 1)[0].trim()
  if (text.startsWith('工具执行失败:') || text.startsWith('操作失败:')) {
    return { kind: 'error', locator: '失败', message: firstLine }
  }
  if (name === 'workspace_read') return readEffect(parseReads(text))
  if (name === 'workspace_edit') {
    const m = /已修改\s*\(替换\s*(\d+)\s*处\)/.exec(text)
    if (!m) return null
    return { kind: 'edit', replaced: Number(m[1]), locator: `替换 ${m[1]} 处` }
  }
  if (name === 'workspace_write') {
    const m = /已(覆盖|创建)\s*\((\d+)\s*行,\s*([^)]+)\)/.exec(text)
    if (!m) return null
    const overwrite = m[1] === '覆盖'
    return {
      kind: 'write',
      mode: overwrite ? 'overwrite' : 'create',
      lines: Number(m[2]),
      size: m[3].trim(),
      locator: `${overwrite ? '覆盖' : '新建'} ${m[2]} 行`
    }
  }
  if (name === 'workspace_delete') {
    const m = /已递归删除\s*(\d+)\s*个文件/.exec(text)
    if (m) return { kind: 'delete', summary: `已递归删除 ${m[1]} 个文件（未真删）`, locator: `删除 ${m[1]} 个文件` }
    if (text.includes('已移入回收区')) return { kind: 'delete', summary: '已移入回收区（未真删）', locator: '已移入回收区' }
    if (text.includes('符号链接已删除')) return { kind: 'delete', summary: '符号链接已删除', locator: '已删除链接' }
    return null
  }
  return null
}

/** 修改过文件的工具: 展开时按 opId 取这一步相对上一版的 diff(后端 TextDiff.Result 结构化行) */
const DIFF_TOOLS = new Set(['workspace_edit', 'workspace_write'])

/** 该工具的结果可以按 opId 拉结构化 diff 吗(读、删、exec 不拉) */
export function canLoadDiff(name, opId) {
  return DIFF_TOOLS.has(name) && !!opId
}
