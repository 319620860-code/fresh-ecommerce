# -*- coding: utf-8 -*-
"""首屏关键路径瀑布分析。

first_paint.py 只给聚合指标（FCP/LCP），回答不了「该砍哪一跳」。
这里把首页冷启动的每条资源按时间轴打出来，并单独抽出关键路径：
  文档 → 入口脚本 → 路由 chunk → 首个 XHR/fetch
定位「串行等待」发生在哪两跳之间。

输出：按开始时间排序的资源表（只列脚本/XHR/文档），以及关键路径耗时分解。
"""
import os

from playwright.sync_api import sync_playwright

CHROME = r"C:\Program Files\Google\Chrome\Application\chrome.exe"
BASE = os.environ.get("XIanda_BASE", "https://www.xianda.me")
TARGET = os.environ.get("XIanda_PATH", "/")

COLLECT = """
() => {
  const nav = performance.getEntriesByType('navigation')[0] || {};
  const res = performance.getEntriesByType('resource') || [];
  const pick = (t) => res.filter(r => r.initiatorType === t);
  return {
    nav: {
      dns: Math.round(nav.domainLookupEnd - nav.domainLookupStart),
      connect: Math.round(nav.connectEnd - nav.connectStart),
      ttfb: Math.round(nav.responseStart),
      html: Math.round(nav.responseEnd - nav.responseStart),
      dcl: Math.round(nav.domContentLoadedEventEnd),
      load: Math.round(nav.loadEventEnd)
    },
    scripts: pick('script').map(r => ({
      name: r.name.split('/').pop(), start: Math.round(r.startTime),
      dur: Math.round(r.duration), size: r.transferSize
    })),
    xhr: res.filter(r => r.initiatorType === 'xmlhttprequest' || r.initiatorType === 'fetch')
      .map(r => ({ name: r.name.replace(location.origin, ''), start: Math.round(r.startTime),
                   dur: Math.round(r.duration), size: r.transferSize })),
    links: pick('link').map(r => ({
      name: r.name.split('/').pop(), start: Math.round(r.startTime), dur: Math.round(r.duration)
    })).slice(0, 12),
    imgCount: res.filter(r => r.initiatorType === 'img').length,
    total: res.length
  };
}
"""


def main():
    with sync_playwright() as p:
        browser = p.chromium.launch(executable_path=CHROME, headless=True,
                                    args=["--no-sandbox", "--disable-dev-shm-usage"])
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        page = ctx.new_page()
        page.goto(BASE + TARGET, wait_until="load", timeout=60000)
        page.wait_for_timeout(3000)
        d = page.evaluate(COLLECT)
        ctx.close()
        browser.close()

    n = d["nav"]
    print(f"=== 文档 {TARGET} ===")
    print(f"  DNS {n['dns']}ms ｜ 建连 {n['connect']}ms ｜ TTFB {n['ttfb']}ms ｜ "
          f"HTML 下载 {n['html']}ms ｜ DOMReady {n['dcl']}ms ｜ load {n['load']}ms")

    print(f"\n=== 脚本按开始时间排序（共 {len(d['scripts'])} 个）===")
    for s in sorted(d["scripts"], key=lambda x: x["start"])[:12]:
        print(f"  {s['start']:>5}ms 起，耗时 {s['dur']:>4}ms  {s['size']/1024:>6.1f}KB  {s['name']}")

    print(f"\n=== 接口请求（{len(d['xhr'])} 个）===")
    for x in sorted(d["xhr"], key=lambda y: y["start"]):
        print(f"  {x['start']:>5}ms 起，耗时 {x['dur']:>4}ms  {x['size']/1024:>6.1f}KB  {x['name'][:70]}")

    print(f"\n=== 预加载/预连接（link，前 12 个）===")
    for l in sorted(d["links"], key=lambda x: x["start"]):
        print(f"  {l['start']:>5}ms 起，耗时 {l['dur']:>4}ms  {l['name'][:60]}")

    print(f"\n=== 汇总 ===")
    print(f"  图片 {d['imgCount']} 个 ｜ 资源总数 {d['total']} 个")

    # 关键路径推演：入口脚本 → 路由 chunk → 首个接口
    scripts = sorted(d["scripts"], key=lambda x: x["start"])
    first_api = min([x["start"] for x in d["xhr"]], default=0)
    print(f"\n关键路径推演：")
    if scripts:
        s0 = scripts[0]
        print(f"  ① HTML 到达 {n['ttfb']}ms")
        print(f"  ② 入口脚本 {s0['name']} 于 {s0['start']}ms 开始，{s0['start'] + s0['dur']}ms 完成")
        if len(scripts) > 1:
            s1 = [s for s in scripts if s["start"] > s0["start"] + 20]
            if s1:
                print(f"  ③ 后续脚本 {s1[0]['name']} 于 {s1[0]['start']}ms 开始"
                      f"（与②之间空等 {s1[0]['start'] - (s0['start'] + s0['dur'])}ms）")
        print(f"  ④ 首个接口于 {first_api}ms 发起")
        print(f"  → 从 HTML 到首个接口发起：{first_api}ms（{first_api - n['ttfb']}ms 花在脚本链上）")


if __name__ == "__main__":
    main()
