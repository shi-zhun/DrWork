/**
 * 思考流里「工具步骤」的展示元数据。
 *
 * <p>为什么需要这层：后端只下发工具名（如 {@code workspace_read}）与一段 JSON 参数，
 * 直接把这两样摊在界面上，用户看到的是「已调用 3 个工具」加三个英文名 ——
 * 知道有工具跑过，但不知道它读了哪个文件、搜了什么词。这里把工具名翻成动作短语，
 * 再从参数里挑出最能说明「这一步在干什么」的字段，作为行内摘要。
 *
 * <p>未收录的工具不隐藏、不报错：退回原始工具名 + 默认图标。新增工具时界面照常可用，
 * 只是少了一句中文，不需要同步改前端。
 */
import { taskDescription, isSubagentFailure } from './subagents.js'

/**
 * 工具名 → {label, 目标字段候选, 图标分类}；与后端 tool/* 的 NAME 常量一一对应。
 *
 * <p>label 统一用<b>完成态</b>（`已读取` / `已搜索`）且不超过 4 个字：这些行是"扫过去"看的，
 * 动词一变位就要重新读一遍才知道做完了没；宽度一致才能让右侧目标对齐成一列。
 * 唯一的例外是 `加载技能`（它本身就是个动作）与 `向你确认`（还没发生，不能写"已"）。
 */
const TOOL_META = {
  // 工作区（本地文件）：每类动作一个独立图标，扫一眼行首就知道是读、写、改还是删
  workspace_read: { label: '已读取', target: ['path', 'file_path'], icon: 'read' },
  workspace_write: { label: '已写入', target: ['path', 'file_path'], icon: 'write' },
  workspace_edit: { label: '已修改', target: ['path', 'file_path'], icon: 'edit' },
  workspace_delete: { label: '已删除', target: ['path'], icon: 'delete' },
  workspace_list: { label: '已浏览', target: ['path', 'dir'], icon: 'folder' },
  workspace_search: { label: '已搜索', target: ['pattern', 'query'], icon: 'search' },
  // V4.0 空间内命令执行: 行内展示命令原文, 退出码另由 execBadge 从结果里取
  workspace_exec: { label: '已执行', target: ['command'], icon: 'terminal' },
  // V4.0 产物落盘: 显式交付, 行内点名交付了哪些文件
  present_files: { label: '已交付', target: ['files', 'remove'], icon: 'package' },
  // 联网 / 知识库: 与工作区搜索同叫"已搜索", 由图标（globe / 放大镜）区分领域
  web_search: { label: '已搜索', target: ['query'], icon: 'globe' },
  web_extract: { label: '已抓取', target: ['url'], icon: 'globe' },
  knowledge_search: { label: '已检索', target: ['query'], icon: 'search' },
  knowledge_base: { label: '已检索', target: ['query'], icon: 'search' },
  knowledge_base_search: { label: '已检索', target: ['query'], icon: 'search' },
  memory_search: { label: '已回忆', target: ['query'], icon: 'search' },
  // 内置小工具
  calculator: { label: '已计算', target: ['expression'], icon: 'tool' },
  time: { label: '已查询', target: ['timezone'], icon: 'tool' },
  weather: { label: '已查询', target: ['city'], icon: 'tool' },
  image_generation: { label: '已生成', target: ['prompt'], icon: 'image' },
  skill_load: { label: '加载技能', target: ['name'], icon: 'layers' },
  ask_user: { label: '向你确认', target: [], icon: 'tool' },
  tool_result_read: { label: '查看结果', target: ['id'], icon: 'read' },
  task: { label: '已派发', target: ['description'], icon: 'layers' }
}

/**
 * 需要拼检索范围的工具：形如 `…\application.yml | gpt-4o|claude-3`。
 *
 * <p>不拼范围的话，连续两条 `已搜索 gpt-4o|…` 看起来是同一个动作做了两遍 ——
 * 用户没法判断是模型在原地打转还是换了范围（后者是好行为，前者要打断）。
 */
const SCOPED_TOOLS = new Set(['workspace_search'])

