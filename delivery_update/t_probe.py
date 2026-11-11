from playwright.sync_api import sync_playwright
import os
CHROME = r"C:/Users/asus/.agent-browser/browsers/chrome-153.0.8010.52/chrome.exe"
# 分享码不入仓库：运行时用 SHARECODE 环境变量注入（留空则直接访问，不带分享码）
SC = os.getenv("SHARECODE", "")
URL = "https://2119111387279683584.app.workbuddy.host/" + (f"?sharecode={SC}" if SC else "")
with sync_playwright() as p:
    b = p.chromium.launch(executable_path=CHROME, headless=True, args=["--no-sandbox"])
    pg = b.new_page(viewport={"width":1366,"height":900})
    pg.goto(URL, wait_until="networkidle", timeout=30000)
    pg.wait_for_timeout(2500)
    print("TITLE:", pg.title())
    print("URL:", pg.url)
    pg.screenshot(path="probe_home.png", full_page=False)
    print("shot saved")
    b.close()
