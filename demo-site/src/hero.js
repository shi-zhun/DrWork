// 首屏模式切换：切换真实运行截图（图片缺失时回退到示意窗口并同步文案）。
const MODE_COPY = {
  chat: {
    title: 'DrWork · 对话模式',
    img: '02-chat.png',
    alt: 'DrWork 对话模式真实运行截图：知识库检索引用与流式回答',
    caption: '对话模式：知识库检索引用、流式回答与追问建议',
    note: '模式：对话 —— ToolScope 不注入文件工具，只做问答与生成。',
    prompt: '解释一下什么是响应式编程。',
    reply: '对话模式无文件工具，只做问答——同一套编排、两套工具注入，靠 sessions.mode 在数据层区分。',
  },
  agent: {
    title: 'DrWork · 空间模式',
    img: '11-workspace-product.png',
    alt: 'DrWork 空间模式真实运行截图：对话、文件改动与 HTML 产物预览同屏',
    caption: '空间模式：对话、文件改动与 HTML 产物预览同屏',
    note: '模式：空间 —— 文件工具按授权档位注入，危险命令逐条审批，产物登记后可撤回。',
    prompt: '把这个文件夹里的发票按月汇总成 xlsx，执行前先出计划。',
    reply: '计划已生成（3 步）。第 2 步涉及命令执行，需要你批准后我再在空间内执行，并登记产物清单。',
  },
};

export function initHero(data) {
  const shotMap = new Map((data.shots || []).map((s) => [s.file, s.src]));
  const root = document.querySelector('[data-hero-shot]');
  const img = document.querySelector('[data-hero-img]');
  const fallback = document.querySelector('[data-hero-fallback]');
  const title = document.querySelector('[data-hero-title]');
  const caption = document.querySelector('[data-hero-caption]');
  const note = document.querySelector('[data-mode-note]');
  const prompt = document.querySelector('[data-mode-prompt]');
  const reply = document.querySelector('[data-mode-reply]');
  const btns = document.querySelectorAll('[data-mode-btn]');

  const showFallback = () => {
    if (root) root.classList.add('is-fallback');
    if (img) img.hidden = true;
    if (fallback) fallback.hidden = false;
  };
  const showImage = () => {
    if (root) root.classList.remove('is-fallback');
    if (img) img.hidden = false;
    if (fallback) fallback.hidden = true;
  };

  if (img) {
    img.addEventListener('error', showFallback);
    img.addEventListener('load', showImage);
    // 图片在脚本执行前就已加载失败（缓存/同步缺失）时直接回退
    if (img.complete && img.naturalWidth === 0) showFallback();
  }

  const apply = (mode) => {
    const copy = MODE_COPY[mode] || MODE_COPY.agent;
    btns.forEach((b) => {
      const active = b.dataset.modeBtn === mode;
      b.classList.toggle('is-active', active);
      b.setAttribute('aria-selected', String(active));
    });
    if (title) title.textContent = copy.title;
    if (caption) caption.textContent = copy.caption;
    if (note) note.textContent = copy.note;
    if (prompt) prompt.textContent = copy.prompt;
    if (reply) reply.textContent = copy.reply;
    if (img) {
      const src = shotMap.get(copy.img) || `shots/${copy.img}`;
      if (img.getAttribute('src') !== src) {
        img.src = src;
        img.alt = copy.alt;
      }
    }
  };

  btns.forEach((btn) => {
    btn.addEventListener('click', () => apply(btn.dataset.modeBtn));
  });
  // 初始状态与 HTML 默认一致：空间模式
  apply('agent');
}
