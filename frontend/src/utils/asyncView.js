import { defineAsyncComponent } from 'vue'
import PageLoading from '@/components/PageLoading.vue'
import PageLoadError from '@/components/PageLoadError.vue'

/**
 * 视图按需加载的统一套法（App.vue 一级视图与三个工作台的二级页签共用）。
 *
 * <p>拆包有个代价: chunk 到货之前组件并不存在, 切过去那一下内容区是空的 —— 点了像没反应。
 * 所以统一套一层: 下载超过 120ms 才显示加载画面(更快的不要闪一下);
 * 下载失败(发版后旧标签点新入口, 旧 chunk 已 404)显示"刷新页面"而不是永久空白。
 */
export const asyncView = (loader) => defineAsyncComponent({
  loader,
  loadingComponent: PageLoading,
  errorComponent: PageLoadError,
  delay: 120,
  timeout: 20000
})
