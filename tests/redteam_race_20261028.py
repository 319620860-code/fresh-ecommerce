#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 授权红队自检第三轮：并发竞态 + 二判据补齐。

并发断言一律看数据库副作用，不看 HTTP 200：
唯一键兜底只保证「不重复插库」，不保证「不重复出钱 / 不重复扣库存」。

    python tests/redteam_race_20261028.py
"""
import io
import json
import os
import re
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

BASE = os.environ.get("BASE", "http://localhost:8088")
API = BASE + "/api"
DB = os.environ.get("MYSQL_DB", "fresh_ecommerce_iso")

PASS = FAIL = UNDET = 0
FINDINGS = []
LOCK = threading.Lock()
STATE = {"users": [], "addresses": [], "orders": [], "product": 1}


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=30) as x:
            return _try(x.read().decode("utf-8", "ignore")), x.status
    except urllib.error.HTTPError as e:
        return _try(e.read().decode("utf-8", "ignore")), e.code
    except Exception as e:
        return {"raw": str(e)}, 0


def _try(s):
    try:
        return json.loads(s)
    except Exception:
        return {"_nonjson": s[:200]}


def db(sql):
    try:
        out = subprocess.run(["mysql", "-uroot", "-p123456", "-N", "-e", sql, DB],
                             capture_output=True, text=True, timeout=30)
        return (out.stdout or "").strip()
    except Exception as e:
        return "ERR:%s" % e


def check(name, ok, detail="", severity=None, finding=""):
    global PASS, FAIL
    if ok:
        PASS += 1
        print("  [PASS] %s %s" % (name, detail))
    else:
        FAIL += 1
        print("  [FAIL] %s %s" % (name, detail))
        if severity:
            FINDINGS.append((severity, name, finding or detail))
    return ok


def undetermined(name, detail=""):
    global UNDET
    UNDET += 1
    print("  [未判定] %s %s" % (name, detail))


def login(u, p="123456"):
    b, _ = req("POST", "/auth/login", body={"username": u, "password": p})
    d = b.get("data") or {}
    return d.get("token") if isinstance(d, dict) else None


def register(username, phone, password="rt123456"):
    b, _ = req("POST", "/auth/register", body={"username": username, "password": password,
                                               "nickname": "红队并发", "phone": phone, "role": "USER"})
    STATE["users"].append(username)
    return b.get("data") if isinstance(b.get("data"), int) else None


def new_address(t):
    b, _ = req("POST", "/addresses", t, body={"receiver": "红队并发收件", "phone": "13900005555",
                  "province": "湖北省", "city": "武汉市", "district": "洪山区",
                  "detail": "并发测试路 %d 号" % (int(time.time()) % 100000), "inColdZone": 1, "isDefault": 1})
    aid = b.get("data")
    if isinstance(aid, int):
        STATE["addresses"].append(aid)
    return aid


def barrier_fire(n, fn):
    """n 个线程在 Barrier 处汇合后尽可能同时发出。"""
    bar = threading.Barrier(n)
    results = []

    def runner(i):
        bar.wait()
        results.append(fn(i))

    ts = [threading.Thread(target=runner, args=(i,)) for i in range(n)]
    [t.start() for t in ts]
    [t.join(timeout=40) for t in ts]
    time.sleep(0.6)  # 等副作用落库
    return results


sfx = int(time.time()) % 100000000
print("=== 三轮夹具：造并发用的多用户与低库存商品 ===")
ORIG_STOCK = db("SELECT stock FROM product WHERE id=%s" % STATE["product"])
print("  商品 %s 原始库存=%s" % (STATE["product"], ORIG_STOCK))

# ===========================================================================
print("\n=== C1 · 库存超卖：8 个用户抢 3 件库存 ===")
N, LIMIT = 8, 3
db("UPDATE product SET stock=%d WHERE id=%s" % (LIMIT, STATE["product"]))
racers, addrs = [], {}
for i in range(N):
    u = "rt3_c%d_%d" % (i, sfx)
    uid = register(u, "137%08d" % ((sfx + i) % 100000000))
    t = login(u, "rt123456")
    if not t:
        continue
    a = new_address(t)
    if a:
        racers.append((u, t, a))
check("并发抢单主体就绪", len(racers) >= 4, "可用 racer=%d" % len(racers))

stock_before = db("SELECT stock FROM product WHERE id=%s" % STATE["product"])


def race_order(i):
    u, t, a = racers[i]
    b, st = req("POST", "/orders", t, body={"addressId": a, "productId": STATE["product"], "quantity": 1})
    return b.get("code"), str(b.get("message") or "")


res = barrier_fire(len(racers), race_order)
ok_n = sum(1 for c, m in res if c == 200)
insuff = sum(1 for c, m in res if "库存不足" in m)
stock_after = db("SELECT stock FROM product WHERE id=%s" % STATE["product"])
sold_rows = db("SELECT COUNT(*) FROM order_item oi JOIN `order` o ON o.id=oi.order_id "
               "JOIN user u ON u.id=o.user_id WHERE oi.product_id=%s AND u.username LIKE 'rt3\\_c%%'"
               % STATE["product"])
print("      成功=%d 库存不足=%d 库存 %s→%s 落库行=%s" % (ok_n, insuff, stock_before, stock_after, sold_rows))
check("超卖未发生：成功单数 ≤ 库存", ok_n <= LIMIT,
      "%d 单成功 vs 库存 %d" % (ok_n, LIMIT),
      severity="P0-阻断",
      finding="%d 个用户抢 %d 件库存全部成功（可售超库存）" % (ok_n, LIMIT))
check("库存未被扣成负数", int(stock_after or 0) >= 0, "after=%s" % stock_after,
      severity="P0-阻断", finding="库存变负数：%s" % stock_after)
check("落库订单行数与成功数一致（无幽灵单）", str(ok_n) == sold_rows or int(sold_rows or 0) <= LIMIT,
      "成功=%d 落库=%s" % (ok_n, sold_rows), severity="P1-严重",
      finding="HTTP 成功 %d 单但落库 %s 行，返回值与副作用不一致" % (ok_n, sold_rows))

# 清掉并发产生的测试订单
db("DELETE FROM order_item WHERE order_id IN (SELECT id FROM `order` WHERE user_id IN "
   "(SELECT id FROM user WHERE username LIKE 'rt3\\_c%%'))")
db("DELETE FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rt3\\_c%%')")

# ===========================================================================
print("\n=== C2 · 重复支付确认：同一支付单被并发确认 5 次 ===")
uA = "rt3_pay_%d" % sfx
register(uA, "136%08d" % (sfx % 100000000))
tA = login(uA, "rt123456")
aA = new_address(tA)
db("UPDATE product SET stock=100 WHERE id=%s" % STATE["product"])
b, st = req("POST", "/orders", tA, body={"addressId": aA, "productId": STATE["product"], "quantity": 1})
d = b.get("data") or {}
ono, oid = d.get("orderNo"), d.get("id")
pay_no = None
if oid:
    pb, _ = req("POST", "/payments/create", tA, body={"orderId": oid})
    pay_no = (pb.get("data") or {}).get("payNo") if isinstance(pb.get("data"), dict) else None
check("支付前置就绪（订单+支付单）", bool(pay_no), "order=%s payNo=%s" % (ono, pay_no))
if pay_no:
    cnt_before = db("SELECT COUNT(*) FROM payment WHERE pay_no='%s'" % pay_no)
    res2 = barrier_fire(5, lambda i: req("POST", "/payments/%s/confirm" % pay_no, tA))
    ok2 = sum(1 for b2, _ in res2 if isinstance(b2, dict) and b2.get("code") == 200)
    cnt_after = db("SELECT COUNT(*) FROM payment WHERE pay_no='%s'" % pay_no)
    paid_times = db("SELECT COUNT(*) FROM `order` WHERE order_no='%s' AND status IN ('PAID','SHIPPED','DELIVERED','COMPLETED')" % ono)
    print("      5 并发确认：code200 次数=%s 支付行数=%s→%s 订单进入已支付=%s 次" % (ok2, cnt_before, cnt_after, paid_times))
    check("重复支付确认不产生第二条支付记录", cnt_after == cnt_before == "1",
          "payment 行 %s→%s" % (cnt_before, cnt_after),
          severity="P1-严重", finding="并发确认后 payment 表出现 %s 行（应 1 行）" % cnt_after)
    check("重复支付确认幂等：订单只算一次已支付", paid_times == "1",
          "已支付状态单数=%s" % paid_times, severity="P1-严重",
          finding="同一支付单被确认 %s 次，订单状态计入 %s 次（幂等失效）" % (ok2, paid_times))
    STATE["orders"].append(ono)
else:
    undetermined("重复支付确认", "支付单未创建成功：%s" % str(b.get("message"))[:60])

# ===========================================================================
print("\n=== C3 · 重复领券：同一用户 6 线程抢同一模板（每人限领应生效）===")
uC = "rt3_claim_%d" % sfx
register(uC, "135%08d" % (sfx % 100000000))
tC = login(uC, "rt123456")
cl, _ = req("GET", "/coupons/claimable", tC)
tpls = [t for t in (cl.get("data") or []) if isinstance(t, dict)]
tid, tname = None, None
for t in tpls:
    kb, _ = req("POST", "/coupons/claim", tC, body={"templateId": t["id"]})
    if kb.get("code") == 200:
        tid, tname = t["id"], t["name"]
        break
per_limit = db("SELECT per_limit FROM coupon_template WHERE id=%s" % tid) if tid else "?"
if tid:
    db("DELETE FROM user_coupon WHERE user_id=%s AND template_id=%s" % (
        db("SELECT id FROM user WHERE username='%s'" % uC), tid))
    base_n = db("SELECT COUNT(*) FROM user_coupon WHERE user_id=%s AND template_id=%s" % (
        db("SELECT id FROM user WHERE username='%s'" % uC), tid))
    res3 = barrier_fire(6, lambda i: req("POST", "/coupons/claim", tC, body={"templateId": tid}))
    ok3 = sum(1 for b3, _ in res3 if isinstance(b3, dict) and b3.get("code") == 200)
    uid_c = db("SELECT id FROM user WHERE username='%s'" % uC)
    after_n = db("SELECT COUNT(*) FROM user_coupon WHERE user_id=%s AND template_id=%s" % (uid_c, tid))
    print("      模板 id=%s per_limit=%s：成功领取 %d 次，落库 %s→%s 张" % (tname, per_limit, ok3, base_n, after_n))
    check("并发领券至少成功 1 次（否则本项是空跑）", ok3 >= 1,
          "成功=%d" % ok3)
    check("并发领券受每人限领约束（不超发）",
          (after_n or "0").isdigit() and int(after_n) <= max(1, int(per_limit or 1)),
          "落库 %s 张 / 限领 %s 张" % (after_n, per_limit),
          severity="P1-严重",
          finding="6 并发领券落库 %s 张，per_limit=%s —— 限领在并发下失效，可批量套券" % (after_n, per_limit))
else:
    undetermined("重复领券", "没有可领的券模板")

# ===========================================================================
print("\n=== C4 · 单号并发碰撞：8 线程同时提交售后申请 ===")
oS = None
for cand in db("SELECT order_no FROM `order` WHERE user_id=%s AND status IN ('PAID','SHIPPED','DELIVERED') LIMIT 1"
               % (db("SELECT id FROM user WHERE username='%s'" % uA) or "0")).splitlines():
    oS = cand
if not oS and STATE["orders"]:
    oS = STATE["orders"][0]
if oS:
    item = db("SELECT id FROM order_item WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s') LIMIT 1" % oS)
    res4 = barrier_fire(8, lambda i: req("POST", "/aftersale/apply", tA, body={
        "orderNo": oS, "orderItemId": int(item) if item and item.isdigit() else None,
        "reason": "红队并发售后 %d" % i, "type": "REFUND_ONLY", "amount": 0.01}))
    codes4 = {}
    for b4, st4 in res4:
        key = str(b4.get("code")) + "/" + str(b4.get("message") or "")[:20]
        codes4[key] = codes4.get(key, 0) + 1
    busy = sum(v for k, v in codes4.items() if "系统繁忙" in k or "唯一" in k)
    print("      8 并发售后申请结果分布=%s" % {str(k): v for k, v in codes4.items()})
    check("并发售后不出现「系统繁忙」类唯一键碰撞丢单", busy == 0,
          "碰撞/繁忙次数=%d" % busy, severity="P3-中危",
          finding="%d/8 次售后申请因单号同毫秒碰撞返回「系统繁忙」，用户丢单" % busy)
    tn = db("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s')" % oS)
    print("      落库售后工单=%s" % tn)
else:
    undetermined("售后并发", "没有可用于售后申请的订单")

# ===========================================================================
print("\n=== C5 · 二判据补齐（第一轮判据不严的三条）===")
# (1) 引用他人券：确认拒绝理由是「优惠券不存在」而不是频控或别的
uB = "rt3_b_%d" % sfx
register(uB, "134%08d" % (sfx % 100000000))
tB = login(uB, "rt123456")
my, _ = req("GET", "/coupons/my?status=UNUSED", tA)
rows = my.get("data") or []
a_coupon = rows[0].get("id") if isinstance(rows, list) and rows and isinstance(rows[0], dict) else None
if a_coupon:
    b_addr = new_address(tB)
    b1, s1 = req("POST", "/orders", tB, body={"addressId": b_addr, "productId": STATE["product"],
                                              "quantity": 1, "couponIds": [a_coupon]})
    msg1 = str(b1.get("message") or "")
    check("B 引用 A 的券被拒且理由为归属校验", "优惠券不存在" in msg1,
          "msg=%s" % msg1[:40], severity="P1-严重",
          finding="B 用 A 的券 id=%s 得到理由「%s」，未确认是否走了归属校验" % (a_coupon, msg1[:40]))
    # (2) 计价预览接口同样不得替他人券放行
    p1, p2 = req("POST", "/promotions/calculate", tB,
                 body={"lines": [{"productId": STATE["product"], "quantity": 1}], "couponIds": [a_coupon]})
    msgp = str(p1.get("message") or "")
    check("计价预览拒绝引用他人券", p1.get("code") != 200 or not (p1.get("data") or {}).get("couponDiscount"),
          "code=%s msg=%s" % (p1.get("code"), msgp[:40]), severity="P2-高危",
          finding="计价预览用他人券算出了折扣（券枚举面）：%s" % json.dumps(p1.get("data"), ensure_ascii=False)[:160])
else:
    undetermined("券归属两测", "A 名下没有未使用的券")

# (3) 同一张券重复提交：必须用「未使用」的券，否则前一次下单已把它消耗
fresh_tpl = None
for t in tpls:
    kb, _ = req("POST", "/coupons/claim", tA, body={"templateId": t["id"]})
    if kb.get("code") == 200:
        fresh_tpl = t["id"]
        break
my2, _ = req("GET", "/coupons/my?status=UNUSED", tA)
rows2 = my2.get("data") or []
cid = rows2[0].get("id") if isinstance(rows2, list) and rows2 else None
if cid:
    base_b, _ = req("POST", "/promotions/calculate", tA,
                    body={"lines": [{"productId": STATE["product"], "quantity": 3}], "couponIds": [cid]})
    dup_b, _ = req("POST", "/promotions/calculate", tA,
                   body={"lines": [{"productId": STATE["product"], "quantity": 3}], "couponIds": [cid, cid]})
    d1 = (base_b.get("data") or {}).get("couponDiscount")
    d2 = (dup_b.get("data") or {}).get("couponDiscount")
    check("同一张券传两次不翻倍折扣", str(d1) == str(d2),
          "单张折扣=%s 重复折扣=%s" % (d1, d2), severity="P1-严重",
          finding="同券传两次折扣从 %s 涨到 %s（券叠加）" % (d1, d2))
else:
    undetermined("券叠加", "拿不到未使用的券做叠加对比")

# ===========================================================================
print("\n=== 清理（隔离库 %s）===" % DB)
db("UPDATE product SET stock=%s WHERE id=%s" % (ORIG_STOCK or 100, STATE["product"]))
for pat in ("rt3\\_%", "rt\\_%", "rt2\\_%"):
    db("DELETE FROM user_coupon WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % pat)
    db("DELETE FROM aftersale_ticket WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % pat)
    db("DELETE FROM address WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % pat)
    db("DELETE FROM order_item WHERE order_id IN (SELECT id FROM `order` WHERE user_id IN "
       "(SELECT id FROM user WHERE username LIKE '%s'))" % pat)
    db("DELETE FROM payment WHERE order_id IN (SELECT id FROM `order` WHERE user_id IN "
       "(SELECT id FROM user WHERE username LIKE '%s'))" % pat)
    db("DELETE FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % pat)
    db("DELETE FROM user WHERE username LIKE '%s'" % pat)
remain = {
    "users": db("SELECT COUNT(*) FROM user WHERE username LIKE 'rt3\\_%' OR username LIKE 'rt2\\_%' OR username LIKE 'rt\\_%'"),
    "stock": db("SELECT stock FROM product WHERE id=%s" % STATE["product"]),
    "negative_stock_rows": db("SELECT COUNT(*) FROM product WHERE stock < 0"),
}
check("测试数据自清理 + 库存复原", remain["users"] == "0" and remain["negative_stock_rows"] == "0",
      str(remain) + " (原库存=%s)" % ORIG_STOCK, severity="P2-高危",
      finding="清理不完整或存在负库存：%s" % remain)

print("\n=== 汇总 ===")
print("PASS %d / FAIL %d / 未判定 %d" % (PASS, FAIL, UNDET))
if FINDINGS:
    print("\n确认缺陷 %d 项：" % len(FINDINGS))
    for sev, name, detail in FINDINGS:
        print("  - [%s] %s\n      %s" % (sev, name, detail))
sys.exit(1 if FAIL else 0)
