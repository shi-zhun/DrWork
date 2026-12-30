<template>
  <header class="app-header">
    <div class="brand">
      <img class="brand-mark" :src="logoUrl" alt="DrWork" />
      <span class="brand-name">DrWork</span>
      <span class="brand-ver">v{{ appVersion }}</span>
    </div>

    <!-- 全局命令入口（UI Demo）：与侧栏「搜索会话」不是一件事 ——
         侧栏搜的是会话标题，这里搜的是页面 / 动作 / 设置；面板仍是 Ctrl/⌘ + K 唤起 -->
    <button class="cmd-trigger" type="button" :aria-label="`打开命令面板（${modKey}+K）`" @click="emit('open-palette')">
      <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
        <circle cx="11" cy="11" r="6.4" stroke="currentColor" stroke-width="1.7" />
        <path d="M19.6 19.6l-3.8-3.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
      </svg>
      <span class="cmd-trigger__text">搜索命令、页面与动作</span>
      <span class="cmd-trigger__keys"><kbd>{{ modKey }}</kbd><kbd>K</kbd></span>
    </button>

    <div class="header-right">
      <!-- 联网搜索开关原先在这里, 现已收敛到对话输入区(与文生图 / 深度思考同一组) ——
           它是"这一轮带不带联网", 属于发送前的上下文选择, 不该占顶栏 -->
      <button
        class="header-icon"
        type="button"
        :title="inboxCount ? `待我处理：${inboxCount} 项` : '待我处理'"
        :aria-label="inboxCount ? `待我处理 ${inboxCount} 项` : '待我处理'"
        @click="emit('open-inbox')"
      >
        <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
          <path d="M6 9.4a6 6 0 1112 0c0 3.4 1 4.7 1.8 5.6H4.2C5 14.1 6 12.8 6 9.4Z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
          <path d="M9.6 18a2.6 2.6 0 004.8 0" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
        </svg>
        <span v-if="inboxCount" class="header-count">{{ inboxCount > 99 ? '99+' : inboxCount }}</span>
      </button>
      <button
        class="header-icon"
        type="button"
        :title="`专注模式（${modKey}+Shift+F）`"
        aria-label="切换专注模式"
        @click="emit('toggle-focus')"
      >
        <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
          <path d="M4.4 9V5.8c0-.8.6-1.4 1.4-1.4H9M15 4.4h3.2c.8 0 1.4.6 1.4 1.4V9M19.6 15v3.2c0 .8-.6 1.4-1.4 1.4H15M9 19.6H5.8c-.8 0-1.4-.6-1.4-1.4V15" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
        </svg>
      </button>
      <ThemeToggle />

      <!-- V2.2 用户菜单 -->
      <el-dropdown v-if="authStore.isLoggedIn" trigger="click" @command="onUserCommand">
        <div class="user-trigger">
          <el-avatar :size="30" class="user-avatar">{{ avatarLetter }}</el-avatar>
          <span class="user-name">{{ authStore.username }}</span>
          <span v-if="authStore.isAdmin" class="user-role">admin</span>
        </div>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="profile" :icon="UserIcon">个人信息</el-dropdown-item>
            <el-dropdown-item command="notify" :icon="Bell">推送配置</el-dropdown-item>
            <el-dropdown-item command="password" :icon="Lock">修改密码</el-dropdown-item>
            <el-dropdown-item v-if="authStore.isAdmin" command="admin" :icon="Setting">管理后台</el-dropdown-item>
            <el-dropdown-item command="logout" :icon="SwitchButton" divided>退出登录</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
      <el-button v-else type="primary" size="default" @click="emit('show-auth')">登录 / 注册</el-button>
    </div>
  </header>

  <!-- 修改密码对话框 -->
  <el-dialog v-model="pwdDialogVisible" title="修改密码" width="420px">
    <el-form label-width="80px">
      <el-form-item label="原密码">
        <el-input v-model="pwdForm.oldPassword" type="password" show-password />
      </el-form-item>
      <el-form-item label="新密码">
        <el-input v-model="pwdForm.newPassword" type="password" placeholder="8 位以上" show-password />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="pwdDialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="pwdLoading" @click="submitChangePassword">确认</el-button>
    </template>
  </el-dialog>

  <!-- V3.3 推送配置 -->
  <NotifyConfigDialog v-model="notifyConfigVisible" />
