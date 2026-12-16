import './style.css';
import data from './generated/project-data.json';
import { initUiFx } from './fx.js';

// ---------- 1) 填充构建时同步的动态数据 ----------
function fillVersion() {
  document.querySelectorAll('[data-version]').forEach((el) => {
    el.textContent = `v${data.version}`;
  });
}

// 数字滚动计数：数字条出现时从 0 缓动到真实值（同步自仓库的扫描结果），
// reduced-motion 时直接落定最终值
function countUp(el, target) {
  if (!el || typeof target !== 'number') return;
  const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  if (reduce) {
    el.textContent = target;
    return;
  }
  const dur = 900;
  const start = performance.now();
  const tick = (now) => {
    const p = Math.min(1, (now - start) / dur);
    const eased = 1 - Math.pow(1 - p, 3);
    el.textContent = Math.round(target * eased);
    if (p < 1) requestAnimationFrame(tick);
  };
  requestAnimationFrame(tick);
}

function fillStats() {
  const set = (id, v) => {
    const el = document.getElementById(id);
    if (el) countUp(el, v);
  };
  set('stat-java', data.stats.javaFiles);
  set('stat-controllers', data.stats.controllers);
  set('stat-views', data.stats.views);
  set('stat-docs', data.stats.docs);
  set('stat-shots', data.stats.screenshots);

  const rel = data.release;
  if (rel && rel.title) {
    const line = document.getElementById('release-line');
    if (line) line.textContent = rel.date ? `最新发布 · ${rel.date}` : '最新发布';
    const title = document.getElementById('release-title');
    if (title) title.textContent = `${rel.title}${rel.date ? `（${rel.date}）` : ''}`;
  }
  const gen = document.getElementById('generated-at');
  if (gen) {
    const d = new Date(data.generatedAt);
    gen.textContent = `同步于 ${d.toLocaleString('zh-CN', { hour12: false })}`;
  }
}

// ---------- 2) 截图墙（来自 docs/images 的同步结果，点开大图） ----------
function renderShots() {
  const grid = document.getElementById('shots-grid');
  if (!grid) return;
  grid.innerHTML = '';
  const list = data.shots || [];
  if (!list.length) {
    grid.innerHTML = '<p class="shots-loading">暂无截图：在仓库 <code>docs/images/</code> 放入图片后重新构建 / 预览即可出现。</p>';
    return;
  }
  const lightbox = document.getElementById('lightbox');
  const lbImg = document.getElementById('lightbox-img');
  const lbCap = document.getElementById('lightbox-cap');

  for (const shot of list) {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'shot reveal';
    btn.setAttribute('aria-label', `放大查看：${shot.caption}`);

    const img = document.createElement('img');
    img.src = shot.src;
    img.alt = shot.caption;
    img.loading = 'lazy';

    const cap = document.createElement('span');
    cap.className = 'shot-cap';
    cap.textContent = shot.caption.padEnd(2, '　') + '　' + shot.file;

    btn.append(img, cap);
    btn.addEventListener('click', () => {
      lbImg.src = shot.src;
      lbImg.alt = shot.caption;
      lbCap.textContent = shot.caption;
      if (typeof lightbox.showModal === 'function') lightbox.showModal();
    });
    grid.appendChild(btn);
  }
}

// ---------- 3) Hero 模式切换示意 ----------
const MODE_COPY = {
  chat: {
    note: '模式：对话 —— ToolScope 不注入文件工具，只做问答与生成。',
    prompt: '解释一下什么是响应式编程。',
    reply: '对话模式无文件工具，只做问答——同一套编排、两套工具注入，靠 sessions.mode 在数据层区分。',
  },
  agent: {
    note: '模式：空间 —— 文件工具按授权档位注入，危险命令逐条审批，产物登记后可撤回。',
    prompt: '把这个文件夹里的发票按月汇总成 xlsx，执行前先出计划。',
    reply: '计划已生成（3 步）。第 2 步涉及命令执行，需要你批准后我再在空间内执行，并登记产物清单。',
  },
};

function initModeSwitch() {
  const btns = document.querySelectorAll('[data-mode-btn]');
  const note = document.querySelector('[data-mode-note]');
  const prompt = document.querySelector('[data-mode-prompt]');
  const reply = document.querySelector('[data-mode-reply]');
  btns.forEach((btn) => {
    btn.addEventListener('click', () => {
      const mode = btn.dataset.modeBtn;
      btns.forEach((b) => {
        const active = b === btn;
        b.classList.toggle('is-active', active);
        b.setAttribute('aria-selected', String(active));
      });
      const copy = MODE_COPY[mode];
      if (copy) {
        if (note) note.textContent = copy.note;
        if (prompt) prompt.textContent = copy.prompt;
        if (reply) reply.textContent = copy.reply;
      }
    });
  });
}

