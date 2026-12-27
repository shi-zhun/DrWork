import data from './generated/project-data.json';

// ---------- 1) 填充构建时同步的动态数据 ----------
export function fillVersion() {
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

export function fillStats() {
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
    if (title) title.textContent = rel.date ? `最新发布 · ${rel.date}` : '最新发布';
  }
  const gen = document.getElementById('generated-at');
  if (gen) {
    const d = new Date(data.generatedAt);
    gen.textContent = `同步于 ${d.toLocaleString('zh-CN', { hour12: false })}`;
  }
}

// ---------- 2) 滚动入场动画（尊重 prefers-reduced-motion 时 CSS 直接显示） ----------
export function initReveal() {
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

// ---------- 3) 顶部滚动进度条 ----------
export function initScrollProgress() {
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

// ---------- 4) 深/浅主题切换（色板与主站 theme.css 双主题同源，见 styles/tokens.css） ----------
export function initThemeToggle() {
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

// ---------- 5) 架构层点击/键盘展开收起细节 ----------
export function initArchToggle() {
  document.querySelectorAll('.arch-layer').forEach((layer) => {
    const toggle = () => {
      const open = layer.classList.toggle('is-open');
      layer.setAttribute('aria-expanded', String(open));
    };
    layer.addEventListener('click', toggle);
    layer.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault();
        toggle();
      }
    });
  });
}

// ---------- 6) 导航滚动高亮（区块滚到视口上部波段时点亮对应导航项，滑块由 fx.js 弹簧跟随） ----------
export function initNavSpy() {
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
