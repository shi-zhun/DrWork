<template>
  <!-- 表单里的对话模型下拉: 平台/自定义分组 + 厂商图标(与对话区 ModelPicker 同源)。
       与 ModelPicker 的区别: 这里不挂自定义模型管理入口, 且必须可清空 —— 留空表示跟随专家/平台默认 -->
  <el-select :model-value="model" clearable filterable
             :placeholder="placeholder" style="width:100%"
             @update:model-value="onChange">
    <template #prefix>
      <span v-if="currentIcon" class="ms-logo trigger-logo" aria-hidden="true" v-html="currentIcon" />
    </template>
    <el-option-group label="平台模型">
      <el-option v-for="m in builtinOtherModels" :key="m.key" :label="m.label" :value="m.key">
        <span class="ms-opt">
          <span v-if="iconOf(m)" class="ms-logo" aria-hidden="true" v-html="iconOf(m)" />
          <span class="ms-label">{{ m.label }}</span>
        </span>
      </el-option>
    </el-option-group>
    <el-option-group v-if="openCodeModels.length" label="OpenCode">
      <el-option v-for="m in openCodeModels" :key="m.key" :label="m.label" :value="m.key">
        <span class="ms-opt">
          <span v-if="iconOf(m)" class="ms-logo" aria-hidden="true" v-html="iconOf(m)" />
          <span class="ms-label">{{ m.label }}</span>
        </span>
      </el-option>
    </el-option-group>
    <el-option-group v-if="customChatModels.length" label="我的自定义模型">
      <el-option v-for="m in customChatModels" :key="m.key" :label="m.label" :value="m.key">
        <span class="ms-opt">
          <span v-if="iconOf(m)" class="ms-logo" aria-hidden="true" v-html="iconOf(m)" />
          <span class="ms-label">{{ m.label }}</span>
        </span>
      </el-option>
    </el-option-group>
  </el-select>
</template>

<script setup>
import { computed } from 'vue'
import { useModelStore } from '@/stores/model'
import { useModelIcons } from '@/composables/useModelIcons'
import { resolveModelBrand } from '@/utils/modelLogo'

const props = defineProps({
  /** 当前选中的模型 key; 空串 = 跟随专家/平台默认 */
  model: { type: String, default: '' },
  placeholder: { type: String, default: '选择模型' }
})
const emit = defineEmits(['update:model'])

const modelStore = useModelStore()
const modelIcons = useModelIcons()

const isCustom = (m) => String(m.key).startsWith('custom:')
const platformChatModels = computed(() => modelStore.chatModels.filter((m) => !isCustom(m)))
/** OpenCode 网关模型单独成组: 同网关同 Key, 不和其它平台模型混排 */
const isOpenCode = (m) => m.provider === 'opencode'
const openCodeModels = computed(() => platformChatModels.value.filter(isOpenCode))
const builtinOtherModels = computed(() => platformChatModels.value.filter((m) => !isOpenCode(m)))
const customChatModels = computed(() => modelStore.chatModels.filter(isCustom))

// 认厂商要看完整模型列表(内置模型带 provider, 自定义模型靠真实模型名兜底)
const iconOf = (m) => modelIcons.value[resolveModelBrand(m?.key, modelStore.models)] || ''
const currentIcon = computed(() => modelIcons.value[resolveModelBrand(props.model, modelStore.models)] || '')

// 清空时 EP 可能传 undefined/null, 统一成空串, 表单提交再按空值转 null
function onChange(val) {
  emit('update:model', val || '')
}
</script>

<style scoped>
/* 下拉项: 图标 + 名称一组, 图标继承选项 currentColor(悬停/选中时跟着变色) */
.ms-opt { display: flex; flex: 1; min-width: 0; align-items: center; gap: 6px; }
.ms-label { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ms-logo { display: inline-flex; align-items: center; justify-content: center; width: 16px; height: 16px; flex: none; }
/* 触发区前缀槽里的图标: EP 已给 .el-select__prefix 留了间距, 这里只补一点 */
.trigger-logo { margin-right: 2px; }
/* 图标是 v-html 注入的 SVG, 拿不到 scoped 属性, 必须 :deep */
.ms-logo :deep(svg) { width: 100%; height: 100%; display: block; }
</style>
