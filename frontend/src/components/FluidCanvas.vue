<template>
  <canvas ref="canvasRef" class="fluid-canvas" aria-hidden="true"></canvas>
</template>

<script setup>
/**
 * 液态光影背景（登录页，全主题）：域扭曲 FBM 噪声的缓慢光流。
 * 同一着色器内含亮/暗两套配色由 u_dark 混合（调用方按当前主题传 dark prop），
 * 亮色在白底上透蓝、深色为深邃近黑底上的蓝紫光晕。
 * WebGL 不可用时 canvas 隐藏并回落容器既有底色；prefers-reduced-motion 只渲染静帧；
 * 组件卸载时释放 GL 上下文。
 */
import { onMounted, onUnmounted, ref } from 'vue'

const props = defineProps({
  /** 当前是否深色主题：着色器内按此混合亮/暗两套配色，切换时逐帧读 prop 即时生效 */
  dark: { type: Boolean, default: false }
})

const canvasRef = ref(null)

const VERT = `
attribute vec2 a_pos;
varying vec2 v_uv;
void main() {
  v_uv = a_pos * 0.5 + 0.5;
  gl_Position = vec4(a_pos, 0.0, 1.0);
}
`

// 亮色版：底为近白的 #fbfbfd，蓝只在高处以「混入」方式透出（在亮底上做加法只会烧成白）
const FRAG = `
precision highp float;
varying vec2 v_uv;
uniform vec2 u_res;
uniform float u_time;
uniform vec2 u_mouse;
uniform float u_dark;

float hash(vec2 p) {
  return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
}
float noise(vec2 p) {
  vec2 i = floor(p);
  vec2 f = fract(p);
  vec2 u = f * f * (3.0 - 2.0 * f);
  return mix(
    mix(hash(i), hash(i + vec2(1.0, 0.0)), u.x),
    mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), u.x),
    u.y
  );
}
float fbm(vec2 p) {
  float v = 0.0;
  float a = 0.5;
  for (int i = 0; i < 5; i++) {
    v += a * noise(p);
    p = p * 2.03 + vec2(11.3, 7.7);
    a *= 0.55;
  }
  return v;
}

void main() {
  vec2 uv = v_uv;
  uv.x *= u_res.x / u_res.y;
  vec2 m = u_mouse;
  m.x *= u_res.x / u_res.y;

  float t = u_time * 0.04;
  vec2 p = uv * vec2(2.6, 1.9);

  vec2 q = vec2(
    fbm(p + vec2(t * 0.7, -t * 0.4)),
    fbm(p + vec2(5.2, 1.3) - vec2(t * 0.5, t * 0.3))
  );
  vec2 r = vec2(
    fbm(p + 1.9 * q + vec2(1.7 + t * 0.6, 9.2 - t * 0.4) + (m - vec2(u_res.x / u_res.y * 0.5, 0.5)) * 0.22),
    fbm(p + 1.9 * q + vec2(8.3 - t * 0.5, 2.8 + t * 0.4))
  );
  float f = fbm(p + 2.2 * r);

  float d = distance(uv, m);

  // 亮色版：在白底上「混入」蓝（做加法只会烧成白）
  vec3 colL = mix(vec3(0.984, 0.984, 0.992), vec3(0.905, 0.937, 1.0), smoothstep(0.0, 0.9, f));
  colL = mix(colL, vec3(0.62, 0.78, 1.0), pow(max(f - 0.42, 0.0), 2.2) * 0.85);
  colL = mix(colL, vec3(0.78, 0.74, 1.0), pow(max(q.x - 0.48, 0.0), 3.0) * 0.4);
  colL = mix(colL, vec3(0.75, 0.86, 1.0), exp(-d * 4.5) * 0.28);

  // 深色版：深邃近黑底，蓝紫只在高光处透出
  vec3 colD = mix(vec3(0.012, 0.012, 0.026), vec3(0.035, 0.045, 0.105), smoothstep(0.0, 0.9, f));
  colD += vec3(0.10, 0.24, 0.62) * pow(max(f - 0.42, 0.0), 2.2) * 1.35;
  colD += vec3(0.34, 0.20, 0.58) * pow(max(q.x - 0.48, 0.0), 3.0) * 0.55;
  colD += vec3(0.05, 0.30, 0.34) * pow(max(r.y - 0.55, 0.0), 3.0) * 0.34;
  colD += vec3(0.16, 0.28, 0.58) * exp(-d * 4.5) * 0.30;
  float vig = smoothstep(1.25, 0.35, distance(v_uv, vec2(0.5, 0.42)));
  colD *= mix(0.55, 1.0, vig);

  vec3 col = mix(colL, colD, u_dark);
  // 抖动消色带（亮底上色带更显眼）
  col += (hash(gl_FragCoord.xy) - 0.5) / 255.0;
  gl_FragColor = vec4(col, 1.0);
}
`

