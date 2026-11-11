const { chromium } = require('playwright-core');

(async () => {
  const browser = await chromium.launch({ channel: 'msedge', headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 });
  const page = await ctx.newPage();
  const fails = [];
  page.on('response', (r) => {
    const u = r.url();
    if (/\.(jpe?g|webp|avif|svg)(\?|$)/.test(u)) {
      if (r.status() >= 400) fails.push([r.status(), u]);
    }
  });
  page.on('requestfailed', (r) => fails.push(['REQFAIL', r.url(), r.failure() && r.failure().errorText]));

  await page.goto('https://xianda.me/products', { waitUntil: 'networkidle', timeout: 90000 });
  await page.waitForTimeout(1500);
  await page.evaluate(async () => {
    for (let y = 0; y < document.body.scrollHeight; y += 600) {
      window.scrollTo(0, y);
      await new Promise((r) => setTimeout(r, 120));
    }
    window.scrollTo(0, 0);
  });
  await page.waitForTimeout(2000);

  const list = await page.evaluate(() => Array.from(document.images).map((img) => {
    const pic = img.closest('picture');
    const srcs = pic ? Array.from(pic.querySelectorAll('source')).map((s) => s.getAttribute('srcset')) : [];
    const r = img.getBoundingClientRect();
    return {
      src: img.getAttribute('src'),
      currentSrc: img.currentSrc,
      complete: img.complete,
      nw: img.naturalWidth,
      nh: img.naturalHeight,
      completeAttr: img.getAttribute('width'),
      rect: [Math.round(r.width), Math.round(r.height)],
      sources: srcs
    };
  }));
  console.log('LIST_IMAGES ' + JSON.stringify(list, null, 1));
  console.log('FAILS ' + JSON.stringify(fails));
  await page.screenshot({ path: 'C:\\Users\\asus\\deploy_xianda\\list_live.png', fullPage: true });

  await page.goto('https://xianda.me/product/14', { waitUntil: 'networkidle', timeout: 90000 });
  await page.waitForTimeout(2500);
  const detail = await page.evaluate(() => Array.from(document.images).map((img) => {
    const r = img.getBoundingClientRect();
    return { src: img.getAttribute('src'), currentSrc: img.currentSrc, complete: img.complete, nw: img.naturalWidth, nh: img.naturalHeight, rect: [Math.round(r.width), Math.round(r.height)] };
  }));
  console.log('DETAIL_IMAGES ' + JSON.stringify(detail, null, 1));
  await page.screenshot({ path: 'C:\\Users\\asus\\deploy_xianda\\detail14_live.png', fullPage: true });
  await browser.close();
})();
