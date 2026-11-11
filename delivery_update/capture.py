import os, json
from playwright.sync_api import sync_playwright

CHROME = r"C:/Users/asus/.agent-browser/browsers/chrome-153.0.8010.52/chrome.exe"
BASE = "https://2119111387279683584.app.workbuddy.host"
SC = os.getenv("SHARECODE", "")  # 分享码不入仓库，运行时用 SHARECODE 环境变量注入
OUT = r"D:/biyesheji/fresh-ecommerce/delivery_update/shots"
os.makedirs(OUT, exist_ok=True)
VW, VH = 1440, 900

def url(route): return f"{BASE}{route}?sharecode={SC}"

def auth(context, tok, userobj, route):
    page = context.new_page()
    page.goto(url(route), wait_until="domcontentloaded")
    page.evaluate("""(a)=>{
        localStorage.setItem('fresh_token', a.t);
        localStorage.setItem('fresh_user', JSON.stringify(a.u));
        document.cookie='token='+a.t+';path=/';
        document.cookie='fresh_token='+encodeURIComponent(a.t)+';path=/';
    }""", {"t":tok,"u":userobj})
    page.goto(url(route), wait_until="networkidle")
    page.wait_for_timeout(2000)
    return page

def grab(page, name, wait=2000):
    page.wait_for_timeout(wait)
    path = os.path.join(OUT, name)
    page.screenshot(path=path, full_page=False)
    print("saved", name, os.path.getsize(path))
    return path

with sync_playwright() as p:
    b = p.chromium.launch(executable_path=CHROME, headless=True, args=["--no-sandbox","--disable-gpu"])
    api = p.request.new_context()
    creds = {}
    for role in ("user","shop","admin"):
        r = api.post(url("/api/auth/login"), data=json.dumps({"username":role,"password":"123456"}),
                    headers={"Content-Type":"application/json"})
        d = r.json()["data"]; creds[role] = (d["token"], d["user"])
    print("tokens ok")

    # ---------- USER ----------
    c = b.new_context(viewport={"width":VW,"height":VH})
    u = auth(c, creds["user"][0], creds["user"][1], "/home")
    grab(u, "user_home.jpg")
    u.goto(url("/products"), wait_until="networkidle"); u.wait_for_timeout(1500); grab(u, "user_products.jpg")
    # product detail (cold chain)
    pr = api.get(url("/api/products?page=1&size=6"), headers={"Authorization":"Bearer "+creds["user"][0]})
    j = pr.json().get("data",{})
    items = j.get("list", j.get("records", []))
    pid = items[0]["id"] if items else 7
    print("product id:", pid)
    u.goto(url(f"/product/{pid}"), wait_until="networkidle"); u.wait_for_timeout(2000); grab(u, "user_product_detail.jpg")
    # add to cart
    try:
        u.click("text=加入购物车", timeout=4000); u.wait_for_timeout(1500)
    except Exception as e:
        print("add-to-cart:", e)
    # cart
    u.goto(url("/cart"), wait_until="networkidle"); u.wait_for_timeout(2000); grab(u, "user_cart.jpg")
    # checkout via 去结算
    try:
        u.goto(url("/cart"), wait_until="networkidle"); u.wait_for_timeout(1200)
        u.click("text=去结算", timeout=5000); u.wait_for_timeout(2500)
    except Exception as e:
        print("去结算 click:", e)
    grab(u, "user_checkout.jpg", wait=2500)
    # orders
    u.goto(url("/orders"), wait_until="networkidle"); u.wait_for_timeout(1800); grab(u, "user_orders.jpg")
    u.close(); c.close()

    # ---------- MERCHANT ----------
    c = b.new_context(viewport={"width":VW,"height":VH})
    m = auth(c, creds["shop"][0], creds["shop"][1], "/merchant/dashboard")
    grab(m, "merchant_dashboard.jpg", wait=2500)
    m.goto(url("/merchant/sales-forecast"), wait_until="networkidle"); m.wait_for_timeout(3500); grab(m, "merchant_sales_forecast.jpg")
    m.close(); c.close()

    # ---------- ADMIN ----------
    c = b.new_context(viewport={"width":VW,"height":VH})
    a = auth(c, creds["admin"][0], creds["admin"][1], "/admin/dashboard")
    grab(a, "admin_dashboard.jpg", wait=2500)
    a.close(); c.close()

    b.close()
print("DONE")
