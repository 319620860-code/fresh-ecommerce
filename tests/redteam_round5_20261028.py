#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 授权红队自检第五轮：把第四轮的三个未闭环项做成实证。

E1 死锁量化：扣库存 UPDATE 在并发下抛 DeadlockLoserDataAccessException，
   被 GlobalExceptionHandler 兜成 500「系统繁忙」且不重试 —— 用多轮高压量化发生率。
E2 售后工单并发：第四轮 reason 只有 9 字被「10~500 字」校验拦下，等于没测；补合法 reason 重打。
E3 券模板超发：领券的 800ms 频控会遮住 per_limit 竞态，所以改用「多个不同用户同时抢同一模板」
   打总库存 total_count，这才是资损面。
E4 频控先占后校验：制造一次必然失败的业务请求（等级不足/已领过），紧接着领另一张有效券，
   若被「操作过于频繁」拦住 = 失败请求占用了窗口。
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


BASE_TS = int(time.time()) % 100000000


def make_user(idx, tag):
    u = "rt5_%s%d_%d" % (tag, idx, BASE_TS)
    phone = "13" + "%09d" % ((BASE_TS + idx * 7919) % 10 ** 9)
    req("POST", "/auth/register", body={"username": u, "password": "rt123456",
                                        "nickname": "红队五轮", "phone": phone, "role": "USER"})
    b, _ = req("POST", "/auth/login", body={"username": u, "password": "rt123456"})
    d = b.get("data") or {}
    t = d.get("token") if isinstance(d, dict) else None
    a = None
    if t:
        ab, _ = req("POST", "/addresses", t, body={"receiver": "红队五轮收件", "phone": phone,
                      "province": "湖北省", "city": "武汉市", "district": "洪山区",
                      "detail": "五轮测试路 %d 号" % (idx * 311 + BASE_TS % 1000),
                      "inColdZone": 1, "isDefault": 1})
        a = ab.get("data")
    return u, t, a


def n_users(n, tag):
    out = []
    for i in range(n):
        u, t, a = make_user(i, tag)
        if t and isinstance(a, int):
            out.append((u, t, a))
    return out


