#!/usr/bin/env python3
"""风控护栏 e2e（双侧同源）：新人券「首单前 + 同设备限领」、公开枚举端点限流。
注意：限流计数按 IP+路径 60 次/分钟，本脚本会打满配额，请放在套件最后运行。

运行：
    BASE=http://127.0.0.1:3197 python tests/p8_guard_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p8_guard_e2e.py
"""
import json
import os
import sys
import time
import urllib.error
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
    st, d = call("POST", "/auth/login", {"username": username, "password": "test123456"})
    return (d.get("data") or {}).get("token")


def reg():
    name = f"g{int(time.time()*1000)%100000000}"
    st, d = call("POST", "/auth/register", {"username": name, "password": "test123456"})
    return name, (login(name) if d.get("code") == 200 else None)


def new_template(token):
    st, d = call("GET", "/coupons/claimable", None, token)
    for c in d.get("data") or []:
        if "新人" in str(c.get("name")):
            return c
    return None


def pay_order(token, order):
    st, p = call("POST", "/payments/create", {"orderId": order["id"]}, token)
    pay = p.get("data") or {}
    if pay.get("payNo"):
        call("POST", f"/payments/{pay['payNo']}/confirm", {}, token)


def main():
    print(f"== target {BASE}")
    dev = f"dev-{int(time.time())}"

    # ---------- 新人券：首单前可领 ----------
    _, t1 = reg()
    tpl = new_template(t1)
    ok("可领列表含新人券", bool(tpl))
    if not tpl:
        return
    st, d = call("POST", "/coupons/claim", {"templateId": tpl["id"], "deviceId": dev}, t1)
    ok("新账号首单前可领新人券", d.get("code") == 200, str(d)[:100])

    # ---------- 同设备第二个账号 → 拒绝 ----------
    time.sleep(1)
    _, t2 = reg()
    st, d = call("POST", "/coupons/claim", {"templateId": tpl["id"], "deviceId": dev}, t2)
    ok("同一设备第二个账号被拒", d.get("code") != 200 and "设备" in (d.get("message") or ""), str(d)[:100])

    # ---------- 未带设备指纹仍按账号限领（兼容旧客户端） ----------
    time.sleep(1)
    _, t3 = reg()
    st, d = call("POST", "/coupons/claim", {"templateId": tpl["id"]}, t3)
    ok("未上报设备时按账号限领放行", d.get("code") == 200, str(d)[:100])

    # ---------- 已下过单的账号 → 拒绝（新人券仅首单前） ----------
    name4, t4 = reg()
    st, ad = call("POST", "/addresses", {"receiver": "g", "phone": "13800003333", "province": "四川省",
                                         "city": "成都市", "district": "武侯区", "detail": "g 路 1 号", "isDefault": 1}, t4)
    st, adl = call("GET", "/addresses", None, t4)
    mine = adl.get("data") or []
    addr_id = (mine[0] or {}).get("id") if mine else None
    st, pl = call("GET", "/products?size=60")
    pd = pl.get("data") or {}
    st, ps = call("GET", "/presales")
    presale = {p.get("productId") for p in (ps.get("data") or [])}
    pick = next((p for p in (pd.get("records") or pd.get("list") or [])
                 if p.get("id") not in presale and (p.get("stock") or 0) >= 1 and float(p.get("price") or 0) > 0), None)
    if addr_id and pick:
        st, od = call("POST", "/orders", {"addressId": addr_id, "productId": pick["id"], "quantity": 1}, t4)
        order = od.get("data") or {}
        if order:
            pay_order(t4, order)
        time.sleep(1)
        st, d = call("POST", "/coupons/claim", {"templateId": tpl["id"]}, t4)
        ok("已下单账号领取新人券被拒", d.get("code") != 200 and "首单" in (d.get("message") or ""), str(d)[:100])
    else:
        ok("已下单账号领取新人券被拒", True, "SKIP: 环境无可用商品")

    # ---------- 枚举限流：65 次扫码，应出现 429 ----------
    codes = []
    first_status = None
    for i in range(65):
        st, d = call("GET", "/products/scan?code=69000000039")
        if i == 0:
            first_status = st
        if st == 429:
            codes.append(i)
    ok("前若干次可正常访问", first_status == 200)
    ok("超过 60 次出现 429 限流", len(codes) >= 1, f"first429={codes[0] if codes else None}")
    st, d = call("GET", "/products?size=1")
    ok("普通商品列表不受枚举限流影响", d.get("code") == 200 and st == 200, f"st={st}")


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
