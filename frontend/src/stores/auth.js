import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import * as authApi from '@/api/auth'

const TOKEN_KEY = 'dcdr_access_token'
const REFRESH_KEY = 'dcdr_refresh_token'
const USER_KEY = 'dcdr_user_info'

/**
 * V2.2 认证状态管理。
 * <p>
 * Token 持久化到 localStorage, 刷新页面不丢失; 用户信息同步缓存以便 UI 立即渲染。
 */
export const useAuthStore = defineStore('auth', () => {
  const accessToken = ref(localStorage.getItem(TOKEN_KEY) || '')
  const refreshToken = ref(localStorage.getItem(REFRESH_KEY) || '')
  const user = ref(JSON.parse(localStorage.getItem(USER_KEY) || 'null'))
  /* 按动作区分的加载态（null | 'login' | 'register' | 'guest'）：
     登录页三个按钮若共绑一个布尔 loading，点任意一个三个一起转圈（实测 bug）；
     loading 保留为派生布尔给其他只关心「在不在忙」的消费方 */
  const loadingAction = ref(null)
  const loading = computed(() => loadingAction.value !== null)

  const isLoggedIn = computed(() => !!accessToken.value)
  const isAdmin = computed(() => user.value?.role === 'admin')
  const username = computed(() => user.value?.username || '')

  /** 设置 Token 与用户信息(登录/注册/刷新时调用) */
  function setAuth(authResp) {
    accessToken.value = authResp.accessToken || ''
    refreshToken.value = authResp.refreshToken || ''
    user.value = authResp.user || null
    localStorage.setItem(TOKEN_KEY, accessToken.value)
    localStorage.setItem(REFRESH_KEY, refreshToken.value)
    localStorage.setItem(USER_KEY, JSON.stringify(user.value))
  }

  /** 清除本地认证状态(登出/401 时调用) */
  function clearAuth() {
    accessToken.value = ''
    refreshToken.value = ''
    user.value = null
    localStorage.removeItem(TOKEN_KEY)
    localStorage.removeItem(REFRESH_KEY)
    localStorage.removeItem(USER_KEY)
  }

  /** 注册人机验证码(不走 loading: 它只是注册表单的一个配件, 拿不到也不应让登录页转圈) */
  async function fetchCaptcha() {
    return authApi.getCaptcha()
  }

  /** 登录 */
  async function login(name, password) {
    loadingAction.value = 'login'
    try {
      const resp = await authApi.login(name, password)
      setAuth(resp)
      return resp
    } finally {
      loadingAction.value = null
    }
  }

  /** 注册(captcha 为滑块+PoW 验证结果对象, 后端关闭验证码时可不传) */
  async function register(name, password, email, captcha) {
    loadingAction.value = 'register'
    try {
      const resp = await authApi.register(name, password, email, captcha)
      setAuth(resp)
      return resp
    } finally {
      loadingAction.value = null
    }
  }

  /**
   * 游客体验: 一次点击换取短期 Token, 无需账号密码。
   * 复用 setAuth 让后续 API 走同一套 Bearer 注入逻辑；没有 refreshToken 也能正常工作
   * （Token 过期后重新点游客体验即可）。
   */
  async function guestLogin() {
    loadingAction.value = 'guest'
    try {
      const resp = await authApi.guestLogin()
      setAuth(resp)
      return resp
    } finally {
      loadingAction.value = null
    }
  }

  /** 登出: 调后端(无状态, 仅记录) + 清本地 */
  async function logout() {
    try { await authApi.logout() } catch (e) { /* 忽略 */ }
    clearAuth()
  }

  /** 拉取最新用户信息(页面初始化时校验 Token 有效性) */
  async function fetchCurrentUser() {
    if (!accessToken.value) return null
    try {
      const u = await authApi.getCurrentUser()
      user.value = u
      localStorage.setItem(USER_KEY, JSON.stringify(u))
      return u
    } catch (e) {
      // Token 失效, 清理本地状态
      clearAuth()
      return null
    }
  }

  return {
    accessToken, refreshToken, user, loading, loadingAction,
    isLoggedIn, isAdmin, username,
    setAuth, clearAuth, login, register, guestLogin, logout, fetchCurrentUser, fetchCaptcha
  }
})