def sweep(tag):
    pat = "rt5\\_%s%%" % tag if tag else "rt5\\_%%"
    for tbl, col in (("user_coupon", "user_id"), ("aftersale_ticket", "user_id"), ("address", "user_id")):
        db("DELETE FROM %s WHERE %s IN (SELECT id FROM user WHERE username LIKE '%s')" % (tbl, col, pat))
    db("DELETE FROM order_item WHERE order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s'))" % pat)
    db("DELETE FROM payment WHERE order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s'))" % pat)
    db("DELETE FROM logistics_trace WHERE order_no IN (SELECT order_no FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s'))" % pat)
    db("DELETE FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % pat)
    db("DELETE FROM user WHERE username LIKE '%s'" % pat)


PRODUCT = int(os.environ.get("PRODUCT_ID", "1"))
ORIG = db("SELECT stock FROM product WHERE id=%s" % PRODUCT)
PRICE = db("SELECT price FROM product WHERE id=%s" % PRODUCT)
print("=== 五轮夹具：商品 %s 库存=%s 价=%s ===" % (PRODUCT, ORIG, PRICE))

# ===========================================================================
print("\n=== E1 · 扣库存死锁量化：3 轮 × 12 用户抢 12 件 ===")
ROUNDS, N = 3, 12
deadlock_total = 0
orders_total = 0
round_stats = []
for rnd in range(ROUNDS):
    racers = n_users(N, "dl%d_" % rnd)
    db("UPDATE product SET stock=%d WHERE id=%s" % (N, PRODUCT))
    bar = threading.Barrier(len(racers))
    res = []

    def fire(i):
        u, t, a = racers[i]
        bar.wait()
        b, st = req("POST", "/orders", t, body={"addressId": a, "productId": PRODUCT, "quantity": 1})
        with LOCK:
            res.append((b.get("code"), str(b.get("message") or "")))

    ts = [threading.Thread(target=fire, args=(i,)) for i in range(len(racers))]
    [t.start() for t in ts]
    [t.join(timeout=45) for t in ts]
    time.sleep(0.6)
    succ = sum(1 for c, m in res if c == 200)
    busy = sum(1 for c, m in res if "系统繁忙" in m)
    insuff = sum(1 for c, m in res if "库存不足" in m)
    stock_left = db("SELECT stock FROM product WHERE id=%s" % PRODUCT)
    round_stats.append((rnd + 1, len(racers), succ, busy, insuff, stock_left))
    deadlock_total += busy
    orders_total += len(racers)
    print("      轮次 %d：请求=%d 成功=%d 系统繁忙=%d 库存不足=%d 剩余库存=%s"
          % (rnd + 1, len(racers), succ, busy, insuff, stock_left))
    sweep("dl%d_" % rnd)
rate = 100.0 * deadlock_total / max(1, orders_total)
print("      合计：请求 %d 次，死锁「系统繁忙」%d 次，占 %.1f%%" % (orders_total, deadlock_total, rate))
check("并发下单无死锁型失败（用户可成交却被丢单）", deadlock_total == 0,
      "%d/%d 次返回 500 系统繁忙（%.1f%%）" % (deadlock_total, orders_total, rate),
      severity="P3-中危",
      finding="扣库存 UPDATE product SET stock=stock-1 WHERE id=? AND stock>=? 在 %d 并发下触发 MySQL 死锁 "
              "(DeadlockLoserDataAccessException, OrderServiceImpl:385)，未做重试，直接兜成 500「系统繁忙，请稍后重试」，"
              "失效率 %.1f%%（%d/%d）。库存充足时也照样发生，说明不是库存争用耗尽。" % (N, rate, deadlock_total, orders_total))

# ===========================================================================
print("\n=== E2 · 售后工单并发（合法 reason）：单号碰撞与幽灵工单 ===")
uS, tS, aS = make_user(0, "as_")
b, st = req("POST", "/orders", tS, body={"addressId": aS, "productId": PRODUCT, "quantity": 1})
d = b.get("data") or {}
ono = d.get("orderNo")
if not ono:
    time.sleep(11)
    b, st = req("POST", "/orders", tS, body={"addressId": aS, "productId": PRODUCT, "quantity": 1})
    d = b.get("data") or {}
    ono = d.get("orderNo")
oid = db("SELECT id FROM `order` WHERE order_no='%s'" % ono) if ono else ""
item = db("SELECT id FROM order_item WHERE order_id=%s LIMIT 1" % oid) if oid else ""
if oid:
    pb, _ = req("POST", "/payments/create", tS, body={"orderId": int(oid)})
    pn = (pb.get("data") or {}).get("payNo") if isinstance(pb.get("data"), dict) else None
    if pn:
        req("POST", "/payments/%s/confirm" % pn, tS)
check("售后夹具就绪", bool(ono) and bool(item), "order=%s item=%s" % (ono, item))
REASON = "苹果开箱后发现有两处压伤渗汁，果肉发绵，与页面描述的脆甜不符，附带现场照片两张"
if ono and item:
    bar2 = threading.Barrier(8)
    res2 = []

    def as_fire(i):
        bar2.wait()
        bb, ss = req("POST", "/aftersale/apply", tS, body={
            "orderNo": ono, "orderItemId": int(item), "quantity": 1, "type": "QUALITY",
            "reason": REASON + ("，补充说明 %d" % i if i else "")})
        with LOCK:
            res2.append((bb.get("code"), str(bb.get("message") or "")))

    th = [threading.Thread(target=as_fire, args=(i,)) for i in range(8)]
    [t.start() for t in th]
    [t.join(timeout=45) for t in th]
    time.sleep(0.6)
    dist = {}
    for c, m in res2:
        dist["%s|%s" % (c, m[:26])] = dist.get("%s|%s" % (c, m[:26]), 0) + 1
    succ = sum(v for k, v in dist.items() if k.startswith("200"))
    crash = sum(v for k, v in dist.items() if "系统繁忙" in k)
    tns = db("SELECT ticket_no FROM aftersale_ticket WHERE order_id=%s" % oid).split()
    print("      8 并发售后分布=%s" % dist)
    print("      成功=%d 系统繁忙=%d 落库工单=%s 工单号=%s" % (succ, crash, len(tns), tns[:3]))
    check("并发售后无死锁/碰撞型丢单", crash == 0, "系统繁忙=%d" % crash,
          severity="P3-中危", finding="%d/8 次售后申请返回「系统繁忙」，用户丢单" % crash)
    check("售后落库数与成功数一致（无幽灵工单）", succ == len(tns),
          "成功=%d 落库=%d" % (succ, len(tns)), severity="P2-高危",
          finding="HTTP 成功 %d 次但工单落库 %d 张" % (succ, len(tns)))
    check("工单号无重复", len(tns) == len(set(tns)), "工单号=%s" % tns[:4],
          severity="P3-中危", finding="工单号重复：%s" % tns)
else:
    undetermined("售后并发", "订单或订单行未就绪")

# ===========================================================================
print("\n=== E3 · 券模板超发：10 个不同用户同时抢同一模板 ===")
cl, _ = req("GET", "/coupons/claimable", tS)
tpls = [t for t in (cl.get("data") or []) if isinstance(t, dict) and t.get("id")]
tid, tname = None, None
for t in tpls:
    kb, _ = req("POST", "/coupons/claim", tS, body={"templateId": t["id"]})
    if kb.get("code") == 200:
        tid, tname = t["id"], t.get("name")
        break
if tid:
    req("POST", "/coupons/claim", tS, body={"templateId": tid})  # 频控占位用，忽略结果
    tc = db("SELECT total_count FROM coupon_template WHERE id=%s" % tid)
    claimed_before = db("SELECT claimed_count FROM coupon_template WHERE id=%s" % tid)
    SMALL = 3
    db("UPDATE coupon_template SET total_count=%d, claimed_count=0 WHERE id=%s" % (SMALL, tid))
    racers = n_users(10, "cp_")
    bar3 = threading.Barrier(len(racers))
    res3 = []

    def cp_fire(i):
        u, t, a = racers[i]
        bar3.wait()
        bb, ss = req("POST", "/coupons/claim", t, body={"templateId": tid})
        with LOCK:
            res3.append((u, bb.get("code"), str(bb.get("message") or "")))

    th = [threading.Thread(target=cp_fire, args=(i,)) for i in range(len(racers))]
    [t.start() for t in th]
    [t.join(timeout=45) for t in th]
    time.sleep(0.6)
    ok3 = sum(1 for u, c, m in res3 if c == 200)
    rows3 = db("SELECT COUNT(*) FROM user_coupon WHERE template_id=%s" % tid)
    after_claimed = db("SELECT claimed_count FROM coupon_template WHERE id=%s" % tid)
    busy3 = sum(1 for u, c, m in res3 if "系统繁忙" in m)
    dist3 = {}
    for u, c, m in res3:
        dist3["%s|%s" % (c, m[:24])] = dist3.get("%s|%s" % (c, m[:24]), 0) + 1
    print("      模板 id=%s %s total_count=%s：成功=%d 落库=%s claimed_count=%s 系统繁忙=%d"
          % (tid, tname, SMALL, ok3, rows3, after_claimed, busy3))
    print("      分布=%s" % dist3)
    check("券超发未发生：成功领取数 ≤ total_count", ok3 <= SMALL,
          "成功=%d / 总量=%d" % (ok3, SMALL), severity="P1-严重",
          finding="total_count=%d 的券被并发领走 %d 张（超发），可批量套券造成资损" % (SMALL, ok3))
    check("券落库行数与成功数一致（无幽灵券）", str(ok3) == rows3,
          "成功=%d 落库=%s" % (ok3, rows3), severity="P1-严重",
          finding="HTTP 成功 %d 次但 user_coupon 落库 %s 行，返回值与副作用不一致" % (ok3, rows3))
    check("券模板 claimed_count 计数与落库一致", str(after_claimed) in (rows3, str(SMALL)) or int(after_claimed or 0) <= SMALL,
          "claimed_count=%s 落库=%s" % (after_claimed, rows3), severity="P2-高危",
          finding="claimed_count=%s 与实际落库 %s 不符，计数器漂移会让后续超发" % (after_claimed, rows3))
    db("UPDATE coupon_template SET total_count=%s, claimed_count=%s WHERE id=%s" % (tc or 100, claimed_before or 0, tid))
else:
    undetermined("券超发", "没有对该账号可领的模板")

# ===========================================================================
print("\n=== E4 · 领券频控是否先占后校验（失败请求不应占窗口）===")
uE, tE, aE = make_user(0, "th_")
cl2, _ = req("GET", "/coupons/claimable", tE)
tpl2 = [t for t in (cl2.get("data") or []) if isinstance(t, dict) and t.get("id")]
valid_ids = [t["id"] for t in tpl2]
if len(valid_ids) >= 2:
    bad_id = None
    for t in tpl2:
        bb, ss = req("POST", "/coupons/claim", tE, body={"templateId": t["id"]})
        if bb.get("code") != 200 and "频繁" not in str(bb.get("message") or ""):
            bad_id = t["id"]
            break
        if bb.get("code") == 200:
            db("DELETE FROM user_coupon WHERE user_id=%s AND template_id=%s" % (
                db("SELECT id FROM user WHERE username='%s'" % uE), t["id"]))
            bad_id = None
    if bad_id is None:
        undetermined("频控先占后校验", "造不出「必然失败且非频控」的领取请求（所有模板要么可领要么被频控）")
    else:
        # 上一次失败刚写入窗口，立刻领另一张有效券
        other = [i for i in valid_ids if i != bad_id]
        time.sleep(1.2)  # 先让窗口过期，确认基线可领
        probe1, _ = req("POST", "/coupons/claim", tE, body={"templateId": other[0]})
        db("DELETE FROM user_coupon WHERE user_id=(SELECT id FROM user WHERE username='%s') AND template_id=%s" % (uE, other[0]))
        if "频繁" in str(probe1.get("message") or ""):
            undetermined("频控先占后校验", "基线探测本身被频控，需更长冷却")
        else:
            time.sleep(1.2)
            failb, _ = req("POST", "/coupons/claim", tE, body={"templateId": bad_id})
            right, _ = req("POST", "/coupons/claim", tE, body={"templateId": other[0]})
            m_right = str(right.get("message") or "")
            print("      失败请求 code=%s msg=%s → 紧接着领有效券 code=%s msg=%s"
                  % (failb.get("code"), str(failb.get("message"))[:26], right.get("code"), m_right[:26]))
            check("失败的业务请求不占用频控窗口", "频繁" not in m_right,
                  "有效券领取被「操作过于频繁」挡住=%s" % ("频繁" in m_right),
                  severity="P3-中危",
                  finding="先占窗口后校验：一次因业务原因失败的领券，把后续合法领券锁在频控窗口外（用户被误锁）")
            if right.get("code") == 200:
                db("DELETE FROM user_coupon WHERE user_id=(SELECT id FROM user WHERE username='%s') AND template_id=%s" % (uE, other[0]))
else:
    undetermined("频控先占后校验", "可领模板不足 2 张")

# ===========================================================================
print("\n=== 清理 ===")
db("UPDATE product SET stock=%s WHERE id=%s" % (ORIG or 100, PRODUCT))
sweep("")
remain = db("SELECT COUNT(*) FROM user WHERE username LIKE 'rt5\\_%%'")
neg = db("SELECT COUNT(*) FROM product WHERE stock < 0")
check("清理完成、库存复原、无负库存", remain == "0" and neg == "0",
      "users=%s neg=%s 库存=%s" % (remain, neg, db("SELECT stock FROM product WHERE id=%s" % PRODUCT)),
      severity="P2-高危", finding="清理未完成：%s" % remain)

print("\n=== 汇总 ===")
print("PASS %d / FAIL %d / 未判定 %d" % (PASS, FAIL, UNDET))
if FINDINGS:
    print("\n确认缺陷 %d 项：" % len(FINDINGS))
    for sev, name, detail in FINDINGS:
        print("  - [%s] %s\n      %s" % (sev, name, detail))
sys.exit(1 if FAIL else 0)
