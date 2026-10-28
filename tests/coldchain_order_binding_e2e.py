#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 冷链温度绑定订单/运单 端到端验证（stdlib + mysql CLI）。
覆盖：
  C1 冷链订单发货生成运单号，订单详情透出 waybillNo
  C2 在途探针采样按「订单 + 运单」绑定落库，订单维度温度接口可查
  C3 温控追溯仅订单本人可查（越权被拒）
  C4 超温拦截仍生效：注入超温后发货被拒，清除超温记录后可正常发货

依赖：后端 8081、MySQL。
在途探针采样由 POST /api/admin/cold-chain/sample 手动触发（定时任务 5 分钟一轮，不适合用例等待）。
"""
import urllib.request, urllib.error, json, sys, os, subprocess, time, datetime

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://127.0.0.1:8081"
# 库名跟着 run_all 下发的 MYSQL 命令串走（旧别名 MYSQL_DB 优先）：写死 fresh_ecommerce 时，
# BASE 指向隔离后端而 db() 仍去读主库，断言全空、报成业务失败（2026-10-28 实测）。
DB = (os.environ.get("MYSQL_DB")
      or (os.environ["MYSQL"].split()[-1] if os.environ.get("MYSQL") else "fresh_ecommerce"))
PW = "123456"
STAMP = datetime.datetime.now().strftime("%m%d%H%M%S")

results = []


def req(method, path, body=None, token=None):
    url = BASE + path
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            return resp.status, json.loads(resp.read().decode())
    except urllib.error.HTTPError as e:
        try:
            b = json.loads(e.read().decode())
        except Exception:
            b = {"raw": "http %d" % e.code}
        return e.code, b


def db(sql):
    p = subprocess.run(["mysql", "-uroot", "-p123456", DB, "-N", "-B", "-e", sql],
                       capture_output=True, text=True)
    if p.returncode != 0:
        raise RuntimeError("mysql failed: %s" % p.stderr)
    return p.stdout.strip()


def login(username):
    st, d = req("POST", "/api/auth/login", {"username": username, "password": PW})
    tok = (d.get("data") or {}).get("token")
    if st != 200 or not tok:
        raise RuntimeError("login %s failed: %s %s" % (username, st, d))
    return tok


def check(name, cond, detail=""):
    results.append((name, bool(cond), detail))
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", name, (" :: " + str(detail)) if detail else ""))


def wait_until(fn, timeout=40, interval=2):
    deadline = time.time() + timeout
    while time.time() < deadline:
        value = fn()
        if value:
            return value
        time.sleep(interval)
    return fn()


def create_cold_order(user, address_id, pid, remark):
    st, d = req("POST", "/api/orders", {
        "addressId": address_id, "productId": pid, "quantity": 1, "remark": remark}, user)
    order = d.get("data") or {}
    if d.get("code") != 200 or not order.get("orderNo"):
        raise RuntimeError("create order failed: %s" % d)
    st, d = req("POST", "/api/payments/create", {"orderId": order["id"]}, user)
    pay_no = (d.get("data") or {}).get("payNo")
    if d.get("code") != 200 or not pay_no:
        raise RuntimeError("create payment failed: %s" % d)
    st, d = req("POST", "/api/payments/%s/confirm" % pay_no, None, user)
    if d.get("code") != 200:
        raise RuntimeError("confirm payment failed: %s" % d)
    status = db("SELECT status FROM `order` WHERE id=%d;" % order["id"])
    if status == "PAID":
        st, d = req("POST", "/api/orders/%s/ship" % order["orderNo"], None, login("shop"))
        if d.get("code") != 200:
            raise RuntimeError("ship failed: %s" % d)
    elif status != "SHIPPED":
        raise RuntimeError("unexpected order status after payment: %s" % status)
    return order


def main():
    shop = login("shop")
    user = login("user")
    admin = login("admin")

    # 收货地址：留空城市以强制标准配送（避免支付即自动拣货，便于断言发货链路）
    st, d = req("POST", "/api/addresses", {
        "receiver": "冷链测试", "phone": "13800000000", "province": "四川省",
        "city": "", "district": "武侯区", "detail": "冷链测试地址-" + STAMP,
        "inColdZone": 1, "isDefault": 0}, user)
    address_id = d.get("data")
    if not address_id:
        raise RuntimeError("create address failed: %s" % d)

    st, d = req("POST", "/api/merchant/products", {
        "name": "冷链温控测试商品-" + STAMP, "categoryId": 1, "price": 29.9, "stock": 20,
        "freshnessLevel": "COLD", "coldChainRequired": 1, "description": "coldchain order e2e"}, shop)
    pid = (d.get("data") or {}).get("id")
    if d.get("code") != 200 or not pid:
        raise RuntimeError("create cold-chain product failed: %s" % d)
    req("PUT", "/api/merchant/products/%s/status?status=1" % pid, None, shop)

    # ---------- C1 下单 → 支付 → 发货生成运单 ----------
    order = create_cold_order(user, address_id, pid, "coldchain-e2e")
    order_no, order_id = order["orderNo"], order["id"]
    delivery_type = db("SELECT delivery_type FROM `order` WHERE id=%d;" % order_id)
    check("C1a 含冷链商品订单标记为 COLD_CHAIN", delivery_type == "COLD_CHAIN", delivery_type)

    waybill = db("SELECT IFNULL(waybill_no,'') FROM `order` WHERE id=%d;" % order_id)
    check("C1b 冷链订单发货生成运单号（CC+订单号）",
          waybill == "CC" + order_no, waybill)

    st, d = req("GET", "/api/orders/%s" % order_no, None, user)
    check("C1c 订单详情透出运单号",
          d.get("code") == 200 and (d.get("data") or {}).get("waybillNo") == waybill,
          (d.get("data") or {}).get("waybillNo"))

    # ---------- C2 在途采样绑定订单/运单 ----------
    # 探针任务 5 分钟一轮，靠等待窗口判定等于掷骰子；改用管理端手动触发接口，用例可确定性复跑
    st, d = req("POST", "/api/admin/cold-chain/sample", None, admin)
    check("C2z 管理端手动触发在途探针采样", st == 200 and (d.get("data") or 0) >= 1,
          "http=%s resp=%s" % (st, d))
    bound = wait_until(lambda: int(db(
        "SELECT COUNT(*) FROM temperature_record WHERE order_id=%d;" % order_id) or 0), timeout=15)
    check("C2a 在途探针采样写入 order_id 绑定", bound > 0, "records=%s" % bound)

    bound_wb = int(db("SELECT COUNT(*) FROM temperature_record WHERE order_id=%d AND waybill_no='%s';"
                      % (order_id, waybill)) or 0)
    check("C2b 绑定记录同步写入运单号", bound_wb > 0, "records=%s" % bound_wb)

    st, d = req("GET", "/api/orders/%s/cold-chain" % order_no, None, user)
    recs = d.get("data") or []
    check("C2c 订单维温度接口返回记录", d.get("code") == 200 and len(recs) > 0, "n=%d" % len(recs))
    check("C2d 返回记录均绑定本单与本运单",
          bool(recs) and all(r.get("orderId") == order_id and r.get("waybillNo") == waybill
                             and r.get("productId") == pid for r in recs),
          recs[0] if recs else None)
    check("C2e 模拟探针采样温度落在冷藏区间",
          all(0 <= float(r.get("temp")) <= 4 for r in recs if r.get("source") == "IOT_MOCK"),
          [r.get("temp") for r in recs[:3]])

    # ---------- C3 越权访问 ----------
    st, d = req("GET", "/api/orders/%s/cold-chain" % order_no, None, admin)
    check("C3 非订单本人不可查看温控追溯", d.get("code") != 200, d.get("message"))

    # ---------- C4 超温拦截仍生效 ----------
    # 下单节流：同一用户 10 秒内只能提交一单
    time.sleep(11)
    st, d = req("POST", "/api/orders", {
        "addressId": address_id, "productId": pid, "quantity": 1, "remark": "coldchain-breach"}, user)
    blocked_order = d.get("data") or {}
    if d.get("code") != 200 or not blocked_order.get("id"):
        raise RuntimeError("create breach order failed: %s" % d)
    st, d = req("POST", "/api/payments/create", {"orderId": blocked_order["id"]}, user)
    pay_no = (d.get("data") or {}).get("payNo")
    req("POST", "/api/payments/%s/confirm" % pay_no, None, user)

    # 支付后立即注入超温并尝试发货：避免高频探针采样把 WARN 挤出「最近 3 条」
    st, d = req("POST", "/api/cold-chain/simulate-breach?productId=%d" % pid, None, shop)
    check("C4a 注入超温记录", d.get("code") == 200, d.get("message"))

    st, d = req("POST", "/api/orders/%s/ship" % blocked_order["orderNo"], None, shop)
    check("C4b 超温订单发货被拦截",
          d.get("code") != 200 and "超温" in (d.get("message") or ""), d.get("message"))
    check("C4c 拦截后订单保持已支付",
          db("SELECT status FROM `order` WHERE id=%d;" % blocked_order["id"]) == "PAID")

    # 清除超温记录后重试发货（模拟商家恢复冷链设备）
    db("DELETE FROM temperature_record WHERE product_id=%d AND status='WARN';" % pid)
    st, d = req("POST", "/api/orders/%s/ship" % blocked_order["orderNo"], None, shop)
    check("C4d 恢复正常后可正常发货", d.get("code") == 200, d.get("message"))
    check("C4e 恢复发货同样生成运单",
          db("SELECT IFNULL(waybill_no,'') FROM `order` WHERE id=%d;" % blocked_order["id"])
          == "CC" + blocked_order["orderNo"])

    # 清理本次测试地址与温度采样，避免污染演示数据
    req("DELETE", "/api/addresses/%s" % address_id, None, user)
    db("DELETE FROM temperature_record WHERE product_id=%d;" % pid)
    # 商品夹具同样要回收：它会一直挂在商家端商品列表，并让 batch_stock_e2e 的
    # B1e 全库不变式（批次合计=商品库存）在下一轮被遗留批次顶红。
    db("DELETE FROM stock_log WHERE product_id=%d;" % pid)
    db("DELETE FROM product_batch WHERE product_id=%d;" % pid)
    db("DELETE FROM purchase_order WHERE product_id=%d;" % pid)
    db("DELETE FROM product WHERE id=%d;" % pid)

    ok = sum(1 for _, c, _ in results if c)
    print("\nPASS=%d FAIL=%d" % (ok, len(results) - ok))
    sys.exit(0 if ok == len(results) else 1)


if __name__ == "__main__":
    main()
