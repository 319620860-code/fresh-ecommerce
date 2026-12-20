# -*- coding: utf-8 -*-
"""用本机 Chrome（Playwright 驱动）做两项视觉验证：
  1) Grafana 生产看板是否真的出图（真实数据）
  2) 数据大屏 /screen 是否真的渲染（拦截 admin 接口注入夹具数据，不碰生产账号）
输出截图到 _shots/，供人工复核。
"""
import json
import os
import sys
import tempfile

from playwright.sync_api import sync_playwright

OUT = os.environ.get("XIanda_SHOTS") or os.path.join(tempfile.gettempdir(), "xianda-visual-shots")
CHROME = r"C:\Program Files\Google\Chrome\Application\chrome.exe"
GRAFANA = "http://127.0.0.1:3001/d/xianda-prod-overview?orgId=1&from=now-6h&to=now&kiosk"
SCREEN = "https://www.xianda.me/screen"

OVERVIEW = {
    "totalUsers": 1286, "totalMerchants": 24, "approvedMerchants": 21, "pendingMerchants": 3,
    "totalProducts": 168, "totalOrders": 3421, "totalSales": 286430.55,
    "grossSales": 286430.55, "netSales": 271204.18,
    "todayOrders": 47, "todaySales": 3862.40, "todayNetSales": 3611.85,
    "todayPaidOrders": 41, "todayAvgOrderValue": 88.09,
    "nearExpiryValue": 1280.60, "pendingShipment": 6,
    "lossAmount": 512.30, "purchaseAmount": 9800.00, "lossRate": 5.23,
    "slowMovingSkuCount": 9, "slowMovingStockValue": 2430.00
}

ANALYTICS = {
    "merchantRank": [
        {"merchantId": 1, "shopName": "优选生鲜旗舰店", "orderCount": 812, "salesAmount": 68210.40, "productCount": 46},
        {"merchantId": 2, "shopName": "海南果业合作社", "orderCount": 604, "salesAmount": 51320.80, "productCount": 31},
        {"merchantId": 3, "shopName": "川西冷链直供", "orderCount": 388, "salesAmount": 31980.20, "productCount": 22},
        {"merchantId": 4, "shopName": "本地菜篮子", "orderCount": 275, "salesAmount": 18740.00, "productCount": 18},
        {"merchantId": 5, "shopName": "东海海鲜档", "orderCount": 190, "salesAmount": 15260.60, "productCount": 12}
    ],
    "categorySales": [
        {"categoryId": 1, "categoryName": "时令水果", "orderCount": 320, "soldQty": 980, "salesAmount": 42180.00},
        {"categoryId": 2, "categoryName": "肉禽蛋品", "orderCount": 280, "soldQty": 760, "salesAmount": 35240.00},
        {"categoryId": 3, "categoryName": "蔬菜豆制品", "orderCount": 240, "soldQty": 1120, "salesAmount": 19860.00},
        {"categoryId": 4, "categoryName": "海鲜水产", "orderCount": 150, "soldQty": 320, "salesAmount": 24310.00},
        {"categoryId": 5, "categoryName": "乳品烘焙", "orderCount": 130, "soldQty": 410, "salesAmount": 12040.00},
        {"categoryId": 6, "categoryName": "粮油调味", "orderCount": 96, "soldQty": 260, "salesAmount": 8020.00}
    ],
    "dailyTrend": [
        {"statDate": "2026-12-15", "orderCount": 41, "salesAmount": 3380.20},
        {"statDate": "2026-12-16", "orderCount": 52, "salesAmount": 4120.60},
        {"statDate": "2026-12-17", "orderCount": 46, "salesAmount": 3760.10},
        {"statDate": "2026-12-18", "orderCount": 58, "salesAmount": 4810.90},
        {"statDate": "2026-12-19", "orderCount": 63, "salesAmount": 5240.30},
        {"statDate": "2026-12-20", "orderCount": 55, "salesAmount": 4520.70},
        {"statDate": "2026-12-21", "orderCount": 47, "salesAmount": 3862.40}
    ],
    "conversionFunnel": {
        "windowDays": 7, "viewUsers": 1840, "cartUsers": 612, "orderUsers": 305,
        "userCount": 1840, "viewToCartRate": 0.3326, "cartToOrderRate": 0.4984,
        "viewToOrderRate": 0.1658, "sampleNote": "近 7 日"
    }
}


