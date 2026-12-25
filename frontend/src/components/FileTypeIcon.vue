<template>
  <span
    class="fti"
    :class="[`fti-${spec.tone}`, { 'fti-small': spec.small }]"
    :style="{ '--fti-size': size }"
    aria-hidden="true"
  >
    <svg v-if="spec.kind === 'html'" class="fti-shield" viewBox="0 0 24 24">
      <path d="M4 3h16l-1.45 16.2L12 21l-6.55-1.8L4 3Z" />
      <text x="12" y="16.2" text-anchor="middle">5</text>
    </svg>
    <template v-else>{{ spec.label }}</template>
  </span>
</template>

<script setup>
/** WorkBuddy 风格的彩色文件类型图标（HTML 盾牌 / JS 黄块 / TS 蓝块 …） */
defineProps({
  /** fileTypeIconOf(path) 的返回值：{ label, tone, small, kind } */
  spec: { type: Object, required: true },
  /** 图标边长（默认 16px；产物卡等处放大用） */
  size: { type: String, default: '16px' }
})
</script>

<style scoped>
.fti {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
  width: var(--fti-size, 16px);
  height: var(--fti-size, 16px);
  border-radius: calc(var(--fti-size, 16px) * 0.22);
  background: var(--dcdr-file-slate);
  color: var(--dcdr-file-on-dark);
  font-family: var(--dcdr-font-sans);
  font-size: calc(var(--fti-size, 16px) * 0.44);
  font-weight: 800;
  line-height: 1;
  letter-spacing: -0.02em;
}

.fti-small {
  font-size: calc(var(--fti-size, 16px) * 0.34);
  letter-spacing: -0.04em;
}

.fti-html { background: transparent; border-radius: 0; }
.fti-shield { display: block; width: var(--fti-size, 16px); height: var(--fti-size, 16px); }
.fti-shield path { fill: var(--dcdr-file-orange); }
.fti-shield text {
  fill: var(--dcdr-file-on-dark);
  font-family: var(--dcdr-font-sans);
  font-size: calc(var(--fti-size, 16px) * 0.625);
  font-weight: 800;
}

.fti-orange { background: var(--dcdr-file-orange); }
.fti-amber { background: var(--dcdr-file-amber); }
.fti-blue { background: var(--dcdr-file-blue); }
.fti-purple { background: var(--dcdr-file-purple); }
.fti-red { background: var(--dcdr-file-red); }
.fti-teal { background: var(--dcdr-file-teal); }
.fti-slate { background: var(--dcdr-file-slate); }

/* 浅底品牌色用深字，避免白字在黄/绿/天蓝上发虚 */
.fti-yellow { background: var(--dcdr-file-yellow); color: var(--dcdr-file-ink); border-radius: 2.5px; }
.fti-green { background: var(--dcdr-file-green); color: var(--dcdr-file-ink); }
.fti-sky { background: var(--dcdr-file-sky); color: var(--dcdr-file-ink); }
</style>
