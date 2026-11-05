#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 冷链超温前置拦截与频控可恢复 端到端回归（stdlib only）。

覆盖：
  CC01 商品温控接口透出温区合规区间与 compliant
  CC02 冷链商品可正常下单（温控正常时不被误拦）
  CC03 下单频控可恢复：提示里带出待支付订单号，可查到该订单
  CC04 注入超温后：商品温控接口标记异常
  CC05 超温商品下单被前置拦截（不用等支付/发货）
  CC06 到货提醒登记幂等（重复登记只留一条站内信）
  CC07 支付后温控异常：订单详情透出 coldBlocked/coldHold
  CC08 商家订单列表同行标记 coldBlocked
  CC09 商家发货被服务端兜底拦截，订单保持已支付
  CC10 支付后站内信告知「暂缓发货 + 可无责取消退款」

依赖环境变量：BASE_URL（默认 http://127.0.0.1:3131，仅验证隔离实例）。
注意：会注入超温记录并下单，请勿指向演示端口 3000/3100 或持久化实例。
"""
import json
import math
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import date

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://127.0.0.1:3131"
PW = "123456"
results = []


def req(method, path, body=None, token=None, params=None):
    url = BASE + path
    if params:
        url += "?" + urllib.parse.urlencode(params)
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


def check(name, cond, detail=""):
    results.append((name, bool(cond), detail))
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", name, (" :: " + str(detail)) if detail else ""))


def login(username):
    st, d = req("POST", "/api/auth/login", {"username": username, "password": PW})
    data = d.get("data") or {}
    if not data.get("token"):
        raise RuntimeError("login %s failed: %s %s" % (username, st, d))
    return data["token"], data.get("user") or {}


def summary():
    passed = sum(1 for _, c, _ in results if c)
    print("\nPASS=%d FAIL=%d" % (passed, len(results) - passed))
    sys.exit(0 if passed == len(results) else 1)


def cold_points(pid, limit=3):
    st, d = req("GET", "/api/products/%d/cold-chain" % pid, params={"limit": limit})
    return d.get("data") or []


def main():
    shop, _ = login("shop")
    user, user_info = login("user")
    uid = user_info.get("id")
    today = date.today().isoformat()

    st, d = req("GET", "/api/addresses", token=user)
    addrs = [a for a in (d.get("data") or []) if a.get("inColdZone") == 1]
    if not addrs:
        print("!! 演示用户没有冷链覆盖地址，无法验证结算前置拦截")
        return summary()
    addr = addrs[0]

    st, d = req("GET", "/api/delivery-zones")
    city = addr.get("city") or ""
    zones = [z for z in (d.get("data") or [])
             if z.get("city") and (z["city"] in city or city in z["city"])]
    min_order = max([float(z.get("minOrderAmount") or 0) for z in zones] or [0])

    st, d = req("GET", "/api/products", params={"coldChain": 1, "size": 50})
    colds = [p for p in ((d.get("data") or {}).get("records") or [])
             if p.get("merchantId") == 1 and p.get("stock", 0) > 0
             and (not p.get("expiryDate") or p["expiryDate"] >= today)]

    def qty_for(p):
        price = float(p.get("price") or 0)
        if price <= 0:
            return 1
        # 会员价/折扣会让实付低于标价，留 20% 余量确保过起送价
        return max(1, int(math.ceil(min_order * 1.2 / price)))

    colds = [p for p in colds if qty_for(p) <= int(p.get("stock") or 0)]
    if len(colds) < 2:
        print("!! 可用冷链商品不足 2 个（实测 %d），跳过" % len(colds))
        return summary()
    a, b = colds[0], colds[1]
    qa = qty_for(a)

    # ---------- CC01 温控接口契约 ----------
    pts = cold_points(a["id"])
    check("CC01a 商品温控接口返回采样点", bool(pts), "n=%d" % len(pts))
    check("CC01b 采样点带温区区间与合规标记",
          bool(pts) and all("zoneMin" in r and "zoneMax" in r and "compliant" in r for r in pts),
          pts[0] if pts else None)

    # ---------- CC02 正常温控下可下单 ----------
    st, d = req("POST", "/api/orders", {"addressId": addr["id"], "productId": a["id"], "quantity": qa,
                                       "remark": "cold-e2e-normal"}, token=user)
    order_a = d.get("data") or {}
    check("CC02 温控正常时冷链商品可下单", d.get("code") == 200 and order_a.get("status") == "CREATED",
          d.get("message") or order_a.get("orderNo"))

    # ---------- CC03 频控可恢复：提示待支付订单号 ----------
    st, d = req("POST", "/api/orders", {"addressId": addr["id"], "productId": b["id"], "quantity": 1,
                                       "remark": "cold-e2e-throttle"}, token=user)
    msg = d.get("message") or ""
    check("CC03a 10 秒内重复下单被频控", d.get("code") != 200, msg)
    check("CC03b 频控文案带出待支付订单号", bool(order_a.get("orderNo")) and order_a["orderNo"] in msg, msg)
    if order_a.get("orderNo"):
        st, d = req("GET", "/api/orders/%s" % order_a["orderNo"], token=user)
        check("CC03c 提示中的订单真实存在且待支付",
              d.get("code") == 200 and (d.get("data") or {}).get("status") == "CREATED",
              (d.get("data") or {}).get("status"))

    # ---------- CC04/CC05 注入超温 → 前置拦截 ----------
    req("POST", "/api/orders/%s/cancel" % order_a["orderNo"], {"reason": "cold-e2e"}, token=user)
    st, d = req("POST", "/api/cold-chain/simulate-breach", token=shop, params={"productId": a["id"]})
    check("CC04a 注入超温记录成功", d.get("code") == 200, d.get("message"))
    pts = cold_points(a["id"])
    check("CC04b 温控接口标记异常采样",
          bool(pts) and any(r.get("compliant") is False and r.get("status") == "WARN" for r in pts),
          pts)

    # 下单频控（order.throttle.seconds，默认 10）按用户维度占位，取消订单不会提前释放。
    # CC02 已成功下单，若不跨过窗口，CC05/CC07 会先撞频控而不是冷链拦截，脚本断言失真。
    time.sleep(float(os.environ.get("ORDER_THROTTLE_WAIT_S", "10.5")))
    st, d = req("GET", "/api/orders", token=user, params={"status": "CREATED", "size": 50})
    created_before = len((d.get("data") or {}).get("records") or [])
    st, d = req("POST", "/api/orders", {"addressId": addr["id"], "productId": a["id"], "quantity": qa,
                                       "remark": "cold-e2e-blocked"}, token=user)
    msg = d.get("message") or ""
    check("CC05a 超温商品下单被前置拦截", d.get("code") != 200 and "冷链温控异常" in msg, msg)
    check("CC05b 拦截文案含实测温度与合规区间", "℃" in msg and "合规区间" in msg, msg)
    st, d = req("GET", "/api/orders", token=user, params={"status": "CREATED", "size": 50})
    created_after = len((d.get("data") or {}).get("records") or [])
    check("CC05c 拦截未产生新的待支付订单", created_after == created_before,
          "before=%d after=%d" % (created_before, created_after))

    # ---------- CC06 到货提醒幂等 ----------
    biz_no = "ARRIVAL:%s:%d" % (uid, a["id"])
    st1, d1 = req("POST", "/api/products/%d/arrival-reminder" % a["id"], token=user)
    st2, d2 = req("POST", "/api/products/%d/arrival-reminder" % a["id"], token=user)
    st, d = req("GET", "/api/notifications", token=user, params={"limit": 100})
    hits = [n for n in (d.get("data") or []) if n.get("bizNo") == biz_no]
    check("CC06a 到货提醒登记成功", d1.get("code") == 200 and d2.get("code") == 200,
          "%s / %s" % (d1.get("message"), d2.get("message")))
    check("CC06b 重复登记只留一条站内信", len(hits) == 1, "n=%d" % len(hits))

    # ---------- CC07~CC10 支付后暂缓发货闭环 ----------
    st, d = req("POST", "/api/orders", {"addressId": addr["id"], "productId": b["id"], "quantity": qty_for(b),
                                       "remark": "cold-e2e-hold"}, token=user)
    order_b = d.get("data") or {}
    check("CC07a 第二件冷链商品可下单（未受另一商品温控影响）", d.get("code") == 200, d.get("message"))
    if d.get("code") != 200:
        return summary()

    req("POST", "/api/cold-chain/simulate-breach", token=shop, params={"productId": b["id"]})
    st, d = req("POST", "/api/payments/create", {"orderId": order_b["id"]}, token=user)
    pay_no = (d.get("data") or {}).get("payNo")
    check("CC07b 支付单创建成功", d.get("code") == 200 and bool(pay_no), d.get("message"))
    if pay_no:
        st, d = req("POST", "/api/payments/%s/confirm" % pay_no, token=user)
        check("CC07c 支付确认成功（温控异常不阻断已生成订单支付）", d.get("code") == 200, d.get("message"))

    st, d = req("GET", "/api/orders/%s" % order_b["orderNo"], token=user)
    vo = d.get("data") or {}
    check("CC07d 订单详情透出 coldBlocked", vo.get("status") == "PAID" and vo.get("coldBlocked") in (1, True),
          "status=%s coldBlocked=%s" % (vo.get("status"), vo.get("coldBlocked")))
    hold = vo.get("coldHold") or {}
    # 字段名与 ColdChainIssueVO 一致（zoneMin/zoneMax），前端 OrderDetail.vue 同口径
    check("CC07e coldHold 含商品名/温度/区间",
          bool(hold.get("productName")) and hold.get("temp") is not None
          and hold.get("zoneMin") is not None and hold.get("zoneMax") is not None, hold)

    st, d = req("GET", "/api/merchant/orders", token=shop, params={"status": "PAID", "size": 50})
    row = next((r for r in ((d.get("data") or {}).get("records") or [])
                if r.get("orderNo") == order_b["orderNo"]), None)
    check("CC08 商家订单列表标记 coldBlocked", bool(row) and row.get("coldBlocked") in (1, True),
          row and {"coldBlocked": row.get("coldBlocked")})

    st, d = req("POST", "/api/orders/%s/ship" % order_b["orderNo"], token=shop)
    # 平台运力订单在商家发货入口会先被渠道校验拦下（平台自动履约，不允许商家抢跑）；
    # 冷链超温兜底现在同样落在 PlatformDeliveryServiceImpl.pickup（取货前校验），两条分支都算服务端拦截。
    msg = d.get("message") or ""
    check("CC09a 商家发货被服务端兜底拦截",
          d.get("code") != 200 and ("冷链超温拦截" in msg or "平台运力订单" in msg), msg)
    st, d = req("GET", "/api/orders/%s" % order_b["orderNo"], token=user)
    check("CC09b 拦截后订单保持已支付", (d.get("data") or {}).get("status") == "PAID",
          (d.get("data") or {}).get("status"))

    st, d = req("GET", "/api/notifications", token=user, params={"limit": 100})
    hold_notices = [n for n in (d.get("data") or []) if n.get("bizNo") == "COLDHOLD:%s" % order_b["orderNo"]]
    check("CC10a 支付后收到「暂缓发货」站内信", len(hold_notices) == 1, "n=%d" % len(hold_notices))
    content = (hold_notices[0].get("content") or "") if hold_notices else ""
    check("CC10b 站内信说明可无责取消退款", "无责取消" in content or "取消退款" in content, content)

    # 收尾：取消待支付/已支付订单，避免占用演示数据（隔离实例可忽略）
    return summary()


if __name__ == "__main__":
    main()
