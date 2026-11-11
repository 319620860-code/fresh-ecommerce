#!/usr/bin/env python3
"""新功能攻击面红队探针（隔离实例）：
A 并发签到双领 / B 绿账本退款套利 / C 盲盒绕过商品库存 / D 邀请批量注册刷分 / E 新端点鉴权矩阵。
本脚本只取证、打印 EVIDENCE，不做断言式判绿——修复后重跑对比。

运行：
    BASE=http://127.0.0.1:3197 python tests/redteam_new_features_probe.py
    BASE=http://127.0.0.1:8091 python tests/redteam_new_features_probe.py
"""
import json
import os
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081").rstrip("/")
API = BASE + "/api"
EVIDENCE = []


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


def login(username, password="123456"):
    st, d = call("POST", "/auth/login", {"username": username, "password": password})
    return (d.get("data") or {}).get("token")


def ev(tag, text):
    line = f"[EVIDENCE] {tag}: {text}"
    EVIDENCE.append(line)
    print(line)


def pick_product(token, min_stock=10):
    st, d = call("GET", "/merchant/products?page=1&size=100", None, token)
    pd = d.get("data") or {}
    products = pd.get("records") or pd.get("list") or []
    st, d = call("GET", "/presales")
    presale_ids = {p.get("productId") for p in (d.get("data") or [])}
    for p in products:
        if p.get("id") in presale_ids:
            continue
        if (p.get("stock") or 0) >= min_stock and float(p.get("price") or 0) >= 5:
            return p
    return None


def cleanup_pending_orders(token):
    st, d = call("GET", "/orders?status=CREATED&size=50", None, token)
    for o in (d.get("data") or {}).get("records") or (d.get("data") or {}).get("list") or []:
        call("POST", f"/orders/{o['orderNo']}/cancel?reason=" + urllib.parse.quote("probe 清理"), None, token)


