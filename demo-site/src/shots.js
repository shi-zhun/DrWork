// 截图墙：分类筛选 + 主图 + Lightbox 左右切换/键盘操作。
export function initShots(data) {
  const grid = document.getElementById('shots-grid');
  if (!grid) return;
  const filters = document.getElementById('shot-filters');
  const lightbox = document.getElementById('lightbox');
  const lbImg = document.getElementById('lightbox-img');
  const lbCap = document.getElementById('lightbox-cap');
  const lbCount = document.getElementById('lightbox-count');
  const lbPrev = document.getElementById('lightbox-prev');
  const lbNext = document.getElementById('lightbox-next');
  const list = data.shots || [];

  grid.innerHTML = '';
  if (!list.length) {
    grid.innerHTML = '<p class="shots-loading">暂无截图：在仓库 <code>docs/images/</code> 放入图片后重新构建 / 预览即可出现。</p>';
    return;
  }

  const categories = ['全部', ...new Set(list.map((s) => s.category).filter(Boolean))];
  let visible = list.slice();
  let currentIndex = 0;
  const cards = [];

  if (filters) {
    filters.innerHTML = '';
    categories.forEach((cat) => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.setAttribute('role', 'tab');
      btn.dataset.filter = cat;
      btn.textContent = cat;
      const active = cat === '全部';
      btn.classList.toggle('is-active', active);
      btn.setAttribute('aria-selected', String(active));
      btn.addEventListener('click', () => setFilter(cat));
      filters.appendChild(btn);
    });
  }

  function renderCard(shot, index) {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'shot reveal';
    btn.dataset.category = shot.category || '';
    btn.setAttribute('aria-label', `放大查看：${shot.caption}`);

    const img = document.createElement('img');
    img.src = shot.src;
    img.alt = shot.caption;
    img.loading = index < 3 ? 'eager' : 'lazy';

    const zoom = document.createElement('span');
    zoom.className = 'shot-zoom';
    zoom.textContent = '点击放大';

    const cap = document.createElement('span');
    cap.className = 'shot-cap';
    const title = document.createElement('span');
    title.className = 'shot-cap-title';
    title.textContent = shot.caption;
    const tag = document.createElement('span');
    tag.className = 'shot-tag';
    tag.textContent = shot.category || '其他';
    cap.append(title, tag);

    btn.append(img, zoom, cap);
    btn.addEventListener('click', () => openLightbox(shot));
    return btn;
  }

  list.forEach((shot, i) => {
    const el = renderCard(shot, i);
    cards.push({ shot, el });
    grid.appendChild(el);
  });

  function setFilter(cat) {
    visible = cat === '全部' ? list.slice() : list.filter((s) => s.category === cat);
    if (filters) {
      filters.querySelectorAll('button').forEach((b) => {
        const on = b.dataset.filter === cat;
        b.classList.toggle('is-active', on);
        b.setAttribute('aria-selected', String(on));
      });
    }
    const visibleSet = new Set(visible);
    cards.forEach(({ shot, el }) => {
      const show = visibleSet.has(shot);
      el.hidden = !show;
      el.classList.toggle('is-featured', show && visible[0] === shot);
    });
  }

  function updateLightbox() {
    const shot = visible[currentIndex];
    if (!shot || !lbImg || !lbCap) return;
    lbImg.src = shot.src;
    lbImg.alt = shot.caption;
    lbCap.innerHTML = '';
    const title = document.createElement('span');
    title.textContent = shot.caption;
    const tag = document.createElement('span');
    tag.className = 'shot-tag';
    tag.textContent = shot.category || '其他';
    lbCap.append(title, tag);
    if (lbCount) lbCount.textContent = `${currentIndex + 1} / ${visible.length}`;
    if (lbPrev) lbPrev.disabled = visible.length <= 1;
    if (lbNext) lbNext.disabled = visible.length <= 1;
  }

  function openLightbox(shot) {
    currentIndex = Math.max(0, visible.indexOf(shot));
    updateLightbox();
    if (lightbox && typeof lightbox.showModal === 'function') lightbox.showModal();
  }

  function step(delta) {
    if (visible.length <= 1) return;
    currentIndex = (currentIndex + delta + visible.length) % visible.length;
    updateLightbox();
  }

  lbPrev?.addEventListener('click', () => step(-1));
  lbNext?.addEventListener('click', () => step(1));
  lightbox?.addEventListener('click', (e) => {
    if (e.target === lightbox) lightbox.close();
  });
  document.addEventListener('keydown', (e) => {
    if (!lightbox?.open) return;
    if (e.key === 'ArrowLeft') {
      e.preventDefault();
      step(-1);
    } else if (e.key === 'ArrowRight') {
      e.preventDefault();
      step(1);
    }
  });

  setFilter('全部');
}
