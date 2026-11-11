const { chromium } = require('playwright-core');
(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 }, deviceScaleFactor: 2 });
  const page = await ctx.newPage();
  await page.goto('https://xianda.me/products', { waitUntil: 'networkidle', timeout: 90000 });
  await page.waitForTimeout(2500);
  const sel = await page.evaluate(() => {
    const img = document.querySelector('img[src="/products/milk.jpg"]');
    let el = img, cand = [];
    for (let i = 0; i < 6 && el; i++) { cand.push(el.className || el.tagName); el = el.parentElement; }
    return cand;
  });
  console.log('ANCESTORS', JSON.stringify(sel));
  const card = page.locator('img[src="/products/milk.jpg"]');
  await card.scrollIntoViewIfNeeded();
  await page.waitForTimeout(1200);
  await page.screenshot({ path: 'C:\\Users\\asus\\deploy_xianda\\grid_zoom.png', clip: await page.evaluate(() => {
    const img = document.querySelector('img[src="/products/milk.jpg"]');
    const r = img.closest('.product-card') ? img.closest('.product-card').getBoundingClientRect() : img.getBoundingClientRect();
    return { x: Math.max(0, r.x-10), y: Math.max(0, r.y-10), width: Math.min(1440, r.width+400), height: Math.min(700, r.height+120) };
  }) });
  await browser.close();
})();
