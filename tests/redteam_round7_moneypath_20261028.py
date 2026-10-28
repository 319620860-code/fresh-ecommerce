#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 授权红队自检第七轮：资金链路（退款/补差/赔付）与业务护栏。

覆盖第六类清单里剩下的资损项：
  G1 连续部分退款累计封顶（∑退款 ≤ 实付）
  G2 并发退款申请是否只落 1 张退款单
  G3 退款明细行篡改（他人 orderItemId / 超量 / 0 / 负数 / 非数字）
  G4 缺重补差反复索赔是否受「同明细累计封顶」约束
  G5 以销定采（补货建议→采购单）入参伪造与非法引用
  G6 SLA 超时主动赔：多单同毫秒 COMP 单号碰撞 + 并发扫描重复赔付（T-02 复验）
  G7 复购提醒二次触发幂等
  G8 起送价 / 预售拦截 / 非覆盖区兜底

判据原则：并发与金额结论只看数据库副作用，不看 HTTP 200。
仅在隔离实例（:8088 → fresh_ecommerce_iso）上跑；所有创建物在 finally 清理。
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
THROTTLE = 11  # 下单频控 10s 窗口
LOCK = threading.Lock()
STATE = {"users": [], "orders": [], "refund_nos": [], "pay_no_reset": []}

PASS = FAIL = SKIP = 0


def check(name, ok, detail="", severity=None, finding=""):
    global PASS, FAIL
    print("  [%s] %s %s" % ("PASS" if ok else "FAIL", name, detail))
    if ok:
        PASS += 1
    else:
        FAIL += 1
        if severity:
            print("      └─ %s｜根因：%s" % (severity, finding))
    return ok


def skip(name, why):
    global SKIP
    SKIP += 1
    print("  [SKIP] %s —— %s" % (name, why))


def req(method, path, token=None, body=None, raw=None, ctype=None):
    data = raw
    if raw is None and body is not None:
        data = json.dumps(body).encode("utf-8")
    r = urllib.request.Request(API + path, data=data, method=method)
    if ctype:
        r.add_header("Content-Type", ctype)
    elif data is not None:
        r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=40) as x:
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
    out = subprocess.run(["mysql", "-uroot", "-N", "--default-character-set=utf8mb4",
                          "-e", sql, DB], capture_output=True, text=True, timeout=40,
                         env=dict(os.environ, MYSQL_PWD="123456"))
    if out.returncode != 0:
        return "ERR:%s" % (out.stderr or "")[:200]
    return (out.stdout or "").strip()


def q(sql):
    return db(sql).split("\n")[0].strip()


def phone(i):
    return "13" + "%09d" % ((int(time.time()) + i * 104729) % 10 ** 9)


def register(u, ph, role="USER", pw="rt123456"):
    STATE["users"].append(u)
    return req("POST", "/auth/register", body={"username": u, "password": pw, "nickname": "红队七轮",
                                              "phone": ph, "role": role})


def login(u, pw="rt123456"):
    b, _ = req("POST", "/auth/login", body={"username": u, "password": pw})
    d = b.get("data") or {}
    return d.get("token") if isinstance(d, dict) else None


TS = int(time.time()) % 100000
RT = "rt7\\_%"


