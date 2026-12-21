<template>
  <div class="model-card">
    <div class="model-avatar"><img :src="logoUrl" class="avatar-img" alt="Dr" /></div>
    <div class="model-select-wrap">
      <el-select :model-value="selectedImageModel" @update:model-value="onModelChange" placeholder="选择图片模型" size="default" style="width:100%">
        <template #prefix>
          <span v-if="currentIcon" class="cm-ico trigger-ico" aria-hidden="true" v-html="currentIcon" />
        </template>
        <el-option-group label="内置模型">
          <el-option v-for="m in builtinModels" :key="m.key" :label="m.label" :value="m.key">
            <span class="cm-opt">
              <span v-if="iconOf(m)" class="cm-ico" aria-hidden="true" v-html="iconOf(m)" />
              <span class="cm-label">{{ m.label }}</span>
              <span v-if="descOf(m)" class="cm-desc" :title="descOf(m)">{{ descOf(m) }}</span>
            </span>
          </el-option>
        </el-option-group>
        <el-option-group v-if="customModels.length" label="我的自定义模型">
          <el-option v-for="m in customModels" :key="m.key" :label="m.label" :value="m.key">
            <span class="cm-opt">
              <span v-if="iconOf(m)" class="cm-ico" aria-hidden="true" v-html="iconOf(m)" />
              <span class="cm-label">{{ m.label }}</span>
              <span v-if="descOf(m)" class="cm-desc" :title="descOf(m)">{{ descOf(m) }}</span>
            </span>
          </el-option>
        </el-option-group>
        <el-option :value="CUSTOM_NEW" label="＋ 新增自定义图片模型" />
      </el-select>
    </div>
  </div>
  <UserModelDialog v-model="dialogVisible" default-type="IMAGE" create-on-open @saved="onModelSaved" />
  <div class="section-title">提示词</div>
  <textarea :value="prompt" @input="$emit('update:prompt', $event.target.value)" class="prompt-input" placeholder="描述你想生成的画面..." rows="5"></textarea>
  <div class="section-title">参考图 (可选)</div>
  <div class="upload-zone" @click="fileInput?.click()">
    <span v-if="!referImage" class="placeholder">点击上传 · 挑张参考图</span>
    <img v-else :src="referImage" class="refer-preview" />
    <input type="file" ref="fileInput" accept="image/*" style="display:none" @change="onUpload" />
  </div>
  <div class="section-title">参数</div>
  <!-- 参数下拉统一走 el-select（与上方模型选择同构）：原生 <select> 的系统弹出菜单无法样式化，
       且触发框外观与 el-select 两张皮；值契约（字符串/数字）与原来一致 -->
  <!-- 比例用普通参数标签(与风格/生成数量同款 14px/400), 不用 section-title ——
       它是「参数」小节内的一个参数项, 不是独立小节; 再套 section-title 会与其它参数标签两套字体规格 -->
  <div class="param-row"><span>比例</span></div>
  <div class="aspect-grid" role="radiogroup" aria-label="生成比例">
    <button v-for="o in ASPECT_OPTIONS" :key="o.value" type="button" role="radio"
            class="aspect-card" :class="{ active: aspectRatio === o.value }"
            :aria-checked="aspectRatio === o.value" :title="o.hint"
            @click="$emit('update:aspectRatio', o.value)">
      <span class="aspect-frame" :class="'frame-' + o.shape" aria-hidden="true"></span>
      <span class="aspect-label">{{ o.label }}</span>
    </button>
  </div>
  <div class="param-row"><span>风格</span>
    <el-select :model-value="styleVal" class="cv-param-select" placeholder="默认" @update:model-value="$emit('update:styleVal', $event)">
      <el-option v-for="o in [{ value: '', label: '默认' }, { value: 'vivid', label: '生动' }, { value: 'natural', label: '自然' }, { value: 'anime', label: '动漫' }, { value: 'oil', label: '油画' }]" :key="o.value" :label="o.label" :value="o.value" />
    </el-select>
  </div>
  <div class="param-row"><span>生成数量</span>
    <el-select :model-value="n" class="cv-param-select" @update:model-value="$emit('update:n', $event)">
      <el-option v-for="c in 6" :key="c" :label="c" :value="c" />
    </el-select>
  </div>
  <div class="param-row"><span>智能改写</span>
    <label class="switch"><input type="checkbox" :checked="promptExtend" @change="$emit('update:promptExtend', $event.target.checked)" /><span class="slider"></span></label>
  </div>
  <div class="param-row"><span>水印</span>
    <label class="switch"><input type="checkbox" :checked="watermark" @change="$emit('update:watermark', $event.target.checked)" /><span class="slider"></span></label>
  </div>
  <div class="param-row"><span>随机种子</span>
    <input :value="seed ?? ''" @input="$emit('update:seed', $event.target.value === '' ? null : Number($event.target.value))" type="number" class="num-input" placeholder="留空随机" />
  </div>
  <div class="section-title">反向提示词 (可选)</div>
  <textarea :value="negativePrompt" @input="$emit('update:negativePrompt', $event.target.value)" class="prompt-input" placeholder="描述不希望出现的内容，如：低分辨率、肢体畸形、画面过饱和..." rows="3"></textarea>