</template>

<script setup>
import { reactive, ref, computed } from 'vue'
import { User as UserIcon, Lock, Setting, SwitchButton, Bell } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { changePassword } from '@/api/auth'
import { extractMessage } from '@/api'
import ThemeToggle from '@/components/ThemeToggle.vue'
import NotifyConfigDialog from '@/components/NotifyConfigDialog.vue'
import logoUrl from '@/assets/dcdr-logo.png'
// 版本号来自虚拟模块(见 vite.config.js): 唯一真值源是 package.json。
// 此前这里是硬编码的 "v3.1", package.json 升到 3.2.0-ui 后它一直没跟着改。
import appVersion from 'virtual:app-version'

// 顶栏不再有任何 prop: 模型选择器 / 联网搜索都在对话输入区
defineProps({ inboxCount: { type: Number, default: 0 } })
const emit = defineEmits(['update:mode', 'show-auth', 'open-palette', 'open-inbox', 'toggle-focus'])

const authStore = useAuthStore()

const modKey = computed(() => (/mac|iphone|ipad/i.test(navigator.platform || navigator.userAgent) ? '⌘' : 'Ctrl'))

const avatarLetter = computed(() => (authStore.username || '?').charAt(0).toUpperCase())

function onUserCommand(cmd) {
  if (cmd === 'logout') {
    ElMessageBox.confirm('确定要退出登录吗?', '提示', { type: 'warning' })
      .then(async () => {
        await authStore.logout()
        ElMessage.success('已退出登录')
        emit('update:mode', 'chat')
      })
      .catch(() => {})
  } else if (cmd === 'admin') {
    emit('update:mode', 'admin')
  } else if (cmd === 'password') {
    pwdDialogVisible.value = true
  } else if (cmd === 'notify') {
    // V3.3: 推送配置与任务解耦, 从用户菜单随时可改
    notifyConfigVisible.value = true
  } else if (cmd === 'profile') {
    ElMessage.info(`当前账号: ${authStore.username} (${authStore.user?.role || '-'})`)
  }
}

// V3.3 推送配置
const notifyConfigVisible = ref(false)

// 修改密码
const pwdDialogVisible = ref(false)
const pwdLoading = ref(false)
const pwdForm = reactive({ oldPassword: '', newPassword: '' })

async function submitChangePassword() {
  if (!pwdForm.oldPassword || !pwdForm.newPassword) {
    ElMessage.warning('请填写完整')
    return
  }
  if (pwdForm.newPassword.length < 8) {
    ElMessage.warning('新密码至少 8 位')
    return
  }
  pwdLoading.value = true
  try {
    await changePassword(pwdForm.oldPassword, pwdForm.newPassword)
    ElMessage.success('密码修改成功')
    pwdDialogVisible.value = false
    pwdForm.oldPassword = ''
    pwdForm.newPassword = ''
  } catch (e) {
    ElMessage.error(extractMessage(e) || '修改失败')
  } finally {
    pwdLoading.value = false
  }
}
</script>

<style scoped>
.app-header {
  position: relative;
  z-index: 2;
  flex: none;
  height: var(--dcdr-header-h);
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 0 20px;
  /* 常驻顶栏用实色底(--dcdr-header-bg 已是实色值): 不配 backdrop-filter,
     它常年悬在滚动区上方, 每帧重算模糊是集显上最明显的掉帧源之一(清单 R4) */
  background: var(--dcdr-header-bg);
  border-bottom: 1px solid var(--dcdr-border);
}