/** 图标用内联 path（24×24 线框，1.8 描边；不引图标库：几个图标不值当多一份依赖） */
const ICON_PATHS = {
  // 文档 + 文本行：读文件
  read: [
    'M7 3.5h6.7L18.5 8v11.2c0 .7-.6 1.3-1.3 1.3H7c-.7 0-1.3-.6-1.3-1.3V4.8c0-.7.6-1.3 1.3-1.3Z',
    'M13.6 3.5V8h4.8',
    'M9 12.3h6',
    'M9 15.6h4.4'
  ],
  // 铅笔：修改已有文件
  edit: [
    'M4.8 19.2l4.4-1 9.6-9.6a2.1 2.1 0 0 0-3-3L6.2 15.2l-1.4 4Z',
    'M13.6 7.8l3 3'
  ],
  // 文档 + 加号：写入 / 新建覆盖
  write: [
    'M7 3.5h6.7L18.5 8v11.2c0 .7-.6 1.3-1.3 1.3H7c-.7 0-1.3-.6-1.3-1.3V4.8c0-.7.6-1.3 1.3-1.3Z',
    'M13.6 3.5V8h4.8',
    'M12.4 12v5M9.9 14.5h5'
  ],
  // 垃圾桶：删除
  delete: [
    'M4.6 7.2h14.8',
    'M9.4 7.2V4.9c0-.5.4-.9.9-.9h3.4c.5 0 .9.4.9.9v2.3',
    'M6.6 7.2l.8 11.6c.1.8.7 1.4 1.5 1.4h6.2c.8 0 1.4-.6 1.5-1.4l.8-11.6',
    'M10 11v5.2M14 11v5.2'
  ],
  // 文件夹：浏览目录
  folder: [
    'M3.5 7.6c0-1 .8-1.8 1.8-1.8h3.6l2 2h7.8c1 0 1.8.8 1.8 1.8v8.6c0 1-.8 1.8-1.8 1.8H5.3c-1 0-1.8-.8-1.8-1.8V7.6Z'
  ],
  search: [
    'M10.8 4.4a6.4 6.4 0 1 1 0 12.8 6.4 6.4 0 0 1 0-12.8Z',
    'M15.6 15.6L20 20'
  ],
  globe: [
    'M12 3.6a8.4 8.4 0 1 1 0 16.8 8.4 8.4 0 0 1 0-16.8Z',
    'M3.6 12h16.8',
    'M12 3.6c2.2 2.4 3.4 5.2 3.4 8.4s-1.2 6-3.4 8.4c-2.2-2.4-3.4-5.2-3.4-8.4s1.2-6 3.4-8.4Z'
  ],
  // 终端提示符：执行命令
  terminal: [
    'M4.5 7.2l4.2 4.3-4.2 4.3',
    'M11.5 16.8h7.5'
  ],
  // 包裹盒子：交付产物
  package: [
    'M4 8.1l8-3.6 8 3.6v7.8l-8 3.6-8-3.6V8.1Z',
    'M4.2 8.2L12 12l7.8-3.8',
    'M12 12v7.5'
  ],
  image: [
    'M6 4.6h12c.8 0 1.4.6 1.4 1.4v12c0 .8-.6 1.4-1.4 1.4H6c-.8 0-1.4-.6-1.4-1.4V6c0-.8.6-1.4 1.4-1.4Z',
    'M8.2 9.2a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3Z',
    'M4.8 17.4l4.6-4.4 3.4 3.2 2.6-2.4 3.8 3.6'
  ],
  tool: [
    'M14.5 6.2a4 4 0 0 1 5.3 5.1l-8.6 8.6a2.6 2.6 0 0 1-3.7-3.7l8.6-8.6',
    'M4.4 4.4l3.2 3.2'
  ],
  // 叠层：加载技能
  layers: [
    'M12 3.8l7.6 3.9L12 11.6 4.4 7.7 12 3.8Z',
    'M4.4 12l7.6 3.9 7.6-3.9',
    'M4.4 16.3l7.6 3.9 7.6-3.9'
  ]
}

/** 路径摘要保留的尾部字符数：文件名与邻近目录最有用，开头用 … 省略 */
const PATH_TAIL = 46
/** 搜索范围比路径更短：同一行里还要给关键词留位置 */
const SCOPE_TAIL = 26
/** 关键词/命令等非路径摘要的长度上限 */
const TARGET_MAX = 48
/** 关键词与范围同行时的上限，避免一行被检索词挤满 */
const QUERY_MAX = 32
/** 参数/结果面板单次渲染上限：工具结果动辄上万字符，全量塞进 DOM 会把滚动压垮 */
const DETAIL_MAX = 1600

/** 安全解析工具参数：模型偶尔给非 JSON（如直接给一段文本），解析失败就原样使用 */
function parseArgs(raw) {
  if (raw == null) return null
  if (typeof raw === 'object') return raw
  const text = String(raw).trim()
  if (!text || (text[0] !== '{' && text[0] !== '[')) return null
  try {
    return JSON.parse(text)
  } catch (e) {
    return null
  }
}

/** 按候选字段顺序取第一个非空值，并把换行/连续空白压成单个空格（命令行原文常带换行） */
function firstValue(args, keys) {
  for (const key of keys || []) {
    const v = args[key]
    if (v != null && String(v).trim()) return String(v).replace(/\s+/g, ' ').trim()
  }
  return ''
}

