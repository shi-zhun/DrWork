<template>
  <div class="model-card">
    <div class="model-avatar"><img :src="logoUrl" class="avatar-img" alt="Dr" /></div>
    <div class="model-select-wrap">
      <el-select :model-value="selectedVideoModel" @update:model-value="onModelChange" placeholder="选择视频模型" size="default" style="width:100%">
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
        <el-option :value="CUSTOM_NEW" label="＋ 新增自定义视频模型" />
      </el-select>
    </div>
  </div>
  <UserModelDialog v-model="dialogVisible" default-type="VIDEO" create-on-open @saved="onModelSaved" />
  <div class="section-title">提示词</div>
  <textarea :value="videoPrompt" @input="$emit('update:videoPrompt', $event.target.value)" class="prompt-input" placeholder="描述你想要生成的视频画面..." rows="5"></textarea>
  <div class="section-title">首帧参考图 (可选)</div>
  <div class="upload-zone" @click="videoFileInput?.click()">
    <span v-if="!videoReferImage" class="placeholder">点击上传首帧参考图（图生视频）</span>
    <img v-else :src="videoReferImage" class="refer-preview" />
    <input type="file" ref="videoFileInput" accept="image/*" style="display:none" @change="onVideoUpload" />
  </div>
  <template v-if="capEndImage">
    <div class="section-title">尾帧参考图 (首尾帧模式, 可选)</div>
    <div class="upload-zone" @click="videoEndFileInput?.click()">
      <span v-if="!videoEndImage" class="placeholder">点击上传尾帧参考图（需配合首帧）</span>
      <img v-else :src="videoEndImage" class="refer-preview" />
      <input type="file" ref="videoEndFileInput" accept="image/*" style="display:none" @change="onVideoEndUpload" />
    </div>
    <p v-if="!videoReferImage" class="param-hint">尾帧需配合首帧参考图一起使用</p>
  </template>
  <template v-if="capNegativePrompt">
    <div class="section-title">反向提示词 (可选)</div>
    <textarea :value="videoNegativePrompt" @input="$emit('update:videoNegativePrompt', $event.target.value)" class="prompt-input" placeholder="描述不希望出现的画面，例如：模糊、变形、文字..." rows="2"></textarea>
  </template>
  <template v-if="capSeed">
    <div class="param-row"><span>随机种子</span>
      <input :value="videoSeed ?? ''" @input="$emit('update:videoSeed', $event.target.value === '' ? null : Number($event.target.value))" type="number" class="num-input" placeholder="留空随机" />
    </div>
  </template>
  <div class="section-title">参数</div>
  <div class="param-row"><span>时长</span>
    <el-select :model-value="videoDuration" class="cv-param-select" @update:model-value="$emit('update:videoDuration', $event)">
      <el-option v-for="d in durationOptions" :key="d" :label="d + ' 秒'" :value="d" />
    </el-select>
  </div>
  <div class="param-row"><span>比例</span></div>
  <div class="aspect-grid" role="radiogroup" aria-label="生成比例">
    <button v-for="o in ASPECT_OPTIONS" :key="o.value" type="button" role="radio"
            class="aspect-card" :class="{ active: videoAspect === o.value }"
            :aria-checked="videoAspect === o.value" :title="o.hint"
            @click="$emit('update:videoAspect', o.value)">
      <span class="aspect-frame" :class="'frame-' + o.shape" aria-hidden="true"></span>
      <span class="aspect-label">{{ o.label }}</span>
    </button>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import logoUrl from '@/assets/dcdr-logo.png'
import UserModelDialog from '@/components/UserModelDialog.vue'
import { useModelIcons } from '@/composables/useModelIcons'
import { resolveModelBrand } from '@/utils/modelLogo'
import { creativeModelDesc } from '@/utils/modelMeta'
import { ASPECT_OPTIONS } from '@/utils/creativeAspect'

