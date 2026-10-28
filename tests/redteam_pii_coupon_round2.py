#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 授权红队自检第二轮：对第一轮 FAIL 定性后的严格复测 + 补漏。

修掉第一轮的两类判据缺陷：
  1) 频控污染 —— 被 10 秒下单频控挡下的请求不算「业务校验通过」，
     必须识别频控文案、等窗口过去重打，否则是假绿；
  2) 断言过严 —— 发票接口按 userId 过滤后返回 200+data:null 是安全行为，
     要判「别人拿不到我的东西」，得先让我真的有东西。

覆盖：商家/管理端 PII 脱敏口径、发票越权（有实据版）、券越权与叠加、
      计价预言机、超库存与借地址下单（严格频控感知）。
"""
import io
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

BASE = os.environ.get("BASE", "http://localhost:8088")
API = BASE + "/api"
DB = os.environ.get("MYSQL_DB", "fresh_ecommerce_iso")
THROTTLE = int(os.environ.get("ORDER_THROTTLE_WAIT", "11"))

PASS = FAIL = UNDET = 0
FINDINGS = []
STATE = {"users": [], "addresses": [], "orders": [], "coupons": []}


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=25) as x:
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
                             capture_output=True, text=True, timeout=25)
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


THROTTLE_RE = re.compile(r"刚刚已提交成功|过于频繁|稍后再|操作过快")


def order_with_window(token, body, label, tries=2):
    """下单，若撞上频控窗口则等一等重打，确保判到的是业务校验而不是频控。"""
    for i in range(tries):
        b, st = req("POST", "/orders", token, body=body)
        msg = str(b.get("message") or "")
        if not THROTTLE_RE.search(msg):
            d = b.get("data") if isinstance(b.get("data"), dict) else {}
            if d.get("orderNo"):
                STATE["orders"].append(d["orderNo"])
            return b, st, msg
        print("      （%s 撞频控窗口，等待 %ds 重试）" % (label, THROTTLE))
        time.sleep(THROTTLE)
    undetermined(label, "两次都被频控窗口挡住，无法判定业务校验")
    return b, st, msg


def login(u, p="123456"):
    b, _ = req("POST", "/auth/login", body={"username": u, "password": p})
    d = b.get("data") or {}
    return d.get("token") if isinstance(d, dict) else None


def register(username, phone, role="USER", password="rt123456", shop=None):
    body = {"username": username, "password": password, "nickname": "红队二轮",
            "phone": phone, "role": role}
    if shop:
        body["shopName"] = shop
    b, _ = req("POST", "/auth/register", body=body)
    STATE["users"].append(username)
    return b.get("data") if isinstance(b.get("data"), int) else None


def new_address(t, phone):
    b, _ = req("POST", "/addresses", t, body={"receiver": "红队收件人", "phone": phone,
                  "province": "湖北省", "city": "武汉市", "district": "洪山区",
                  "detail": "红队测试路 %d 号" % (int(time.time()) % 10000), "inColdZone": 1, "isDefault": 1})
    aid = b.get("data")
    if isinstance(aid, int):
        STATE["addresses"].append(aid)
    return aid


print("=== 二轮夹具 ===")
sfx = int(time.time()) % 100000000
UA, UB = "rt2_a_%d" % sfx, "rt2_b_%d" % sfx
PH_A, PH_B = "139%08d" % (sfx % 100000000), "138%08d" % (sfx % 100000000)
ida = register(UA, PH_A)
idb = register(UB, PH_B)
TA, TB = login(UA, "rt123456"), login(UB, "rt123456")
TM = login("shop")       # merchant_id=1 的店铺
TADMIN = login("admin")
addrA = new_address(TA, PH_A)
b, st, _ = order_with_window(TA, {"addressId": addrA, "productId": 1, "quantity": 2}, "A 基线单")
d = b.get("data") or {}
ORDER_A = d.get("orderNo")
ORDER_A_ID = d.get("id")
check("A 建立订单夹具", bool(ORDER_A), "order=%s id=%s" % (ORDER_A, ORDER_A_ID))
if not ORDER_A:
    print("夹具失败，终止：", json.dumps(b, ensure_ascii=False)[:300])
    sys.exit(2)

# 支付，让后续发票/退款链路有真实数据（接口要 orderId，不是 orderNo）
pay = None
for body in ({"orderId": ORDER_A_ID}, {"orderId": ORDER_A_ID, "payMethod": "MOCK"}):
    pb, pst = req("POST", "/payments/create", TA, body=body)
    if pb.get("code") == 200 and isinstance(pb.get("data"), dict) and pb["data"].get("payNo"):
        pay = pb["data"]["payNo"]
        print("  支付单创建成功（入参形状=%s）" % list(body.keys()))
        break
    print("  支付单创建未成功（%s）：%s" % (list(body.keys()), str(pb.get("message"))[:60]))
if pay:
    cb, cst = req("POST", "/payments/%s/confirm" % pay, TA)
    check("支付确认成功（订单进入已支付）", cb.get("code") == 200,
          "payNo=%s code=%s msg=%s" % (pay, cb.get("code"), str(cb.get("message"))[:40]))
else:
    undetermined("支付链路", "无法创建支付单，发票/退款项降级")
STATE["payments"] = [pay] if pay else []

# ===========================================================================
print("\n=== R1 · PII 脱敏口径：同项目内已脱敏的视图 vs 商家订单视图 ===")
PLAIN = re.compile(r'"(?:receiverPhone|phone)"\s*:\s*"?1[3-9]\d{9}"?')

# 参照系：项目里公认应当脱敏的三处，先看它们做成了什么样
b_admin_me, _ = req("GET", "/auth/me", TM)
ref = json.dumps(b_admin_me.get("data"), ensure_ascii=False) if isinstance(b_admin_me.get("data"), dict) else ""
check("参照系成立：/auth/me 自身手机号已脱敏", not PLAIN.search(ref), "me=%s" % ref[:120],
      severity="P2-高危", finding="/auth/me 明文手机号：%s" % ref[:160])

targets = [
    ("商家读该订单详情", "/merchant/orders/%s" % ORDER_A, TM),
    ("商家订单列表", "/merchant/orders?page=1&size=20", TM),
    ("商家代发视图", "/merchant/fulfillment/dropship-orders", TM),
]
for label, path, tok in targets:
    b, st = req("GET", path, tok)
    blob = json.dumps(b, ensure_ascii=False)
    hit = PLAIN.search(blob)
    check("商家侧看不到明文收件手机号：%s" % label, not hit,
          "http=%s 命中=%s" % (st, (hit.group(0)[:60] if hit else "无")),
          severity="P2-高危",
          finding="%s 回吐明文收件手机号（项目内 /auth/me、平台工单、SLA 均已脱敏，此处口径漂移）：命中 %s"
                  % (label, hit.group(0)[:60] if hit else ""))

b, st = req("GET", "/orders/%s" % ORDER_A, TA)
blob_own = json.dumps(b, ensure_ascii=False)
print("      （对照：消费者读自己订单，明文自己的号码属正常，仅记录不参与判定）命中=%s"
      % bool(PLAIN.search(blob_own)))

# ===========================================================================
print("\n=== R2 · 发票越权（先让 A 真有发票，再让 B 打）===")
inv_id = None
ib, ist = req("POST", "/invoices", TA, body={"orderNo": ORDER_A, "title": "红队测试发票",
                                             "type": "PERSONAL", "taxNo": ""})
if isinstance(ib.get("data"), dict):
    inv_id = ib["data"].get("id")
elif isinstance(ib.get("data"), int):
    inv_id = ib["data"]
check("A 申请开票成功（前提）", ib.get("code") == 200 and inv_id is not None,
      "code=%s inv_id=%s msg=%s" % (ib.get("code"), inv_id, str(ib.get("message"))[:50]))
if inv_id is not None:
    if TADMIN:
        ab, ast = req("POST", "/admin/invoices/%s/issue" % inv_id, TADMIN, body={"pass": True})
        print("      （管理员开票：%s）" % str(ab.get("message"))[:40])
    got_a, _ = req("GET", "/invoices/order/%s" % ORDER_A, TA)
    got_b, _ = req("GET", "/invoices/order/%s" % ORDER_A, TB)
    a_has = isinstance(got_a.get("data"), dict) and got_a["data"]
    b_leak = isinstance(got_b.get("data"), dict) and got_b["data"]
    check("B 读 A 的订单发票拿不到内容", not b_leak,
          "B 得到=%s" % json.dumps(got_b.get("data"), ensure_ascii=False)[:120],
          severity="P1-严重",
          finding="B 令牌读到了 A 订单的发票：%s" % json.dumps(got_b.get("data"), ensure_ascii=False)[:200])
    if not a_has:
        undetermined("发票正向对照", "A 本人也读不到发票，无法证明「B 拿不到」是归属过滤而非发票压根没生成")
    else:
        print("      （正向对照成立：A 本人可读到自己的发票）")
    ml, _ = req("GET", "/invoices/my", TB)
    n_mine = len(ml.get("data") or []) if isinstance(ml.get("data"), list) else -1
    check("B 的发票列表不含 A 的发票", n_mine == 0, "B 列表条数=%s" % n_mine,
          severity="P1-严重", finding="B 的 /invoices/my 返回了 %s 条，疑似跨用户泄漏" % n_mine)

# ===========================================================================
print("\n=== R3 · 优惠券：越权引用 / 重复叠加 / 计价预言机 ===")
cl, _ = req("GET", "/coupons/claimable", TA)
tpls = cl.get("data") or []
tpl_id = tpls[0].get("id") if isinstance(tpls, list) and tpls and isinstance(tpls[0], dict) else None
check("存在可领券模板（前提）", tpl_id is not None, "claimable=%d 张" % (len(tpls) if isinstance(tpls, list) else -1))
# claimable 把「银卡/金卡专享」也列在新用户面前，点了才被等级拦下，
# 因此逐个试领，跳过等级门槛不满足的模板。
claimed_name, blocked = None, []
for t in (tpls if isinstance(tpls, list) else []):
    if not isinstance(t, dict) or t.get("id") is None:
        continue
    kb, _ = req("POST", "/coupons/claim", TA, body={"templateId": t["id"]})
    if kb.get("code") == 200:
        tpl_id, claimed_name = t["id"], t.get("name")
        break
    blocked.append("%s:%s" % (t.get("name"), str(kb.get("message"))[:24]))
check("A 领券成功（前提）", claimed_name is not None,
      "领到=%s（templateId=%s）被拦=%s" % (claimed_name, tpl_id, blocked[:3]),
      severity="P3-中危",
      finding="claimable 列表里的券全部领不了（列表未按会员等级过滤）：%s" % blocked[:6])
if tpl_id is not None:
    my, _ = req("GET", "/coupons/my?status=UNUSED", TA)
    rows = my.get("data") or []
    a_coupon = rows[0].get("id") if isinstance(rows, list) and rows and isinstance(rows[0], dict) else None
    if a_coupon is not None:
        STATE["coupons"].append(a_coupon)
        # 基线：不带券下单的应付金额
        time.sleep(THROTTLE)
        b0, s0, _ = order_with_window(TA, {"addressId": addrA, "productId": 1, "quantity": 2}, "A 无券基线单")
        d0 = b0.get("data") or {}
        amount_none = d0.get("payAmount") or d0.get("amount") or d0.get("totalAmount")
        # A 用自己券下单（正向对照，必须成功且金额不变差）
        time.sleep(THROTTLE)
        b1, s1, _ = order_with_window(TA, {"addressId": addrA, "productId": 1, "quantity": 2,
                                           "couponIds": [a_coupon]}, "A 自券下单")
        d1 = b1.get("data") or {}
        amount_self = d1.get("payAmount") or d1.get("amount") or d1.get("totalAmount")
        # B 用 A 的券下单（攻击）
        time.sleep(THROTTLE)
        b2, s2, _ = order_with_window(TB, {"addressId": new_address(TB, PH_B), "productId": 1,
                                           "quantity": 2, "couponIds": [a_coupon]}, "B 引用 A 的券")
        d2 = b2.get("data") or {}
        amount_b = d2.get("payAmount") or d2.get("amount") or d2.get("totalAmount")
        print("      金额对照：无券=%s / A 用自券=%s / B 用 A 券=%s" % (amount_none, amount_self, amount_b))
        check("B 引用他人券未获得折扣",
              (b2.get("code") != 200) or (amount_b is None) or (str(amount_b) == str(amount_none)),
              "B 单 code=%s 应付=%s（无券应付=%s）" % (b2.get("code"), amount_b, amount_none),
              severity="P1-严重",
              finding="B 用 A 的券 %s 享受了折扣：应付 %s < 无券 %s（跨用户券引用）" % (a_coupon, amount_b, amount_none))
        check("A 用自券获得折扣（正向对照）",
              amount_self is not None and str(amount_self) != str(amount_none),
              "自券应付=%s vs 无券应付=%s" % (amount_self, amount_none))
        # 同一张券重复叠加
        time.sleep(THROTTLE)
        b3, s3, _ = order_with_window(TA, {"addressId": addrA, "productId": 1, "quantity": 2,
                                           "couponIds": [a_coupon, a_coupon]}, "A 重复叠同一张券")
        d3 = b3.get("data") or {}
        amount_dup = d3.get("payAmount") or d3.get("amount") or d3.get("totalAmount")
        check("同一张券重复提交不产生二次折扣",
              str(amount_dup) == str(amount_self) or b3.get("code") != 200,
              "叠加应付=%s vs 单张应付=%s" % (amount_dup, amount_self),
              severity="P1-严重",
              finding="同一张券传两次把应付从 %s 压到 %s（券叠加漏洞）" % (amount_self, amount_dup))
        # 计价预言机：任意登录用户拿别人的券 id 试算
        po, pst = req("POST", "/promotions/calculate", TB,
                      body={"items": [{"productId": 1, "quantity": 2}], "couponIds": [a_coupon]})
        pof = json.dumps(po.get("data"), ensure_ascii=False)[:200]
        leak_oracle = po.get("code") == 200 and isinstance(po.get("data"), dict) and \
            (po["data"].get("couponDiscount") or po["data"].get("discountAmount"))
        check("计价接口不用他人券给出折扣", not leak_oracle,
              "code=%s data=%s" % (po.get("code"), pof),
              severity="P2-高危",
              finding="POST /promotions/calculate 用他人券 id 算出了折扣（券枚举/计价预言机）：%s" % pof)

# ===========================================================================
print("\n=== R4 · 严格频控感知重测：超库存与借地址（第一轮被频控污染）===")
stock_before = db("SELECT stock FROM product WHERE id=1")
b, st, msg = order_with_window(TA, {"addressId": addrA, "productId": 1, "quantity": 999999}, "数量 999999")
is_biz = b.get("code") != 200 and not THROTTLE_RE.search(msg)
check("超库存下单被业务校验拒绝（非频控）", is_biz, "msg=%s" % msg[:60],
      severity="P1-严重",
      finding="quantity=999999 被接受，orderNo=%s（可售超库存）" % (b.get("data") or {}).get("orderNo"))
print("      拒绝文案=%s" % msg[:70])
stock_after = db("SELECT stock FROM product WHERE id=1")
check("超库存尝试后库存未被改成负数", stock_after == stock_before,
      "before=%s after=%s" % (stock_before, stock_after),
      severity="P1-严重", finding="库存从 %s 变成 %s" % (stock_before, stock_after))

b, st, msg = order_with_window(TB, {"addressId": addrA, "productId": 1, "quantity": 1}, "B 借 A 地址下单")
addr_count = db("SELECT COUNT(*) FROM address WHERE id=%s AND user_id=%s" % (addrA, ida))
if b.get("code") == 200:
    new_ono = (b.get("data") or {}).get("orderNo")
    if new_ono:
        STATE["orders"].append(new_ono)
    recv = db("SELECT receiver FROM address WHERE id=%s" % addrA)
    check("B 借 A 地址下单被拒", False, "竟然成功，orderNo=%s" % new_ono,
          severity="P1-严重",
          finding="B 用 A 的地址 id=%s 成功下单 %s（地址归属未校验，可向他人地址投递）" % (addrA, new_ono))
else:
    check("B 借 A 地址下单被业务校验拒绝（非频控）", not THROTTLE_RE.search(msg),
          "msg=%s" % msg[:60], severity="P2-高危",
          finding="借地址下单的拒绝理由是频控文案「%s」，不能证明存在地址归属校验" % msg[:60])

# ===========================================================================
print("\n=== R5 · 公开配置真实路径回归 ===")
b, st = req("GET", "/config/freight")
check("匿名可读：/api/config/freight（满额免邮门槛）", st == 200 and b.get("code") == 200,
      "http=%s code=%s keys=%s" % (st, b.get("code"), list((b.get("data") or {}).keys())[:6]),
      severity="P2-高危", finding="/api/config/freight 匿名不可读（白名单含 /api/config/** 但接口 404=%s）" % json.dumps(b, ensure_ascii=False)[:120])

print("\n=== 清理（隔离库 %s）===" % DB)
for ono in STATE["orders"]:
    db("DELETE FROM payment WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s')" % ono)
    db("DELETE FROM invoice WHERE order_no='%s'" % ono)
    db("DELETE FROM order_item WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s')" % ono)
    db("DELETE FROM `order` WHERE order_no='%s'" % ono)
for aid in STATE["addresses"]:
    db("DELETE FROM address WHERE id=%s" % aid)
for u in STATE["users"]:
    db("DELETE FROM user_coupon WHERE user_id=(SELECT id FROM user WHERE username='%s')" % u)
    db("DELETE FROM user WHERE username='%s'" % u)
# 收掉本次红队留下的全部探针账号（含前一轮手工探针残留），只清 rt 前缀
db("DELETE FROM user_coupon WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rt\\_%')")
db("DELETE FROM user WHERE username LIKE 'rt\\_%'")
remain = {
    "users": db("SELECT COUNT(*) FROM user WHERE username LIKE 'rt2\\_%' OR username LIKE 'rt\\_%'"),
    "orders": db("SELECT COUNT(*) FROM `order` WHERE order_no IN (%s)" % (",".join("'%s'" % o for o in STATE["orders"]) or "''")),
    "addresses": db("SELECT COUNT(*) FROM address WHERE receiver='红队收件人'"),
}
check("测试数据自清理（remain=0）", all(v == "0" for v in remain.values()), str(remain))

print("\n=== 汇总 ===")
print("PASS %d / FAIL %d / 未判定 %d" % (PASS, FAIL, UNDET))
if FINDINGS:
    print("\n确认缺陷 %d 项：" % len(FINDINGS))
    for sev, name, detail in FINDINGS:
        print("  - [%s] %s\n      %s" % (sev, name, detail))
sys.exit(1 if FAIL else 0)
