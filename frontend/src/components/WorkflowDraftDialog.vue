<template>
  <el-dialog
    :model-value="modelValue"
    title="沉淀为工作流"
    width="min(860px, 94vw)"
    align-center
    :close-on-click-modal="false"
    @update:model-value="(v) => emit('update:modelValue', v)"
    @open="onOpen"
  >
    <div v-loading="loadingAgents" class="wf-body">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="这是 AI 根据当前会话生成的工作流草稿"
        description="工作流每一步都要指定一个专家来执行。请确认步骤与专家后再保存；保存后可在「自动化 → 工作流」里查看和编辑。"
      />
      <el-alert
        v-if="!loadingAgents && !agents.length"
        type="warning"
        :closable="false"
        show-icon
        title="还没有可用的专家"
        description="工作流步骤必须绑定专家。请先到「专家」页创建一个专家，再回来沉淀工作流。"
      />
      <el-form label-position="top" class="wf-form">
        <el-form-item label="工作流名称" required>
          <el-input v-model="form.name" maxlength="80" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="form.description" type="textarea" :rows="2" maxlength="300" />
        </el-form-item>
        <el-form-item label="执行专家（应用到全部步骤，保存后可在工作流里逐步骤调整）" required>
          <el-select v-model="form.agentId" placeholder="选择专家" filterable :disabled="!agents.length">
            <el-option v-for="a in agents" :key="a.id" :label="a.name || a.id" :value="a.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <div class="wf-steps-head">
        <span class="wf-steps-title">步骤（{{ form.steps.length }}）</span>
        <el-button size="small" :disabled="form.steps.length >= 8" @click="addStep">添加步骤</el-button>
      </div>
      <div v-for="(step, idx) in form.steps" :key="idx" class="wf-step">
        <div class="wf-step-head">
          <span class="wf-step-no">{{ idx + 1 }}</span>
          <el-input v-model="step.name" size="small" maxlength="24" placeholder="步骤名（工作流内唯一）" />
          <el-button size="small" text :disabled="form.steps.length <= 1" @click="form.steps.splice(idx, 1)">删除</el-button>
        </div>
        <el-input v-model="step.input" type="textarea" :rows="4" placeholder="这一步给执行模型的完整指令" />
        <p class="wf-step-hint">
          {{ idx === 0 ? '执行时会自动附带【用户输入】${user_message}' : '执行时会自动附带【上一步输出】${prev.output}' }}
        </p>
      </div>
    </div>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="!agents.length" @click="submit">保存工作流</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { createWorkflow, extractMessage, getAgents } from '@/api'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  draft: { type: Object, default: null },
  defaultAgentId: { type: String, default: '' }
})
const emit = defineEmits(['update:modelValue', 'saved'])

const loadingAgents = ref(false)
const saving = ref(false)
const agents = ref([])
const form = reactive({ name: '', description: '', agentId: '', steps: [] })

async function onOpen() {
  const d = props.draft || {}
  form.name = d.name || ''
  form.description = d.description || ''
  form.steps = (Array.isArray(d.steps) ? d.steps : []).map((s) => ({
    name: s.name || '',
    input: s.input || ''
  }))
  if (!form.steps.length) form.steps = [{ name: '', input: '' }]
  loadingAgents.value = true
  try {
    const list = await getAgents()
    agents.value = Array.isArray(list) ? list : []
    const ids = agents.value.map((a) => a.id)
    form.agentId = ids.includes(props.defaultAgentId) ? props.defaultAgentId : (ids[0] || '')
  } catch (e) {
    agents.value = []
    ElMessage.error(extractMessage(e) || '加载专家列表失败')
  } finally {
    loadingAgents.value = false
  }
}

function addStep() {
  if (form.steps.length >= 8) return
  form.steps.push({ name: '步骤' + (form.steps.length + 1), input: '' })
}

async function submit() {
  if (!form.name.trim()) return ElMessage.warning('请填写工作流名称')
  if (!form.agentId) return ElMessage.warning('请选择执行专家')
  if (!form.steps.length) return ElMessage.warning('至少需要一步')
  for (const s of form.steps) {
    if (!s.name.trim()) return ElMessage.warning('每个步骤必须有名称')
    if (!s.input.trim()) return ElMessage.warning(`步骤「${s.name.trim()}」缺少指令`)
  }
  saving.value = true
  try {
    await createWorkflow({
      name: form.name.trim(),
      description: form.description.trim() || undefined,
      mode: 'sequential',
      steps: form.steps.map((s) => ({
        name: s.name.trim(),
        agentId: form.agentId,
        input: s.input
      })),
      enabled: true
    })
    emit('update:modelValue', false)
    emit('saved')
  } catch (e) {
    ElMessage.error(extractMessage(e) || '保存工作流失败')
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
/* 居中 + 内容区独立滚动: 高内容不裁标题, 底部按钮始终可见 */
.wf-body { display: flex; flex-direction: column; gap: var(--dcdr-space-3); max-height: min(60vh, 540px); overflow-y: auto; padding-right: 4px; }
.wf-form :deep(.el-form-item) { margin-bottom: var(--dcdr-space-3); }
.wf-form :deep(.el-form-item__label) { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); }
.wf-steps-head { display: flex; align-items: center; justify-content: space-between; }
.wf-steps-title { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); }
.wf-step { display: flex; flex-direction: column; gap: 6px; padding: 10px; border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner); background: var(--dcdr-surface-faint); }
.wf-step-head { display: flex; align-items: center; gap: 8px; }
.wf-step-no { flex: none; width: 22px; height: 22px; display: grid; place-items: center; border-radius: 50%; background: var(--dcdr-accent-wash); color: var(--dcdr-accent); font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); }
.wf-step-head :deep(.el-input) { flex: 1; }
.wf-step-hint { margin: 0; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); font-family: var(--dcdr-font-mono); }
</style>
