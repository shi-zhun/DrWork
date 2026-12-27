<template>
  <!-- Teleport 到 body：避免被侧栏 contain: layout 截留 fixed 定位，弹窗宽度被压成侧栏宽 -->
  <Teleport to="body">
  <div class="gi-mask" @click.self="$emit('close')">
    <div class="gi-dialog" role="dialog" aria-modal="true" aria-label="初始化 Git 仓库">
      <div class="gi-head">
        <h3>初始化 Git 仓库</h3>
        <button class="gi-close" type="button" aria-label="关闭" @click="$emit('close')">×</button>
      </div>
      <p class="gi-tip">
        当前空间还不是 Git 仓库。初始化后即可在这里选择、新建和切换分支；
        只会创建 <span class="mono">.git</span>，不会提交、暂存或修改现有文件。
      </p>
      <label class="gi-field">
        <span>初始分支名</span>
        <input v-model="branch" class="gi-input mono" type="text" placeholder="main"
               aria-label="初始分支名" autocomplete="off" :disabled="busy" @keyup.enter="doInit" />
      </label>
      <p class="gi-hint">默认 main；也可以输入 master、develop 等。</p>
      <p v-if="errorMsg" class="gi-error" role="alert">{{ errorMsg }}</p>
      <div class="gi-actions">
        <button class="gi-btn" type="button" :disabled="busy" @click="$emit('close')">取消</button>
        <button class="gi-btn gi-btn-primary" type="button" :disabled="busy || !!validateBranchDraft(branch)"
                @click="doInit">{{ busy ? '初始化中…' : '初始化' }}</button>
      </div>
    </div>
  </div>
  </Teleport>
</template>

<script setup>
/** 非 Git 空间初始化仓库弹窗（OpenCode「创建 Git 仓库」口径）：显式用户操作，指定初始分支。 */
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { initWorkspaceGit } from '@/api/workspaces'
import { extractMessage } from '@/api/http'
import { validateBranchDraft } from '@/utils/gitBranch'

const props = defineProps({
  workspaceId: { type: String, required: true }
})
const emit = defineEmits(['close', 'inited'])

const branch = ref('main')
const busy = ref(false)
const errorMsg = ref('')

async function doInit() {
  const invalid = validateBranchDraft(branch.value)
  if (invalid) {
    errorMsg.value = invalid
    return
  }
  if (busy.value) return
  busy.value = true
  errorMsg.value = ''
  try {
    const res = await initWorkspaceGit(props.workspaceId, branch.value.trim())
    ElMessage.success(`已初始化 Git 仓库，当前分支 ${res.branch}`)
    emit('inited', res)
    emit('close')
  } catch (e) {
    errorMsg.value = extractMessage(e) || '初始化 Git 仓库失败'
  } finally {
    busy.value = false
  }
}
</script>

<style scoped>
.gi-mask {
  position: fixed; inset: 0; background: var(--dcdr-mask);
  display: flex; align-items: center; justify-content: center; z-index: var(--dcdr-z-modal);
}
.gi-dialog {
  width: min(520px, 92vw); box-sizing: border-box; padding: 18px 20px;
  background: var(--dcdr-surface); border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card); box-shadow: var(--dcdr-shadow-pop);
}
.gi-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 6px; }
.gi-head h3 { margin: 0; font-size: var(--dcdr-fs-md); color: var(--dcdr-text-1); }
.gi-close {
  border: none; background: transparent; font-size: var(--dcdr-fs-xl); cursor: pointer;
  color: var(--dcdr-text-3); line-height: 1;
}
.gi-close:hover { color: var(--dcdr-text-1); }
.gi-tip { margin: 6px 0 12px; font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-text-2); }
.gi-field { display: flex; flex-direction: column; gap: 6px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); }
.gi-input {
  height: 34px; padding: 0 10px; box-sizing: border-box;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-2); color: var(--dcdr-text-1); font-size: var(--dcdr-fs-sm);
}
.gi-input:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.gi-hint { margin: 6px 0 0; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.gi-error { margin: 8px 0 0; font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-danger); }
.gi-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 14px; }
.gi-btn {
  height: 32px; padding: 0 14px; border-radius: var(--dcdr-radius-inner);
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1); font-size: var(--dcdr-fs-xs); cursor: pointer;
}
.gi-btn:hover { border-color: var(--dcdr-accent-line); }
.gi-btn:disabled { opacity: .55; cursor: default; }
.gi-btn-primary { background: var(--dcdr-accent); border-color: var(--dcdr-accent); color: var(--dcdr-text-inverse); }
.gi-btn:focus-visible, .gi-close:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.mono { font-family: var(--dcdr-font-mono); }
</style>