/* ---------- 全局命令入口（UI Demo 的顶栏搜索框） ---------- */
.cmd-trigger {
  position: absolute;
  left: 50%;
  transform: translateX(-50%);
  width: min(330px, 30vw);
  height: 34px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 10px;
  border: 1px solid var(--dcdr-border);
  border-radius: 8px;
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-3);
  cursor: pointer;
  transition:
    background var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease),
    color var(--dcdr-dur) var(--dcdr-ease);
}

.cmd-trigger:hover {
  background: var(--dcdr-hover);
  border-color: var(--dcdr-border-strong);
  color: var(--dcdr-text-2);
}

.cmd-trigger svg {
  width: 15px;
  height: 15px;
  flex: none;
}

.cmd-trigger__text {
  min-width: 0;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  font-size: var(--dcdr-fs-xs);
}

.cmd-trigger__keys {
  margin-left: auto;
  display: flex;
  gap: 4px;
  flex: none;
}

.cmd-trigger kbd {
  min-width: 20px;
  height: 20px;
  padding: 0 5px;
  display: grid;
  place-items: center;
  border: 1px solid var(--dcdr-border-strong);
  border-bottom-width: 2px;
  border-radius: 5px;
  background: var(--dcdr-surface-2);
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
}

/* ---------- 品牌 ---------- */
.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: none;
}

.brand-mark {
  width: 32px;
  height: 32px;
  border-radius: 10px;
  object-fit: cover;
  box-shadow: var(--dcdr-glow-accent);
}

.brand-name {
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-lg);
  font-weight: var(--dcdr-fw-bold);
  letter-spacing: var(--dcdr-ls-snug);
  color: var(--dcdr-text-1);
}

.brand-agent {
  font-weight: var(--dcdr-fw-medium);
  color: var(--dcdr-text-2);
}

.brand-ver {
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  padding: 2px 6px;
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-hover);
  color: var(--dcdr-text-2);
}

/* ---------- 右侧 ---------- */
.header-right {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 10px;
  flex: none;
}

/* 顶栏图标按钮(待我处理 / 专注模式): 与主题按钮同尺寸同圆角, 一组三个视觉重量一致 */
.header-icon {
  position: relative;
  width: 30px;
  height: 30px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--dcdr-radius-pill);
  border: 1px solid var(--dcdr-border);
  background: var(--dcdr-hover);
  color: var(--dcdr-text-2);
  cursor: pointer;
  transition:
    color var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease),
    background var(--dcdr-dur) var(--dcdr-ease);
}

.header-icon:hover {
  color: var(--dcdr-accent-soft);
  border-color: var(--dcdr-accent-line);
}

.header-icon svg {
  width: 15px;
  height: 15px;
}

.header-count {
  position: absolute;
  top: -5px;
  right: -6px;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  display: grid;
  place-items: center;
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-warning);
  color: var(--dcdr-text-inverse);
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  line-height: 1;
}

/* ---------- 用户 ---------- */
.user-trigger {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 8px;
  border-radius: var(--dcdr-radius-pill);
  cursor: pointer;
  transition: background var(--dcdr-dur) var(--dcdr-ease);
}

.user-trigger:hover {
  background: var(--dcdr-hover);
}

.user-avatar {
  background: linear-gradient(135deg, var(--dcdr-accent-2) 0%, var(--dcdr-accent) 100%);
  color: #fff;
  font-weight: var(--dcdr-fw-semibold);
  font-size: var(--dcdr-fs-sm);
}

.user-name {
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-1);
  max-width: 100px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.user-role {
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  padding: 2px 6px;
  border-radius: var(--dcdr-radius-pill);
  background: rgba(255, 143, 163, 0.16);
  color: var(--dcdr-danger);
}

@media (max-width: 860px) {
  .cmd-trigger {
    display: none;
  }
}

@media (max-width: 900px) {
  /* 窄屏只留头像: 铃铛/专注/主题 + 用户名会把顶栏挤成两行 */
  .user-name,
  .user-role {
    display: none;
  }
}
</style>
