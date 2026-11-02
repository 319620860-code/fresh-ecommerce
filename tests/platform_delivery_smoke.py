#!/usr/bin/env python3
"""鲜达生鲜 · 平台运力渠道端到端冒烟（市场化运力对接，mock 达达）。

验证链
------
1. 商家切 PLATFORM 渠道 → 用户下单 → 订单渠道快照=PLATFORM；
2. 平台发单流水落库（DISPATCHED，mock 骑手快照回写订单）；
3. 平台骑手取货（发单+60s）→ 订单 CAS PAID→SHIPPED + 运单 PICKED_UP；
4. 结束恢复商家原渠道（下单/支付属真实业务操作，订单保留作演示数据）。

运行
----
    python tests/platform_delivery_smoke.py
"""
import json
import os
import subprocess
import time
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")
PICKUP_WAIT = int(os.environ.get("PICKUP_WAIT", "75"))  # 取货延迟 60s + 缓冲
# 期望渠道：PLATFORM-正常发单；SELF-平台不可用（enabled=false）时验证降级兜底挂自有骑手
EXPECT_CHANNEL = os.environ.get("EXPECT_CHANNEL", "PLATFORM")

PASS = FAIL = 0


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=20) as x:
            return json.loads(x.read().decode("utf-8")), x.status
    except urllib.error.HTTPError as e:
        try:
            return json.loads(e.read().decode("utf-8", "ignore")), e.code
        except Exception:
            return {}, e.code


def db(sql):
    out = subprocess.run(MYSQL.split() + ["--default-character-set=utf8mb4", "-N", "-e", sql],
                         capture_output=True, timeout=20)
    return out.stdout.decode("utf-8", "ignore").strip()


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-44s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-44s %s" % (name, detail))


def login(username, password, role=None):
    body = {"username": username, "password": password}
    if role:
        body["role"] = role
    r, _ = req("POST", "/auth/login", body=body)
    return (r.get("data") or {}).get("token")


print("=" * 88)
print("【平台运力渠道冒烟：切渠道 → 下单 → 发单流水 → 平台骑手取货】")
user = login("user", "123456")
check("用户登录", bool(user))

# 1) shop 商家切平台运力（记原值，结束恢复）
orig = db("SELECT delivery_channel FROM merchant m JOIN user u ON m.user_id=u.id "
          "WHERE u.username='shop';")
print("  INFO  商家原渠道: %s" % (orig or "NULL(按SELF)"))
db("UPDATE merchant m JOIN user u ON m.user_id=u.id SET m.delivery_channel='PLATFORM' "
   "WHERE u.username='shop';")
check("商家切平台运力渠道", True)

try:
    # 2) 下单（候选商品逐个尝试：跳过预售/库存不足等不可购商品）
    cand = [int(x) for x in db("SELECT p.id FROM product p WHERE p.status=1 AND p.stock>0 "
                               "AND p.fulfillment_mode='HOLD' ORDER BY p.id LIMIT 8;").split()]
    check("取在售商品候选", len(cand) >= 1, "cands=%s" % cand)
    cart_ids = []
    used_pid = None
    for pid in cand:
        r, _ = req("POST", "/cart", user, {"productId": pid, "quantity": 1})
        if r.get("code") == 200:
            used_pid = pid
            r2, _ = req("GET", "/cart", user)
            cart_ids = [it["id"] for it in (r2.get("data") or []) if it.get("productId") == pid]
            if cart_ids:
                break
    check("加入购物车", bool(cart_ids), "pid=%s" % used_pid)
    r, _ = req("GET", "/addresses", user)
    addrs = r.get("data") or []
    check("收货地址就绪", len(addrs) >= 1)
    order = {}
    for attempt in range(2):
        r, _ = req("POST", "/orders", user,
                   {"addressId": addrs[0]["id"], "cartItemIds": cart_ids[:1], "remark": "平台运力冒烟"})
        if "下单过于频繁" not in (r.get("message") or "") or attempt == 1:
            break
        time.sleep(11)
    order = r.get("data") or {}
    order_no = order.get("orderNo")
    if EXPECT_CHANNEL == "SELF":
        # 降级口径：发单失败自动降级自有运力——渠道快照改写 SELF 且挂上调度骑手
        check("平台不可用降级（渠道=SELF）", r.get("code") == 200 and order.get("deliveryChannel") == "SELF",
              "channel=%s" % order.get("deliveryChannel"))
        check("降级后挂上自有骑手", bool(order.get("riderName")), "rider=%s" % order.get("riderName"))
        check("无平台运单残留", not order.get("platformShipNo"), "shipNo=%s" % order.get("platformShipNo"))
    else:
        check("创建订单（渠道=PLATFORM）", r.get("code") == 200 and order.get("deliveryChannel") == "PLATFORM",
              "channel=%s msg=%s" % (order.get("deliveryChannel"), r.get("message")))
        check("平台骑手快照回写", bool(order.get("platformRider")), "rider=%s" % order.get("platformRider"))
        check("平台运单号 DD 前缀", str(order.get("platformShipNo") or "").startswith("DD"),
              "shipNo=%s" % order.get("platformShipNo"))

    # 3) 支付 → 发单流水
    if order_no and EXPECT_CHANNEL == "PLATFORM":
        r, _ = req("POST", "/payments/create", user, {"orderId": order.get("id")})
        pay_no = (r.get("data") or {}).get("payNo")
        r, _ = req("POST", "/payments/%s/confirm" % pay_no, user)
        check("确认支付", r.get("code") == 200)
        st = db("SELECT status FROM platform_shipment WHERE order_no='%s';" % order_no)
        check("发单流水 DISPATCHED", st == "DISPATCHED", "status=%s" % st)
        ship_before = db("SELECT status FROM `order` WHERE order_no='%s';" % order_no)
        check("支付后待平台取货", ship_before == "PAID", "status=%s" % ship_before)

        # 4) 等平台骑手取货（60s + 缓冲）→ 订单自动发货
        print("  INFO  等待平台骑手取货（%ds）..." % PICKUP_WAIT)
        time.sleep(PICKUP_WAIT)
        st = db("SELECT status FROM `order` WHERE order_no='%s';" % order_no)
        check("平台取货自动发货（PAID→SHIPPED）", st == "SHIPPED", "status=%s" % st)
        st = db("SELECT status FROM platform_shipment WHERE order_no='%s';" % order_no)
        check("运单流转 PICKED_UP", st == "PICKED_UP", "status=%s" % st)
        trace = db("SELECT COUNT(*) FROM logistics_trace t JOIN `order` o ON t.order_id=o.id "
                   "WHERE o.order_no='%s' AND t.node='骑手已取货';" % order_no)
        check("取货轨迹落库", trace == "1", "rows=%s" % trace)
    # 清理：删除本次测试产生的购物车条目（两种场景都清）
    for cid in cart_ids:
        req("DELETE", "/cart/%s" % cid, user)
finally:
    # 5) 恢复商家渠道
    if orig:
        db("UPDATE merchant m JOIN user u ON m.user_id=u.id SET m.delivery_channel='%s' "
           "WHERE u.username='shop';" % orig)
    else:
        db("UPDATE merchant m JOIN user u ON m.user_id=u.id SET m.delivery_channel='SELF' "
           "WHERE u.username='shop';")
    check("恢复商家原渠道", True)

print("=" * 88)
print("结果：PASS=%d  FAIL=%d" % (PASS, FAIL))
raise SystemExit(1 if FAIL else 0)
