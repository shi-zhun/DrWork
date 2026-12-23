<template>
  <el-dialog
    :model-value="modelValue"
    :title="`${isPending ? '补全正文' : '编辑技能'}：${skill?.displayName || skill?.name || ''}`"
    width="min(860px, 94vw)"
    top="6vh"
    :close-on-click-modal="false"
    @update:model-value="(v) => emit('update:modelValue', v)"
    @open="onOpen"
  >
    <div v-loading="loading" class="se-body">
      <el-alert
        v-if="isPending"
        type="info"
        :closable="false"
        show-icon
        class="se-tip"
        title="该技能是从市场引入的骨架，正文待补全"
        description="打开来源页复制完整说明粘贴到下方正文框，保存后会自动清除「待补全」标记；参考资源文件会原样保留。"
      />
      <div v-if="sourceUrl" class="se-src-row">
        <a :href="sourceUrl" target="_blank" rel="noopener" class="se-src">打开来源页复制正文 ↗</a>
        <span class="se-muted">技能标识：{{ detail?.name || skill?.name }}</span>
      </div>
      <el-form label-position="top" class="se-form">
        <el-form-item label="展示名称">
          <el-input v-model="form.displayName" maxlength="80" placeholder="留空则沿用技能标识" />
        </el-form-item>
        <el-form-item label="简介（必填，模型据此判断何时加载）" required>
          <el-input
            v-model="form.description"
            type="textarea"
            :rows="2"
            maxlength="500"
            placeholder="一句话说明这个技能擅长什么、什么时候该用它"
          />
        </el-form-item>
        <el-form-item label="技能正文 SKILL.md（必填，支持 Markdown）" required>
          <el-input
            v-model="form.instructions"
            type="textarea"
            :rows="14"
            class="se-md-input"
            placeholder="粘贴或编写完整的技能指令正文（无需再写 frontmatter，保存时后端会自动生成）"
          />
        </el-form-item>
      </el-form>
    </div>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="loading || !detail" @click="submit">保存</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getSkill, updateSkill, extractMessage } from '@/api'
import { safeHttpUrl } from '@/utils/url'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  skill: { type: Object, default: null }
})

const emit = defineEmits(['update:modelValue', 'saved'])

const loading = ref(false)
const saving = ref(false)
const detail = ref(null)
const form = reactive({ displayName: '', description: '', instructions: '' })
let openSeq = 0

const isPending = computed(() => !!props.skill?.instructionsPending)
const sourceUrl = computed(() => safeHttpUrl(detail.value?.sourceUrl || props.skill?.sourceUrl))

async function onOpen() {
  const seq = ++openSeq
  detail.value = null
  form.displayName = props.skill?.displayName || ''
  form.description = ''
  form.instructions = ''
  const name = props.skill?.name || props.skill?.id
  if (!name) {
    ElMessage.warning('未指定要编辑的技能')
    emit('update:modelValue', false)
    return
  }
  loading.value = true
  try {
    const d = await getSkill(name)
    if (seq !== openSeq) return
    detail.value = d
    form.displayName = d.displayName || ''
    form.description = d.description || ''
    form.instructions = d.instructions || ''
  } catch (e) {
    if (seq !== openSeq) return
    ElMessage.error(extractMessage(e) || '加载技能详情失败')
    emit('update:modelValue', false)
  } finally {
    if (seq === openSeq) loading.value = false
  }
}

async function submit() {
  const d = detail.value
  const name = d?.name || props.skill?.name
  if (!d || !name) return
  // 后端 SkillFormat 对空 description / 空正文会报 SKILL_FORMAT_INVALID，提前在表单侧拦住
  if (!form.description.trim()) return ElMessage.warning('请填写技能简介，它是模型判断何时加载的唯一信号')
  if (!form.instructions.trim()) return ElMessage.warning('请填写技能正文后再保存')

  saving.value = true
  try {
    await updateSkill(name, {
      name: d.name, // 必须与路径 id 一致，否则后端 400
      displayName: form.displayName.trim(),
      description: form.description.trim(),
      instructions: form.instructions,
      requiredTools: d.requiredTools || undefined,
      sourceUrl: d.sourceUrl || undefined
      // 不传 resources：undefined 序列化时被 axios 省略，后端按 null 保留磁盘旧资源
    })
    emit('update:modelValue', false)
    emit('saved', d)
  } catch (e) {
    ElMessage.error(extractMessage(e) || '保存失败')
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.se-body { min-height: 200px; display: flex; flex-direction: column; gap: var(--dcdr-space-3); }
.se-tip { margin-bottom: var(--dcdr-space-1); }
.se-src-row { display: flex; align-items: center; justify-content: space-between; gap: var(--dcdr-space-3); }
.se-src { color: var(--dcdr-accent); font-size: var(--dcdr-fs-sm); text-decoration: none; }
.se-src:hover { text-decoration: underline; }
.se-muted { color: var(--dcdr-text-3); font-size: var(--dcdr-fs-xs); }
.se-form :deep(.el-form-item) { margin-bottom: var(--dcdr-space-3); }
.se-form :deep(.el-form-item__label) { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); }
.se-md-input :deep(.el-textarea__inner) { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs); line-height: var(--dcdr-lh-normal); }
</style>
