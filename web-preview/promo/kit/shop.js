/* 宣传页店铺上下文：按 ?shop=ID 拉取公开店铺信息，替换店名与分槽宣传图。
 * 无 shop 参数时保持模板原样（演示预览）。图片接口 404 时回落到同目录静态图。
 */
(function () {
  var id = new URLSearchParams(location.search).get('shop');
  if (!id || !/^\d+$/.test(id)) return;

  fetch('/api/public/promo-shops', { headers: { Accept: 'application/json' } })
    .then(function (r) { return r.json(); })
    .then(function (j) {
      var list = (j && j.data) || [];
      var shop = null;
      for (var i = 0; i < list.length; i++) {
        if (String(list[i].id) === id) { shop = list[i]; break; }
      }
      if (!shop) return;

      document.querySelectorAll('[data-shop-sub]').forEach(function (el) {
        el.textContent = shop.shopName || el.textContent;
      });
      document.title = (shop.shopName || '鲜达生鲜') + ' · 一个刻度';

      document.querySelectorAll('img[data-slot]').forEach(function (img) {
        var slot = img.getAttribute('data-slot');
        var local = img.getAttribute('src');
        img.addEventListener('error', function () {
          if (img.src.indexOf(local) === -1) img.src = local;
        }, { once: true });
        img.src = '/api/public/promo-img?shop=' + encodeURIComponent(id) + '&slot=' + encodeURIComponent(slot);
      });
    })
    .catch(function () {});
})();
