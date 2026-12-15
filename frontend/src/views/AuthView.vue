<template>
  <div class="auth-container">
    <!-- 液态光影铺底（全主题：着色器内按 dark prop 混亮/暗配色） -->
    <FluidCanvas class="auth-fluid" :dark="isDarkTheme" />
    <div class="auth-card">
      <div class="auth-header">
        <img :src="logoUrl" class="auth-logo" alt="DrWork" />
        <div>
          <h2 class="auth-title">DrWork</h2>
          <p class="auth-subtitle">一人公司多模态 AI 助手工作台</p>
        </div>
      </div>

      <el-tabs v-model="activeTab" class="auth-tabs" stretch>
        <el-tab-pane label="登录" name="login">
          <el-form ref="loginFormRef" :model="loginForm" :rules="loginRules" label-position="top" @submit.prevent="handleLogin">
            <el-form-item label="用户名" prop="username">
              <el-input v-model="loginForm.username" placeholder="请输入用户名" :prefix-icon="User" size="large" />
            </el-form-item>
            <el-form-item label="密码" prop="password">
              <el-input v-model="loginForm.password" type="password" placeholder="请输入密码"
                        :prefix-icon="Lock" size="large" show-password @keyup.enter="handleLogin" />
            </el-form-item>
            <el-button type="primary" size="large" class="auth-submit dcdr-magnetic" :loading="busyAction === 'login'" :disabled="!!busyAction && busyAction !== 'login'" @click="handleLogin">
              登录
            </el-button>
          </el-form>
        </el-tab-pane>

        <el-tab-pane label="注册" name="register">
          <el-form ref="registerFormRef" :model="registerForm" :rules="registerRules" label-position="top" @submit.prevent="handleRegister">
            <el-form-item label="用户名" prop="username">
              <el-input v-model="registerForm.username" placeholder="3-64 位字母/数字/下划线" :prefix-icon="User" size="large" />
            </el-form-item>
            <el-form-item label="密码" prop="password">
              <el-input v-model="registerForm.password" type="password" placeholder="8 位以上, 含大小写与数字"
                        :prefix-icon="Lock" size="large" show-password />
            </el-form-item>
            <el-form-item label="邮箱(可选)" prop="email">
              <el-input v-model="registerForm.email" placeholder="example@domain.com" :prefix-icon="Message" size="large" />
            </el-form-item>
            <el-form-item v-if="captchaEnabled" label="人机验证">
              <div class="slider-captcha">
                <div class="slider-bg" ref="bgRef">
                  <img v-if="captcha.backgroundImage" :src="captcha.backgroundImage" alt="滑块验证码背景" draggable="false" />
                  <img v-if="captcha.pieceImage" class="slider-piece" :src="captcha.pieceImage" alt=""
                       draggable="false" :style="pieceStyle" />
                  <button v-if="!captcha.backgroundImage" type="button" class="slider-load" @click="refreshCaptcha">
                    点击获取验证码
                  </button>
                </div>
                <div class="slider-track" ref="trackRef"
                     @pointerdown="startDrag" @pointermove="moveDrag" @pointerup="endDrag" @pointercancel="endDrag">
                  <div class="slider-fill" :style="{ width: fillWidth }" />
                  <div class="slider-handle" :style="{ left: handleLeft }">
                    <el-icon><DArrowRight /></el-icon>
                  </div>
                  <span class="slider-tip">{{ sliderTip }}</span>
                </div>
              </div>
            </el-form-item>
            <el-button type="primary" size="large" class="auth-submit dcdr-magnetic" :loading="busyAction === 'register'" :disabled="!!busyAction && busyAction !== 'register'" @click="handleRegister">
              注册
            </el-button>
            <p class="auth-tip">首位注册用户自动成为管理员</p>
          </el-form>
        </el-tab-pane>
      </el-tabs>

      <div class="guest-entry">
        <div class="guest-divider"><span>或</span></div>
        <el-button size="large" class="guest-button" :loading="busyAction === 'guest'" :disabled="!!busyAction && busyAction !== 'guest'" @click="handleGuest">
          游客体验（无需注册）
        </el-button>
        <p class="auth-tip">体验账号仅开放只读空间，额度用尽后次日重置</p>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, computed, nextTick, onMounted, onUnmounted } from 'vue'
import { User, Lock, Message, DArrowRight } from '@element-plus/icons-vue'
import { solvePow } from '@/utils/pow'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'
import { extractMessage } from '@/api/http'
import logoUrl from '@/assets/dcdr-logo.png'
import FluidCanvas from '@/components/FluidCanvas.vue'

const authStore = useAuthStore()
const themeStore = useThemeStore()
// 流体底全主题挂载，亮/暗由 prop 切换（着色器内混合，不卸载不重建 GL）
const isDarkTheme = computed(() => themeStore.resolved === 'dark')
// 三个入口各转各的圈（store 按动作记 loadingAction），其余按钮忙时禁用防连点
const busyAction = computed(() => authStore.loadingAction)
const emit = defineEmits(['success'])

