/* 宣传页导流组件：页尾二维码位 + 进店链接 + ?mode=poster 长图模式
 * 用法（放在页面动画脚本之前）：
 *   <script src="kit/daoliu.js" data-shop="店名" data-qr="img/qr.png(可选)" data-link="进店链接(可选)"></script>
 * 页尾放 <div class="dl-qr"></div>：有 data-qr 用商家图，没有则按进店链接即时生成二维码。
 * 需要进店按钮时放 <a class="dl-link">文字</a>：有 data-link 走商家链接，没有回落到该店商品列表（data-shop-id）或商城首页。
 * 默认样式写在 head 最前面，页面里同名选择器可以覆盖。
 */
(function () {
  var s = document.currentScript, d = s.dataset;
  var params = new URLSearchParams(location.search);
  var poster = params.get('mode') === 'poster';
  // 商家未配置进店链接时的回落目标：优先取脚本 data-shop-id，其次取分享页 URL 的 ?shop=；进该店商品列表
  var qsShop = params.get('shop');
  var shopId = d.shopId && /^\d+$/.test(d.shopId) ? d.shopId : (/^\d+$/.test(qsShop || '') ? qsShop : '');
  var fallbackPath = shopId ? '/products?merchant=' + shopId : '/home';
  var shareCode = params.get('sharecode');
  var fallbackLink = location.origin + fallbackPath + (shareCode ? (fallbackPath.indexOf('?') >= 0 ? '&' : '?') + 'sharecode=' + encodeURIComponent(shareCode) : '');
  if (poster) {
    document.documentElement.classList.add('poster');
    var orig = window.matchMedia.bind(window);
    window.matchMedia = function (q) {
      if (/prefers-reduced-motion/.test(q)) {
        var noop = function () {};
        return { matches: /:\s*reduce/.test(q), media: q, onchange: null, addListener: noop, removeListener: noop, addEventListener: noop, removeEventListener: noop };
      }
      return orig(q);
    };
  }
  var css = [
    '.dl-qr{width:132px;height:132px;box-sizing:border-box;padding:6px;background:#fff;flex:0 0 auto}',
    '.dl-qr img{display:block;width:100%;height:100%;object-fit:contain}',
    '.dl-qr .dl-qr0{display:grid;place-items:center;width:100%;height:100%;box-sizing:border-box;border:1px dashed #999;color:#666;font-size:13px;line-height:1.5;text-align:center}',
    '.dl-link{cursor:pointer}',
    'html.poster .dl-link{display:none}'
  ].join('\n');
  function freezeViewportUnits() {
    var vh = window.innerHeight / 100, vw = window.innerWidth / 100;
    document.querySelectorAll('style').forEach(function (el) {
      el.textContent = el.textContent.replace(/(-?\d*\.?\d+)(s|d|l)?v(h|w)\b/g, function (m, n, k, axis) {
        return (parseFloat(n) * (axis === 'h' ? vh : vw)).toFixed(2) + 'px';
      });
    });
  }
  function build() {
    if (poster) freezeViewportUnits();
    var st = document.createElement('style'); st.textContent = css; document.head.insertBefore(st, document.head.firstChild);
    var esc = function (v) { return String(v == null ? '' : v).replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); };
    var validLink = function (v) { return !!v && /^(https?:|weixin:)/i.test(v); };
    var link = validLink(d.link) ? d.link : fallbackLink;
    var qrAlt = esc(d.shop || '店铺') + '二维码';
    var placeholder = '<span class="dl-qr0">二维码<br>待替换</span>';
    document.querySelectorAll('.dl-qr').forEach(function (el) {
      if (d.qr) { el.innerHTML = '<img src="' + esc(d.qr) + '" alt="' + qrAlt + '">'; return; }
      if (!window.QRCode || !validLink(link)) { el.innerHTML = placeholder; return; }
      window.QRCode.toDataURL(link, { margin: 1, width: 480, errorCorrectionLevel: 'M', color: { dark: '#0f3d2e', light: '#ffffff' } }, function (err, url) {
        el.innerHTML = err || !url ? placeholder : '<img src="' + url + '" alt="' + qrAlt + '">';
      });
    });
    document.querySelectorAll('.dl-link').forEach(function (a) {
      a.setAttribute('href', link);
      if (/^https?:/i.test(link)) { a.setAttribute('target', '_blank'); a.setAttribute('rel', 'noopener'); }
    });
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', build); else build();
})();