// ---------- 4) 滚动入场动画（尊重 prefers-reduced-motion 时 CSS 直接显示） ----------
function initReveal() {
  const els = document.querySelectorAll('.reveal');
  if (!('IntersectionObserver' in window)) {
    els.forEach((el) => el.classList.add('in'));
    return;
  }
  const io = new IntersectionObserver(
    (entries) => {
      for (const e of entries) {
        if (e.isIntersecting) {
          e.target.classList.add('in');
          io.unobserve(e.target);
        }
      }
    },
    { threshold: 0.12 },
  );
  els.forEach((el) => io.observe(el));
}

// ---------- 5) 顶部滚动进度条 ----------
function initScrollProgress() {
  const bar = document.getElementById('scroll-progress');
  if (!bar) return;
  const onScroll = () => {
    const max = document.documentElement.scrollHeight - window.innerHeight;
    const pct = max > 0 ? (window.scrollY / max) * 100 : 0;
    bar.style.width = `${pct}%`;
  };
  window.addEventListener('scroll', onScroll, { passive: true });
  onScroll();
}

// ---------- 6) 深/浅主题切换（色板与主站 theme.css 双主题同源，见 style.css 文件头） ----------
function initThemeToggle() {
  const btn = document.getElementById('theme-toggle');
  if (!btn) return;
  const root = document.documentElement;
  const syncLabel = () => {
    const light = root.dataset.theme === 'light';
    // 按钮文案显示「点击后切到哪一档」，与主站主题切换的语义一致
    btn.textContent = light ? '深色' : '浅色';
    btn.setAttribute('aria-pressed', String(light));
    btn.setAttribute('aria-label', light ? '切换到深色主题' : '切换到浅色主题');
  };
  btn.addEventListener('click', () => {
    const next = root.dataset.theme === 'light' ? 'dark' : 'light';
    // 切换过渡与主站 theme.js 的 applyWithTransition 同口径：挂类 → 切主题 → 220ms 后摘类（reduced-motion 直接生效）
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    if (!reduce) root.classList.add('theme-switching');
    root.dataset.theme = next;
    if (!reduce) window.setTimeout(() => root.classList.remove('theme-switching'), 220);
    try {
      localStorage.setItem('dcdr-demo-theme', next);
    } catch {
      // 隐私模式等场景存不下，本次会话内切换仍有效
    }
    syncLabel();
  });
  syncLabel();
}

// ---------- 7) 架构层点击展开/收起细节 ----------
function initArchToggle() {
  document.querySelectorAll('.arch-layer').forEach((layer) => {
    layer.addEventListener('click', () => layer.classList.toggle('is-open'));
  });
}

// ---------- 8) 导航滚动高亮（区块滚到视口上部波段时点亮对应导航项，滑块由 fx.js 弹簧跟随） ----------
function initNavSpy() {
  const nav = document.querySelector('.site-nav');
  if (!nav) return;
  const links = new Map(
    [...nav.querySelectorAll('a[href^="#"]')].map((a) => [a.getAttribute('href').slice(1), a]),
  );
  const setActive = (id) => {
    links.forEach((a, key) => {
      const on = key === id;
      a.classList.toggle('is-active', on);
      if (on) a.setAttribute('aria-current', 'true');
      else a.removeAttribute('aria-current');
    });
  };
  const visible = new Set();
  const spy = new IntersectionObserver(
    (entries) => {
      entries.forEach((e) => {
        if (e.isIntersecting) visible.add(e.target.id);
        else visible.delete(e.target.id);
      });
      // 波段内取文档序最靠前的一个；都不在波段（如页首 Hero 区）则不高亮，滑块淡出
      setActive([...links.keys()].find((id) => visible.has(id)) || null);
    },
    { rootMargin: '-30% 0px -60% 0px' },
  );
  links.forEach((_a, id) => {
    const sec = document.getElementById(id);
    if (sec) spy.observe(sec);
  });
}

fillVersion();
fillStats();
renderShots();
initModeSwitch();
initReveal();
initScrollProgress();
initThemeToggle();
initArchToggle();
initNavSpy();
// 全站交互层（聚光灯/倾斜/磁吸/光晕光标/涟漪/页签滑块）：与主站 uiFx 同源手感，见 fx.js。
// 须在 renderShots 之后执行：decorate() 要给截图墙的 .shot 补挂载类。
initUiFx();