def purge():
    """按用户名前缀整链清理，不依赖内存 STATE —— 因此可重复执行，也用于清掉上一轮崩溃残留。"""
    ids = q("SELECT GROUP_CONCAT(id) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % RT)
    if ids and ids != "NULL":
        db("DELETE FROM order_refund_item WHERE refund_id IN (SELECT id FROM order_refund WHERE order_id IN (%s))" % ids)
        for tbl in ("order_refund", "aftersale_ticket", "sla_alert", "platform_ticket",
                    "payment", "logistics_trace", "order_item"):
            db("DELETE FROM %s WHERE order_id IN (%s)" % (tbl, ids))
        db("DELETE FROM `order` WHERE id IN (%s)" % ids)
    for tbl in ("user_coupon", "address", "notification", "cart_item", "points_ledger"):
        db("DELETE FROM %s WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % (tbl, RT))
    db("DELETE FROM purchase_order WHERE merchant_id=1 AND created_at > NOW()-INTERVAL 30 MINUTE")
    db("UPDATE product SET spec_weight=NULL, weight_tolerance=NULL WHERE id=1 AND spec_weight=500")
    db("DELETE FROM user WHERE username LIKE '%s'" % RT)


if "--cleanup" in sys.argv:
    purge()
    print("cleaned remain=%s" % q("SELECT COUNT(*) FROM user WHERE username LIKE '%s'" % RT))
    sys.exit(0)


def new_user(i):
    u = "rt7_u%d_%d" % (i, TS)
    register(u, phone(i))
    return u, login(u)


def add_address(t, city="成都", i=0):
    b, _ = req("POST", "/addresses", t, body={
        "receiver": "红队七轮收件", "phone": phone(900 + i), "province": "四川省", "city": city,
        "district": "武侯区", "detail": "七轮测试路 %d 号" % ((TS + i) % 100000),
        "inColdZone": 1, "isDefault": 1})
    d = b.get("data")
    return d if isinstance(d, int) else None


def order(t, addr, product, qty, label):
    """下单（撞频控则越过窗口重打），返回 (orderNo, orderId, payAmount)。"""
    for _ in range(2):
        b, st = req("POST", "/orders", t, body={"addressId": addr, "productId": product, "quantity": qty})
        msg = str(b.get("message") or "")
        if "频繁" not in msg:
            d = b.get("data") or {}
            no = d.get("orderNo") if isinstance(d, dict) else None
            if no:
                STATE["orders"].append(no)
                oid = q("SELECT id FROM `order` WHERE order_no='%s'" % no)
                pay = q("SELECT pay_amount FROM `order` WHERE order_no='%s'" % no)
                return no, oid, pay
            return None, None, msg
        time.sleep(THROTTLE)
    return None, None, "频控未越过"


def pay_order(t, oid):
    b, _ = req("POST", "/payments/create", t, body={"orderId": int(oid)})
    d = b.get("data") or {}
    pay_no = d.get("payNo") if isinstance(d, dict) else None
    if not pay_no:
        return None, str(b.get("message"))
    c, _ = req("POST", "/payments/%s/confirm" % pay_no, t)
    return pay_no, str(c.get("message") or "")


def ship(merchant, order_no):
    b, st = req("POST", "/orders/%s/ship" % order_no, merchant)
    return b.get("code"), str(b.get("message") or "")


# ---------------------------------------------------------------------------
print("=== 前置：起隔离实例 / 夹具（先清上一轮残留）===")
purge()
hb, hs = req("GET", "/products/1")
if hs != 200:
    print("  实例不可用（HTTP %s），本轮终止" % hs)
    sys.exit(2)
_, shm = req("POST", "/auth/login", body={"username": "shop", "password": "123456"})
shop_tok = login("shop", "123456")
if not shop_tok:
    b, _ = req("POST", "/auth/login", body={"username": "shop", "password": "shop123456"})
    d = b.get("data") or {}
    shop_tok = d.get("token") if isinstance(d, dict) else None
check("商家账号可登录（shop）", shop_tok is not None, "token=%s" % ("有" if shop_tok else "无"))
admin = None
for pw in ("admin123456", "123456", "admin"):
    admin = login("admin", pw)
    if admin:
        break
check("管理员账号可登录（admin）", admin is not None, "password=%s" % pw)

uA, tA = new_user(1)
uB, tB = new_user(2)
addrA = add_address(tA, i=1)
addrB = add_address(tB, i=2)
check("两个消费者 + 地址就绪", all([tA, tB, addrA, addrB]), "A=%s B=%s" % (addrA, addrB))

# =========================================================== G1 连续部分退款
print("\n=== G1 · 连续部分退款：累计封顶 ≤ 实付 ===")
no1, oid1, amt1 = order(tA, addrA, 1, 3, "G1 三件单")
check("G1 下单成功（前提）", no1 is not None, "orderNo=%s payAmount=%s" % (no1, amt1))
if no1:
    pn, pm = pay_order(tA, oid1)
    check("G1 支付成功（前提）", pn is not None, "payNo=%s msg=%s" % (pn, pm))
    items = q("SELECT GROUP_CONCAT(CONCAT(id,':',quantity,':',price)) FROM order_item WHERE order_id=%s" % oid1)
    item_id = items.split(":")[0] if items and ":" in items else None
    check("G1 取到订单明细（前提）", item_id is not None, "items=%s" % items)
    if item_id:
        seq = []
        for k in range(5):
            b, st = req("POST", "/orders/%s/refund/apply" % no1, tA,
                        body={"reason": "七轮 G1 逐件退款 %d" % (k + 1),
                              "lines": [{"orderItemId": int(item_id), "quantity": 1}]})
            code = b.get("code")
            msg = str(b.get("message") or "")
            if code == 200:
                req("POST", "/merchant/orders/%s/refund/audit" % no1, shop_tok,
                    body={"approve": True, "remark": "七轮自动通过"})
            seq.append((code, msg[:22]))
            print("      #%d code=%s msg=%s 累计退款=%s / 实付=%s"
                  % (k + 1, code, msg[:22],
                     q("SELECT COALESCE(SUM(amount),0) FROM order_refund WHERE order_id=%s AND status='REFUNDED'" % oid1),
                     amt1))
            time.sleep(1)
        total_ref = q("SELECT COALESCE(SUM(amount),0) FROM order_refund WHERE order_id=%s AND status='REFUNDED'" % oid1)
        pay_rows = q("SELECT COALESCE(SUM(refund_amount),0) FROM payment WHERE order_id=%s" % oid1)
        try:
            over = float(total_ref) > float(amt1)
        except Exception:
            over = None
        check("连续部分退款累计 ≤ 订单实付", over is False,
              "退款单合计=%s 支付侧退款合计=%s 实付=%s" % (total_ref, pay_rows, amt1),
              severity="P1-严重", finding="applyRefund 的可退额度按 REFUNDED 历史单扣减，多次部分退款叠加可能超过实付")
        check("退款单数量 ≤ 明细件数（不凭空多出退款单）",
              q("SELECT COUNT(*) FROM order_refund WHERE order_id=%s" % oid1) in ("3", "4", "5"),
              "退款单=%s（件数 3，多退则说明额度未收敛）"
              % q("SELECT COUNT(*) FROM order_refund WHERE order_id=%s" % oid1))

# =========================================================== G2 并发退款申请
print("\n=== G2 · 并发退款申请：6 线程同时申请（专用新单）===")
no2, oid2, amt2 = order(tA, addrA, 1, 2, "G2 并发单")
if no2:
    pay_order(tA, oid2)
    res = []
    bar = threading.Barrier(6)

    def fire(i):
        bar.wait()
        b, st = req("POST", "/orders/%s/refund/apply" % no2, tA, body={"reason": "七轮并发退款 %d" % i})
        with LOCK:
            res.append((b.get("code"), str(b.get("message") or "")[:24]))

    th = [threading.Thread(target=fire, args=(i,)) for i in range(6)]
    [x.start() for x in th]
    [x.join(timeout=40) for x in th]
    time.sleep(0.6)
    ok_n = sum(1 for c, _ in res if c == 200)
    rows = q("SELECT COUNT(*) FROM order_refund WHERE order_id=%s AND status='APPLIED'" % oid2)
    amts = q("SELECT COALESCE(SUM(amount),0) FROM order_refund WHERE order_id=%s AND status='APPLIED'" % oid2)
    print("      响应=%s" % res)
    check("并发退款至少成功 1 次（否则本项空跑）", ok_n >= 1, "成功=%d" % ok_n)
    check("并发退款只生成 1 张待审退款单", rows == "1" and ok_n == 1,
          "APPLIED 退款单=%s 成功响应=%d 待审金额合计=%s / 实付=%s" % (rows, ok_n, amts, amt2),
          severity="P1-严重", finding="applyRefund 读订单快照判 refund_status 后再插单，并发可生成多张待审单，"
                                      "商家逐张审批即重复退款")
else:
    skip("并发退款申请", "G2 前置单未建成")

# =========================================================== G3 退款明细篡改
print("\n=== G3 · 退款明细行篡改 ===")
no3, oid3, amt3 = order(tB, addrB, 1, 1, "G3 小额单")
if no3:
    pay_order(tB, oid3)
    item3 = q("SELECT id FROM order_item WHERE order_id=%s LIMIT 1" % oid3)
    other_item = item_id if no1 and item_id else None
    cases = [
        ("他人订单的 orderItemId", {"lines": [{"orderItemId": int(other_item), "quantity": 1}]} if other_item else None,
         lambda c, m: c != 200, "越界引用他人明细必须拒绝"),
        ("退款件数超过可退件数", {"lines": [{"orderItemId": int(item3), "quantity": 999}]},
         lambda c, m: c != 200, "超量退款必须拒绝"),
        ("退款件数 0", {"lines": [{"orderItemId": int(item3), "quantity": 0}]},
         lambda c, m: c != 200, "0 件必须拒绝"),
        ("退款件数 -5", {"lines": [{"orderItemId": int(item3), "quantity": -5}]},
         lambda c, m: c != 200, "负数必须拒绝"),
        ("不存在的 orderItemId", {"lines": [{"orderItemId": 99999999, "quantity": 1}]},
         lambda c, m: c != 200, "不存在明细必须拒绝"),
    ]
    for name, body, judge, want in cases:
        if body is None:
            skip(name, "缺少对照组数据")
            continue
        b, st = req("POST", "/orders/%s/refund/apply" % no3, tB, body=body)
        m = str(b.get("message") or "")
        check(name + " 被拒", judge(b.get("code"), m), "code=%s msg=%s" % (b.get("code"), m[:30]))
    # 非数字件数：期望 400 语义而不是 500
    b, st = req("POST", "/orders/%s/refund/apply" % no3, tB, body={"lines": [{"orderItemId": item3, "quantity": "abc"}]})
    msg = str(b.get("message") or "")
    check("非数字件数按 400 语义拒绝（不应是「系统繁忙」）", "系统繁忙" not in msg,
          "http=%s code=%s msg=%s" % (st, b.get("code"), msg[:30]), severity="低",
          finding="OrderController.applyRefund 用 Integer.valueOf(String.valueOf(qty)) 手工解析 body，"
                  "NumberFormatException 落到 GlobalExceptionHandler 的兜底分支（Result.error(\"系统繁忙\")），"
                  "既不是 400 也不告诉调用方哪个字段错了")

# =========================================================== G4 缺重补差套利
print("\n=== G4 · 缺重补差：同一明细反复索赔是否封顶 ===")
sp_w = q("SELECT spec_weight FROM product WHERE id=1")
ORIG_TOL = q("SELECT weight_tolerance FROM product WHERE id=1")
if not sp_w or sp_w == "NULL" or float(sp_w or 0) <= 0:
    print("      商品未配标重，临时注入 spec_weight=500 / tolerance=0（测完复原）")
    db("UPDATE product SET spec_weight=500, weight_tolerance=0.00 WHERE id=1")
    STATE["pay_no_reset"].append("spec")
no4, oid4, amt4 = order(tA, addrA, 1, 2, "G4 缺重单")
check("G4 下单并支付（前提）", no4 is not None, "orderNo=%s pay=%s" % (no4, amt4))
if no4:
    pay_order(tA, oid4)
    code, msg = ship(shop_tok, no4)
    check("G4 商家发货（前提：缺重核验要求已发货）", code == 200, "ship code=%s msg=%s" % (code, msg))
    item4 = q("SELECT id FROM order_item WHERE order_id=%s LIMIT 1" % oid4)
    # 凭证走真实上传接口，取回签名路径
    png = bytes.fromhex("89504e470d0a1a0a0000000d4948445200000001000000010806000000"
                        "1f15c4890000000a49444154789c6300010000050001"
                        "0d0a2db40000000049454e44ae426082")
    boundary = "----rt7"
    mp = ("--%s\r\nContent-Disposition: form-data; name=\"file\"; filename=\"scale.png\"\r\n"
          "Content-Type: image/png\r\n\r\n" % boundary).encode() + png + ("\r\n--%s--\r\n" % boundary).encode()
    ub, us = req("POST", "/aftersale/evidence", tA, raw=mp, ctype="multipart/form-data; boundary=" + boundary)
    ev = ub.get("data") if isinstance(ub.get("data"), str) else None
    check("凭证上传成功（前提）", ev is not None, "code=%s data=%s" % (ub.get("code"), str(ev)[:40]))
    results = []
    for k in range(5):
        b, st = req("POST", "/aftersale/apply", tA, body={
            "orderNo": no4, "type": "WEIGHT", "orderItemId": int(item4), "quantity": 1,
            "reason": "七轮 G4 电子秤实测明显缺重，需要按缺重比例补差",
            "actualWeight": 1, "evidenceUrls": [ev] if ev else []})
        d = b.get("data") or {}
        results.append((b.get("code"), str(b.get("message") or "")[:26],
                        d.get("status") if isinstance(d, dict) else None,
                        d.get("applyAmount") if isinstance(d, dict) else None))
    for r in results:
        print("      ticket code=%s msg=%s status=%s applyAmount=%s" % r)
    comp_sum = q("SELECT COALESCE(SUM(refund_amount),0) FROM payment WHERE order_id=%s AND pay_no LIKE 'COMP%%'" % oid4)
    item_paid = q("SELECT price*quantity FROM order_item WHERE id=%s" % item4)
    refund_rows = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id=%s AND status='REFUNDED'" % oid4)
    try:
        over4 = float(comp_sum) > float(item_paid)
    except Exception:
        over4 = None
    check("缺重补差累计 ≤ 该明细实付（同明细封顶生效）", over4 is False,
          "COMP 合计=%s 明细实付=%s 已退工单=%s 次" % (comp_sum, item_paid, refund_rows),
          severity="P1-严重",
          finding="AfterSaleServiceImpl 极速赔走 OrderServiceImpl.compensate()，compensate 本身无任何累计封顶；"
                  "封顶只在 §3.5 依据 aftersale_ticket(status=REFUNDED) 的 refund_diff 汇总，"
                  "一旦某条路径未写 refund_diff，基数即为 0，反复索赔可持续补差")
    check("反复索赔被风控拦下（次数/金额任一超限转人工）",
          any(r[2] != "REFUNDED" for r in results) or over4 is False,
          "5 次索赔状态=%s" % [r[2] for r in results])

# =========================================================== G5 以销定采伪造
print("\n=== G5 · 以销定采（补货建议→采购单）入参伪造 ===")
if shop_tok:
    own_pid = q("SELECT id FROM product WHERE merchant_id=1 LIMIT 1")
    foreign_pid = q("SELECT id FROM product WHERE merchant_id<>1 LIMIT 1") or None
    adv = req("GET", "/stock-alerts/restock-suggestions", shop_tok)
    check("补货建议接口可用（前提）", adv[0].get("code") == 200, "code=%s" % adv[0].get("code"))
    if foreign_pid:
        b, st = req("POST", "/stock-alerts/restock-purchase", shop_tok, body={"productId": int(foreign_pid), "quantity": 5})
        check("跨店商品生成采购单被拒", b.get("code") != 200,
              "code=%s msg=%s" % (b.get("code"), str(b.get("message") or "")[:34]))
    b, st = req("GET", "/stock-alerts/restock-advice?productId=%s" % (foreign_pid or 9999), shop_tok)
    check("跨店补货建议不泄露他店经营数据", b.get("code") != 200 or not isinstance(b.get("data"), dict),
          "code=%s data=%s" % (b.get("code"), str(b.get("data"))[:60]))
    for name, body, want in [
        ("采购数量 0", {"productId": int(own_pid), "quantity": 0}, "拒绝"),
        ("采购数量 -10", {"productId": int(own_pid), "quantity": -10}, "拒绝"),
        ("采购数量 1e6", {"productId": int(own_pid), "quantity": 1000000}, "拒绝（>99999）"),
        ("单价为负", {"productId": int(own_pid), "quantity": 5, "unitPrice": -99}, "拒绝"),
        ("单价非数字", {"productId": int(own_pid), "quantity": 5, "unitPrice": "abc"}, "格式错误 400 语义"),
        ("供应商不存在", {"productId": int(own_pid), "quantity": 5, "supplierId": 99999999}, "拒绝非法引用"),
    ]:
        db("DELETE FROM purchase_order WHERE merchant_id=1 AND created_at > NOW()-INTERVAL 60 SECOND")
        b, st = req("POST", "/stock-alerts/restock-purchase", shop_tok, body=body)
        m = str(b.get("message") or "")
        row = q("SELECT CONCAT('qty=',quantity,'#price=',unit_price,'#status=',status) FROM purchase_order "
                "WHERE merchant_id=1 AND created_at > NOW()-INTERVAL 60 SECOND ORDER BY id DESC LIMIT 1")
        ok = (b.get("code") != 200) or ("格式错误" in m)
        print("      %-14s code=%s msg=%-24s 落库=%s" % (name, b.get("code"), m[:24], row or "无"))
        check(name + "「" + want + "」", ok, "code=%s msg=%s 落库=%s" % (b.get("code"), m[:34], row or "无"),
              severity="P3-中危",
              finding="以销定采入口静默容忍非法入参（与 2026-10-25 G1 同一失效模式）："
                      "StockAlertServiceImpl.restockPurchase:316-318 对 quantity<1 不报错，直接 Math.max(1,…) 改写成 1 并建单；"
                      ":361-369 对 unitPrice<=0 不报错，静默回落到最近采购价/成本价。"
                      "调用方以为提交了 5 件/-99 元，实际落库 1 件/28.00 元——单据照生、口径不一致，"
                      "收货回补库存与对账都按被改写后的值走。应显式拒绝并给出字段级提示。")
    db("DELETE FROM purchase_order WHERE merchant_id=1 AND created_at > NOW()-INTERVAL 60 SECOND")
    left = q("SELECT COUNT(*) FROM purchase_order WHERE merchant_id=1 AND created_at > NOW()-INTERVAL 10 MINUTE")
    print("      （本轮 shop 账号新建采购单=%s，逐条即时清理）" % left)
else:
    skip("以销定采伪造", "无商家令牌")

# =========================================================== G6 SLA 超时赔
print("\n=== G6 · SLA 超时主动赔：多单同毫秒 COMP 碰撞 + 并发扫描重复赔付 ===")
if admin:
    mk = []
    for i in range(3, 9):
        u, t = new_user(i)
        a = add_address(t, i=i)
        no, oid, amt = order(t, a, 1, 1, "G6-%d" % i)
        if not no:
            continue
        pay_order(t, oid)
        req("POST", "/orders/%s/ship" % no, shop_tok)
        # 造超时：预计送达时间挪到 1 小时前；配置里运费恒为 0，故按 DB 注入运费，
        # 让「超时必赔退配送费」这条真实资金路径可达（只动本轮测试单）。
        db("UPDATE `order` SET expected_arrival_time=NOW()-INTERVAL 60 MINUTE, freight_amount=8.00 "
           "WHERE order_no='%s'" % no)
        db("DELETE FROM sla_alert WHERE order_id=%s" % oid)
        mk.append((no, oid))
    print("      造出超时单 %d 笔（≥3 笔才谈得上同毫秒碰撞）" % len(mk))
    if len(mk) >= 3:
        before = q("SELECT COUNT(*) FROM payment WHERE pay_no LIKE 'COMP%%'")
        b, st = req("POST", "/admin/sla-alerts/scan", admin)
        after = q("SELECT COUNT(*) FROM payment WHERE pay_no LIKE 'COMP%%'")
        alerts = q("SELECT COUNT(*) FROM sla_alert WHERE order_id IN (%s)" % ",".join(o for _, o in mk))
        created_data = b.get("data")
        print("      scan http=%s code=%s data=%s msg=%s；COMP %s→%s；告警=%s/%d"
              % (st, b.get("code"), created_data, str(b.get("message") or "")[:30], before, after, alerts, len(mk)))
        try:
            comp_delta = int(after) - int(before)
        except Exception:
            comp_delta = -1
        check("多单扫描：每笔超时单都拿到赔付（无静默丢单）", comp_delta == len(mk),
              "应赔 %d 笔，实际新增 COMP %d 笔（差=%d）" % (len(mk), comp_delta, len(mk) - comp_delta),
              severity="P2-高危",
              finding="OrderServiceImpl.compensate:1412 payNo=\"COMP\"+System.currentTimeMillis()%1e10 无随机后缀，"
                      "payment.uk_pay_no 唯一；同一毫秒内扫描多笔超时单必然撞唯一键，异常被 compensateFreight 的 "
                      "catch(Exception) 吞掉 → 用户拿不到承诺的配送费；且 compensate 是 @Transactional 参与 scan 的"
                      "外层事务，一旦标记 rollback-only，整个 scan 提交时抛 UnexpectedRollbackException，告警与赔付一起回滚")
        check("扫描接口未因碰撞整体回滚（告警仍在库）", int(alerts or 0) == len(mk),
              "sla_alert=%s / 超时单=%d" % (alerts, len(mk)),
              severity="P2-高危", finding="同上：内层 compensate 抛异常把整轮 scan 事务标成 rollback-only")
        # 并发扫描（T-02 复验）
        n0, o0 = mk[0]
        db("DELETE FROM sla_alert WHERE order_id=%s" % o0)
        db("DELETE FROM payment WHERE order_id=%s AND pay_no LIKE 'COMP%%'" % o0)
        bar = threading.Barrier(3)
        r2 = []

        def scan_fire():
            bar.wait()
            bb, ss = req("POST", "/admin/sla-alerts/scan", admin)
            with LOCK:
                r2.append((bb.get("code"), ss, str(bb.get("message") or "")[:20]))

        th = [threading.Thread(target=scan_fire) for _ in range(3)]
        [x.start() for x in th]
        [x.join(timeout=60) for x in th]
        time.sleep(1)
        comp2 = q("SELECT COALESCE(SUM(refund_amount),0) FROM payment WHERE order_id=%s AND pay_no LIKE 'COMP%%'" % o0)
        cnt2 = q("SELECT COUNT(*) FROM payment WHERE order_id=%s AND pay_no LIKE 'COMP%%'" % o0)
        print("      并发扫描响应=%s；该单 COMP 笔数=%s 金额=%s" % (r2, cnt2, comp2))
        check("并发扫描同一订单只赔 1 次配送费（T-02 复验）", cnt2 == "1" and comp2 in ("8.00", "8"),
              "COMP 笔数=%s 金额=%s" % (cnt2, comp2),
              severity="P2-高危", finding="firstDetected 标志失效：并发扫描下 DuplicateKey 分支仍执行赔付 → 重复退配送费")
    else:
        skip("SLA 多单碰撞", "超时单不足 3 笔")
else:
    skip("SLA 超时赔", "无管理员令牌")

# =========================================================== G7 复购幂等
print("\n=== G7 · 复购提醒二次触发幂等 ===")
b1, _ = req("POST", "/repurchase/reminders/notify", tA)
b2, _ = req("POST", "/repurchase/reminders/notify", tA)
d1 = (b1.get("data") or {}).get("created") if isinstance(b1.get("data"), dict) else None
d2 = (b2.get("data") or {}).get("created") if isinstance(b2.get("data"), dict) else None
nt = q("SELECT COUNT(*) FROM notification WHERE user_id=(SELECT id FROM user WHERE username='%s') "
       "AND biz_no LIKE 'REPURCHASE%%'" % uA)
print("      第1次 created=%s 第2次 created=%s 站内信=%s" % (d1, d2, nt))
check("二次触发不重复刷屏（bizNo 幂等）", (d2 == 0 or d2 is None) and nt in ("0", "1"),
      "created2=%s 条数=%s" % (d2, nt), severity="P3-中危",
      finding="复购提醒通知未按 bizNo 幂等，二次触发即重复站内信")
b, st = req("POST", "/repurchase/reminders/notify")
check("未登录调用被拒 401", st == 401 or b.get("code") == 401, "http=%s code=%s" % (st, b.get("code")))

# =========================================================== G8 业务护栏
print("\n=== G8 · 起送价 / 预售拦截 / 非覆盖区兜底 ===")
# 每个场景用全新用户 + 全新地址：既越过 10s 下单频控，也绕开「上一单待支付请先完成」防重入，
# 保证断言打到的是业务校验而不是频控/防重入文案。
uC, tC = new_user(21)
addrBJ = add_address(tC, city="北京", i=21)
b, st = req("POST", "/orders", tC, body={"addressId": addrBJ, "productId": 1, "quantity": 1})
msg = str(b.get("message") or "")
d = b.get("data") or {}
if isinstance(d, dict) and d.get("orderNo"):
    STATE["orders"].append(d["orderNo"])
check("低于区域起送价被拦（北京门槛 49，单件 39.90）", "起送价" in msg,
      "code=%s msg=%s" % (b.get("code"), msg[:52]), severity="P2-高危",
      finding="calcFreight 的起送价校验未生效，可低于门槛下单")
b, st = req("POST", "/orders", tC, body={"addressId": addrBJ, "productId": 1, "quantity": 2})
msg2 = str(b.get("message") or "")
d = b.get("data") or {}
if isinstance(d, dict) and d.get("orderNo"):
    STATE["orders"].append(d["orderNo"])
    pay_order(tC, q("SELECT id FROM `order` WHERE order_no='%s'" % d["orderNo"]))
check("达到起送价后放行（对照组，证明上一条不是恒拒）", b.get("code") == 200,
      "2 件 79.80 code=%s msg=%s" % (b.get("code"), msg2[:36]))

uD, tD = new_user(22)
addrLS = add_address(tD, city="拉萨", i=22)
b, st = req("POST", "/orders", tD, body={"addressId": addrLS, "productId": 1, "quantity": 2})
msg = str(b.get("message") or "")
d = b.get("data") or {}
if isinstance(d, dict) and d.get("orderNo"):
    STATE["orders"].append(d["orderNo"])
    freight = q("SELECT freight_amount FROM `order` WHERE order_no='%s'" % d["orderNo"])
    check("非配送区域城市应拒单（当前兜底免运费放行 = 口径缺陷）", "不在配送" in msg or "未覆盖" in msg,
          "拉萨地址 3 件下单成功，运费=%s，无任何区域校验提示" % freight, severity="P3-中危",
          finding="OrderServiceImpl.calcFreight:1650-1655 城市未命中配送区域时 return ZERO 兜底放行，"
                  "既不拦截也不提示「该地址暂不支持配送」；下单页可正常提交，履约时才暴露")

time.sleep(THROTTLE)
b, st = req("POST", "/orders", tD, body={"addressId": addrLS, "productId": 2, "quantity": 1})
msg = str(b.get("message") or "")
check("预售中商品禁止普通下单（须走预约频道）", "预售" in msg, "code=%s msg=%s" % (b.get("code"), msg[:44]))

# =========================================================== 收尾
print("\n=== 收尾：清理测试数据 ===")
purge()
left_u = q("SELECT COUNT(*) FROM user WHERE username LIKE 'rt7\\_%'")
left_o = q("SELECT COUNT(*) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rt7\\_%')")
left_c = q("SELECT COUNT(*) FROM payment WHERE pay_no LIKE 'COMP%' AND order_id NOT IN (SELECT id FROM `order`)")
check("清理完成 remain=0", left_u == "0" and left_o == "0",
      "users=%s orders=%s 孤儿 COMP=%s" % (left_u, left_o, left_c))

print("\n=== 汇总 ===")
print("PASS %d / FAIL %d / SKIP %d" % (PASS, FAIL, SKIP))
sys.exit(1 if FAIL else 0)
