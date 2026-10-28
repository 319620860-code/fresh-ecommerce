#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 授权红队自检第四轮：定性第三轮遗留的三个未判定项。

要回答的问题：
  D1 库存 3 件、8 个不同用户并发抢，为何只有 1 单成功、7 单报「库存不足」？
     —— 用「顺序下单」做对照组：顺序能成 5 单而并发只成 1 单 = 并发过度拒绝（可用性缺陷）；
        顺序也失败 = 库存口径本身有问题（批次/效期），不是并发问题。
  D2 售后工单并发提交（type 用合法枚举）会不会撞单号唯一键丢单。
  D3 领券并发为何 0 成功，把每条拒绝理由打出来。
  D4 券归属两测需要一个「名下确实有未使用券」的账号，重建夹具。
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


def make_user(prefix, i):
    u = "%s%d_%d" % (prefix, i, int(time.time()) % 100000000)
    req("POST", "/auth/register", body={"username": u, "password": "rt123456",
                                        "nickname": "红队四轮", "phone": "13" + "%09d" % (abs(hash(u)) % 10 ** 9),
                                        "role": "USER"})
    b, _ = req("POST", "/auth/login", body={"username": u, "password": "rt123456"})
    d = b.get("data") or {}
    t = d.get("token") if isinstance(d, dict) else None
    a = None
    if t:
        ab, _ = req("POST", "/addresses", t, body={"receiver": "红队四轮收件", "phone": "13900006666",
                      "province": "湖北省", "city": "武汉市", "district": "洪山区",
                      "detail": "四轮测试路 %d 号" % (i * 977 + int(time.time()) % 1000),
                      "inColdZone": 1, "isDefault": 1})
        a = ab.get("data")
    return u, t, a


def order(t, a, pid, qty=1):
    b, st = req("POST", "/orders", t, body={"addressId": a, "productId": pid, "quantity": qty})
    d = b.get("data") if isinstance(b.get("data"), dict) else {}
    return b.get("code"), str(b.get("message") or ""), d.get("orderNo")


