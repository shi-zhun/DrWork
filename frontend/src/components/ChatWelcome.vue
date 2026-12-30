<template>
  <div class="welcome">
    <div class="welcome-badge">
      <span class="welcome-halo" aria-hidden="true" />
      <img :src="logoUrl" class="welcome-icon" alt="Dr" />
    </div>
    <!-- 两种模式的欢迎页不只是文案不同: 快捷入口代表"这个入口默认能干什么",
         对话给看/画, 空间给读/改/跑。混用会让用户第一眼就误判这个页面能做什么 -->
    <template v-if="isAgent">
      <h2>在空间里干活</h2>
      <p>在左侧空间组头点 <b>+</b> 新建一个对话，然后让我读代码、改文件、跑构建</p>
      <div class="quick-actions">
        <button class="quick-card" @mousemove="spotlight" @click="emit('quick-send', '讲讲这个目录的结构和主要模块')">
          <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
            <path d="M3.6 7.4C3.6 6.2 4.6 5.2 5.8 5.2H9.4L11.2 7.2H18.2C19.4 7.2 20.4 8.2 20.4 9.4V17.4C20.4 18.6 19.4 19.6 18.2 19.6H5.8C4.6 19.6 3.6 18.6 3.6 17.4V7.4Z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>
            <path d="M7.4 12.2L9.6 14L7.4 15.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>
            <path d="M11.4 15.8H15.4" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>
          </svg>
          <span class="quick-text">
            <b>讲讲这个目录</b>
            <i>先看结构再动手</i>
          </span>
        </button>
        <button class="quick-card" @mousemove="spotlight" @click="emit('quick-send', '改好这个脚本并跑通构建')">
          <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
            <rect x="3.2" y="4.6" width="17.6" height="14.8" rx="2.4" stroke="currentColor" stroke-width="1.7"/>
            <path d="M7 9.6L9.6 11.8L7 14" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>
            <path d="M11.6 14H16" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>
          </svg>
          <span class="quick-text">
            <b>改好并跑通构建</b>
            <i>改文件 + 跑命令验证</i>
          </span>
        </button>
        <button class="quick-card" @mousemove="spotlight" @click="emit('quick-send', '把 README 补一下')">
          <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
            <path d="M5.4 5.2C5.4 4.1 6.3 3.2 7.4 3.2H18.4V17.6H7.4C6.3 17.6 5.4 18.5 5.4 19.6V5.2Z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>
            <path d="M18.4 17.6V20.8H7.4" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>
            <path d="M9 7.8H14.6M9 11H13" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>
          </svg>
          <span class="quick-text">
            <b>补 README</b>
            <i>读代码写文档</i>
          </span>
        </button>
      </div>
    </template>
    <template v-else>
      <h2>你好，我是 Dr</h2>
      <p>文字对话、图片理解、视频分析，也可以直接让我画</p>
      <div class="quick-actions">
        <button class="quick-card" @mousemove="spotlight" @click="emit('quick-send', '帮我分析这张图片')">
          <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
            <rect x="3.2" y="4.4" width="17.6" height="15.2" rx="2.6" stroke="currentColor" stroke-width="1.7"/>
            <circle cx="8.8" cy="9.8" r="1.7" stroke="currentColor" stroke-width="1.7"/>
            <path d="M3.6 16.8L8.4 12.6L13 16.8L16.4 14L20.4 17.4" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>
          </svg>
          <span class="quick-text">
            <b>图片理解</b>
            <i>上传截图或照片</i>
          </span>
        </button>
        <button class="quick-card" @mousemove="spotlight" @click="emit('quick-send', '描述这个视频的内容')">
          <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
            <rect x="3.2" y="5.4" width="13.4" height="13.2" rx="2.4" stroke="currentColor" stroke-width="1.7"/>
            <path d="M16.6 10.4L20.4 8.2V15.8L16.6 13.6" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>
            <path d="M6.8 9.4H11.4M6.8 12.2H10" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>
          </svg>
          <span class="quick-text">
            <b>视频分析</b>
            <i>逐帧理解与摘要</i>
          </span>
        </button>
        <button class="quick-card" @mousemove="spotlight" @click="emit('quick-send', '帮我创作一张图片')">
          <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
            <path d="M12 3.4L13.6 8.8L19 10.4L13.6 12L12 17.4L10.4 12L5 10.4L10.4 8.8L12 3.4Z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>
            <path d="M18.2 15.6L18.9 17.7L21 18.4L18.9 19.1L18.2 21.2L17.5 19.1L15.4 18.4L17.5 17.7L18.2 15.6Z" stroke="currentColor" stroke-width="1.5" stroke-linejoin="round"/>
          </svg>
          <span class="quick-text">
            <b>AI 绘图</b>
            <i>用一句话生成图片</i>
          </span>
        </button>
      </div>
    </template>
    <div class="welcome-hint mono">
      {{ isAgent
        ? 'Enter 发送 · Shift + Enter 换行 · 文件改动可撤回，命令不可撤回'
        : 'Enter 发送 · Shift + Enter 换行 · 支持图片与视频附件' }}
    </div>
    <TodayBriefing
      :inbox="inbox"
      :sessions="sessions"
      :is-agent="isAgent"
      @open-inbox="emit('open-inbox')"
      @open-session="(id) => emit('open-session', id)"
      @send="(text) => emit('quick-send', text)"
    />
  </div>
</template>

<script setup>
import logoUrl from '@/assets/dcdr-logo.png'
import TodayBriefing from '@/components/TodayBriefing.vue'

