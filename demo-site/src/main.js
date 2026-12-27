import './style.css';
import data from './generated/project-data.json';
import { initUiFx } from './fx.js';
import {
  fillVersion,
  fillStats,
  initReveal,
  initScrollProgress,
  initThemeToggle,
  initArchToggle,
  initNavSpy,
} from './ui.js';
import { initHero } from './hero.js';
import { initShots } from './shots.js';

fillVersion();
fillStats();
initShots(data);
initHero(data);
initReveal();
initScrollProgress();
initThemeToggle();
initArchToggle();
initNavSpy();
// 全站交互层（聚光灯/倾斜/磁吸/光晕光标/涟漪/页签滑块）：与主站 uiFx 同源手感，见 fx.js。
// 须在 initShots 之后执行：decorate() 要给截图墙的 .shot 补挂载类，并给筛选页签注册滑块。
initUiFx();