/** present_files 只带 remove 时表示撤回声明，不是交付 */
function isRemoveCall(args) {
  if (!args) return false
  const nonEmpty = (v) => (Array.isArray(v) ? v.some(x => String(x ?? '').trim()) : !!(v != null && String(v).trim()))
  return nonEmpty(args.remove) && !nonEmpty(args.files)
}

/** 尾部截断：关键词、命令这类"开头最要紧"的值用它 —— 被砍掉的是结尾 */
function clipTail(text, max) {
  const s = text == null ? '' : String(text)
  return s.length > max ? s.slice(0, max) + '…' : s
}

/** 路径截断：保留尾部（`…\resources\application.yml`），被砍掉的是前缀 —— 文件名永远看得见 */
function shortenPath(p, max) {
  const s = p == null ? '' : String(p).replace(/\s+/g, ' ').trim()
  if (s.length <= max) return s
  const tail = s.slice(s.length - max)
  // 尾段开头若正好落在目录名/文件名中间，往后挪到分隔符处：`…n/resources/` 比 `…/resources/` 难读
  const cut = tail.search(/[\\/]/)
  return '…' + (cut >= 0 && cut < 12 ? tail.slice(cut) : tail)
}

/** 超长文本截断，保留尾部提示，避免用户以为内容就这么点 */
export function clipText(text, max = DETAIL_MAX) {
  const s = text == null ? '' : String(text)
  if (s.length <= max) return s
  return s.slice(0, max) + '\n…(已截断，原始 ' + s.length + ' 字符)'
}

/** 参数格式化成可读 JSON（解析不出结构就原样返回） */
export function prettyArgs(raw) {
  const parsed = parseArgs(raw)
  if (parsed == null) return clipText(raw)
  // 单行紧凑值（如 path 只有一个）不必展开成多行 JSON，省得一步工具占三行
  try {
    return clipText(JSON.stringify(parsed, null, 2))
  } catch (e) {
    return clipText(raw)
  }
}

/**
 * 把工具名与参数翻译成一行展示信息。
 *
 * <p>这里只用<b>入参</b>确定"动作 + 目标"(模型想做的事), 不再从 offset/limit 推读了多少行 ——
 * 实际读到的区间/行数与改动效果属于结果层, 见 {@link module:utils/toolEffect}。
 *
 * @param {string} name    后端工具名
 * @param {string} argsRaw 工具参数（JSON 字符串或原始文本）
 * @return {{label: string, target: string, icon: string[]}}
 *         label=动作短语，target=行内摘要，icon=svg path 数组
 */
export function describeTool(name, argsRaw) {
  const raw = name || 'tool'
  const meta = TOOL_META[raw]
  const parsed = parseArgs(argsRaw)
  const args = meta && parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : null
  let target = ''
  if (args) {
    const paths = Array.isArray(args.paths) ? args.paths.filter(Boolean) : null
    if (raw === 'workspace_read' && paths && paths.length) {
      // 批量读：每个文件读的区间各不相同，给一个区间只会误导；说清"读了几个"更有用
      target = paths.length > 1
        ? shortenPath(String(paths[0]), PATH_TAIL) + ' 等 ' + paths.length + ' 个'
        : shortenPath(String(paths[0]), PATH_TAIL)
    } else {
      target = describeTarget(raw, args)
    }
  }
  // MCP 工具名形如 mcp__server__tool：原名太长且带分隔符，只留最后一段更像个动作
  // present_files 的 remove 动作是撤回声明，不能仍显示"已交付"
  const label = meta
    ? (raw === 'present_files' && isRemoveCall(args) ? '已移除' : meta.label)
    : (raw.startsWith('mcp__') ? '调用 ' + raw.split('__').pop() : raw)
  const iconKey = meta ? meta.icon : 'tool'
  return { label, target, icon: ICON_PATHS[iconKey] || ICON_PATHS.tool }
}

/**
 * 行内摘要：检索类拼「范围 | 关键词」，路径类保留尾部，其余尾部截断。
 *
 * <p>范围取 {@code path} 优先、{@code glob} 其次：模型限定范围时通常给 path，
 * 只按文件名过滤时才给 glob，两者都给时 path 更具体。
 */
function describeTarget(raw, args) {
  const keys = TOOL_META[raw].target || []
  const value = firstValue(args, keys)
  if (!value) return ''
  if (SCOPED_TOOLS.has(raw)) {
    const scope = shortenPath(firstValue(args, ['path', 'glob']), SCOPE_TAIL)
    const query = clipTail(value, QUERY_MAX)
    return scope ? scope + ' | ' + query : query
  }
  const isPath = keys.includes('path') || keys.includes('file_path')
  return isPath ? shortenPath(value, PATH_TAIL) : clipTail(value, TARGET_MAX)
}