defineProps({
  isAgent: { type: Boolean, default: false },
  inbox: { type: Object, default: () => ({ count: 0, items: [] }) },
  sessions: { type: Array, default: () => [] }
})

const emit = defineEmits(['quick-send', 'open-session', 'open-inbox'])

/**
 * 快捷卡聚光灯: 把鼠标位置写成 CSS 变量, ::before 径向光跟随在变暗的卡面上游走。
 * 只写 --mx/--my 两个幂等变量, 无状态无监听清理问题; 静态样式见 .quick-card::before。
 */
function spotlight(e) {
  const t = e.currentTarget
  const r = t.getBoundingClientRect()
  t.style.setProperty('--mx', `${((e.clientX - r.left) / r.width) * 100}%`)
  t.style.setProperty('--my', `${((e.clientY - r.top) / r.height) * 100}%`)
}
</script>

<style scoped>
/* 欢迎页 */
.welcome { text-align: center; padding-top: 36px; max-width: 620px; margin: 0 auto; }
/* margin 左右 auto 才是居中: img 是块级元素, 父级的 text-align:center 管不到它 —— 之前只有下边距,
   logo 因此贴着容器左缘、和居中的标题错位(看起来"图放歪了") */
.welcome-icon { display: block; margin: 0 auto 18px; width: 64px; height: 64px; border-radius: var(--dcdr-radius-card); object-fit: cover; box-shadow: var(--dcdr-shadow-card), 0 0 0 1px var(--dcdr-border); position: relative; }

/* Logo 光晕: 品牌三色 conic 大 blur 缓慢自转, 静置时只是柔光, 转起来有"活着的气息";
   只旋转 transform, 不逐帧重绘渐变。 */
.welcome-badge { position: relative; display: inline-block; }
.welcome-halo {
  position: absolute; top: 50%; left: 50%;
  width: 104px; height: 104px; margin: -56px 0 0 -52px;
  border-radius: 36px; pointer-events: none;
  /* 光晕跟随强调色预设: 青瓷/琥珀主题下不再残留蓝紫 */
  background: conic-gradient(from 0deg,
    color-mix(in srgb, var(--dcdr-accent) 70%, transparent),
    color-mix(in srgb, var(--dcdr-accent-2) 62%, transparent),
    color-mix(in srgb, var(--dcdr-success) 55%, transparent),
    color-mix(in srgb, var(--dcdr-accent) 70%, transparent));
  filter: blur(22px); opacity: .7;
  animation: welcome-halo-spin 12s linear infinite;
}
@keyframes welcome-halo-spin { to { transform: rotate(360deg); } }

/* 入场交错: badge→标题→副文→快捷卡→提示, 每层延后 80ms, 只动 opacity/transform */
.welcome > * { animation: welcome-in .55s cubic-bezier(.2,.8,.2,1) both; }
.welcome > *:nth-child(2) { animation-delay: .08s; }
.welcome > *:nth-child(3) { animation-delay: .16s; }
.welcome > *:nth-child(4) { animation-delay: .24s; }
.welcome > *:nth-child(5) { animation-delay: .32s; }
@keyframes welcome-in { from { opacity: 0; transform: translateY(10px); } to { opacity: 1; transform: translateY(0); } }

@media (prefers-reduced-motion: reduce) {
  .welcome > * { animation: none; }
  .welcome-halo { animation: none; }
  .quick-card::before { display: none; }
}
.welcome h2 { font-size: var(--dcdr-fs-4xl); color: var(--dcdr-text-1); margin-bottom: 8px; font-weight: var(--dcdr-fw-bold); letter-spacing: -0.2px; }
.welcome p { color: var(--dcdr-text-2); font-size: var(--dcdr-fs-sm); margin-bottom: 24px; }

/* 快捷入口：线性图形 + 双行文案，不用 emoji —— emoji 在深色底上自带彩色描边，
   和整套 1.7px 线性图标不是一套语言，且各平台字形差异大。 */
.quick-actions { display: flex; gap: 8px; justify-content: center; flex-wrap: wrap; }
.quick-card {
  display: flex; align-items: center; gap: 8px; padding: 10px 12px; text-align: left; position: relative; overflow: hidden;
  background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  cursor: pointer; font-family: inherit; transition: border-color 0.18s ease, background 0.18s ease, transform 0.18s ease;
}
/* 聚光灯层: @mousemove 写入 --mx/--my(见 spotlight()), 光只在卡面内, 不接管点击 */
.quick-card::before {
  content: ''; position: absolute; inset: 0; pointer-events: none; opacity: 0;
  background: radial-gradient(180px circle at var(--mx, 50%) var(--my, 50%), var(--dcdr-accent-wash), transparent 65%);
  transition: opacity 0.25s ease;
}
.quick-card:hover::before { opacity: 1; }
.quick-icon, .quick-text { position: relative; }
.quick-card:hover { border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); transform: translateY(-1px); }
.quick-card:active { transform: translateY(0) scale(0.99); }
.quick-icon { width: 18px; height: 18px; flex: none; color: var(--dcdr-accent); }
.quick-text { display: flex; flex-direction: column; gap: 2px; }
.quick-text b { font-size: var(--dcdr-fs-sm); font-weight: var(--dcdr-fw-medium); color: var(--dcdr-text-1); }
.quick-text i { font-size: var(--dcdr-fs-xs); font-style: normal; color: var(--dcdr-text-3); }
.welcome-hint { margin-top: 22px; font-size: var(--dcdr-fs-xs); letter-spacing: var(--dcdr-ls-snug); color: var(--dcdr-text-3); }
</style>
