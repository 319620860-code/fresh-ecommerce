const { chromium } = require('playwright-core');

(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 });
  const page = await ctx.newPage();
  await page.goto('https://xianda.me/', { waitUntil: 'networkidle', timeout: 90000 });
  await page.waitForTimeout(2000);
  await page.evaluate(async () => {
    for (let y = 0; y < document.body.scrollHeight; y += 500) { window.scrollTo(0, y); await new Promise(r => setTimeout(r, 120)); }
    window.scrollTo(0, 0);
  });
  await page.waitForTimeout(2000);
  const info = await page.evaluate(() => Array.from(document.images).map(img => {
    const r = img.getBoundingClientRect();
    return { src: img.getAttribute('src'), cs: img.currentSrc, complete: img.complete, nw: img.naturalWidth, w: Math.round(r.width), h: Math.round(r.height) };
  }));
  console.log('HOME_IMAGES ' + JSON.stringify(info));
  await page.screenshot({ path: 'C:\\Users\\asus\\deploy_xianda\\home_live.png', fullPage: true });

  const m = await ctx.newPage();
  await m.setViewportSize({ width: 390, height: 844 });
  await m.goto('https://xianda.me/products', { waitUntil: 'networkidle', timeout: 90000 });
  await m.waitForTimeout(2000);
  await m.screenshot({ path: 'C:\\Users\\asus\\deploy_xianda\\list_mobile.png', fullPage: false });
  await browser.close();
})();
