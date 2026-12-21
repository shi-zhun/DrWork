/**
 * 创作页「比例」选项与像素尺寸的通用映射。
 *
 * <p>为什么需要这一层：图片模型分两种协议 ——
 * <ul>
 *   <li>AMD（oneclickamd）按语义比例工作，提交 {@code aspectRatio}（1:1 / 16:9 / …）；</li>
 *   <li>qwen / zhipu / 自定义模型按像素工作，提交 {@code size}（1024x1024 等）。</li>
 * </ul>
 * 让用户在 UI 上只选一次比例，由提交处按模型协议分流：AMD 传比例本身，其余查本表折算成像素。
 * 这样两类模型的控件体验一致，不必各写一套选项。
 *
 * <p>选项清单与折算值是唯一真值源：卡片 UI、提交分流、历史参数回填都读这里，改一处全生效。
 */

/**
 * 比例选项。{@code shape} 供 CSS 画长宽比图标（square / landscape / portrait / wide）。
 * label 用比例本身，用户一眼能认；hint 补一句横竖语义，避免 16:9 与 9:16 看反。
 */
export const ASPECT_OPTIONS = [
  { value: '1:1', label: '1:1', hint: '方形', shape: 'square', size: '1024x1024' },
  { value: '4:3', label: '4:3', hint: '横版', shape: 'landscape', size: '1024x768' },
  { value: '3:4', label: '3:4', hint: '竖版', shape: 'portrait', size: '768x1024' },
  { value: '16:9', label: '16:9', hint: '宽屏横版', shape: 'wide', size: '1280x720' },
  { value: '9:16', label: '9:16', hint: '宽屏竖版', shape: 'tall', size: '720x1280' },
  { value: '21:9', label: '21:9', hint: '超宽', shape: 'ultra-wide', size: '1344x576' }
]

const BY_VALUE = new Map(ASPECT_OPTIONS.map((o) => [o.value, o]))

/** 比例 → 像素尺寸串（qwen 等按像素的协议用）；未知比例回退到 1:1 */
export function aspectToSize(value) {
  return BY_VALUE.get(value)?.size || ASPECT_OPTIONS[0].size
}

/** 是否是可识别的比例值 */
export function isKnownAspect(value) {
  return BY_VALUE.has(value)
}

/**
 * 像素尺寸串 → 最接近的比例（回填历史记录用）。
 *
 * <p>老记录只存了 {@code size}、没有 aspectRatio，套用参数时要能反推出比例让卡片高亮。
 * 按宽高比数值取最接近的一项 —— 不要求精确相等（各厂商的像素档位本就不是标准比例，
 * 如 2688x1536≈1.75 归到 16:9），否则老记录永远高亮不了。
 */
export function sizeToAspect(size) {
  if (!size || typeof size !== 'string') return null
  const m = size.match(/^(\d+)\s*[x×*]\s*(\d+)$/i)
  if (!m) return null
  const ratio = Number(m[1]) / Number(m[2])
  if (!Number.isFinite(ratio) || ratio <= 0) return null
  let best = null
  let bestDiff = Infinity
  for (const o of ASPECT_OPTIONS) {
    const [w, h] = o.value.split(':').map(Number)
    const diff = Math.abs(Math.log(ratio / (w / h)))
    if (diff < bestDiff) {
      bestDiff = diff
      best = o.value
    }
  }
  return best
}

/** 取比例选项的形状类名（供 CSS 画图标）；未知值回退方形 */
export function aspectShape(value) {
  return BY_VALUE.get(value)?.shape || 'square'
}
