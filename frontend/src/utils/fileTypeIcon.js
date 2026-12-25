import { extOf } from './artifact.js'

/**
 * 文件路径 → 文件类型图标描述（WorkBuddy 风格的彩色类型图标）。
 *
 * <p>只做"这是什么文件"：返回 { label, tone, kind? }，画图在 FileTypeIcon.vue。
 * 扩展名不认识但存在时退回扩展名前两位（如 `FOO` → `FO`），连扩展名也没有（README、.env）
 * 返回 null，由调用方退回动作图标（读取文档 / 文件夹等）。
 */
const BY_EXT = {
  html: ['5', 'html', 'html'], htm: ['5', 'html', 'html'], xhtml: ['5', 'html', 'html'], vue: ['V', 'green'],
  js: ['JS', 'yellow'], mjs: ['JS', 'yellow'], cjs: ['JS', 'yellow'], jsx: ['JS', 'yellow'], es6: ['JS', 'yellow'],
  ts: ['TS', 'blue'], tsx: ['TS', 'blue'], mts: ['TS', 'blue'], cts: ['TS', 'blue'],
  css: ['#', 'blue'], scss: ['S', 'purple'], sass: ['S', 'purple'], less: ['L', 'purple'],
  json: ['{}', 'amber'], jsonc: ['{}', 'amber'],
  md: ['MD', 'blue'], markdown: ['MD', 'blue'], mdx: ['MD', 'blue'], mdown: ['MD', 'blue'],
  yml: ['Y', 'red'], yaml: ['Y', 'red'],
  xml: ['<>', 'orange'], svg: ['<>', 'orange'], xsl: ['<>', 'orange'], xslt: ['<>', 'orange'],
  py: ['PY', 'sky'], pyw: ['PY', 'sky'],
  java: ['J', 'orange'],
  kt: ['KT', 'purple'], kts: ['KT', 'purple'],
  go: ['GO', 'sky'],
  rs: ['RS', 'orange'],
  rb: ['RB', 'red'],
  php: ['PHP', 'purple'],
  c: ['C', 'blue'], h: ['H', 'slate'],
  cpp: ['C+', 'blue'], cc: ['C+', 'blue'], cxx: ['C+', 'blue'], hpp: ['C+', 'blue'], hh: ['C+', 'blue'],
  cs: ['C#', 'purple'], csx: ['C#', 'purple'],
  sh: ['>_', 'slate'], bash: ['>_', 'slate'], zsh: ['>_', 'slate'],
  ps1: ['PS', 'blue'], psm1: ['PS', 'blue'],
  bat: ['>_', 'slate'], cmd: ['>_', 'slate'],
  sql: ['SQL', 'teal'], mysql: ['SQL', 'teal'], pgsql: ['SQL', 'teal'],
  ini: ['CFG', 'slate'], toml: ['CFG', 'slate'], cfg: ['CFG', 'slate'], conf: ['CFG', 'slate'], properties: ['CFG', 'slate'],
  proto: ['PB', 'orange'],
  lua: ['L', 'blue'], r: ['R', 'blue'],
  swift: ['SW', 'orange'], scala: ['SC', 'red'], sc: ['SC', 'red'],
  dart: ['DA', 'sky'], ex: ['EX', 'purple'], exs: ['EX', 'purple'],
  clj: ['CL', 'blue'], cljs: ['CL', 'blue'], cljc: ['CL', 'blue'],
  graphql: ['GQ', 'red'], gql: ['GQ', 'red'],
  hcl: ['TF', 'purple'], tf: ['TF', 'purple'], tfvars: ['TF', 'purple'],
  dockerfile: ['DK', 'sky'],
  txt: ['TXT', 'slate'], log: ['TXT', 'slate'], out: ['TXT', 'slate'],
  pdf: ['PDF', 'red'],
  png: ['IMG', 'green'], jpg: ['IMG', 'green'], jpeg: ['IMG', 'green'], gif: ['IMG', 'green'],
  webp: ['IMG', 'green'], bmp: ['IMG', 'green'], ico: ['IMG', 'green'], avif: ['IMG', 'green'],
  doc: ['W', 'blue'], docx: ['W', 'blue'],
  xls: ['X', 'green'], xlsx: ['X', 'green'], csv: ['CSV', 'green'], tsv: ['CSV', 'green'],
  ppt: ['P', 'orange'], pptx: ['P', 'orange'],
  zip: ['ZIP', 'slate'], gz: ['ZIP', 'slate'], tar: ['ZIP', 'slate'], jar: ['ZIP', 'red'], rar: ['ZIP', 'slate'], '7z': ['ZIP', 'slate']
}

function spec(label, tone, kind) {
  return { label, tone, small: label.length > 2, kind: kind || '' }
}

export function fileTypeIconOf(path) {
  if (!path) return null
  const norm = String(path).replace(/\\/g, '/')
  const base = norm.slice(norm.lastIndexOf('/') + 1)
  if (/^dockerfile/i.test(base)) return spec('DK', 'sky')
  if (/^makefile$/i.test(base)) return spec('MK', 'amber')
  const ext = extOf(norm)
  if (!ext) return null
  const hit = BY_EXT[ext]
  if (hit) return spec(hit[0], hit[1], hit[2])
  // 没用收录的扩展名也给个同色系占位，至少一眼能看出不同文件类型
  const label = ext.slice(0, 2).toUpperCase()
  return spec(label, 'slate')
}