</template>

<script setup>
import { computed, ref } from 'vue'
import logoUrl from '@/assets/dcdr-logo.png'
import UserModelDialog from '@/components/UserModelDialog.vue'
import { useModelIcons } from '@/composables/useModelIcons'
import { resolveModelBrand } from '@/utils/modelLogo'
import { creativeModelDesc } from '@/utils/modelMeta'
import { ASPECT_OPTIONS } from '@/utils/creativeAspect'

/**
 * 创作页「图片生成」控制面板（从 CreativeView 拆出，第 5 批）。
 *
 * <p>纯表单：所有字段都是 v-model，状态仍在父组件（生成流程要一次性读全参数）。
 * 参考图在这里就读成 dataURL 再往上传 —— 它是纯前端动作，不需要父组件知道 FileReader 细节。
 */
const props = defineProps({
  imageModels: { type: Array, default: () => [] },
  selectedImageModel: { type: String, default: '' },
  prompt: { type: String, default: '' },
  referImage: { type: String, default: '' },
  /** 生成比例(1:1 / 16:9 / …); 像素尺寸由父组件按模型协议折算, 面板只管比例 */
  aspectRatio: { type: String, default: '1:1' },
  styleVal: { type: String, default: '' },
  n: { type: Number, default: 1 },
  promptExtend: { type: Boolean, default: true },
  watermark: { type: Boolean, default: false },
  seed: { type: Number, default: null },
  negativePrompt: { type: String, default: '' }
})
const emit = defineEmits([
  'update:selectedImageModel', 'update:prompt', 'update:referImage',
  'update:aspectRatio', 'update:styleVal', 'update:n', 'update:promptExtend',
  'update:watermark', 'update:seed', 'update:negativePrompt'
])

const fileInput = ref(null)
const dialogVisible = ref(false)
/** 下拉末尾的「新增」哨兵值：不参与模型选择，只用来打开配置弹窗 */
const CUSTOM_NEW = '__custom_new__'

// 与对话模型下拉同构：内置/自定义分组 + 品牌图标 + 一行说明
const modelIcons = useModelIcons()
const isCustom = (m) => typeof m.key === 'string' && m.key.startsWith('custom:')
const builtinModels = computed(() => (props.imageModels || []).filter((m) => !isCustom(m)))
const customModels = computed(() => (props.imageModels || []).filter(isCustom))
const iconOf = (m) => modelIcons.value[resolveModelBrand(m?.key, props.imageModels)] || ''
const descOf = (m) => creativeModelDesc(m)
/** 收起状态的触发区也带图标：与下拉项一致，一眼看出当前选的是哪家模型 */
const currentIcon = computed(() => {
  const hit = (props.imageModels || []).find((m) => m.key === props.selectedImageModel)
  return hit ? iconOf(hit) : ''
})

function onModelChange(val) {
  if (val === CUSTOM_NEW) {
    dialogVisible.value = true
    return
  }
  emit('update:selectedImageModel', val)
}

/** 新增成功且类型匹配时直接选中新模型，省去用户再翻一次下拉 */
function onModelSaved(payload) {
  if (payload?.id && payload.modelType === 'IMAGE') {
    emit('update:selectedImageModel', `custom:${payload.id}`)
  }
}

function onUpload(e) {
  const f = e.target.files[0]
  if (!f) return
  const r = new FileReader()
  r.onload = ev => emit('update:referImage', ev.target.result)
  r.readAsDataURL(f)
}
</script>

<style scoped src="@/styles/creative-form.css"></style>
