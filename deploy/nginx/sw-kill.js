/*
 * 自毁 Service Worker（部署在 /sw.js）。
 *
 * 用途只有一个：如果 xianda.me 这个源此前注册过任何 Service Worker（旧域名迁移、
 * 别的预览环境留下的注册、或以后接入 PWA），新包上线后旧 SW 仍会把缓存页面回给用户，
 * 表现是「改了代码但页面不变」。这个脚本被激活后会清空全部 Cache 并注销自己，
 * 然后把打开的窗口导航一次，让页面回到真正的网络请求。
 *
 * 项目本身不注册 Service Worker，所以它平时不会运行——只在存在旧注册时被浏览器拉取。
 */
self.addEventListener('install', () => {
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    (async () => {
      const keys = await caches.keys();
      await Promise.all(keys.map((k) => caches.delete(k)));
      await self.registration.unregister();
      const clients = await self.clients.matchAll({ type: 'window' });
      clients.forEach((client) => client.navigate(client.url));
    })()
  );
});

/* 兜底：万一还有请求落到这个 SW，直接走网络，不做任何缓存 */
self.addEventListener('fetch', () => {});