def shoot_grafana(browser):
    print("=== Grafana 看板 ===")
    page = browser.new_page(viewport={"width": 1680, "height": 1050})
    errors = []
    page.on("console", lambda m: errors.append(m.text) if m.type == "error" else None)
    page.goto(GRAFANA, wait_until="domcontentloaded", timeout=90000)
    page.wait_for_timeout(9000)

    panels = page.eval_on_selector_all(
        "[class*='panel-container'], [data-testid^='data-testid Panel']",
        "els => els.length")
    no_data = page.evaluate("() => (document.body.innerText.match(/No data/gi) || []).length")
    title = page.title()
    body_head = page.evaluate("() => document.body.innerText.slice(0, 400).replace(/\\n+/g,' | ')")
    path = os.path.join(OUT, "grafana-overview.png")
    page.screenshot(path=path, full_page=False)
    print(f"  标题: {title}")
    print(f"  面板节点数: {panels} ｜ 'No data' 出现次数: {no_data}")
    print(f"  首屏文本: {body_head[:260]}")
    print(f"  控制台错误: {len(errors)}")
    for e in errors[:3]:
        print("   -", e[:160])
    print(f"  截图: {path}")
    page.close()
    return {"panels": panels, "no_data": no_data, "errors": len(errors), "title": title}


def shoot_screen(browser):
    print("\n=== 数据大屏 /screen ===")
    # service_workers="block" 是必须的：站内有 Service Worker，
    # SW 发出的请求不经过 page.route 拦截，会导致夹具数据注入失效（页面显示全 0）
    ctx = browser.new_context(viewport={"width": 1920, "height": 1080}, service_workers="block")
    # 注入登录态：只写 localStorage，不碰任何真实账号
    ctx.add_init_script("""
      localStorage.setItem('fresh_token', 'e2e-visual-check-token');
      localStorage.setItem('fresh_user', JSON.stringify({
        id: 1, username: 'admin', nickname: '平台管理员', role: 'ADMIN'
      }));
    """)

    def handler(route, request):
        url = request.url
        if "/api/admin/stats/analytics" in url:
            body = json.dumps({"code": 200, "message": "success", "data": ANALYTICS})
        elif "/api/admin/overview" in url:
            body = json.dumps({"code": 200, "message": "success", "data": OVERVIEW})
        else:
            route.continue_()
            return
        route.fulfill(status=200, content_type="application/json; charset=utf-8", body=body)

    ctx.route("**/api/admin/**", handler)

    page = ctx.new_page()
    errors = []

    def on_console(m):
        # 站内 CSP 会拦掉 Cloudflare Web Analytics 的第三方 beacon，
        # 属既有策略与第三方脚本的冲突，与本页逻辑无关，不计入失败判据
        if m.type == "error" and "cloudflareinsights" not in m.text:
            errors.append(m.text)

    page.on("console", on_console)
    page.on("pageerror", lambda e: errors.append("pageerror: " + str(e)))

    page.goto(SCREEN, wait_until="domcontentloaded", timeout=90000)
    page.wait_for_timeout(6000)

    url_now = page.url
    text = page.evaluate("() => document.body.innerText.replace(/\\n+/g, ' | ')")
    path = os.path.join(OUT, "screen-full.png")
    page.screenshot(path=path, full_page=False)

    switched = "screen-canvas" in page.content()
    print(f"  当前地址: {url_now}")
    print(f"  大屏容器已渲染: {switched}")
    print(f"  页面文本: {text[:420]}")
    print(f"  控制台错误: {len(errors)}")
    for e in errors[:5]:
        print("   -", e[:200])
    print(f"  截图: {path}")
    ctx.close()
    return {"url": url_now, "rendered": switched, "errors": len(errors), "text": text}


def main():
    os.makedirs(OUT, exist_ok=True)
    with sync_playwright() as p:
        browser = p.chromium.launch(executable_path=CHROME, headless=True,
                                    args=["--no-sandbox", "--disable-dev-shm-usage"])
        try:
            g = shoot_grafana(browser)
        except Exception as e:
            print("  Grafana 验证异常:", e)
            g = {"error": str(e)}
        try:
            s = shoot_screen(browser)
        except Exception as e:
            print("  大屏验证异常:", e)
            s = {"error": str(e)}
        browser.close()

    print("\n" + "=" * 50)
    g_ok = isinstance(g, dict) and g.get("panels", 0) >= 12 and g.get("no_data", 99) <= 3
    s_ok = isinstance(s, dict) and s.get("rendered") and s.get("errors", 1) == 0
    print("Grafana 看板出图：", "PASS" if g_ok else "FAIL", g)
    print("数据大屏渲染：", "PASS" if s_ok else "FAIL",
          {k: s.get(k) for k in ("url", "rendered", "errors")} if isinstance(s, dict) else s)
    sys.exit(0 if (g_ok and s_ok) else 1)


if __name__ == "__main__":
    main()
