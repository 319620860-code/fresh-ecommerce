import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const frontend = path.resolve(here, '..');
const repo = path.resolve(frontend, '..');
const dist = path.join(frontend, 'dist');
const staticDir = path.join(repo, 'backend', 'src', 'main', 'resources', 'static');
const promo = path.join(repo, 'web-preview', 'promo');

if (!fs.existsSync(path.join(dist, 'index.html'))) {
  console.error('[sync-static] dist/index.html 不存在，请先执行 vite build');
  process.exit(1);
}

fs.cpSync(dist, staticDir, { recursive: true, force: true });
console.log('[sync-static] dist -> ' + staticDir);

if (fs.existsSync(path.join(promo, 'index.html'))) {
  fs.cpSync(promo, path.join(staticDir, 'promo'), { recursive: true, force: true });
  console.log('[sync-static] web-preview/promo -> ' + path.join(staticDir, 'promo'));
} else {
  console.error('[sync-static] web-preview/promo/index.html 不存在');
  process.exit(1);
}

for (const rel of ['index.html', 'promo/index.html', 'promo/kit/shop.js', 'promo/kit/daoliu.js']) {
  if (!fs.existsSync(path.join(staticDir, rel))) {
    console.error('[sync-static] 缺少 ' + rel);
    process.exit(1);
  }
}
console.log('[sync-static] OK');
