<template>
  <div v-if="pickedCount" class="picked-chips">
    <span v-if="currentAgentName" class="pchip expert">
      <span class="pchip-k">专家</span>{{ currentAgentName }}
      <button class="pchip-x tap-44" title="取消选择专家" @click="emit('remove-agent')" aria-label="取消选择专家">×</button>
    </span>
    <span v-for="kb in pickedKbs" :key="kb.id" class="pchip">
      <span class="pchip-k">库</span>{{ kb.name }}
      <button class="pchip-x tap-44" title="移出本轮" @click="emit('remove-kb', kb.id)" aria-label="移出本轮">×</button>
    </span>
    <span v-for="s in pickedSkills" :key="s.name" class="pchip">
      <span class="pchip-k">技能</span>{{ s.displayName || s.name }}
      <button class="pchip-x tap-44" title="移出本轮" @click="emit('remove-skill', s.name)" aria-label="移出本轮">×</button>
    </span>
  </div>
</template>

<script setup>
defineProps({
  pickedCount: { type: Number, default: 0 },
  currentAgentName: { type: String, default: '' },
  pickedKbs: { type: Array, default: () => [] },
  pickedSkills: { type: Array, default: () => [] }
})

const emit = defineEmits(['remove-agent', 'remove-kb', 'remove-skill'])
</script>

<style scoped>
/* 已选上下文 chips(V3.4): 加号面板收起后, "这轮带了什么"仍要可见 */
.picked-chips { display: flex; flex-wrap: wrap; gap: 6px; }
.pchip {
  display: inline-flex; align-items: center; gap: 4px; max-width: 220px;
  padding: 3px 4px 3px 8px; border-radius: 999px;
  font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1);
  background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border);
}
.pchip.expert { border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.pchip-k { flex: none; font-size: var(--dcdr-fs-xs); letter-spacing: var(--dcdr-ls-snug); color: var(--dcdr-text-3); }
.pchip-x {
  flex: none; width: 16px; height: 16px; padding: 0; border: none; border-radius: 50%;
  background: transparent; color: var(--dcdr-text-3); cursor: pointer; font-size: var(--dcdr-fs-xs); line-height: 1;
  display: inline-flex; align-items: center; justify-content: center; transition: 0.15s ease; transition-property: var(--dcdr-transition-props);
}
.pchip-x:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
</style>
