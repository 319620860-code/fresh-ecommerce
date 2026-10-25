/**
 * 整改回执前端新功能端到端测试（本地隔离 web-online 副本）。
 * 覆盖：§10.2 商户端 SLA 处理页 / §10.3 会员价 C 端展示 / §10.5 数量钳制、
 *       提现二次确认、localStorage 脏数据容错。
 * 运行：node tests/ui_rectify_features.cjs   （需先起 4631 隔离实例）
 */
const { chromium } = require('playwright-core');
const EXEC = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
const BASE = 'http://127.0.0.1:4631';

let PASS = 0, FAIL = 0;
function check(name, cond, detail = '') {
  if (cond) { PASS++; console.log('  PASS  %-52s %s', name, detail); }
  else { FAIL++; console.log('  FAIL  %-52s %s', name, detail); }
}

async function apiLogin(username) {
  const res = await fetch(BASE + '/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password: '123456' })
  });
  const j = await res.json();
  return j.data; // {token, user}
}

function authedContext(browser, loginData) {
  return browser.newContext({
    viewport: { width: 1280, height: 900 },
    storageState: undefined,
  }).then(async (ctx) => {
    await ctx.addInitScript(([t, u]) => {
      localStorage.setItem('fresh_token', t);
      localStorage.setItem('fresh_user', u);
    }, [loginData.token, JSON.stringify(loginData.user)]);
    return ctx;
  });
}

