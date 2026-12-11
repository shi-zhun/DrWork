/**
 * 全站交互层（2026-12 统一到全部主题：颜色一律走 --dcdr-* 令牌，
 * 深/浅两套主题共用同一套动效手感，浅色档的白 pill 等差异只在 theme.css 里覆盖）。
 *
 * 两部分：
 *  1. 指针类（触屏与 reduced-motion 不启用）：卡片聚光灯坐标写入、[data-tilt] 弹簧倾斜、
 *     .dcdr-magnetic 磁吸、光标氛围光 + 点击涟漪 + [data-cursor] 标签；
 *  2. 页签滑块（全设备启用，reduced-motion 时只是无过渡直接就位）：
 *     - EP 页签：自动给每个 .el-tabs__nav 挂滑块指示器（card 型页签跳过）；
 *     - [data-seg] 分段组：容器加该属性即获得滑块（data-seg="bar" 为下划线式），
 *       活跃子项认 .is-active / .active。
 * 全部用事件委托 + MutationObserver 发现新挂载的页签，单个 rAF 推进弹簧表，
 * 不给业务组件绑监听、不依赖 Vue 生命周期（HubShell 有自己的组件内滑块，不走这里）。
 */

const SPOT_SELECTOR = '.dcdr-spot'
const TILT_SELECTOR = '[data-tilt]'
const MAGNETIC_SELECTOR = '.dcdr-magnetic'
const LABEL_SELECTOR = '[data-cursor]'
const GLOW_SIZE = 560
function prefersReducedMotion() {
  try {
    return window.matchMedia('(prefers-reduced-motion: reduce)').matches
  } catch {
    return false
  }
}

function finePointer() {
  try {
    return window.matchMedia('(pointer: fine)').matches
  } catch {
    return false
  }
}

function clamp(v, min, max) {
  return Math.min(max, Math.max(min, v))
}

/* ================= 页签滑块系统（全主题、全设备） ================= */

const sliderSystems = new Map()

function sliderItem(container, kind) {
  if (kind === 'ep') return container.querySelector('.el-tabs__item.is-active')
  return container.querySelector(':scope > .is-active') || container.querySelector(':scope > .active')
}

function placeSlider(rec) {
  const { container, indicator, kind } = rec
  const item = sliderItem(container, kind)
  if (!item) {
    indicator.style.opacity = '0'
    rec.lastKey = ''
    return
  }
  let x = item.offsetLeft
  let y = item.offsetTop
  let w = item.offsetWidth
  let h = item.offsetHeight
  if (kind === 'seg' && container.dataset.seg === 'bar') {
    y += h - 2
    h = 2
  }
  const key = `${x}|${y}|${w}|${h}`
  if (key === rec.lastKey) return
  rec.lastKey = key
  if (!rec.placed) {
    // 首帧直接就位不播动画：关过渡写入，强制回流后恢复
    rec.placed = true
    indicator.style.transition = 'none'
    indicator.style.width = `${w}px`
    indicator.style.height = `${h}px`
    indicator.style.transform = `translate(${x}px, ${y}px)`
    indicator.style.opacity = '1'
    void indicator.offsetWidth
    indicator.style.transition = ''
    return
  }
  indicator.style.width = `${w}px`
  indicator.style.height = `${h}px`
  indicator.style.transform = `translate(${x}px, ${y}px)`
  indicator.style.opacity = '1'
}

function registerSlider(container, kind) {
  if (!container || sliderSystems.has(container) || !container.isConnected) return
  if (kind === 'ep') {
    // card / border-card 型页签有自己的边框体系，滑块 pill 会与之打架，跳过
    if (container.closest('.el-tabs--card, .el-tabs--border-card')) return
    if (!container.querySelector('.el-tabs__item')) return
  }
  // 收编已有指示器并删掉多余的：模块曾重复初始化时同一容器会被挂两个指示器
  // （叠在一起看不出、切换时只有一个动，另一个留在原页签 → 两页签同时亮）。
  // 全局单例标记（见 initUiFx）已防再重复初始化，这里是第二道保险。
  const indicatorClass = kind === 'ep' ? 'ste-indicator' : 'seg-indicator'
  const existing = container.querySelectorAll(`:scope > .${indicatorClass}`)
  let indicator = existing[0] || null
  existing.forEach((el, i) => {
    if (i > 0) el.remove()
  })
  if (!indicator) {
    indicator = document.createElement('span')
    indicator.className = indicatorClass
    indicator.setAttribute('aria-hidden', 'true')
    container.prepend(indicator)
  }

  const rec = { container, indicator, kind, placed: false, lastKey: '' }
  rec.observer = new MutationObserver((mutations) => {
    // 自己写 indicator 样式会触发本观察者的属性回调：只认指示器以外的变化就够了
    for (const m of mutations) {
      if (m.target === indicator) continue
      placeSlider(rec)
      break
    }
  })
  rec.observer.observe(container, { attributes: true, subtree: true, childList: true })
  if (typeof ResizeObserver !== 'undefined') {
    rec.resizeObserver = new ResizeObserver(() => placeSlider(rec))
    rec.resizeObserver.observe(container)
  }
  sliderSystems.set(container, rec)
  placeSlider(rec)
}

