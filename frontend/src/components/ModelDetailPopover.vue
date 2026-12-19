<template>
  <!-- 模型详情（悬停模型名一行触发）。
       三格思考强度图标已下线：它只表达"强/弱"，而模型名一行本来就有位置放完整信息。
       卡片里两块设置都只落在本机（localStorage），不写账号设置、也不调后端接口 ——
       需求明确要求这两项"不需要入库"，所以没有保存按钮，滑动即生效。 -->
  <!-- show-after 300ms: 鼠标划过模型列表时不要一路弹卡片, 停一下才展开;
       hide-after 160ms 留一点容错, 从模型名移到卡片上时不会闪断。 -->
  <el-popover trigger="hover" placement="left" :width="320" :show-after="300" :hide-after="160"
              :disabled="disabled" :teleported="true" popper-class="model-detail-popper"
              :fallback-placements="['right', 'top', 'bottom']">
    <template #reference>
      <slot />
    </template>

    <!-- mousedown.stop: 滑块拖拽不能冒泡到 el-option 的选中逻辑；click.stop 同理，
         否则松开鼠标就会切模型、下拉直接收起，滑块等于没法用 -->
    <div class="md-pop" @click.stop @mousedown.stop>
      <div class="md-head">
        <div class="md-title">{{ title }}</div>
        <div v-if="subtitle" class="md-sub" :title="subtitle">{{ subtitle }}</div>
        <div v-if="tags.length" class="md-tags">
          <span v-for="t in tags" :key="t" class="md-tag">{{ t }}</span>
        </div>
      </div>

      <div class="md-sec">
        <div class="md-sec-head">
          <span class="md-k">思考强度</span>
          <span class="md-v">{{ effortText }}</span>
        </div>
        <!-- show-tooltip=false: 滑块自带的数字气泡只有档位下标(0/1/2), 对用户没有意义;
             当前档位已经在标题右侧用中文/档位名显示 -->
        <template v-if="efforts.length">
          <el-slider :model-value="effortLevel" :min="0" :max="efforts.length"
                     :step="1" show-stops :show-tooltip="false"
                     @update:model-value="onEffortSlide" />
          <div class="md-scale" aria-hidden="true">
            <span v-for="(label, i) in effortScale" :key="i" class="md-scale-item"
                  :class="{ on: effortLevel === i }"
                  :style="{ left: scalePos(i, effortScale.length) }">{{ label }}</span>
          </div>
        </template>
        <div v-else class="md-off">该模型不支持按档位调整思考强度</div>
      </div>

      <div class="md-sec">
        <div class="md-sec-head">
          <span class="md-k">上下文大小</span>
          <span class="md-v">{{ ctxText }}</span>
        </div>
        <template v-if="ctxSteps.length > 1">
          <el-slider :model-value="ctxIndex" :min="0" :max="ctxSteps.length - 1"
                     :step="1" show-stops :show-tooltip="false"
                     @update:model-value="onCtxSlide" />
          <div class="md-scale" aria-hidden="true">
            <span v-for="(label, i) in ctxScale" :key="i" class="md-scale-item"
                  :class="{ on: ctxIndex === i }"
                  :style="{ left: scalePos(i, ctxScale.length) }">{{ label }}</span>
          </div>
        </template>
        <div v-else class="md-off">
          {{ ctxWindow > 0 ? `窗口仅 ${formatWindow(ctxWindow)}，没有更小的档位` : '该模型未声明上下文窗口，无法调整' }}
        </div>
        <div class="md-tip">
          <span v-if="ctxWindow > 0">默认 {{ formatWindow(ctxWindow) }}，向下调小仅保存在本机</span>
          <span v-else>窗口由模型配置决定，未声明时无法调整</span>
          <button v-if="ctxOverride" type="button" class="md-reset" @click.stop="resetCtx">
            恢复默认
          </button>
        </div>
      </div>
    </div>
  </el-popover>
</template>

<script setup>
import { computed } from 'vue'
import { useModelStore } from '@/stores/model'
import { contextLadder, formatWindow, modelTags } from '@/utils/modelMeta'

