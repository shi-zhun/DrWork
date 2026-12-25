/**
 * 结构化 diff 行 → 标准 unified patch。
 *
 * <p>后端 {@code TextDiff} 输出的是带 oldNo/newNo/skip 的行对象（为了前端画行号、折叠条）；
 * {@code @pierre/diffs} 的解析入口只吃文本 patch。两种格式差一层很薄的转换，
 * 单独放在这里：解析器认的是标准 hunk 头（@@ -a,b +c,d @@）与 ---/+++ 文件名，
 * 拼错一个计数就会整块错位，所以必须可单测。
 *
 * <p>口径：
 * <ul>
 *   <li>skip 行把 diff 切成多个 hunk，hunk 头里的起始行号/行数按该 hunk 内实际行计算；</li>
 *   <li>纯新增 / 纯删除用 /dev/null 一侧（与 git diff 一致），不写 a/ b/ 前缀 ——
 *       否则解析器会把同一文件误判成 rename-changed；</li>
 *   <li>旧版后端返回的字符串行（含 hunk 类型）无法还原真实行号，返回空串交给调用方降级。</li>
 * </ul>
 */

const cache = new WeakMap()

export function hasLegacyLines(lines) {
  if (!Array.isArray(lines)) return true
  // 只按"行结构是否存在"判旧版：skip 等行后端可能不带 text（null/缺省），不能算旧格式
  return lines.some((l) => !l || typeof l !== 'object' || l.type === 'hunk')
}

/**
 * @param {Array<{type:string, oldNo?:number, newNo?:number, text?:string, skipped?:number}>} lines
 * @param {string} [path] 用于文件名头与语言识别
 * @returns {string} unified patch；无法转换（空 / 旧格式）时返回空串
 */
export function buildUnifiedPatch(lines, path = '') {
  if (!Array.isArray(lines) || !lines.length || hasLegacyLines(lines)) return ''
  const hit = cache.get(lines)
  if (hit && hit.path === path) return hit.patch

  const patch = build(lines, path)
  cache.set(lines, { path, patch })
  return patch
}

function build(lines, path) {
  let pureAdd = true
  let pureDel = true
  for (const l of lines) {
    if (l.type === 'add') pureDel = false
    else if (l.type === 'del') pureAdd = false
    else if (l.type === 'equal') {
      pureAdd = false
      pureDel = false
    }
  }

  const hunks = []
  let cur = null

  function finishHunk() {
    if (!cur) return
    const oldNos = []
    const newNos = []
    for (const l of cur.lines) {
      if ((l.type === 'equal' || l.type === 'del') && Number(l.oldNo) > 0) oldNos.push(Number(l.oldNo))
      if ((l.type === 'equal' || l.type === 'add') && Number(l.newNo) > 0) newNos.push(Number(l.newNo))
    }
    const oldStart = oldNos.length ? Math.min(...oldNos) : 0
    const newStart = newNos.length ? Math.min(...newNos) : 0
    // 一侧计数为 0 时（纯新增/纯删块）按 unified diff 约定：起始行 = 另一侧起始行 - 1
    // 例：在老文件第 5 行之后插入 → @@ -5,0 +6,N @@；删老文件 1-2 行 → @@ -1,2 +0,0 @@
    cur.oldStart = cur.oldCount > 0 ? oldStart : Math.max(0, newStart - 1)
    cur.newStart = cur.newCount > 0 ? newStart : Math.max(0, oldStart - 1)
    hunks.push(cur)
    cur = null
  }

  for (const l of lines) {
    if (l.type === 'skip') {
      finishHunk()
      continue
    }
    if (!cur) {
      cur = { lines: [], oldCount: 0, newCount: 0, oldStart: 0, newStart: 0 }
    }
    cur.lines.push(l)
    if (l.type === 'equal') {
      cur.oldCount++
      cur.newCount++
    } else if (l.type === 'del') {
      cur.oldCount++
    } else if (l.type === 'add') {
      cur.newCount++
    }
  }
  finishHunk()
  if (!hunks.length) return ''

  const name = path || 'file'
  const before = pureAdd ? '/dev/null' : name
  const after = pureDel ? '/dev/null' : name
  const out = [`--- ${before}`, `+++ ${after}`]

  for (const h of hunks) {
    out.push(`@@ -${h.oldStart},${h.oldCount} +${h.newStart},${h.newCount} @@`)
    for (const l of h.lines) {
      const sign = l.type === 'add' ? '+' : l.type === 'del' ? '-' : ' '
      out.push(sign + (l.text ?? ''))
    }
  }
  return out.join('\n') + '\n'
}
