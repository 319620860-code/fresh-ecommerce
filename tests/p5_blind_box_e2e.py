#!/usr/bin/env python3
"""惜食盲盒 e2e（双侧同源，数据驱动）：创建校验、预售拦截、内容隐藏、购买分摊、
库存与取消回补、上下架、角色隔离。自动挑选「可售且非预售」商品组装盲盒，可重复执行。

运行：
    BASE=http://127.0.0.1:3197 python tests/p5_blind_box_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p5_blind_box_e2e.py
"""
import json
import os
import sys
import time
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


def main():
    print(f"== target {BASE}")
    shop = login("shop")
    user = login("user")
    ok("商家/用户登录", bool(shop) and bool(user))
    if not shop or not user:
        return

    # ---------- 挑可售、非预售商品（数据驱动） ----------
    st, d = call("GET", "/products?size=60")
    pd = d.get("data") or {}
    products = pd.get("records") or pd.get("list") or []
    st, d = call("GET", "/presales")
    presales = d.get("data") or []
    presale_ids = {p.get("productId") for p in presales}
    eligible = [p for p in products
                if p.get("id") not in presale_ids and (p.get("stock") or 0) >= 5 and float(p.get("price") or 0) > 0]
    eligible.sort(key=lambda x: -float(x.get("price") or 0))
    chosen = []
    total = 0.0
    for p in eligible:
        chosen.append(p)
        total += float(p["price"])
        if len(chosen) >= 3 and total >= 60:
            break
    ok("可挑到 2-3 件非预售可售商品组装盲盒", len(chosen) >= 2 and total > 0,
       str([(p["id"], p["price"]) for p in chosen]))
    if len(chosen) < 2:
        print("环境商品不足，跳过")
        return
    price = max(29.9, round(total * 0.6, 2))
    if price >= total:
        price = round(total * 0.5, 2)
    items = [{"productId": p["id"], "quantity": 1} for p in chosen]
    title = f"E2E 惜食盲盒 {int(time.time())}"

    # ---------- 预售商品不可进盒 ----------
    if presale_ids:
        pid = sorted(presale_ids)[0]
        st, d = call("POST", "/merchant/blind-boxes", {
            "title": "E2E 预售盒", "price": 9.9, "stock": 1, "items": [{"productId": pid, "quantity": 1}]
        }, shop)
        ok("预售中商品不能放进盲盒", d.get("code") != 200 and "预售" in (d.get("message") or ""), str(d)[:100])
    else:
        ok("预售中商品不能放进盲盒", True, "SKIP: 当前无进行中预售")

    # ---------- 创建（校验 + 成功） ----------
    st, d = call("POST", "/merchant/blind-boxes", {
        "title": title, "description": "自动化测试盲盒", "price": price, "stock": 2, "items": items
    }, shop)
    box = d.get("data") or {}
    ok("商家创建盲盒", d.get("code") == 200 and bool(box.get("id")), str(d)[:140])
    if not box.get("id"):
        return
    box_id = box["id"]
    ok("原价合计 = 所选商品售价合计", abs(float(box.get("originalTotal") or 0) - total) < 0.02,
       f"{box.get('originalTotal')} vs {round(total, 2)}")
    expected_pct = max(0, round((1 - price / total) * 100))
    ok("立省比例按原价合计计算", int(box.get("savePercent") or 0) == expected_pct,
       f"{box.get('savePercent')} vs {expected_pct}")
    ok("件数统计 = 商品数", box.get("itemCount") == len(chosen), str(box.get("itemCount")))

    st, d = call("POST", "/merchant/blind-boxes", {
        "title": "E2E 违规价盒", "price": round(total + 1, 2), "stock": 1, "items": items[:2]
    }, shop)
    ok("盲盒价≥原价合计被拒", d.get("code") != 200 and "原价合计" in (d.get("message") or ""), str(d)[:100])
    st, d = call("POST", "/merchant/blind-boxes", {"title": "E2E 空盒", "price": 9.9, "stock": 1, "items": []}, shop)
    ok("空内容被拒", d.get("code") != 200)
    st, d = call("POST", "/merchant/blind-boxes", {
        "title": "E2E 越权盒", "price": 9.9, "stock": 1, "items": items[:1]
    }, user)
    ok("消费者创建被拒", d.get("code") != 200, str(d)[:100])

    # ---------- 公开浏览：内容隐藏 ----------
    st, d = call("GET", "/blind-boxes")
    ids = [b.get("id") for b in (d.get("data") or [])]
    ok("公开列表包含新盲盒", box_id in ids)
    st, d = call("GET", f"/blind-boxes/{box_id}")
    detail = d.get("data") or {}
    ok("详情可读", d.get("code") == 200)
    ok("详情不泄露内容明细", "items" not in detail, str(list(detail.keys())))
    ok("详情给出件数与品类提示", detail.get("itemCount") == len(chosen)
       and isinstance(detail.get("categoryHints"), list), str(detail.get("categoryHints")))

    # ---------- 购买 ----------
    st, d = call("GET", "/addresses", None, user)
    addrs = d.get("data") or []
    addr = next((a for a in addrs if a.get("isDefault") == 1), addrs[0] if addrs else None)
    ok("用户有默认收货地址", bool(addr))
    if not addr:
        return
    st, d = call("POST", f"/blind-boxes/{box_id}/order", {"addressId": addr["id"]}, user)
    ob = d.get("data") or {}
    ok("购买成功生成订单", d.get("code") == 200 and bool(ob.get("orderNo")), str(d)[:140])
    order_no = ob.get("orderNo")
    if not order_no:
        return
    st, d = call("GET", f"/orders/{order_no}", None, user)
    order = d.get("data") or {}
    ok("订单商品行数 = 盲盒件数", len(order.get("items") or []) == len(chosen),
       str(len(order.get("items") or [])))
    ok("订单商品合计 = 盲盒价", abs(float(order.get("totalAmount") or 0) - price) < 0.02,
       f"{order.get('totalAmount')} vs {price}")
    ok("备注含盲盒标记与名称",
       "[BLIND_BOX:" in (order.get("remark") or "") and "惜食盲盒" in (order.get("remark") or ""),
       (order.get("remark") or "")[:80])
    st, d = call("GET", f"/blind-boxes/{box_id}")
    ok("购买后库存 -1", (d.get("data") or {}).get("stock") == 1, str((d.get("data") or {}).get("stock")))

    # ---------- 取消回补 ----------
    st, d = call("POST", f"/orders/{order_no}/cancel?reason=" + urllib.parse.quote("E2E 取消"), None, user)
    ok("未支付订单可取消", d.get("code") == 200, str(d)[:100])
    st, d = call("GET", f"/blind-boxes/{box_id}")
    ok("取消后盲盒库存回补为 2", (d.get("data") or {}).get("stock") == 2,
       str((d.get("data") or {}).get("stock")))

    # ---------- 抢光 ----------
    call("POST", f"/blind-boxes/{box_id}/order", {"addressId": addr["id"]}, user)
    call("POST", f"/blind-boxes/{box_id}/order", {"addressId": addr["id"]}, user)
    st, d = call("POST", f"/blind-boxes/{box_id}/order", {"addressId": addr["id"]}, user)
    ok("库存为 0 后再买被拒（已抢光）", d.get("code") != 200 and "抢光" in (d.get("message") or ""), str(d)[:100])

    # ---------- 上下架 ----------
    st, d = call("PUT", f"/merchant/blind-boxes/{box_id}/status?status=0", None, shop)
    ok("商家下架", d.get("code") == 200 and (d.get("data") or {}).get("status") == 0)
    st, d = call("GET", "/blind-boxes")
    ok("下架后公开列表不含", box_id not in [b.get("id") for b in (d.get("data") or [])])
    st, d = call("GET", f"/blind-boxes/{box_id}")
    ok("下架后详情不可读", d.get("code") != 200, str(d)[:100])
    st, d = call("PUT", f"/merchant/blind-boxes/{box_id}/status?status=1", None, shop)
    ok("重新上架成功", (d.get("data") or {}).get("status") == 1)

    # ---------- 清理：下架本脚本创建的 E2E 盒 ----------
    st, d = call("GET", "/merchant/blind-boxes", None, shop)
    for b in d.get("data") or []:
        if str(b.get("title") or "").startswith("E2E 惜食盲盒") and b.get("status") == 1:
            call("PUT", f"/merchant/blind-boxes/{b['id']}/status?status=0", None, shop)


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