let gl = null
let raf = 0
let running = false
let mouse = [0.5, 0.55]
let mouseTarget = [0.5, 0.55]
let startAt = 0
let loseCtxExt = null
const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches

function compile(type, src) {
  const sh = gl.createShader(type)
  gl.shaderSource(sh, src)
  gl.compileShader(sh)
  if (!gl.getShaderParameter(sh, gl.COMPILE_STATUS)) {
    gl.deleteShader(sh)
    return null
  }
  return sh
}

function resize() {
  const canvas = canvasRef.value
  if (!canvas || !gl) return
  const dpr = Math.min(window.devicePixelRatio || 1, 1.5)
  const w = Math.max(1, Math.round(canvas.clientWidth * dpr))
  const h = Math.max(1, Math.round(canvas.clientHeight * dpr))
  if (canvas.width !== w || canvas.height !== h) {
    canvas.width = w
    canvas.height = h
    gl.viewport(0, 0, w, h)
  }
}

let locRes = null
let locTime = null
let locMouse = null
let locDark = null

function draw(now) {
  const canvas = canvasRef.value
  if (!canvas || !gl) return
  resize()
  mouse[0] += (mouseTarget[0] - mouse[0]) * 0.06
  mouse[1] += (mouseTarget[1] - mouse[1]) * 0.06
  gl.uniform2f(locRes, canvas.width, canvas.height)
  gl.uniform1f(locTime, (now - startAt) / 1000)
  gl.uniform2f(locMouse, mouse[0], mouse[1])
  gl.uniform1f(locDark, props.dark ? 1 : 0)
  gl.drawArrays(gl.TRIANGLES, 0, 3)
}

function frame(now) {
  if (!running) return
  draw(now)
  raf = requestAnimationFrame(frame)
}

function onPointerMove(e) {
  const canvas = canvasRef.value
  if (!canvas) return
  const r = canvas.getBoundingClientRect()
  if (r.height === 0) return
  mouseTarget = [
    Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)),
    1 - Math.min(1, Math.max(0, (e.clientY - r.top) / r.height))
  ]
}

function onVisibility() {
  if (reducedMotion) return
  if (document.hidden) {
    running = false
    cancelAnimationFrame(raf)
  } else if (!running) {
    running = true
    raf = requestAnimationFrame(frame)
  }
}

onMounted(() => {
  const canvas = canvasRef.value
  if (!canvas) return
  gl = canvas.getContext('webgl', { antialias: false, alpha: false, powerPreference: 'low-power' })
  if (!gl) {
    canvas.style.display = 'none'
    return
  }
  loseCtxExt = gl.getExtension('WEBGL_lose_context')
  const vs = compile(gl.VERTEX_SHADER, VERT)
  const fs = compile(gl.FRAGMENT_SHADER, FRAG)
  if (!vs || !fs) {
    canvas.style.display = 'none'
    return
  }
  const prog = gl.createProgram()
  gl.attachShader(prog, vs)
  gl.attachShader(prog, fs)
  gl.linkProgram(prog)
  if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) {
    canvas.style.display = 'none'
    return
  }
  gl.useProgram(prog)
  const buf = gl.createBuffer()
  gl.bindBuffer(gl.ARRAY_BUFFER, buf)
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW)
  const loc = gl.getAttribLocation(prog, 'a_pos')
  gl.enableVertexAttribArray(loc)
  gl.vertexAttribPointer(loc, 2, gl.FLOAT, false, 0, 0)
  locRes = gl.getUniformLocation(prog, 'u_res')
  locTime = gl.getUniformLocation(prog, 'u_time')
  locMouse = gl.getUniformLocation(prog, 'u_mouse')
  locDark = gl.getUniformLocation(prog, 'u_dark')

  startAt = performance.now()
  window.addEventListener('pointermove', onPointerMove, { passive: true })
  document.addEventListener('visibilitychange', onVisibility)

  if (reducedMotion) {
    // 静帧：把时间定在画面最顺的一点，只画一帧
    mouse = [0.5, 0.55]
    draw(startAt + 14000)
  } else {
    running = true
    raf = requestAnimationFrame(frame)
  }
})

onUnmounted(() => {
  running = false
  cancelAnimationFrame(raf)
  window.removeEventListener('pointermove', onPointerMove)
  document.removeEventListener('visibilitychange', onVisibility)
  if (gl && loseCtxExt) loseCtxExt.loseContext()
  gl = null
})
</script>

<style scoped>
.fluid-canvas {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  pointer-events: none;
}
</style>
