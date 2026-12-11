import { onUnmounted, ref, watch } from 'vue'

/**
 * 流式已进行秒数: 入参是起始时刻(ref<number|null>), 返回每秒自增的 elapsed。
 *
 * <p>为什么不让父组件拿着秒数 ref 再往下传: 秒数每秒变化, 父组件(如 ChatView)只要在模板里
 * 读了它, 整棵渲染树就跟着每秒重跑一遍。起始时刻每轮只设置一次, 把秒数收进展示组件自持后,
 * 每秒只有这个组件自己更新。startedAt 为 null(未在流式中)时 elapsed 恒 0 且不起定时器。
 */
export function useElapsed(startedAt) {
  const elapsed = ref(0)
  let timer = null
  function stop() {
    if (timer) { clearInterval(timer); timer = null }
  }
  function tick() {
    const start = startedAt.value
    elapsed.value = start ? Math.max(0, Math.floor((Date.now() - start) / 1000)) : 0
  }
  watch(startedAt, (v) => {
    stop()
    tick()
    if (v != null) timer = setInterval(tick, 1000)
  }, { immediate: true })
  onUnmounted(stop)
  return elapsed
}