const activeTab = ref('login')
const loginFormRef = ref()
const registerFormRef = ref()

const loginForm = reactive({ username: '', password: '' })
const registerForm = reactive({ username: '', password: '', email: '' })

// 滑块验证码状态: 默认按启用展示; 后端返回 enabled=false(部署方关掉)时隐藏整行
// verified 是松手时定格的提交快照(id/落点/轨迹/PoW 解), 注册接口只认这份快照, 不认之后再挪动的位置
const captchaEnabled = ref(true)
const captchaId = ref('')
const captcha = reactive({
  backgroundImage: '', pieceImage: '', width: 320, height: 160,
  pieceSize: 44, pieceY: 0, powPrefix: '', powDifficulty: 4
})
const sliderX = ref(0) // 原图坐标
const verified = ref(null)
const powBusy = ref(false)
const powTries = ref(0)
const trackRef = ref(null)
const trackWidth = ref(320)
let dragging = false
let dragStartClientX = 0
let dragStartSliderX = 0
let dragStartAt = 0
let dragPoints = []

const displayScale = computed(() => trackWidth.value / captcha.width)
const pieceStyle = computed(() => ({
  left: `${sliderX.value * displayScale.value}px`,
  top: `${captcha.pieceY * displayScale.value}px`,
  width: `${captcha.pieceSize * displayScale.value}px`
}))
const handleLeft = computed(() => `${sliderX.value * displayScale.value}px`)
const fillWidth = computed(() => `${handleLeft.value}`)
const sliderTip = computed(() => {
  if (verified.value) return '验证通过'
  if (powBusy.value) return `计算验证中…已试 ${powTries.value} 次`
  return captchaId.value ? '拖动滑块对准缺口' : '点击上方获取验证码'
})

function measureTrack() {
  if (trackRef.value) trackWidth.value = trackRef.value.clientWidth || 320
}

async function refreshCaptcha() {
  verified.value = null
  sliderX.value = 0
  dragPoints = []
  dragging = false
  powBusy.value = false
  try {
    const resp = await authStore.fetchCaptcha()
    captchaEnabled.value = resp.enabled !== false
    captchaId.value = resp.captchaId || ''
    Object.assign(captcha, {
      backgroundImage: resp.backgroundImage || '',
      pieceImage: resp.pieceImage || '',
      width: resp.width || 320,
      height: resp.height || 160,
      pieceSize: resp.pieceSize || 44,
      pieceY: resp.pieceY || 0,
      powPrefix: resp.powPrefix || '',
      powDifficulty: resp.powDifficulty ?? 4
    })
  } catch {
    // 拿不到验证码就让用户点背景位重试, 不弹错误打断填表
    captchaId.value = ''
    captcha.backgroundImage = ''
    captcha.pieceImage = ''
  }
  await nextTick()
  measureTrack()
}
onMounted(async () => {
  await refreshCaptcha()
  window.addEventListener('resize', measureTrack)
})
onUnmounted(() => window.removeEventListener('resize', measureTrack))

function startDrag(e) {
  if (!captchaEnabled.value || verified.value || powBusy.value || !captchaId.value) return
  dragging = true
  dragStartAt = performance.now()
  dragStartClientX = e.clientX
  dragStartSliderX = sliderX.value
  dragPoints = [{ x: Math.round(sliderX.value), t: 0 }]
  trackRef.value?.setPointerCapture?.(e.pointerId)
}

function moveDrag(e) {
  if (!dragging) return
  const rect = trackRef.value.getBoundingClientRect()
  const delta = (e.clientX - dragStartClientX) * captcha.width / rect.width
  const maxX = captcha.width - captcha.pieceSize
  sliderX.value = Math.min(maxX, Math.max(0, dragStartSliderX + delta))
  const t = Math.round(performance.now() - dragStartAt)
  const last = dragPoints[dragPoints.length - 1]
  if (!last || t - last.t >= 16) dragPoints.push({ x: Math.round(sliderX.value), t })
}

async function endDrag() {
  if (!dragging) return
  dragging = false
  const durationMs = Math.round(performance.now() - dragStartAt)
  if (sliderX.value < 8) { // 只是点了一下轨道, 不算尝试, 复位即可
    sliderX.value = 0
    dragPoints = []
    return
  }
  dragPoints.push({ x: Math.round(sliderX.value), t: durationMs })
  powBusy.value = true
  powTries.value = 0
  try {
    const powNonce = await solvePow(captcha.powPrefix, captcha.powDifficulty,
      tries => { powTries.value = tries })
    verified.value = {
      captchaId: captchaId.value,
      sliderX: Math.round(sliderX.value),
      powNonce,
      durationMs,
      points: dragPoints
    }
  } catch {
    verified.value = null
  } finally {
    powBusy.value = false
  }
}

const loginRules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

