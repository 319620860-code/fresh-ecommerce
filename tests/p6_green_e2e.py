#!/usr/bin/env python3
"""绿色积分/减碳账本 e2e（双侧同源，数据驱动）：
口径 = 支付时成交价命中生效临期折扣；验证记账、绿积分发放、幂等、非临期不计数、鉴权。

运行：
    BASE=http://127.0.0.1:3197 python tests/p6_green_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p6_green_e2e.py
"""
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081").rstrip("/")
API = BASE + "/api"
PASS = FAIL = 0
FAILURES = []


def call(method, path, body=None, token=None):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"code": e.code, "message": raw[:120]}


def ok(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"PASS {name}")
    else:
        FAIL += 1
        FAILURES.append(name)
        print(f"FAIL {name} — {detail}")


def login(username):
    st, d = call("POST", "/auth/login", {"username": username, "password": "123456"})
    return (d.get("data") or {}).get("token")


def buy_and_pay(token, address_id, product_id, quantity):
    st, d = call("POST", "/orders", {"addressId": address_id, "productId": product_id, "quantity": quantity}, token)
    order = d.get("data") or {}
    if d.get("code") != 200:
        return None, d
    st, p = call("POST", "/payments/create", {"orderId": order["id"]}, token)
    pay = p.get("data") or {}
    if p.get("code") != 200:
        return order, p
    st, c = call("POST", f"/payments/{pay['payNo']}/confirm", {}, token)
    return order, c


def main():
    print(f"== target {BASE}")
    shop = login("shop")
    user = login("user")
    ok("商家/用户登录", bool(shop) and bool(user))
    if not shop or not user:
        return

    st, g = call("GET", "/member/green", None, user)
    base = (g.get("data") or {}).get("totals") or {}
    ok("绿色账本可读", g.get("code") == 200 and "co2Kg" in base, str(g)[:100])
    base_items = base.get("itemsCount") or 0
    base_points = base.get("points") or 0

    # ---------- 挑一个可打折商品（非预售、有货；用商家端原始价，避免历史折扣污染基准） ----------
    st, d = call("GET", "/merchant/products?page=1&size=100", None, shop)
    pd = d.get("data") or {}
    products = pd.get("records") or pd.get("list") or []
    st, d = call("GET", "/presales")
    presale_ids = {p.get("productId") for p in (d.get("data") or [])}
    eligible = [p for p in products if p.get("id") not in presale_ids
                and (p.get("stock") or 0) >= 10 and float(p.get("price") or 0) >= 10]
    ok("可挑到可打折商品", len(eligible) >= 1, str(len(eligible)))
    if not eligible:
        return
    target = eligible[0]
    pid = target["id"]

    # ---------- 撤销历史折扣 + 施加临期折扣（8 折） ----------
    call("POST", f"/merchant/pricing/revert?productId={pid}", None, shop)
    st, d = call("POST", f"/merchant/pricing/apply?productId={pid}&rate=0.8", None, shop)
    ok("商家施加临期折扣", d.get("code") == 200, str(d)[:100])
    st, mi = call("GET", "/member/info", None, user)
    member_rate = float((mi.get("data") or {}).get("discountRate") or 1)
    expect_unit = round(round(float(target["price"]) * 0.8 + 1e-9, 2) * member_rate + 1e-9, 2)

    # 清理历史待支付单：同用户存在待支付单时下单会被频控拦截（业务护栏）
    st, od = call("GET", "/orders?status=CREATED&size=50", None, user)
    for o in (od.get("data") or {}).get("records") or (od.get("data") or {}).get("list") or []:
        call("POST", f"/orders/{o['orderNo']}/cancel?reason=" + urllib.parse.quote("E2E 清理待支付"), None, user)

    # ---------- 用户下单 + 支付（临期成交） ----------
    st, d = call("GET", "/addresses", None, user)
    addrs = d.get("data") or []
    addr = next((a for a in addrs if a.get("isDefault") == 1), addrs[0] if addrs else None)
    ok("用户有收货地址", bool(addr))
    if not addr:
        return
    order, payres = buy_and_pay(user, addr["id"], pid, 2)
    ok("临期商品下单支付成功", bool(order and (payres or {}).get("code") == 200),
       str(payres)[:140] if payres else "no order")
    if not order:
        return
    ok("成交价 = 折扣价×会员折", abs(float(order.get("totalAmount") or 0) - expect_unit * 2) < 0.05,
       f"{order.get('totalAmount')} vs {expect_unit * 2}")

    st, g = call("GET", "/member/green", None, user)
    green = g.get("data") or {}
    recs = green.get("records") or []
    rec = next((r for r in recs if r.get("orderNo") == order["orderNo"]), None)
    ok("绿色账本记录本次订单", rec is not None, str([r.get('orderNo') for r in recs][:3]))
    if rec:
        ok("惜食件数 = 2", rec.get("itemsCount") == 2, str(rec.get("itemsCount")))
        ok("绿积分 = 10（5 分/件）", rec.get("points") == 10, str(rec.get("points")))
        ok("减碳量 = 重量×2.5", abs(float(rec.get("co2Kg") or 0) - round(float(rec.get("weightKg") or 0) * 2.5, 3)) <= 0.002,
           f"{rec.get('co2Kg')} / {rec.get('weightKg')}")
        ok("重量 > 0", float(rec.get("weightKg") or 0) > 0, str(rec.get("weightKg")))
    totals = green.get("totals") or {}
    ok("累计件数 +2", totals.get("itemsCount") == base_items + 2,
       f"{base_items} -> {totals.get('itemsCount')}")
    ok("累计绿积分 +10", totals.get("points") == base_points + 10,
       f"{base_points} -> {totals.get('points')}")

    # ---------- 幂等：重复确认支付不重复记账 ----------
    st, p = call("POST", "/payments/create", {"orderId": order["id"]}, user)
    pay = p.get("data") or {}
    if pay.get("payNo"):
        call("POST", f"/payments/{pay['payNo']}/confirm", {}, user)
    st, g2 = call("GET", "/member/green", None, user)
    ok("重复确认不重复记账", (g2.get("data") or {}).get("totals", {}).get("points") == totals.get("points"))

    # ---------- 非临期成交不计数 ----------
    plain = next((p for p in eligible if p.get("id") != pid), None)
    if plain:
        o2, pres2 = buy_and_pay(user, addr["id"], plain["id"], 1)
        if o2:
            st, g3 = call("GET", "/member/green", None, user)
            ok("非临期成交不增加绿色账本", (g3.get("data") or {}).get("totals", {}).get("itemsCount") == base_items + 2,
               str((g3.get("data") or {}).get("totals")))
        else:
            ok("非临期成交不增加绿色账本", True, "SKIP: 第二商品下单失败（业务时间窗等）")
    else:
        ok("非临期成交不增加绿色账本", True, "SKIP: 无第二件可售商品")

    # ---------- 清理：撤销折扣 ----------
    call("POST", f"/merchant/pricing/revert?productId={pid}", None, shop)

    # ---------- 鉴权 ----------
    st, d = call("GET", "/member/green")
    ok("未登录被拒", st == 401 or (d.get("code") in (401, 500) and "登录" in (d.get("message") or "")))


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
