#!/usr/bin/env python3
"""高德 Web 服务 e2e（双侧同源）：地理编码、地址自动补坐标、真实驾车路径。

运行：
    BASE=http://127.0.0.1:3197 python tests/p10_geo_route_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p10_geo_route_e2e.py
配置了 AMAP_WEB_KEY 的实例：EXPECT_AMAP_WEB=1（默认）；未配置时传 0 验证安全降级。
"""
import json
import math
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081").rstrip("/")
API = BASE + "/api"
EXPECT = os.environ.get("EXPECT_AMAP_WEB", "1") == "1"
ADDRESS = "四川省成都市武侯区科华北路6号"
PASS = FAIL = 0
FAILURES = []


def call(method, path, body=None, token=None):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.status, json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"code": e.code, "message": raw[:160]}


def ok(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"PASS {name}")
    else:
        FAIL += 1
        FAILURES.append(name)
        print(f"FAIL {name} — {detail}")


def login(username="user"):
    st, d = call("POST", "/auth/login", {"username": username, "password": "123456"})
    return (d.get("data") or {}).get("token")


def main():
    print(f"== target {BASE} expect_amap_web={EXPECT}")
    tok = login()
    ok("用户登录", bool(tok))
    if not tok:
        return

    st, d = call("GET", "/geo/geocode?address=" + urllib.parse.quote(ADDRESS))
    ok("地理编码未登录被拒", st == 401 or (d.get("code") in (401, 500)
                                    and "登录" in (d.get("message") or "")), str(d)[:100])
    st, d = call("GET", "/geo/geocode?address=", token=tok)
    ok("空地址被拒", d.get("code") != 200, str(d)[:100])

    st, d = call("GET", "/geo/geocode?address=" + urllib.parse.quote(ADDRESS), token=tok)
    data = d.get("data") or {}
    if EXPECT:
        ok("地理编码返回坐标", d.get("code") == 200
           and abs((data.get("latitude") or 0) - 30.633) < 0.05
           and abs((data.get("longitude") or 0) - 104.076) < 0.05, str(data)[:160])
        ok("地理编码标记来源 amap", data.get("source") == "amap", str(data)[:100])
    else:
        ok("未配置 Web Key 时明确提示而非 500",
           d.get("code") != 200 and ("未开通" in (d.get("message") or "") or "解析" in (d.get("message") or "")),
           str(d)[:120])

    address_id = None
    order_no = None
    try:
        st, d = call("POST", "/addresses", {
            "receiver": "路径测试", "phone": "13900005678",
            "province": "四川省", "city": "成都市", "district": "武侯区",
            "detail": "科华北路6号", "isDefault": 0
        }, tok)
        address_id = d.get("data")
        ok("无坐标地址新增成功", d.get("code") == 200 and bool(address_id), str(d)[:120])
        st, al = call("GET", "/addresses", token=tok)
        addr = next((a for a in (al.get("data") or []) if a.get("id") == address_id), None)
        if EXPECT:
            ok("新增地址自动补齐经纬度", addr is not None and addr.get("latitude") is not None
               and addr.get("longitude") is not None,
               str(addr)[:140])
        else:
            ok("未配置 Web Key 时地址仍可保存（坐标为空）",
               addr is not None and addr.get("latitude") is None, str(addr)[:140])

        if not address_id:
            return

        # 选一个价格/库存合适的商品，满足起送价（数据驱动，兼容两侧差异）
        st, pl = call("GET", "/products?page=1&size=50")
        rows = (pl.get("data") or {}).get("records") or (pl.get("data") or {}).get("list") or []
        product = None
        qty = 1
        for p in rows:
            price = float(p.get("price") or 0)
            stock = int(p.get("stock") or 0)
            if price > 0 and stock >= 4:
                need = max(1, math.ceil(35.0 / price))
                if need <= stock:
                    product = p
                    qty = need
                    break
        ok("找到可用于下单的商品", product is not None)
        if not product:
            return

        st, d = call("POST", "/orders", {"addressId": address_id,
                                         "productId": product["id"], "quantity": qty}, tok)
        order_no = (d.get("data") or {}).get("orderNo")
        ok("创建测试订单", d.get("code") == 200 and bool(order_no), str(d)[:140])
        if not order_no:
            return

        st, d = call("GET", f"/orders/{order_no}/dispatch-map", token=tok)
        data = d.get("data") or {}
        route = data.get("route") or {}
        if EXPECT:
            ok("dispatch-map 返回真实驾车路径", d.get("code") == 200 and bool(route)
               and float(route.get("distanceKm") or 0) > 0
               and int(route.get("durationMinutes") or 0) > 0, str(d)[:160])
            ok("路径折线点足够绘制", len(route.get("polyline") or []) >= 10,
               f"points={len(route.get('polyline') or [])}")
            ok("路径来源标记 amap", route.get("source") == "amap", str(route)[:120])
            ok("直线距离与驾车里程并存", data.get("distanceKm") is not None
               and float(route.get("distanceKm") or 0) > 0,
               f"straight={data.get('distanceKm')} route={route.get('distanceKm')}")
        else:
            ok("未配置 Web Key 时 dispatch-map 安全降级（无路径、无 500）",
               d.get("code") == 200 and route in (None, {}), str(d)[:160])
    finally:
        if order_no:
            st, d = call("POST", f"/orders/{order_no}/cancel?reason=" + urllib.parse.quote("道路径测试"), None, tok)
            ok("清理：取消测试订单", d.get("code") == 200, str(d)[:100])
        if address_id:
            st, d = call("DELETE", f"/addresses/{address_id}", token=tok)
            ok("清理：删除测试地址", d.get("code") == 200, str(d)[:100])


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