const registerRules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { min: 3, max: 64, message: '长度 3-64 字符', trigger: 'blur' },
    { pattern: /^[a-zA-Z0-9_]+$/, message: '仅字母/数字/下划线', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 8, max: 64, message: '8 位以上', trigger: 'blur' }
  ],
  email: [{ type: 'email', message: '邮箱格式不正确', trigger: 'blur' }]
  // 滑块验证不在表单规则里: 它没有可绑定的输入值, 完成与否在 handleRegister 里查 verified 快照
}

async function handleLogin() {
  if (!loginFormRef.value) return
  await loginFormRef.value.validate(async (valid) => {
    if (!valid) return
    try {
      await authStore.login(loginForm.username, loginForm.password)
      ElMessage.success(`欢迎回来, ${authStore.username}`)
      emit('success')
    } catch (e) {
      ElMessage.error(extractMessage(e) || '登录失败')
    }
  })
}

async function handleRegister() {
  if (!registerFormRef.value) return
  await registerFormRef.value.validate(async (valid) => {
    if (!valid) return
    if (captchaEnabled.value && !verified.value) {
      ElMessage.warning('请先拖动滑块完成人机验证')
      return
    }
    try {
      await authStore.register(registerForm.username, registerForm.password, registerForm.email || undefined,
        verified.value || undefined)
      ElMessage.success('注册成功, 已自动登录')
      emit('success')
    } catch (e) {
      ElMessage.error(extractMessage(e) || '注册失败')
      // 验证码用过即失效: 失败后旧题已不能再试, 立刻换一道
      refreshCaptcha()
    }
  })
}

async function handleGuest() {
  try {
    await authStore.guestLogin()
    ElMessage.success('已进入体验模式')
    emit('success')
  } catch (e) {
    ElMessage.error(extractMessage(e) || '游客模式未启用')
  }
}
</script>

<style scoped>
.auth-container {
  position: relative;
  overflow: hidden;
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background:
    radial-gradient(1100px 720px at 22% -12%, rgba(46, 167, 255, 0.22), transparent 62%),
    radial-gradient(900px 640px at 92% 112%, rgba(147, 129, 255, 0.18), transparent 62%),
    var(--dcdr-bg);
  padding: 20px;
}
.auth-fluid {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
}
.auth-card {
  position: relative;
  z-index: 1;
  background: var(--dcdr-surface);
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  padding: 36px 40px;
  width: 100%;
  max-width: 420px;
  box-shadow: var(--dcdr-shadow-pop);
}
.auth-header { display: flex; align-items: center; gap: 14px; margin-bottom: 28px; }
.auth-logo { width: 48px; height: 48px; border-radius: 12px; object-fit: cover; }
.auth-title { font-size: var(--dcdr-fs-4xl); font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-text-1); margin: 0; }
.auth-subtitle { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); margin: 4px 0 0; }
.auth-tabs :deep(.el-tabs__header) { margin-bottom: 20px; }
.auth-submit { width: 100%; margin-top: 8px; }
.auth-tip { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); text-align: center; margin: 12px 0 0; }
.guest-entry { margin-top: 20px; }
.guest-divider {
  display: flex;
  align-items: center;
  gap: 12px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  margin-bottom: 16px;
}
.guest-divider::before, .guest-divider::after {
  content: '';
  flex: 1;
  height: 1px;
  background: var(--dcdr-border);
}
.guest-button { width: 100%; }
.slider-captcha { width: 320px; max-width: 100%; user-select: none; }
.slider-bg {
  position: relative; width: 100%; overflow: hidden; min-height: 88px;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
}
.slider-bg > img:first-child { display: block; width: 100%; height: auto; }
.slider-piece { position: absolute; cursor: grab; filter: drop-shadow(0 2px 6px rgb(0 0 0 / 45%)); }
.slider-load {
  position: absolute; inset: 0; width: 100%; border: none; background: transparent;
  color: var(--dcdr-text-3); font-size: var(--dcdr-fs-sm); cursor: pointer;
}
.slider-track {
  position: relative; height: 44px; margin-top: 10px; overflow: hidden;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-faint); touch-action: none; cursor: pointer;
}
.slider-fill {
  position: absolute; top: 0; bottom: 0; left: 0;
  background: linear-gradient(90deg, rgb(46 167 255 / 25%), rgb(147 129 255 / 25%));
}
.slider-handle {
  position: absolute; top: 0; z-index: 1; width: 44px; height: 100%;
  display: flex; align-items: center; justify-content: center;
  background: var(--dcdr-surface); border: 1px solid var(--dcdr-border-strong);
  border-radius: var(--dcdr-radius-pill); box-shadow: var(--dcdr-shadow-card);
  color: var(--dcdr-accent); cursor: grab;
}
.slider-tip {
  position: absolute; inset: 0; display: flex; align-items: center; justify-content: center;
  padding-left: 44px; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-xs); pointer-events: none;
}
</style>
