import { safeHttpUrl, escapeAttr } from './url.js'

/**
 * 正文引用角标渲染（从 useMarkdown 抽出，便于单测且不把 composable 撑过 300 行）。
 *
 * <p>模型正文里的 [[n]] / [n] 转成可点的弱化角标；连续引用（如 [[1]][[4]]、[1] [4]）
 * 合并进一枚 .cite-group 胶囊，避免一串实心圆点糊在标点上。
 * 没有对应来源的标记保留原文，不再渲染一个点了没反应的死角标。
 */

// 单个标记：[[n]] 或 [n]（后面紧跟 ( 的是 markdown 链接文本，不能当引用）
const CITE_TOKEN = '(?:\\[\\[(\\d+)\\]\\]|\\[(\\d+)\\](?!\\())'
// 一串标记：相邻标记之间只允许同一行内的空白
const CITE_RUN = new RegExp(`${CITE_TOKEN}(?:[ \\t\\u00a0]*${CITE_TOKEN})*`, 'g')
const RAW_TOKEN = /\[\[?\d+\]\]?/g

/** 单个角标：有 http(s) 链接时是外链，否则是可定位到来源卡片的 span */
function citeOf(n, sources) {
  const source = sources && sources[n - 1]
  if (!source) return null
  const num = `<span class="cite-num">${n}</span>`
  const url = safeHttpUrl(source.url)
  if (!url) return `<span class="cite" data-cite="${n}">${num}</span>`
  return `<a class="cite" data-cite="${n}" href="${escapeAttr(url)}" target="_blank" rel="noopener noreferrer">${num}</a>`
}

function renderRun(run, sources) {
  const tokens = run.match(RAW_TOKEN) || []
  const parts = tokens.map((raw) => {
    const n = Number(raw.match(/\d+/)[0])
    return { raw, html: citeOf(n, sources) }
  })
  // 整串都有来源才合并；混了无来源标记时逐个渲染，保留原标记不丢信息
  if (parts.length && parts.every(p => p.html)) {
    if (parts.length === 1) return parts[0].html
    return `<span class="cite-group">${parts.map(p => p.html).join('<span class="cite-sep">,</span>')}</span>`
  }
  return parts.map(p => p.html || p.raw).join('')
}

/**
 * 把已渲染 HTML 里的引用标记替换成角标。
 * <p>调用方必须先把代码块 / 行内代码 / 链接 / 公式等不该改写的片段 stash 走。
 */
export function renderCitations(html, sources) {
  if (!html) return html
  return html.replace(CITE_RUN, (run) => renderRun(run, sources || []))
}
