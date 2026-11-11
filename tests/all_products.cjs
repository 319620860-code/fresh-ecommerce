const { chromium } = require('playwright-core');
(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true });
  const ctx = await browser.newContext({ viewport: { width: 390, height: 900 }, deviceScaleFactor: 2 });
  const page = await ctx.newPage();
  const bad = [];
  page.on('response', (r) => { if (/\.(jpe?g|webp|avif)(\?|$)/.test(r.url()) && r.status() >= 400) bad.push([r.status(), r.url()]); });
  page.on('requestfailed', (r) => bad.push(['REQFAIL', r.url()]));
  const out = [];
  for (let id = 1; id <= 16; id++) {
    await page.goto('https://xianda.me/product/' + id, { waitUntil: 'networkidle', timeout: 90000 });
    await page.waitForTimeout(1200);
    const r = await page.evaluate(() => Array.from(document.images).map(i => ({
      s: i.getAttribute('src'), cs: i.currentSrc, c: i.complete, nw: i.naturalWidth, cls: i.className
    })));
    const broken = r.filter(x => x.nw === 0);
    out.push({ id, total: r.length, broken: broken.length, detail: broken.map(b => b.s + ' | ' + b.cls) });
  }
  console.log('RESULT ' + JSON.stringify(out));
  console.log('BAD ' + JSON.stringify(bad));
  await browser.close();
})();
