const B = process.env.LIVE_URL || 'https://xianda-fresh-37800.app.workbuddy.host';
const SC = require('./lib/live-site.cjs').scParam();
let pass = 0, fail = 0;
function ok(c, name, extra) { if (c) { pass++; console.log('  ✔ ' + name); } else { fail++; console.log('  ✘ ' + name + (extra ? ' | ' + extra : '')); } }
async function api(method, path, opts = {}) {
  const h = { 'Content-Type': 'application/json' };
  if (opts.token) h['X-Auth-Token'] = opts.token;
  const sep = path.includes('?') ? '&' : '?';
  const r = await fetch(B + path + sep + SC, { method, headers: h, body: opts.body ? JSON.stringify(opts.body) : undefined });
  let j = null; try { j = await r.json(); } catch (e) {}
  return { status: r.status, json: j, headers: r.headers };
}
(async () => {
  console.log('== 线上静态资源与上传链路验证 ==');
  // 1) 苹果图（此前显示占位符的）
  const apple = await fetch(B + '/products/apple-matte.png?' + SC);
  ok(apple.status === 200 && (apple.headers.get('content-type') || '').startsWith('image/'), '苹果商品图可访问（200 + image/png）', apple.status + ' ' + apple.headers.get('content-type'));
  // 2) 缺失图片应明确 404（不再被 HTML 冒充）
  const miss = await fetch(B + '/products/no-such-image.png?' + SC);
  ok(miss.status === 404, '缺失图片返回明确 404', 'status=' + miss.status);
  // 3) SPA 深链回退仍正常
  const spa = await fetch(B + '/home?' + SC);
  ok(spa.status === 200 && (spa.headers.get('content-type') || '').includes('html'), 'SPA 路由回退正常');
  // 4) 商家登录 + 真实上传 + 立即可访问
  const slogin = await api('POST', '/api/auth/login', { body: { username: 'shop', password: '123456' } });
  const shopTok = slogin.json.data.token;
  ok(!!shopTok, '商家登录');
  // 1x1 透明 PNG
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64');
  const form = new FormData();
  form.append('file', new Blob([png], { type: 'image/png' }), 'verify.png');
  const up = await fetch(B + '/api/upload/image?' + SC, { method: 'POST', headers: { 'X-Auth-Token': shopTok }, body: form });
  const upJson = await up.json();
  ok(up.status === 200 && upJson.code === 200 && upJson.data.startsWith('/products/p_'), '商家上传图片', JSON.stringify(upJson).slice(0, 120));
  const got = await fetch(B + upJson.data + '?' + SC);
  ok(got.status === 200 && (got.headers.get('content-type') || '').startsWith('image/'), '上传图片立即可访问（修复 uploads/products 回退）', got.status + ' ' + got.headers.get('content-type'));
  // 5) 推荐接口苹果图字段
  const rec = await api('GET', '/api/products/recommend');
  const appleRec = rec.json.data.find(p => p.name.includes('苹果'));
  ok(appleRec && appleRec.mainImage === '/products/apple-matte.png', '推荐接口返回正确图片路径');
  console.log('\n验证结果: ' + pass + ' 通过 / ' + fail + ' 失败');
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error('ERR', e); process.exit(1); });