/**
 * 创作页「视频生成」控制面板（从 CreativeView 拆出，第 5 批）。
 *
 * <p>能力开关（尾帧 / 反向词 / 种子）由后端 ModelInfo.capabilities 下发，父组件算好传进来 ——
 * 子组件不猜模型能力，只按开关决定显不显示这几项。
 */
const props = defineProps({
  videoModels: { type: Array, default: () => [] },
  selectedVideoModel: { type: String, default: '' },
  videoPrompt: { type: String, default: '' },
  videoDuration: { type: Number, default: 5 },
  videoAspect: { type: String, default: '16:9' },
  videoReferImage: { type: String, default: '' },
  videoEndImage: { type: String, default: '' },
  videoNegativePrompt: { type: String, default: '' },
  videoSeed: { type: Number, default: null },
  capEndImage: { type: Boolean, default: false },
  capNegativePrompt: { type: Boolean, default: false },
  capSeed: { type: Boolean, default: false }
})
const emit = defineEmits([
  'update:selectedVideoModel', 'update:videoPrompt', 'update:videoDuration',
  'update:videoAspect', 'update:videoReferImage', 'update:videoEndImage',
  'update:videoNegativePrompt', 'update:videoSeed'
])

// 时长选项(秒)随选中模型下发(ModelInfo.durations), 未配置回退 5/10 —— 与 videoCaps 同源
const durationOptions = computed(() => {
  const d = (props.videoModels || []).find(m => m.key === props.selectedVideoModel)?.durations
  return Array.isArray(d) && d.length ? d : [5, 10]
})
// 换模型 / 套用历史参数后当前时长可能不在新模型可选值内, 回落到首项, 避免把不支持的值发给上游
watch(
  [() => props.videoDuration, durationOptions],
  ([dur, opts]) => {
    if (!opts.includes(dur)) emit('update:videoDuration', opts[0])
  },
  { immediate: true }
)

const videoFileInput = ref(null)
const videoEndFileInput = ref(null)
const dialogVisible = ref(false)
/** 下拉末尾的「新增」哨兵值：不参与模型选择，只用来打开配置弹窗 */
const CUSTOM_NEW = '__custom_new__'

// 与对话模型下拉同构：内置/自定义分组 + 品牌图标 + 一行说明
const modelIcons = useModelIcons()
const isCustom = (m) => typeof m.key === 'string' && m.key.startsWith('custom:')
const builtinModels = computed(() => (props.videoModels || []).filter((m) => !isCustom(m)))
const customModels = computed(() => (props.videoModels || []).filter(isCustom))
const iconOf = (m) => modelIcons.value[resolveModelBrand(m?.key, props.videoModels)] || ''
const descOf = (m) => creativeModelDesc(m)
/** 收起状态的触发区也带图标：与下拉项一致，一眼看出当前选的是哪家模型 */
const currentIcon = computed(() => {
  const hit = (props.videoModels || []).find((m) => m.key === props.selectedVideoModel)
  return hit ? iconOf(hit) : ''
})

function onModelChange(val) {
  if (val === CUSTOM_NEW) {
    dialogVisible.value = true
    return
  }
  emit('update:selectedVideoModel', val)
}

/** 新增成功且类型匹配时直接选中新模型，省去用户再翻一次下拉 */
function onModelSaved(payload) {
  if (payload?.id && payload.modelType === 'VIDEO') {
    emit('update:selectedVideoModel', `custom:${payload.id}`)
  }
}


function readAsDataUrl(file, key) {
  if (!file) return
  const r = new FileReader()
  r.onload = ev => emit(key, ev.target.result)
  r.readAsDataURL(file)
}
function onVideoUpload(e) { readAsDataUrl(e.target.files[0], 'update:videoReferImage') }
function onVideoEndUpload(e) { readAsDataUrl(e.target.files[0], 'update:videoEndImage') }
</script>

<style scoped src="@/styles/creative-form.css"></style>