const props = defineProps({
  /** /api/models 返回的单个模型项（含 reasoningEfforts / maxInputTokens / capabilities） */
  model: { type: Object, required: true },
  /**
   * 禁用悬浮卡片（= 立刻关闭，不只是不再响应悬停）。
   * <p>由 ModelPicker 在下拉收起时置 true：那时参照元素已被隐藏、尺寸归零，卡片若还开着
   * 会被定位到视口左上角并停到 hide-after 到点，看着就是"切换模型时左上角闪一下"。
   */
  disabled: { type: Boolean, default: false }
})

// 厂商档位 → 中文；不认识的取值原样显示（新厂商加档位不需要改这里）
const EFFORT_TEXT = { low: '低', medium: '中', high: '高', xhigh: '极高', minimal: '极简', max: '最大' }
const labelOf = (v) => EFFORT_TEXT[v] || v

const modelStore = useModelStore()

const title = computed(() => props.model?.label || props.model?.name || props.model?.key || '')
const subtitle = computed(() => {
  const m = props.model
  if (!m) return ''
  const candidates = [m.model, m.name]
  return candidates.find((v) => v && v !== title.value) || ''
})
const tags = computed(() => modelTags(props.model))

// ===== 思考强度（沿用原三格图标的语义：0 = 跟随模型默认） =====
const efforts = computed(() => props.model?.reasoningEfforts || [])
const effort = computed(() => modelStore.thinkingEffortOf(props.model?.key))
const effortLevel = computed(() => {
  const i = efforts.value.indexOf(effort.value)
  return i < 0 ? 0 : i + 1
})
const effortText = computed(() => (effortLevel.value ? labelOf(efforts.value[effortLevel.value - 1]) : '跟随模型默认'))
const effortScale = computed(() => ['默认', ...efforts.value.map(labelOf)])
/** 刻度文字按档位下标均匀落位（首尾帖边对齐，中间居中，避免长文字被弹层裁切） */
const scalePos = (i, n) => (n <= 1 ? '0%' : `${(i / (n - 1)) * 100}%`)
/** 滑块 0 档 = 不设置，写回空串让请求里不带 thinkingEffort */
const onEffortSlide = (v) => modelStore.setThinkingEffort(props.model?.key, v > 0 ? efforts.value[v - 1] : '')

// ===== 上下文大小（本机覆盖，最多调到模型声明的窗口） =====
const ctxWindow = computed(() => {
  const n = Number(props.model?.maxInputTokens)
  return Number.isFinite(n) && n > 0 ? n : 0
})
const ctxSteps = computed(() => contextLadder(ctxWindow.value))
const ctxOverride = computed(() => modelStore.contextWindowOf(props.model?.key))
/** 生效值：本机改过就用改后的，否则是模型声明的窗口；模型窗口被配置改小时按新窗口封顶 */
const ctxValue = computed(() => (ctxOverride.value > 0 ? Math.min(ctxOverride.value, ctxWindow.value) : ctxWindow.value))
const ctxText = computed(() => (ctxWindow.value > 0 ? formatWindow(ctxValue.value) : '未声明'))
const ctxIndex = computed(() => {
  const i = ctxSteps.value.indexOf(ctxValue.value)
  if (i >= 0) return i
  // 存量覆盖值落在梯子之外（模型窗口被配置改小过）：退到不超过它的最近一档
  let best = 0
  ctxSteps.value.forEach((v, idx) => { if (v <= ctxValue.value) best = idx })
  return best
})
// 每一档都标出来（300K / 600K / 模型窗口），与思考强度的刻度表达一致
const ctxScale = computed(() => ctxSteps.value.map(formatWindow))
/**
 * 滑到最后一档（= 模型声明的窗口）等价于恢复默认，不落覆盖值 ——
 * 否则 localStorage 里会留一条"改了但看起来没改"的记录，换模型后自己也分不清。
 */
const onCtxSlide = (v) => {
  const idx = Math.max(0, Math.min(ctxSteps.value.length - 1, Number(v) || 0))
  const tokens = ctxSteps.value[idx]
  modelStore.setContextWindow(props.model?.key, tokens >= ctxWindow.value ? null : tokens)
}
const resetCtx = () => modelStore.setContextWindow(props.model?.key, null)
</script>

<style scoped>
.md-pop {
  display: flex;
  flex-direction: column;
  gap: var(--dcdr-space-4);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.5;
  color: var(--dcdr-text-1);
}