function unregisterSlider(container) {
  const rec = sliderSystems.get(container)
  if (!rec) return
  rec.observer?.disconnect()
  rec.resizeObserver?.disconnect()
  sliderSystems.delete(container)
}

function scanSliders(root) {
  if (!root || typeof root.querySelectorAll !== 'function') return
  root.querySelectorAll('.el-tabs__nav').forEach((nav) => registerSlider(nav, 'ep'))
  root.querySelectorAll('[data-seg]').forEach((el) => registerSlider(el, 'seg'))
}

function initSliderSystems() {
  scanSliders(document)
  if (document.fonts?.ready) {
    document.fonts.ready.then(() => sliderSystems.forEach((rec) => placeSlider(rec))).catch(() => {})
  }
  window.addEventListener('resize', () => sliderSystems.forEach((rec) => placeSlider(rec)), { passive: true })

  const bodyObserver = new MutationObserver((mutations) => {
    for (const m of mutations) {
      m.addedNodes.forEach((node) => {
        if (node.nodeType !== 1) return
        if (node.matches?.('.el-tabs__nav')) registerSlider(node, 'ep')
        if (node.matches?.('[data-seg]')) registerSlider(node, 'seg')
        scanSliders(node)
      })
      m.removedNodes.forEach((node) => {
        if (node.nodeType !== 1) return
        for (const container of [...sliderSystems.keys()]) {
          if (container === node || node.contains?.(container)) unregisterSlider(container)
        }
      })
    }
  })
  bodyObserver.observe(document.body, { childList: true, subtree: true })
}

/* ================= 指针类交互（精细指针 + 非减动效才启用） ================= */

let pointerInited = false

