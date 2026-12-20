# -*- coding: utf-8 -*-
"""生产环境首屏时序实测。

补充「接口级压测」看不到的那一半：真实浏览器从输入网址到看到内容的完整时序，
包含 HTML 下载、JS/CSS 拉取、接口并行、首屏绘制。

测三类页面：首页、商品列表、商品详情。每页跑冷/热两遍：
  冷 = 新建上下文（无缓存），模拟首次访问
  热 = 同一上下文二次导航（浏览器缓存命中），模拟站内跳转

输出：TTFB / FCP / LCP / DOMContentLoaded / load、资源数、失败请求、控制台错误。
"""
import json
import os
import sys
import tempfile

from playwright.sync_api import sync_playwright

CHROME = r"C:\Program Files\Google\Chrome\Application\chrome.exe"
BASE = os.environ.get("XIanda_BASE", "https://www.xianda.me")
OUT = os.environ.get("XIanda_SHOTS") or os.path.join(tempfile.gettempdir(), "xianda-visual-shots")

PAGES = [
    {"path": "/", "name": "首页"},
    {"path": "/products", "name": "商品列表"},
    {"path": "/product/7", "name": "商品详情"},
]

LCP_SCRIPT = """
window.__lcp = 0;
try {
  new PerformanceObserver((list) => {
    const e = list.getEntries();
    if (e.length) window.__lcp = e[e.length - 1].startTime;
  }).observe({ type: 'largest-contentful-paint', buffered: true });
} catch (err) {}
"""

COLLECT = """
() => {
  const nav = performance.getEntriesByType('navigation')[0] || {};
  const paints = performance.getEntriesByType('paint') || [];
  const fcp = (paints.find(p => p.name === 'first-contentful-paint') || {}).startTime || 0;
  const res = performance.getEntriesByType('resource') || [];
  return {
    ttfb: Math.round(nav.responseStart || 0),
    dcl: Math.round(nav.domContentLoadedEventEnd || 0),
    load: Math.round(nav.loadEventEnd || 0),
    fcp: Math.round(fcp),
    lcp: Math.round(window.__lcp || 0),
    transferBytes: res.reduce((s, r) => s + (r.transferSize || 0), 0),
    resourceCount: res.length
  };
}
"""


def measure(ctx, page_path, label):
    page = ctx.new_page()
    failed = []
    errors = []
    page.on("requestfailed", lambda r: failed.append(r.url[:110]))
    page.on("response", lambda r: failed.append(f"{r.status} {r.url[:100]}") if r.status >= 400 else None)
    page.on("console", lambda m: errors.append(m.text[:140])
            if m.type == "error" and "cloudflareinsights" not in m.text else None)

    page.goto(BASE + page_path, wait_until="load", timeout=60000)
    page.wait_for_timeout(2500)  # 等懒加载与图表渲染完成，避免 LCP 取早
    m = page.evaluate(COLLECT)
    page.close()
    m["label"] = label
    m["failed"] = failed
    m["errors"] = errors
    return m


def fmt(m):
    return (f"{m['label']:<10} TTFB {m['ttfb']:>5}ms  FCP {m['fcp']:>5}ms  LCP {m['lcp']:>5}ms  "
            f"DCL {m['dcl']:>5}ms  load {m['load']:>5}ms  "
            f"资源 {m['resourceCount']:>2} 个 / {m['transferBytes']/1024:>6.1f}KB  "
            f"失败 {len(m['failed'])}  错误 {len(m['errors'])}")


def main():
    os.makedirs(OUT, exist_ok=True)
    results = []
    with sync_playwright() as p:
        browser = p.chromium.launch(executable_path=CHROME, headless=True,
                                    args=["--no-sandbox", "--disable-dev-shm-usage"])
        for item in PAGES:
            print(f"\n=== {item['name']} {item['path']} ===")
            # 冷启动：全新上下文，无缓存
            cold = browser.new_context(viewport={"width": 1440, "height": 900})
            cold.add_init_script(LCP_SCRIPT)
            m1 = measure(cold, item["path"], "冷启动")
            print("  " + fmt(m1))
            # 热导航：同一上下文二次进入，命中浏览器缓存
            cold.add_init_script(LCP_SCRIPT)
            m2 = measure(cold, item["path"], "二次访问")
            print("  " + fmt(m2))
            cold.close()

            for m in (m1, m2):
                if m["failed"]:
                    print("    失败请求：" + "; ".join(m["failed"][:5]))
                if m["errors"]:
                    print("    控制台错误：" + "; ".join(m["errors"][:3]))
            results.append({"page": item["name"], "path": item["path"], "cold": m1, "warm": m2})

        # 首页截图留档
        ctx = browser.new_context(viewport={"width": 1440, "height": 900})
        pg = ctx.new_page()
        pg.goto(BASE + "/", wait_until="load", timeout=60000)
        pg.wait_for_timeout(3000)
        shot = os.path.join(OUT, "home-first-paint.png")
        pg.screenshot(path=shot)
        ctx.close()
        print(f"\n首页截图：{shot}")

        browser.close()

    out_json = os.path.join(OUT, "first-paint.json")
    with open(out_json, "w", encoding="utf-8") as f:
        json.dump(results, f, ensure_ascii=False, indent=2)
    print(f"明细 JSON：{out_json}")

    bad = [(r["page"], len(r["cold"]["failed"]) + len(r["cold"]["errors"])) for r in results]
    sys.exit(0 if all(n == 0 for _, n in bad) else 1)


if __name__ == "__main__":
    main()