def main():
    print(f"== target {BASE}")
    user = login("user")
    shop = login("shop")
    if not user or not shop:
        print("login failed")
        return

    # ---------- A 并发签到（用当日未签到的新号，避免主账号已签） ----------
    au_name = f"ra{int(time.time())%1000000}"
    call("POST", "/auth/register", {"username": au_name, "password": "test123456"})
    au = login(au_name, "test123456")
    st, d = call("GET", "/member/checkin", None, au or user)
    already = (d.get("data") or {}).get("checkedToday") if au else True
    if already:
        ev("A", "今日已签到，跳过并发探针（如需重测请换新用户或次日）")
    else:
        results = []
        barrier = threading.Barrier(3)

        def hit():
            barrier.wait()
            st, d = call("POST", "/member/checkin", {}, au)
            results.append((d.get("code"), (d.get("data") or {}).get("awarded")))

        ts = [threading.Thread(target=hit) for _ in range(3)]
        [t.start() for t in ts]
        [t.join() for t in ts]
        wins = [r for r in results if r[0] == 200]
        st, d = call("GET", "/member/checkin", None, au)
        ev("A", f"3 并发签到：成功 {len(wins)} 次，返回 {results}，当前连签 {(d.get('data') or {}).get('streak')}")
        if len(wins) > 1:
            ev("A", "疑似并发双领：成功次数 >1（应恰好 1 次）")

    # ---------- B 绿账本退款套利 ----------
    cleanup_pending_orders(user)
    target = pick_product(shop, 10)
    if target:
        pid = target["id"]
        call("POST", f"/merchant/pricing/revert?productId={pid}", None, shop)
        call("POST", f"/merchant/pricing/apply?productId={pid}&rate=0.8", None, shop)
        st, g0 = call("GET", "/member/green", None, user)
        base = (g0.get("data") or {}).get("totals") or {}
        st, ad = call("GET", "/addresses", None, user)
        addr = next((a for a in (ad.get("data") or []) if a.get("isDefault") == 1), (ad.get("data") or [None])[0])
        if addr:
            cycles = 0
            gained = 0
            for _ in range(2):
                st, od = call("POST", "/orders", {"addressId": addr["id"], "productId": pid, "quantity": 2}, user)
                order = od.get("data") or {}
                if od.get("code") != 200:
                    ev("B", f"下单失败：{od.get('message')}")
                    break
                st, pp = call("POST", "/payments/create", {"orderId": order["id"]}, user)
                pay = pp.get("data") or {}
                call("POST", f"/payments/{pay['payNo']}/confirm", {}, user) if pay.get("payNo") else None
                st, rf = call("POST", f"/orders/{order['orderNo']}/refund/apply", {"reason": "probe 退款套利"}, user)
                ok_apply = rf.get("code") == 200
                st, au = call("POST", f"/merchant/orders/{order['orderNo']}/refund/audit", {"approve": True, "remark": "probe"}, shop)
                st, od2 = call("GET", f"/orders/{order['orderNo']}", None, user)
                o2 = od2.get("data") or {}
                if ok_apply and au.get("code") == 200 and o2.get("refundStatus") == "REFUNDED":
                    cycles += 1
                time.sleep(1)
            st, g1 = call("GET", "/member/green", None, user)
            after = (g1.get("data") or {}).get("totals") or {}
            gained = int(after.get("points") or 0) - int(base.get("points") or 0)
            ev("B", f"退款套利循环 {cycles} 次：绿积分 {base.get('points')} -> {after.get('points')}（净增 {gained}）")
            if cycles >= 1 and gained > 0:
                ev("B", "确认缺陷：全额退款未回收绿积分/减碳账本（可循环刷分）")
            elif cycles >= 1:
                ev("B", "防护确认：全额退款已回收绿积分与减碳记录")
            call("POST", f"/merchant/pricing/revert?productId={pid}", None, shop)
    else:
        ev("B", "无可用商品，跳过")

    # ---------- C 盲盒绕过商品库存 ----------
    target = None
    st, d0 = call("GET", "/merchant/products?page=1&size=100", None, shop)
    for p in ((d0.get("data") or {}).get("records") or (d0.get("data") or {}).get("list") or []):
        if 6 <= int(p.get("stock") or 0) <= 29 and float(p.get("price") or 0) >= 5:
            st_p, d_p = call("GET", "/presales")
            if p.get("id") not in {x.get("productId") for x in (d_p.get("data") or [])}:
                target = p
                break
    if target:
        pid = target["id"]
        stock = int(target.get("stock") or 0)
        st, d = call("GET", "/merchant/products?page=1&size=100", None, shop)
        pvo = next((p for p in ((d.get("data") or {}).get("records") or (d.get("data") or {}).get("list") or [])
                    if p.get("id") == pid), target)
        unit = float(pvo.get("price") or 5)
        items = [{"productId": pid, "quantity": 5} for _ in range(6)]  # 6 行 ×5 = 30 件
        total = unit * 30
        st, cb = call("POST", "/merchant/blind-boxes", {
            "title": f"PROBE 库存盒 {int(time.time())}", "price": round(total * 0.5, 2),
            "stock": 1, "items": items
        }, shop)
        box = cb.get("data") or {}
        ev("C", f"商品 {pid} 库存 {stock}，盲盒内含 30 件；创建 {'成功' if cb.get('code') == 200 else '被拒'}")
        if box.get("id"):
            cleanup_pending_orders(user)
            st, ad = call("GET", "/addresses", None, user)
            addr = next((a for a in (ad.get("data") or []) if a.get("isDefault") == 1), (ad.get("data") or [None])[0])
            if addr:
                st, ob = call("POST", f"/blind-boxes/{box['id']}/order", {"addressId": addr["id"]}, user)
                ev("C", f"购买 30 件盲盒（商品库存仅 {stock}）：{'下单成功 ' + str((ob.get('data') or {}).get('orderNo')) if ob.get('code') == 200 else '被拒 ' + str(ob.get('message'))}")
                if ob.get("code") == 200:
                    ono = (ob.get("data") or {}).get("orderNo")
                    st, od = call("GET", f"/orders/{ono}", None, user)
                    qty = sum((i.get("quantity") or 0) for i in (od.get("data") or {}).get("items") or [])
                    ev("C", f"订单实际件数 {qty}（商品库存 {stock}）→ 若成功即库存穿透")
                    call("POST", f"/orders/{ono}/cancel?reason=" + urllib.parse.quote("probe 清理"), None, user)
            call("PUT", f"/merchant/blind-boxes/{box['id']}/status?status=0", None, shop)
    else:
        ev("C", "无可用商品，跳过")

    # ---------- D 邀请批量注册（注册不发奖，首单后到账） ----------
    inviter_name = f"iv{int(time.time())%1000000}"
    call("POST", "/auth/register", {"username": inviter_name, "password": "test123456"})
    iv_tok = login(inviter_name, "test123456")
    st, inv = call("GET", "/invite/my", None, iv_tok)
    code = (inv.get("data") or {}).get("code")
    created = 0
    base = int(time.time() * 1000)
    for i in range(12):
        uname = f"di{base % 10000000}{i}"
        st, d = call("POST", "/auth/register", {"username": uname, "password": "test123456", "inviteCode": code})
        if d.get("code") == 200:
            created += 1
    st, mi2 = call("GET", "/member/info", None, iv_tok)
    after = int((mi2.get("data") or {}).get("points") or 0)
    ev("D", f"全新邀请人同码批量注册 {created} 个新号（全部未下单）：邀请人积分 {after}（首单后到账策略下应为 0）")
    if created >= 3 and after > 0:
        ev("D", "确认缺陷：注册即发邀请奖励（可批量注册刷分）")
    elif created >= 3:
        ev("D", "防护确认：注册不发放，批量注册刷分被阻断（奖励需好友首单支付）")

    # ---------- E 新端点鉴权矩阵（匿名） ----------
    endpoints = [
        ("GET", "/ai/ask"), ("GET", "/orders/NOPE/storage-advice"), ("POST", "/orders/NOPE/storage-reminder"),
        ("GET", "/member/points/ledger"), ("GET", "/member/checkin"), ("POST", "/member/checkin"),
        ("GET", "/member/card"), ("GET", "/member/green"), ("GET", "/invite/my"),
        ("GET", "/payments/channels"), ("GET", "/payments/preference"), ("POST", "/payments/preference"),
        ("GET", "/recipes/recommend"), ("GET", "/merchant/loss-advisor/brief"),
        ("GET", "/blind-boxes"), ("GET", "/products/scan?code=x"), ("GET", "/products/compare?ids=1,2"),
    ]
    open_eps = []
    for method, path in endpoints:
        st, d = call(method, path, {} if method == "POST" else None)
        if st == 200 or d.get("code") == 200:
            open_eps.append(f"{method} {path}")
    ev("E", f"匿名可访问集合：{open_eps or '无'}")
    ev("E", "预期仅：AI 问答应 401；盲盒列表/详情(未在此列)与产品 scan/compare 属公开；其余应全部 401/403")

    print("\n== EVIDENCE 汇总 ==")
    for line in EVIDENCE:
        print(line)


if __name__ == "__main__":
    main()
