<template>
  <el-dialog
    :model-value="modelValue"
    title="沉淀为技能"
    width="min(760px, 94vw)"
    align-center
    :close-on-click-modal="false"
    @update:model-value="(v) => emit('update:modelValue', v)"
  >
    <div class="sd-body">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="这是 AI 根据当前会话生成的草稿"
        description="请确认或修改后再保存；保存后会进入「专家 → 技能」，之后可以继续编辑或停用。"
      />
      <el-form label-position="top" class="sd-form">
        <el-form-item label="技能标识（kebab-case，3~64 位）" required>
          <el-input v-model="form.name" maxlength="64" placeholder="例如 weekly-report" />
        </el-form-item>
        <el-form-item label="展示名称">
          <el-input v-model="form.displayName" maxlength="80" placeholder="留空则沿用技能标识" />
        </el-form-item>
        <el-form-item label="简介（模型据此判断何时加载）" required>
          <el-input v-model="form.description" type="textarea" :rows="2" maxlength="500" />
        </el-form-item>
        <el-form-item label="技能正文 SKILL.md" required>
          <el-input v-model="form.instructions" type="textarea" :rows="14" class="sd-md-input" />
        </el-form-item>
        <el-form-item label="标签（用逗号分隔，可留空）">
          <el-input v-model="form.tagsText" placeholder="日报, 周报" />
        </el-form-item>
      </el-form>
    </div>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" @click="submit">保存技能</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { createSkill, extractMessage } from '@/api'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  draft: { type: Object, default: null }
})

const emit = defineEmits(['update:modelValue', 'saved'])
const NAME_RE = /^[a-z0-9][a-z0-9-]{1,62}[a-z0-9]$/
const saving = ref(false)
const form = reactive({ name: '', displayName: '', description: '', instructions: '', tagsText: '' })

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return
    const d = props.draft || {}
    form.name = d.name || ''
    form.displayName = d.displayName || ''
    form.description = d.description || ''
    form.instructions = d.instructions || ''
    form.tagsText = Array.isArray(d.tags) ? d.tags.join(', ') : ''
  }
)

async function submit() {
  const name = form.name.trim()
  if (!NAME_RE.test(name)) {
    ElMessage.warning('技能标识须为 kebab-case（小写字母、数字、连字符，3~64 位）')
    return
  }
  if (!form.description.trim()) {
    ElMessage.warning('请填写技能简介，它是模型判断何时加载的唯一信号')
    return
  }
  if (!form.instructions.trim()) {
    ElMessage.warning('请填写技能正文后再保存')
    return
  }
  const tags = form.tagsText.split(/[,，]/).map((t) => t.trim()).filter(Boolean).slice(0, 8)
  saving.value = true
  try {
    const saved = await createSkill({
      name,
      displayName: form.displayName.trim() || undefined,
      description: form.description.trim(),
      instructions: form.instructions,
      tags
    })
    emit('update:modelValue', false)
    emit('saved', saved)
  } catch (e) {
    ElMessage.error(extractMessage(e) || '保存技能失败')
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.sd-body { display: flex; flex-direction: column; gap: var(--dcdr-space-3); max-height: min(64vh, 560px); overflow-y: auto; padding-right: 4px; }
.sd-form :deep(.el-form-item) { margin-bottom: var(--dcdr-space-3); }
.sd-form :deep(.el-form-item__label) { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); }
.sd-md-input :deep(.el-textarea__inner) {
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  line-height: var(--dcdr-lh-normal);
}
</style>