/** 命令被拒绝时工具返回的文案前缀（见 AbstractWorkspaceTool#run） */
const EXEC_REJECT_PREFIX = '操作失败:'

/**
 * 命令工具的结果摘要，用于 ThinkingTrace 的行内小标（如 `exit 0` / `超时` / `已拒绝`）。
 *
 * <p>为什么单独解析结果文本而不是让后端多下发一个字段：工具结果本来就是模型读的那段文字，
 * 前端再解析一遍属于"同一事实两个来源"；但这里的解析只用于展示，解析不出就返回 null ——
 * 不会因为后端换了措辞就把界面弄坏，最差只是少一个小标。
 *
 * @param {string} name   工具名
 * @param {string} result 工具结果原文
 * @return {{text: string, ok: boolean}|null}
 */
export function execBadge(name, result) {
  if (name !== 'workspace_exec' || !result) return null
  const text = String(result)
  const exit = /退出码:\s*(-?\d+)/.exec(text)
  if (exit) return { text: 'exit ' + exit[1], ok: exit[1] === '0' }
  if (text.includes('状态: 超时')) return { text: '超时', ok: false }
  if (text.startsWith(EXEC_REJECT_PREFIX)) return { text: '已拒绝', ok: false }
  return null
}

/** 工具调用项 → 时间线里的工具段落(历史消息只有"已完成"这一种状态, 结果由后端回填) */
function toToolSegment(t) {
  return {
    kind: 'tool',
    name: t?.name,
    id: t?.id,
    args: t?.arguments,
    result: t?.result || '',
    status: 'done',
    opId: t?.opId || ''
  }
}

/**
 * 子任务 task → 思考流里的轻量标识（不是可展开的工具步骤）。
 *
 * <p>子任务的完整过程在输入框上方「子任务」面板 / 只读详情里；思考流只留一行
 * 「子任务 · 短标题」，让用户知道这一轮思考中途派发过子任务，又不把工具往返铺进时间线。
 */
function toSubtaskSegment(t) {
  return {
    kind: 'subtask',
    id: t?.id || '',
    description: taskDescription(t?.arguments),
    status: isSubagentFailure(t?.result) ? 'failed' : 'done'
  }
}

function invocationSegment(t) {
  return t?.name === 'task' ? toSubtaskSegment(t) : toToolSegment(t)
}

/**
 * 历史消息 → 思考流时间线。
 *
 * <p>优先用后端落库的 {@code trace}：它是「这段思考有多少字符」+「接着调了哪个工具」的有序列表，
 * 配合 {@code reasoningContent} 的累加偏移，就能把一大段拼接起来的思考切回
 * "想了 → 做了 → 又想了"的真实顺序（落库原因见 Message.trace）。
 *
 * <p>老消息没有 {@code trace}（升级前保存的）：退回"整段思考 + 全部工具"——
 * 那份顺序信息本来就没存，编不出来，只能这样。
 *
 * @param {object} msg 后端返回的消息 DTO
 * @return {Array} 可直接喂给 ThinkingTrace 的 segments
 */
export function buildTraceSegments(msg) {
  if (!msg) return []
  // task 子任务不在时间线里展开：只收成一行轻量标识，完整过程看上方「子任务」面板 / 只读详情
  const invocations = Array.isArray(msg.toolInvocations)
    ? msg.toolInvocations.filter(Boolean)
    : []
  const reasoning = msg.reasoningContent || ''
  const steps = Array.isArray(msg.trace) ? msg.trace : []

  if (!steps.length) {
    const segs = reasoning ? [{ kind: 'reason', text: reasoning }] : []
    invocations.forEach(t => segs.push(invocationSegment(t)))
    return segs
  }

  const segs = []
  const used = new Set()
  let offset = 0
  for (const step of steps) {
    if (!step) continue
    if (step.t === 'reason') {
      const n = Number(step.n) || 0
      const text = reasoning.slice(offset, offset + n)
      offset += n
      if (text) segs.push({ kind: 'reason', text })
    } else if (step.t === 'tool') {
      // 按 id 找对应的调用；找不到就跳过（宁可少一行，也不张冠李戴到别的工具上）
      const idx = invocations.findIndex((t, i) => !used.has(i) && t?.id && t.id === step.id)
      if (idx < 0) continue
      used.add(idx)
      segs.push(invocationSegment(invocations[idx]))
    }
  }
  // 兜底 1: 时间线没引用到的调用（id 缺失或配对失败）补在末尾，至少不丢信息
  invocations.forEach((t, i) => { if (!used.has(i)) segs.push(invocationSegment(t)) })
  // 兜底 2: 切片没覆盖完的思考尾段（截断/改写过）补一段，避免文字凭空消失
  if (offset < reasoning.length) segs.push({ kind: 'reason', text: reasoning.slice(offset) })
  return segs
}