(async () => {
  const browser = await chromium.launch({
    executablePath: EXEC, headless: true,
    args: ['--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage']
  });

  const shop = await apiLogin('shop');
  const user = await apiLogin('user');
  console.log('准备：shop/user 登录 %s/%s', !!shop.token, !!user.token);

  // ============ T1+T1b 商户端 SLA 处理页 ============
  console.log('\n【T1 商户端 SLA 处理页】');
  {
    const ctx = await authedContext(browser, shop);
    const page = await ctx.newPage();
    const errors = [];
    page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });
    page.on('pageerror', (e) => errors.push('PAGEERR: ' + e.message));
    const apiStatus = {};
    page.on('response', (r) => {
      if (r.url().includes('/api/merchant/sla-alerts')) apiStatus[r.url()] = r.status();
    });
    await page.goto(BASE + '/merchant/sla-alerts', { waitUntil: 'load' });
    await page.waitForTimeout(2000);
    const bodyText = await page.evaluate(() => document.body.innerText);
    check('页面渲染含 SLA/履约 关键内容', /SLA|履约|告警/.test(bodyText),
      'title片段=' + (bodyText.match(/SLA[^\n]*|履约[^\n]*/) || [''])[0].slice(0, 30));
    check('列表接口 200', Object.values(apiStatus).every((s) => s === 200) && Object.keys(apiStatus).length > 0,
      JSON.stringify(apiStatus));
    check('种子告警出现在列表', bodyText.includes('FDEMO0001SHIP') || bodyText.includes('PENDING') || bodyText.includes('待处理'));
    check('无 console 错误', errors.length === 0, errors.slice(0, 3).join(' | '));

    // 处理流转：点击处理 → 二次确认 → 确认 → 告警消失/状态变化
    const handleBtn = page.locator('button', { hasText: /处理|标记/ }).first();
    if (await handleBtn.count() > 0) {
      await handleBtn.click();
      await page.waitForTimeout(800);
      // 二次确认（ElMessageBox 或 popconfirm）
      const confirmVisible = await page.locator('.el-message-box, .el-popconfirm, .el-popover:visible').count();
      check('处理前出现二次确认', confirmVisible > 0);
      const okBtn = page.locator('.el-message-box__btns button, .el-popconfirm__action button').filter({ hasText: /确定|确认/ }).first();
      if (await okBtn.count() > 0) { await okBtn.click(); await page.waitForTimeout(1500); }
      const bodyAfter = await page.evaluate(() => document.body.innerText);
      const pendingGone = !bodyAfter.includes('FDEMO0001SHIP');
      const emptyOrHandled = pendingGone || bodyAfter.includes('已处理');
      check('处理后告警流转(列表清空或标记已处理)', emptyOrHandled);
    } else {
      check('处理前出现二次确认', false, '未找到处理按钮');
    }
    await page.close(); await ctx.close();
  }

  // ============ T2 会员价 C 端展示 ============
  console.log('\n【T2 会员价 C 端展示】');
  {
    const ctx = await authedContext(browser, user);
    const page = await ctx.newPage();
    const errors = [];
    page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });
    page.on('pageerror', (e) => errors.push('PAGEERR: ' + e.message));
    let memberApiOk = false;
    page.on('response', (r) => { if (r.url().includes('/api/member/info')) memberApiOk = r.status() === 200; });
    await page.goto(BASE + '/product/7', { waitUntil: 'load' });
    await page.waitForTimeout(2000);
    const bodyText = await page.evaluate(() => document.body.innerText);
    check('member/info 接口被前端消费(200)', memberApiOk);
    check('商品详情展示会员价提示', /会员价|会员/.test(bodyText),
      '片段=' + (bodyText.match(/会员[^\n]{0,20}/) || [''])[0]);
    check('无 console 错误', errors.length === 0, errors.slice(0, 3).join(' | '));
    await page.close(); await ctx.close();
  }

  // ============ T3 下单数量钳制 ============
  console.log('\n【T3 下单数量钳制】');
  for (const q of ['0', '-5', 'abc', '99999']) {
    const ctx = await authedContext(browser, user);
    const page = await ctx.newPage();
    await page.goto(BASE + '/order-confirm?productId=7&quantity=' + q, { waitUntil: 'load' });
    await page.waitForTimeout(2000);
    const bodyText = await page.evaluate(() => document.body.innerText);
    const noNaN = !bodyText.includes('NaN');
    // 数量输入框值应为 1~999 的合法整数
    const qtyVal = await page.evaluate(() => {
      const inputs = [...document.querySelectorAll('input')];
      const el = inputs.find((i) => /数量|件/.test(i.placeholder || '') || i.className.includes('el-input__inner'));
      const boxes = [...document.querySelectorAll('.el-input-number input')];
      if (boxes.length) return boxes[0].value;
      return el ? el.value : null;
    });
    const qtyNum = Number(qtyVal);
    const clamped = qtyVal === null ? true : (Number.isFinite(qtyNum) && qtyNum >= 1 && qtyNum <= 999);
    check('quantity=%s 被钳制为合法值(1~999)'.replace('%s', q), noNaN && clamped,
      'input=%s noNaN=%s' .replace('%s', qtyVal) .replace('%s', noNaN));
    await page.close(); await ctx.close();
  }

  // ============ T5 提现二次确认 ============
  console.log('\n【T5 提现二次确认】');
  {
    const ctx = await authedContext(browser, shop);
    const page = await ctx.newPage();
    await page.goto(BASE + '/merchant/funds', { waitUntil: 'load' });
    await page.waitForTimeout(2000);
    const withdrawBtn = page.locator('button', { hasText: /提现/ }).first();
    if (await withdrawBtn.count() > 0) {
      await withdrawBtn.click();
      await page.waitForTimeout(1000);
      const dialogVisible = await page.locator('.el-dialog:visible, .el-overlay:not([style*="display: none"])').count();
      check('提现弹窗打开', dialogVisible > 0);
      // 弹窗内提交
      const submitBtn = page.locator('.el-dialog button', { hasText: /提交|申请|确认/ }).first();
      if (await submitBtn.count() > 0) {
        await submitBtn.click();
        await page.waitForTimeout(1000);
        const confirmBox = await page.locator('.el-message-box:visible').count();
        const confirmText = confirmBox ? await page.locator('.el-message-box').innerText() : '';
        check('提交后出现二次确认(明示金额/账户)', confirmBox > 0 && /确认|金额|账户|提现/.test(confirmText),
          'box=' + confirmText.slice(0, 50).replace(/\n/g, ' '));
        const cancelBtn = page.locator('.el-message-box button', { hasText: /取消/ }).first();
        if (await cancelBtn.count() > 0) await cancelBtn.click();
      } else {
        check('提交后出现二次确认(明示金额/账户)', false, '未找到弹窗提交按钮');
      }
    } else {
      check('提现弹窗打开', false, '未找到提现按钮');
    }
    await page.close(); await ctx.close();
  }

  // ============ T6 localStorage 脏数据容错 ============
  console.log('\n【T6 localStorage 脏数据容错】');
  {
    const ctx = await browser.newContext({ viewport: { width: 1280, height: 900 } });
    await ctx.addInitScript(() => {
      localStorage.setItem('fresh_user', '%%%corrupt-json{{{');
      localStorage.setItem('fresh_token', 'bad.token.here');
    });
    const page = await ctx.newPage();
    const errors = [];
    page.on('pageerror', (e) => errors.push('PAGEERR: ' + e.message));
    await page.goto(BASE + '/', { waitUntil: 'load' });
    await page.waitForTimeout(2000);
    const textLen = await page.evaluate(() => document.body.innerText.length);
    const hasContent = textLen > 50;
    check('脏 localStorage 不白屏(页面正常渲染)', hasContent && errors.length === 0,
      'textLen=%s pageerr=%s'.replace('%s', textLen).replace('%s', errors.length));
    await page.close(); await ctx.close();
  }

  await browser.close();
  console.log('\n【汇总】PASS=%d FAIL=%d', PASS, FAIL);
  process.exit(FAIL ? 1 : 0);
})().catch((e) => { console.error('ERR', e); process.exit(2); });
