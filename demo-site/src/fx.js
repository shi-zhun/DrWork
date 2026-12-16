/**
 * 演示站交互层 —— 同源移植自产品前端的 `frontend/src/interactions/uiFx.js`，
 * 选择器、弹簧参数（tilt 0.11/0.8、magnetic 0.16/0.8、钳制值、光晕滞后 0.07）
 * 与页签滑块的 520ms 弹簧曲线与主站一致，样式在 style.css「全站交互层」段，
 * 颜色经 --dcdr-* 别名与主站令牌同源。差异只有两点：本站没有 Element Plus，
 * 故不做 EP 页签分支；页签组（.mode-switch）的活跃项同时认 aria-selected。
 * 另在 init 时给卡片/按钮补挂载点（dcdr-spot / dcdr-magnetic / data-cursor），
 * 与主站组件在模板里写挂载点等价。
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

/* 给本站静态结构补上与主站组件同名的交互挂载点（主站是模板里写 class，这里集中补） */
function decorate() {
  document.querySelectorAll('.card, .shot, .tour li, .steps li').forEach((el) => {
    el.classList.add('dcdr-spot')
  })
  // 卡片再挂轻倾斜（主站 StatCard 同款 spot+tilt，角度取 3°：内容卡比统计卡大，避免晃眼）；
  // 截图墙是按钮且自带上浮，不倾斜
  document.querySelectorAll('.card').forEach((el) => {
    el.dataset.tilt = '3'
  })
  document.querySelectorAll('.hero-actions .btn').forEach((el) => {
    el.classList.add('dcdr-magnetic')
  })
  document.querySelectorAll('.shot').forEach((el) => {
    el.dataset.cursor = '点击放大'
  })
}

/* ================= 页签滑块系统（全设备；reduced-motion 时 CSS 关过渡直接就位） ================= */

const sliderSystems = new Map()

function sliderItem(container) {
  return (
    container.querySelector(':scope > .is-active') ||
    container.querySelector(':scope > .active') ||
    container.querySelector(':scope > [aria-selected="true"]')
  )
}

function placeSlider(rec) {
  const { container, indicator } = rec
  const item = sliderItem(container)
  if (!item) {
    indicator.style.opacity = '0'
    rec.lastKey = ''
    return
  }
  const key = `${item.offsetLeft}|${item.offsetTop}|${item.offsetWidth}|${item.offsetHeight}`
  if (key === rec.lastKey) return
  rec.lastKey = key
  if (!rec.placed) {
    // 首帧直接就位不播动画：关过渡写入，强制回流后恢复（同主站）
    rec.placed = true
    indicator.style.transition = 'none'
    indicator.style.width = `${item.offsetWidth}px`
    indicator.style.height = `${item.offsetHeight}px`
    indicator.style.transform = `translate(${item.offsetLeft}px, ${item.offsetTop}px)`
    indicator.style.opacity = '1'
    void indicator.offsetWidth
    indicator.style.transition = ''
    return
  }
  indicator.style.width = `${item.offsetWidth}px`
  indicator.style.height = `${item.offsetHeight}px`
  indicator.style.transform = `translate(${item.offsetLeft}px, ${item.offsetTop}px)`
  indicator.style.opacity = '1'
}

function registerSlider(container) {
  if (!container || sliderSystems.has(container) || !container.isConnected) return
  const existing = container.querySelectorAll(':scope > .seg-indicator')
  let indicator = existing[0] || null
  existing.forEach((el, i) => {
    if (i > 0) el.remove()
  })
  if (!indicator) {
    indicator = document.createElement('span')
    indicator.className = 'seg-indicator'
    indicator.setAttribute('aria-hidden', 'true')
    container.prepend(indicator)
  }

  const rec = { container, indicator, placed: false, lastKey: '' }
  rec.observer = new MutationObserver((mutations) => {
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
  root.querySelectorAll('[data-seg]').forEach((el) => registerSlider(el))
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
        if (node.matches?.('[data-seg]')) registerSlider(node)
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

/* ================= 指针类交互（精细指针 + 非减动效才启用；逻辑同主站 uiFx） ================= */

let pointerInited = false

function initPointerFx() {
  if (pointerInited || !finePointer() || prefersReducedMotion() || !document.body) return
  pointerInited = true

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
      // 全宽按钮离中心可达两百像素，系数压小并钳制（同主站）
      const s = springOf(magneticSprings, magEl)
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

  window.addEventListener('pointerdown', (e) => {
    const ripple = document.createElement('span')
    ripple.className = 'dcdr-cursor-ripple'
    ripple.setAttribute('aria-hidden', 'true')
    ripple.style.left = `${e.clientX}px`
    ripple.style.top = `${e.clientY}px`
    document.body.appendChild(ripple)
    window.setTimeout(() => ripple.remove(), 700)
  }, { passive: true })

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

const WINDOW_INIT_KEY = '__dcdrDemoFxInited'

export function initUiFx() {
  if (window[WINDOW_INIT_KEY] || !document.body) return
  window[WINDOW_INIT_KEY] = true
  decorate()
  initSliderSystems()
  initPointerFx()
}