function initPointerFx() {
  if (pointerInited || !finePointer() || prefersReducedMotion() || !document.body) return
  pointerInited = true

  // 氛围层 DOM：样式在 theme.css 的交互段（元素存在本身即代表已启用）。
  // 已存在则收编不重建（防模块重复初始化时叠出两团光晕/两个标签）
  let glow = document.querySelector('.dcdr-cursor-glow')
  let tag = document.querySelector('.dcdr-cursor-tag')
  if (!glow) {
    glow = document.createElement('div')
    glow.className = 'dcdr-cursor-glow'
    glow.setAttribute('aria-hidden', 'true')
  }
  if (!tag) {
    tag = document.createElement('div')
    tag.className = 'dcdr-cursor-tag'
    tag.setAttribute('aria-hidden', 'true')
    tag.appendChild(document.createElement('span'))
  }
  document.querySelectorAll('.dcdr-cursor-glow, .dcdr-cursor-tag').forEach((el) => {
    if (el !== glow && el !== tag) el.remove()
  })
  document.body.append(glow, tag)
  const tagText = tag.querySelector('span') || tag.appendChild(document.createElement('span'))

  let mx = window.innerWidth / 2
  let my = window.innerHeight / 2
  let gx = mx
  let gy = my
  let tx = mx
  let ty = my
  let visible = false

  /** 弹簧状态表：el -> {x,y,vx,vy,tx,ty}，tilt 的 x/y 是角度、magnetic 是像素位移 */
  const tiltSprings = new Map()
  const magneticSprings = new Map()
  let tiltTarget = null
  let magneticTarget = null

  function springOf(map, el) {
    let s = map.get(el)
    if (!s) {
      s = { x: 0, y: 0, vx: 0, vy: 0, tx: 0, ty: 0 }
      map.set(el, s)
    }
    return s
  }

  function stepSpring(s, stiffness, damping) {
    s.vx += (s.tx - s.x) * stiffness
    s.vx *= damping
    s.x += s.vx
    s.vy += (s.ty - s.y) * stiffness
    s.vy *= damping
    s.y += s.vy
  }

  window.addEventListener('pointermove', (e) => {
    mx = e.clientX
    my = e.clientY
    if (!visible) {
      visible = true
      gx = mx
      gy = my
      tx = mx
      ty = my
      document.body.classList.add('dcdr-cursor-visible')
    }

    const target = e.target?.closest?.(SPOT_SELECTOR)
    if (target) {
      const r = target.getBoundingClientRect()
      if (r.width > 0 && r.height > 0) {
        target.style.setProperty('--dcdr-sx', `${(((e.clientX - r.left) / r.width) * 100).toFixed(1)}%`)
        target.style.setProperty('--dcdr-sy', `${(((e.clientY - r.top) / r.height) * 100).toFixed(1)}%`)
      }
    }

    const tiltEl = e.target?.closest?.(TILT_SELECTOR)
    if (tiltEl !== tiltTarget) {
      if (tiltTarget) {
        const prev = springOf(tiltSprings, tiltTarget)
        prev.tx = 0
        prev.ty = 0
      }
      tiltTarget = tiltEl
    }
    if (tiltEl) {
      const maxDeg = parseFloat(tiltEl.dataset.tilt) || 6
      const r = tiltEl.getBoundingClientRect()
      if (r.width > 0 && r.height > 0) {
        const px = (e.clientX - r.left) / r.width
        const py = (e.clientY - r.top) / r.height
        const s = springOf(tiltSprings, tiltEl)
        s.tx = (0.5 - py) * 2 * maxDeg
        s.ty = (px - 0.5) * 2 * maxDeg
      }
    }

    const magEl = e.target?.closest?.(MAGNETIC_SELECTOR)
    if (magEl !== magneticTarget) {
      if (magneticTarget) {
        const prev = springOf(magneticSprings, magneticTarget)
        prev.tx = 0
        prev.ty = 0
      }
      magneticTarget = magEl
    }
    if (magEl) {
      const r = magEl.getBoundingClientRect()
      const dx = e.clientX - (r.left + r.width / 2)
      const dy = e.clientY - (r.top + r.height / 2)
      const s = springOf(magneticSprings, magEl)
      // 全宽按钮离中心可达两百像素，系数压小并钳制：吸住感来自跟随而非位移幅度
      s.tx = clamp(dx * 0.045, -8, 8)
      s.ty = clamp(dy * 0.045, -5, 5)
    }
  }, { passive: true })

  document.addEventListener('pointerover', (e) => {
    const labelled = e.target?.closest?.(LABEL_SELECTOR)
    if (labelled) tagText.textContent = labelled.dataset.cursor
    tag.classList.toggle('is-on', Boolean(labelled))
  }, { passive: true })

  document.addEventListener('pointerleave', () => {
    visible = false
    document.body.classList.remove('dcdr-cursor-visible')
  })

  // 点击涟漪：原地扩散一次即消失，不留任何常驻形状
  window.addEventListener('pointerdown', (e) => {
    const ripple = document.createElement('span')
    ripple.className = 'dcdr-cursor-ripple'
    ripple.setAttribute('aria-hidden', 'true')
    ripple.style.left = `${e.clientX}px`
    ripple.style.top = `${e.clientY}px`
    document.body.appendChild(ripple)
    window.setTimeout(() => ripple.remove(), 700)
  }, { passive: true })

  // 单循环：光晕重滞后（像光在水里漫）、标签轻滞后（贴身）、弹簧表推进
  function tick() {
    if (visible) {
      gx += (mx - gx) * 0.07
      gy += (my - gy) * 0.07
      tx += (mx - tx) * 0.38
      ty += (my - ty) * 0.38
      glow.style.transform = `translate(${gx - GLOW_SIZE / 2}px, ${gy - GLOW_SIZE / 2}px)`
      tag.style.transform = `translate(${tx + 16}px, ${ty + 16}px)`
    }
    for (const [el, s] of tiltSprings) {
      // 组件可能已被 Vue 卸载：脱离文档的直接丢弃，别再写样式
      if (!el.isConnected) {
        tiltSprings.delete(el)
        continue
      }
      stepSpring(s, 0.11, 0.8)
      el.style.transform = `perspective(900px) rotateX(${s.x.toFixed(3)}deg) rotateY(${s.y.toFixed(3)}deg)`
      if (s.tx === 0 && s.ty === 0 && Math.abs(s.x) < 0.02 && Math.abs(s.y) < 0.02) {
        el.style.transform = ''
        tiltSprings.delete(el)
      }
    }
    for (const [el, s] of magneticSprings) {
      if (!el.isConnected) {
        magneticSprings.delete(el)
        continue
      }
      stepSpring(s, 0.16, 0.72)
      el.style.setProperty('--dcdr-mx', `${s.x.toFixed(2)}px`)
      el.style.setProperty('--dcdr-my', `${s.y.toFixed(2)}px`)
      if (s.tx === 0 && s.ty === 0 && Math.abs(s.x) < 0.05 && Math.abs(s.y) < 0.05) {
        el.style.setProperty('--dcdr-mx', '0px')
        el.style.setProperty('--dcdr-my', '0px')
        magneticSprings.delete(el)
      }
    }
    requestAnimationFrame(tick)
  }
  requestAnimationFrame(tick)
}

const WINDOW_INIT_KEY = '__dcdrUiFxInited'

export function initUiFx() {
  // 全局单例：开发环境 HMR 会让本模块重新求值，模块级标记会重置而 window 标记不会；
  // 没有它，热更新后第二次 init 会再建一套注册表/观察者/指示器，切换页签时
  // 只有一个指示器动、另一个留在原地，两页签同时亮（2026-12 实测踩到）。
  if (window[WINDOW_INIT_KEY] || !document.body) return
  window[WINDOW_INIT_KEY] = true
  initSliderSystems()
  initPointerFx()
}
