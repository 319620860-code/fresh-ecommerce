/* 首屏接口预取：在 HTML 解析阶段就发起首页 5 个公开 GET，
   与入口 JS / 样式并行下载，省掉「等入口 JS 下载并执行完才发请求」这一整跳。

   动机：线上链路是 中国 → Cloudflare 边缘 → cloudflared 隧道 → 杭州源站，
   RTT 远高于同机部署。首屏数据若等到应用初始化后才发，冷态会白等 1~3 秒。

   为什么放在 public/prefetch/ 而不是 src/：
   - 由 vite 打包的 module 入口默认 defer，要等 DOM 解析完（甚至等 CSSOM）才执行，
     且实测 vite 不会把带 async 的 module script 当入口，产物里直接丢失；
   - 这里用普通 async 脚本：下载完立即执行，不等解析、不等样式表。
   后端对 /prefetch/** 下 365 天 immutable 缓存，热态零请求。

   约定：
   - 结果挂在 window.__HOME_PREFETCH__，由 src/api/request.js 的请求拦截器消费：
     命中后把 config.adapter 换掉，调用方（含 api/category.js 的去重缓存）完全无感知。
   - 鉴权头与 request.js 一致（Authorization + X-Auth-Token 同时带），
     否则已登录用户会取到匿名的热度推荐，属于功能退化。
   - 这里不做任何业务判断；失败就 reject，请求层自动回退到真实网络请求。 */
(function () {
  if (typeof fetch !== 'function' || window.__HOME_PREFETCH__) return

  // 首页楼层用的四个接口只有 / 会消费；其余路由（商品详情、列表等）预取它们纯属浪费带宽。
  // 分类树是顶栏导航的数据源，全站每个页面都要，所以非首页时只预取它。
  var ENDPOINTS =
    window.location.pathname === '/'
      ? [
          '/api/products/recommend?limit=8',
          '/api/categories',
          '/api/seckills',
          '/api/presales',
          '/api/blind-boxes'
        ]
      : ['/api/categories']

  var headers = {}
  try {
    var token = localStorage.getItem('fresh_token')
    if (token) {
      headers.Authorization = 'Bearer ' + token
      // 线上网关会丢弃 Authorization，只透传自定义头；两个都带才能两边都通
      headers['X-Auth-Token'] = token
    }
  } catch (e) {
    /* 隐私模式等存储不可用时按匿名取，不影响页面后续请求 */
  }

  var bag = {}
  window.__HOME_PREFETCH__ = bag
  for (var i = 0; i < ENDPOINTS.length; i++) {
    bag[ENDPOINTS[i]] = fetch(ENDPOINTS[i], {
      headers: headers,
      credentials: 'same-origin'
    }).then(function (r) {
      if (!r.ok) throw new Error('HTTP ' + r.status)
      return r.json()
    })
  }
})()