.md-head {
  display: flex;
  flex-direction: column;
  gap: var(--dcdr-space-1);
  min-width: 0;
}

/* 标题独占一行、允许换行：不再与 ID 胶囊挤在同一行导致两者都截断 */
.md-title {
  font-size: var(--dcdr-fs-md);
  font-weight: var(--dcdr-fw-semibold);
  line-height: 1.35;
  color: var(--dcdr-text-1);
  overflow-wrap: anywhere;
}

/* 展示名/ID 作副标题：单行省略，完整值放 title 悬浮可见 */
.md-sub {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--dcdr-text-3);
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  line-height: 1.4;
}

.md-tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--dcdr-space-1);
  margin-top: 2px;
}

.md-tag {
  padding: 1px 8px;
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-2xs);
  line-height: 18px;
}

/* 两块设置不再套灰色小面板：用细分隔线分层，避免"卡片里再套两个框"的拥挤感 */
.md-sec {
  padding-top: var(--dcdr-space-4);
  border-top: 1px solid var(--dcdr-border);
}

.md-sec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--dcdr-space-2);
  margin-bottom: var(--dcdr-space-2);
}

.md-k {
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs);
  font-weight: var(--dcdr-fw-medium);
}

/* 当前取值用强调色胶囊托底：滑块调一下就变，扫一眼就能看到生效值 */
.md-v {
  padding: 1px 8px;
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent-soft);
  font-size: var(--dcdr-fs-2xs);
  font-weight: var(--dcdr-fw-semibold);
  line-height: 18px;
}

.md-off {
  padding: var(--dcdr-space-2) 0 2px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.md-tip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--dcdr-space-2);
  margin-top: var(--dcdr-space-3);
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  line-height: 1.55;
}

.md-reset {
  flex: none;
  padding: 0;
  border: none;
  background: transparent;
  color: var(--dcdr-accent-soft);
  font-size: var(--dcdr-fs-2xs);
  font-weight: var(--dcdr-fw-medium);
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease);
}

.md-reset:hover {
  color: var(--dcdr-accent);
  text-decoration: underline;
}

/* 滑块：更细的轨道 + 品牌蓝渐变已选区 + 描边小圆钮；两侧留白给首尾刻度文字落脚 */
.md-pop :deep(.el-slider) {
  --el-slider-height: 4px;
  --el-slider-border-radius: var(--dcdr-radius-pill);
  --el-slider-main-bg-color: var(--dcdr-accent);
  --el-slider-runway-bg-color: var(--dcdr-border);
  --el-slider-stop-bg-color: var(--dcdr-surface);
  --el-slider-button-size: 14px;
  box-sizing: border-box;
  height: 24px;
  padding: 0 10px;
}

.md-pop :deep(.el-slider__bar) {
  background: var(--dcdr-accent-grad);
}

.md-pop :deep(.el-slider__button) {
  border-width: 2px;
  border-color: var(--dcdr-accent);
  background: var(--dcdr-surface);
  box-shadow: var(--dcdr-shadow-xs);
}

/* 刻度文字自己排布（不再用 EP marks 的绝对定位）：首尾贴边、中间居中，互不挤压 */
.md-scale {
  position: relative;
  height: 18px;
  margin: var(--dcdr-space-1) 10px 0;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  line-height: 18px;
}

.md-scale-item {
  position: absolute;
  top: 0;
  transform: translateX(-50%);
  white-space: nowrap;
  transition: color var(--dcdr-dur) var(--dcdr-ease);
}

.md-scale-item:first-child {
  transform: none;
}

.md-scale-item:last-child {
  transform: translateX(-100%);
}

.md-scale-item.on {
  color: var(--dcdr-accent-soft);
  font-weight: var(--dcdr-fw-semibold);
}
</style>

<!-- 弹层容器是 teleport 到 body 的，scoped 够不到，按 popper-class 写全局样式 -->
<style>
.el-popover.model-detail-popper.el-popper {
  padding: 14px 16px 16px;
  border: 1px solid var(--dcdr-border);
  border-radius: 14px;
  background: var(--dcdr-surface);
  box-shadow: var(--dcdr-shadow-pop);
}

.el-popover.model-detail-popper.el-popper .el-popper__arrow::before {
  background: var(--dcdr-surface);
  border-color: var(--dcdr-border);
}
</style>