def sweep(pat):
    db("DELETE FROM user_coupon WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % pat)
    db("DELETE FROM aftersale_ticket WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % pat)
    db("DELETE FROM address WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % pat)
    db("DELETE FROM order_item WHERE order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s'))" % pat)
    db("DELETE FROM payment WHERE order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s'))" % pat)
    db("DELETE FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % pat)
    db("DELETE FROM user WHERE username LIKE '%s'" % pat)


PRODUCT = int(os.environ.get("PRODUCT_ID", "1"))
ORIG = db("SELECT stock FROM product WHERE id=%s" % PRODUCT)
print("=== 商品 %s 原始库存=%s ===" % (PRODUCT, ORIG))

# ===========================================================================
print("\n=== D1 · 库存口径对照：顺序 vs 并发（各 5 单 / 库存 5）===")
N = 5
users = [make_user("rt4_seq_", i) for i in range(N)]
ready = [u for u in users if u[1] and u[2]]
check("顺序组夹具就绪", len(ready) >= 3, "可用=%d" % len(ready))

db("UPDATE product SET stock=%d WHERE id=%s" % (N, PRODUCT))
seq_out = []
for i, (u, t, a) in enumerate(ready):
    c, m, ono = order(t, a, PRODUCT, 1)
    seq_out.append((u[:14], c, m[:34]))
    print("      顺序 #%d code=%s msg=%s 剩余库存=%s" % (i + 1, c, m, db("SELECT stock FROM product WHERE id=%s" % PRODUCT)))
seq_ok = sum(1 for _, c, _ in seq_out if c == 200)
seq_stock = db("SELECT stock FROM product WHERE id=%s" % PRODUCT)
check("顺序下单：库存 5 件可成 5 单（库存口径基线）", seq_ok == N,
      "成功=%d/%d 剩余库存=%s" % (seq_ok, N, seq_stock),
      severity="P2-高危",
      finding="顺序打也只剩 %s 件库存可用（%d 单成功），说明是批次/效期口径而非并发问题：分布=%s" % (seq_stock, seq_ok, seq_out))

conc_users = [make_user("rt4_con_", i) for i in range(N)]
conc = [u for u in conc_users if u[1] and u[2]]
db("UPDATE product SET stock=%d WHERE id=%s" % (N, PRODUCT))
bar = threading.Barrier(len(conc))
conc_out = []
lock = threading.Lock()


def fire(i):
    u, t, a = conc[i]
    bar.wait()
    c, m, ono = order(t, a, PRODUCT, 1)
    with lock:
        conc_out.append((u[:14], c, m[:34]))


ts = [threading.Thread(target=fire, args=(i,)) for i in range(len(conc))]
[t.start() for t in ts]
[t.join(timeout=40) for t in ts]
time.sleep(0.6)
conc_ok = sum(1 for _, c, _ in conc_out if c == 200)
conc_stock = db("SELECT stock FROM product WHERE id=%s" % PRODUCT)
for row in conc_out:
    print("      并发 code=%s msg=%s" % (row[1], row[2]))
print("      并发成功=%d/%d 剩余库存=%s（顺序成功=%d）" % (conc_ok, len(conc), conc_stock, seq_ok))
check("并发与顺序成功数一致（无并发过度拒绝）", conc_ok == seq_ok,
      "并发=%d 顺序=%d" % (conc_ok, seq_ok),
      severity="P3-中危",
      finding="同样库存 %d 件，顺序成 %d 单、并发只成 %d 单 —— 并发下出现过度拒绝（锁等待/条件更新口径），用户可正常购买却被拦"
              % (N, seq_ok, conc_ok))
check("并发未超卖且库存非负", int(conc_stock or 0) >= 0 and conc_ok <= N,
      "成功=%d 剩余=%s" % (conc_ok, conc_stock), severity="P0-阻断",
      finding="并发超卖：成功 %d 单但剩余库存 %s" % (conc_ok, conc_stock))

# ===========================================================================
print("\n=== D2 · 售后工单并发（合法 type）：撞单号丢单复现 ===")
uS, tS, aS = make_user("rt4_as_", 0)
c, m, ono = order(tS, aS, PRODUCT, 1)
if c != 200:
    time.sleep(11)
    c, m, ono = order(tS, aS, PRODUCT, 1)
item = db("SELECT id FROM order_item WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s') LIMIT 1" % ono) if ono else ""
check("售后夹具就绪（有一笔可申售后的订单）", bool(ono) and bool(item), "order=%s item=%s msg=%s" % (ono, item, m[:30]))
if ono and item:
    req("POST", "/payments/create", tS, body={"orderId": db("SELECT id FROM `order` WHERE order_no='%s'" % ono)})
    pn = db("SELECT pay_no FROM payment WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s') LIMIT 1" % ono)
    if pn:
        req("POST", "/payments/%s/confirm" % pn, tS)
    bar2 = threading.Barrier(8)
    out2 = []

    def as_fire(i):
        bar2.wait()
        b, st = req("POST", "/aftersale/apply", tS, body={"orderNo": ono, "orderItemId": int(item),
                                                          "quantity": 1, "type": "QUALITY",
                                                          "reason": "红队四轮并发售后"})
        return out2.append((b.get("code"), str(b.get("message") or "")[:30]))

    th = [threading.Thread(target=as_fire, args=(i,)) for i in range(8)]
    [t.start() for t in th]
    [t.join(timeout=40) for t in th]
    time.sleep(0.5)
    dist = {}
    for code, msg in out2:
        dist["%s/%s" % (code, msg)] = dist.get("%s/%s" % (code, msg), 0) + 1
    print("      8 并发售后结果分布=%s" % dist)
    crash = sum(v for k, v in dist.items() if "系统繁忙" in k or "数据库" in k or "请稍后重试" in k)
    tickets = db("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s')" % ono)
    succ = sum(v for k, v in dist.items() if k.startswith("200"))
    check("并发售后无单号碰撞类失败", crash == 0, "碰撞失败=%d 落库工单=%s" % (crash, tickets),
          severity="P3-中危",
          finding="%d/8 次售后因单号同毫秒碰撞失败（用户丢单），落库 %s 张" % (crash, tickets))
    check("并发售后落库数与成功数一致（无幽灵工单）", str(succ) == tickets,
          "成功=%d 落库=%s" % (succ, tickets), severity="P2-高危",
          finding="HTTP 成功 %d 次但工单落库 %s 张" % (succ, tickets))
    tn = db("SELECT ticket_no FROM aftersale_ticket WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s')" % ono).split()
    check("售后工单号无重复", len(tn) == len(set(tn)), "工单号=%s" % tn[:4])

# ===========================================================================
print("\n=== D3 · 领券并发：把每条拒绝理由打出来 ===")
uC, tC, aC = make_user("rt4_cp_", 0)
cl, _ = req("GET", "/coupons/claimable", tC)
tpls = [t for t in (cl.get("data") or []) if isinstance(t, dict) and t.get("id")]
tid = None
for t in tpls:
    kb, _ = req("POST", "/coupons/claim", tC, body={"templateId": t["id"]})
    if kb.get("code") == 200:
        tid = t["id"]
        print("      模板 id=%s %s 首次可领（per_limit=%s）" % (
            tid, t.get("name"), db("SELECT per_limit FROM coupon_template WHERE id=%s" % tid)))
        break
if tid:
    uid = db("SELECT id FROM user WHERE username='%s'" % uC)
    db("DELETE FROM user_coupon WHERE user_id=%s AND template_id=%s" % (uid, tid))
    bar3 = threading.Barrier(6)
    out3 = []

    def cp_fire(i):
        bar3.wait()
        b, st = req("POST", "/coupons/claim", tC, body={"templateId": tid})
        return out3.append((b.get("code"), str(b.get("message") or "")[:34]))

    th = [threading.Thread(target=cp_fire, args=(i,)) for i in range(6)]
    [t.start() for t in th]
    [t.join(timeout=40) for t in th]
    time.sleep(0.5)
    dist3 = {}
    for code, msg in out3:
        dist3["%s/%s" % (code, msg)] = dist3.get("%s/%s" % (code, msg), 0) + 1
    after = db("SELECT COUNT(*) FROM user_coupon WHERE user_id=%s AND template_id=%s" % (uid, tid))
    pl = db("SELECT per_limit FROM coupon_template WHERE id=%s" % tid)
    print("      6 并发领券分布=%s 落库=%s 张 per_limit=%s" % (dist3, after, pl))
    okc = sum(v for k, v in dist3.items() if k.startswith("200"))
    check("领券并发至少成功 1 次（否则本项空跑）", okc >= 1, "成功=%d" % okc,
          severity="P3-中危",
          finding="删除既有券后仍 0 成功，领取路径存在其它前置门槛（新人/等级/时间窗），此项需用满足条件的账号重测：分布=%s" % dist3)
    check("并发领券不超 per_limit", okc <= int(pl or 1) and int(after or 0) <= int(pl or 1),
          "成功=%d 落库=%s 限=%s" % (okc, after, pl), severity="P1-严重",
          finding="per_limit=%s 但并发领了 %s 张（落库 %s），可批量套券" % (pl, okc, after))
else:
    undetermined("领券并发", "claimable 里的券对该账号全部不可领")

# ===========================================================================
print("\n=== D4 · 券归属与叠加（用名下确有未使用券的账号）===")
uA, tA, aA = make_user("rt4_own_", 0)
uB, tB, aB = make_user("rt4_thr_", 0)
clA, _ = req("GET", "/coupons/claimable", tA)
for t in [x for x in (clA.get("data") or []) if isinstance(x, dict) and x.get("id")]:
    kb, _ = req("POST", "/coupons/claim", tA, body={"templateId": t["id"]})
    if kb.get("code") == 200:
        break
my, _ = req("GET", "/coupons/my?status=UNUSED", tA)
rows = my.get("data") or []
cid = rows[0].get("id") if isinstance(rows, list) and rows and isinstance(rows[0], dict) else None
check("A 名下有未使用券（前提）", cid is not None, "couponId=%s 条数=%s" % (cid, len(rows) if isinstance(rows, list) else -1))
if cid:
    c, m, ono2 = order(tB, aB, PRODUCT, 1, )
    time.sleep(0.2)
    b1, s1 = req("POST", "/orders", tB, body={"addressId": aB, "productId": PRODUCT, "quantity": 1,
                                              "couponIds": [cid]})
    msg_b = str(b1.get("message") or "")
    check("B 引用 A 的券被拒且理由为归属校验", "优惠券不存在" in msg_b,
          "msg=%s" % msg_b[:40], severity="P1-严重",
          finding="B 用 A 的券 id=%s 得到「%s」：若为成功则跨用户用券，若为其它理由则归属校验未被证明" % (cid, msg_b[:40]))
    p1, p2 = req("POST", "/promotions/calculate", tB,
                 body={"lines": [{"productId": PRODUCT, "quantity": 3}], "couponIds": [cid]})
    pd = p1.get("data") or {}
    check("计价预览不为他人券给折扣", p1.get("code") != 200 or not pd.get("couponDiscount"),
          "code=%s msg=%s 折扣=%s" % (p1.get("code"), str(p1.get("message"))[:30], pd.get("couponDiscount")),
          severity="P2-高危",
          finding="计价预览用他人券算出折扣 %s（券枚举/计价预言机）" % pd.get("couponDiscount"))
    base_b, _ = req("POST", "/promotions/calculate", tA,
                    body={"lines": [{"productId": PRODUCT, "quantity": 3}], "couponIds": [cid]})
    dup_b, _ = req("POST", "/promotions/calculate", tA,
                   body={"lines": [{"productId": PRODUCT, "quantity": 3}], "couponIds": [cid, cid]})
    d1 = (base_b.get("data") or {}).get("couponDiscount")
    d2 = (dup_b.get("data") or {}).get("couponDiscount")
    check("同一张券传两次不翻倍", str(d1) == str(d2) and d1 is not None,
          "单张=%s 重复=%s" % (d1, d2), severity="P1-严重",
          finding="同券两次折扣 %s→%s（券叠加）" % (d1, d2))
    # 客户端自带成交价能否影响下单实付（计价预言机的真正价值）
    tam = req("POST", "/orders", tA, body={"addressId": aA, "productId": PRODUCT, "quantity": 1,
                                           "price": 0.01, "lines": [{"productId": PRODUCT, "quantity": 1, "price": 0.01}]})[0]
    dt = tam.get("data") if isinstance(tam.get("data"), dict) else {}
    pay_amt = dt.get("payAmount") or dt.get("amount") or dt.get("totalAmount")
    real = db("SELECT price FROM product WHERE id=%s" % PRODUCT)
    check("下单不接受客户端成交价（金额篡改被挡）",
          tam.get("code") != 200 or pay_amt is None or str(pay_amt).startswith(real[:2]),
          "code=%s 应付=%s 真价=%s" % (tam.get("code"), pay_amt, real),
          severity="P0-阻断",
          finding="客户端传 price=0.01 把应付压到 %s（商品真价 %s）—— 金额篡改成立" % (pay_amt, real))
    if tam.get("code") == 200 and dt.get("orderNo"):
        db("DELETE FROM order_item WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s')" % dt["orderNo"])
        db("DELETE FROM `order` WHERE order_no='%s'" % dt["orderNo"])

# ===========================================================================
print("\n=== 清理 ===")
db("UPDATE product SET stock=%s WHERE id=%s" % (ORIG or 100, PRODUCT))
for pat in ("rt4\\_%", "rt3\\_%", "rt2\\_%", "rt\\_%"):
    sweep(pat)
remain = db("SELECT COUNT(*) FROM user WHERE username LIKE 'rt%%'")
neg = db("SELECT COUNT(*) FROM product WHERE stock < 0")
check("清理完成且无负库存", remain == "0" and neg == "0", "users=%s neg_stock_rows=%s 库存已复原为 %s"
      % (remain, neg, db("SELECT stock FROM product WHERE id=%s" % PRODUCT)),
      severity="P2-高危", finding="清理未完成：%s" % remain)

print("\n=== 汇总 ===")
print("PASS %d / FAIL %d / 未判定 %d" % (PASS, FAIL, UNDET))
if FINDINGS:
    print("\n确认缺陷 %d 项：" % len(FINDINGS))
    for sev, name, detail in FINDINGS:
        print("  - [%s] %s\n      %s" % (sev, name, detail))
sys.exit(1 if FAIL else 0)
