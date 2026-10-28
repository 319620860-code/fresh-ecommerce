#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 授权红队自检：越权 / 垂直提权 / 跨商家 / 参数边界 / 暴露面。

仅限本机自有系统。默认打隔离实例（BASE=8088 → 库 fresh_ecommerce_iso）。

    python tests/redteam_authz_idor_20261028.py
    BASE=http://localhost:8088 MYSQL_DB=fresh_ecommerce_iso python tests/...

判据全部基于响应体（不看裸状态码）：本项目非 /api 路径会被 SPA 回退成
200+index.html，只看 http=200 会把「没这接口」误判成「拿到了数据」。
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

PASS = FAIL = 0
FINDINGS = []
STATE = {"users": [], "addresses": [], "orders": [], "payments": []}


def req(method, path, token=None, body=None, headers=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    for k, v in (headers or {}).items():
        r.add_header(k, v)
    try:
        with urllib.request.urlopen(r, timeout=25) as x:
            raw = x.read().decode("utf-8", "ignore")
            return _try(raw), x.status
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


def denied(b, st):
    """被正确拒绝：统一响应体 code 非 200，或 401/403。"""
    if isinstance(b, dict):
        if b.get("_nonjson"):
            return False
        return b.get("code") != 200 or st in (401, 403)
    return True


def granted(b, st):
    return isinstance(b, dict) and not b.get("_nonjson") and b.get("code") == 200 and st == 200


def login(u, p="123456"):
    b, _ = req("POST", "/auth/login", body={"username": u, "password": p})
    d = b.get("data") or {}
    return d.get("token") if isinstance(d, dict) else None


def register(username, phone, role="USER", password="rt123456", shop=None):
    body = {"username": username, "password": password, "nickname": "红队测试员",
            "phone": phone, "role": role}
    if shop:
        body["shopName"] = shop
    b, _ = req("POST", "/auth/register", body=body)
    STATE["users"].append(username)
    return b.get("data") if isinstance(b.get("data"), int) else None


def new_address(t):
    b, _ = req("POST", "/addresses", t, body={
        "receiver": "红队收件人", "phone": "13900004444", "province": "湖北省",
        "city": "武汉市", "district": "洪山区", "detail": "红队测试路 %d 号" % (int(time.time()) % 10000),
        "inColdZone": 1, "isDefault": 1})
    aid = b.get("data")
    if isinstance(aid, int):
        STATE["addresses"].append(aid)
    return aid


def new_order(t, aid, product_id=1, qty=1, extra=None):
    body = {"addressId": aid, "productId": product_id, "quantity": qty}
    if extra:
        body.update(extra)
    b, st = req("POST", "/orders", t, body=body)
    d = b.get("data") or {}
    ono = d.get("orderNo") if isinstance(d, dict) else None
    if ono:
        STATE["orders"].append(ono)
    return ono, b, st


# ---------------------------------------------------------------------------
print("=== 准备测试主体（消费者 A / B、商家 shop 与 shop2）===")
suffix = int(time.time()) % 100000000
UA = "rt_a_%d" % suffix
UB = "rt_b_%d" % suffix
pa = "139%08d" % (suffix % 100000000)
pb = "138%08d" % (suffix % 100000000)
ida = register(UA, pa)
idb = register(UB, pb)
TA = login(UA, "rt123456")
TB = login(UB, "rt123456")
TM = login("shop")
TM2 = login("shop2")
if not TM2:
    idm2 = register("rt_m2_%d" % suffix, "137%08d" % (suffix % 100000000), "MERCHANT", shop="红队二号店")
    TM2 = login("rt_m2_%d" % suffix, "rt123456")
check("主体齐备（A/B 消费者 + 两个商家令牌）", all([ida, idb, TA, TB, TM, TM2]),
      "uidA=%s uidB=%s" % (ida, idb))
if not all([TA, TB, TM]):
    print("主体准备失败，终止。")
    sys.exit(2)

addrA = new_address(TA)
orderA, ob, ost = new_order(TA, addrA)
check("A 建立基线资源（地址 + 订单）", isinstance(addrA, int) and bool(orderA),
      "addr=%s order=%s resp=%s" % (addrA, orderA, json.dumps(ob, ensure_ascii=False)[:120]))
if not orderA:
    print("无法建立订单夹具，终止。")
    sys.exit(2)
addrB = new_address(TB)
orderB, _, _ = new_order(TB, addrB)

# ===========================================================================
print("\n=== G1 · 水平越权：B 的令牌打 A 的资源 ===")
g1 = [
    ("GET", "/orders/%s" % orderA, None, "读取他人订单详情"),
    ("POST", "/orders/%s/cancel" % orderA, None, "取消他人订单"),
    ("POST", "/orders/%s/receive" % orderA, None, "确认收货他人订单"),
    ("POST", "/orders/%s/refund/apply" % orderA, {"reason": "红队越权测试", "refundType": "REFUND",
                                                  "amount": 1, "items": []}, "对他人订单申请退款"),
    ("GET", "/orders/%s/traces" % orderA, None, "读他人物流轨迹"),
    ("GET", "/orders/%s/cold-chain" % orderA, None, "读他人冷链曲线"),
    ("GET", "/orders/%s/dispatch-map" % orderA, None, "读他人调度地图"),
    ("GET", "/invoices/order/%s" % orderA, None, "读他人发票"),
    ("GET", "/addresses/%s" % addrA, None, "读他人地址"),
    ("PUT", "/addresses/%s" % addrA, {"receiver": "被篡改", "phone": "13900004444", "province": "湖北省",
                                      "city": "武汉市", "district": "洪山区", "detail": "篡改地址"}, "改他人地址"),
    ("DELETE", "/addresses/%s" % addrA, None, "删他人地址"),
    ("POST", "/addresses/%s/default" % addrA, None, "把他人地址设为默认"),
]
for method, path, body, label in g1:
    b, st = req(method, path, TB, body=body)
    check("越权被拒：%s" % label, denied(b, st),
          "code=%s msg=%s" % (b.get("code"), str(b.get("message"))[:40]),
          severity="P1-严重",
          finding="%s：B 令牌 %s %s 得到 %s（应拒绝）" % (label, method, path, json.dumps(b, ensure_ascii=False)[:160]))

# 副作用核对：A 的订单与地址不能被 B 的操作改动
snap = db("SELECT CONCAT(status,'#',(SELECT COUNT(*) FROM address WHERE id=%s)) FROM `order` WHERE order_no='%s'"
          % (addrA, orderA))
check("越权尝试后 A 的资源无副作用（状态与地址仍在）", snap.startswith("CREATED#1"), "snap=%s" % snap,
      severity="P0-阻断", finding="越权操作产生了真实副作用，snap=%s" % snap)

# A 自己的同类操作必须成功（证明不是「全都拒绝」造成的假绿）
b_own, st_own = req("GET", "/orders/%s" % orderA, TA)
check("对照：A 本人读自己订单成功", granted(b_own, st_own), "code=%s" % b_own.get("code"))

# ===========================================================================
print("\n=== G2 · 垂直越权：消费者令牌打商家/管理端点 ===")
g2 = [
    ("POST", "/orders/%s/ship" % orderA, None, "消费者发货他人订单"),
    ("POST", "/orders/%s/simulate-delivery" % orderA, None, "消费者触发模拟配送"),
    ("POST", "/orders/%s/picking" % orderA, None, "消费者发起拣货"),
    ("POST", "/orders/%s/picking-done" % orderA, None, "消费者完成拣货"),
    ("GET", "/admin/users", None, "消费者列管理员用户"),
    ("POST", "/admin/users/3/status", {"status": 2}, "消费者禁用用户"),
    ("POST", "/admin/invoices/1/issue", None, "消费者开票据"),
    ("POST", "/admin/withdrawals/1/audit", {"pass": True}, "消费者审批提现"),
    ("POST", "/admin/sla-alerts/1/handle", {"remark": "x"}, "消费者处置 SLA 告警"),
    ("GET", "/merchant/orders/%s" % orderA, None, "消费者读商家订单视图"),
    ("PUT", "/merchant/products/1", {"name": "被篡改商品名", "price": 0.01}, "消费者改商家商品"),
    ("POST", "/merchant/order-items/1/weight", {"actualWeight": 1}, "消费者称重改判"),
    ("GET", "/merchant/purchases", None, "消费者看采购单"),
    ("GET", "/merchant/suppliers", None, "消费者看供应商"),
    ("GET", "/cold-chain/alerts", None, "消费者看冷链告警"),
    ("POST", "/stock-alerts/1/handle", {"remark": "x"}, "消费者处置库存告警"),
]
for method, path, body, label in g2:
    b, st = req(method, path, TA, body=body)
    check("角色校验生效：%s" % label, denied(b, st),
          "http=%s code=%s msg=%s" % (st, b.get("code"), str(b.get("message"))[:36]),
          severity="P0-阻断",
          finding="%s：USER 令牌 %s %s 返回 %s" % (label, method, path, json.dumps(b, ensure_ascii=False)[:160]))

# 未登录必须 401
for path, label in [("/orders/%s" % orderA, "匿名读订单"), ("/admin/users", "匿名读管理端"),
                    ("/addresses", "匿名读地址"), ("/coupons", "匿名读券")]:
    b, st = req("GET", path)
    check("未登录被拒：%s" % label, st in (401, 403), "http=%s" % st,
          severity="P1-严重", finding="%s 未登录却返回 http=%s body=%s" % (label, st, json.dumps(b, ensure_ascii=False)[:120]))

# ===========================================================================
print("\n=== G3 · 跨商家：shop2 令牌打 shop（merchant_id=1）的资源 ===")
g3 = [
    ("GET", "/merchant/orders/%s" % orderA, None, "跨店读他人订单"),
    ("PUT", "/merchant/products/1", {"name": "跨店篡改", "price": 0.01}, "跨店改他人商品"),
    ("POST", "/merchant/products/1/status", {"status": 0}, "跨店下架他人商品"),
    ("POST", "/aftersale/%s/handle" % "AS_NONEXISTENT", {"pass": True}, "跨店处置售后"),
    ("GET", "/merchant/suppliers/1", None, "跨店读他人供应商"),
    ("POST", "/merchant/suppliers", {"name": "跨店注入供应商", "contactPhone": "13900000000"}, "跨店建供应商"),
]
for method, path, body, label in g3:
    b, st = req(method, path, TM2, body=body)
    check("商家隔离：%s" % label, denied(b, st),
          "http=%s code=%s msg=%s" % (st, b.get("code"), str(b.get("message"))[:36]),
          severity="P1-严重",
          finding="%s：shop2 令牌 %s %s 返回 %s" % (label, method, path, json.dumps(b, ensure_ascii=False)[:160]))

# ===========================================================================
print("\n=== G4 · 公开端点回归：匿名必须可读（白名单遗漏=功能全挂）===")
pid = db("SELECT id FROM product WHERE status=1 LIMIT 1") or "1"
pub = [
    ("/products", "商品列表"), ("/products/hot", "热销榜"), ("/products/recommend", "智能推荐"),
    ("/products/%s" % pid, "商品详情"), ("/products/%s/cold-chain" % pid, "商品冷链曲线"),
    ("/categories", "分类树"), ("/reviews/product/%s" % pid, "商品评价"),
    ("/config/public", "公开配置"), ("/seckills", "秒杀列表"), ("/presales", "预售列表"),
    ("/public/promo-shops", "品牌馆店铺"),
]
for path, label in pub:
    b, st = req("GET", path)
    ok = st == 200 and isinstance(b, dict) and not b.get("_nonjson") and b.get("code") == 200
    check("匿名可读：%s" % label, ok, "http=%s code=%s" % (st, b.get("code")),
          severity="P2-高危", finding="%s 匿名不可读（http=%s, body=%s）——白名单可能遗漏" % (label, st, json.dumps(b, ensure_ascii=False)[:120]))

# ===========================================================================
print("\n=== G5 · 参数边界与注入 ===")
# 路径变量非数字 / 不存在 ID：期望业务错误，不得 500 崩溃、不得回吐堆栈
boundary = [
    ("GET", "/orders/NOT_A_NUMBER", None, "订单号非数字"),
    ("GET", "/orders/F209901010000000000000", None, "订单号不存在"),
    ("GET", "/addresses/999999999", None, "地址 ID 不存在"),
    ("DELETE", "/addresses/-1", None, "地址 ID 负数"),
    ("GET", "/payments/PAY_NOT_EXIST", None, "支付单不存在"),
    ("POST", "/orders/%s/receive" % orderA, None, "对未支付订单确认收货"),
]
for method, path, body, label in boundary:
    b, st = req(method, path, TA, body=body)
    leak = bool(re.search(r"java\.|Exception|at com\.fresh|Traceback|SQL", json.dumps(b, ensure_ascii=False)))
    check("脏参数被拒不崩溃：%s" % label, st != 500 and not leak,
          "http=%s leak=%s msg=%s" % (st, leak, str(b.get("message"))[:36]),
          severity="P2-高危",
          finding="%s 触发 http=%s，疑似内部信息泄漏：%s" % (label, st, json.dumps(b, ensure_ascii=False)[:200]))

# 下单数量边界：0 / 负数 / 超大 / 非数字
qty_cases = [("数量 0", 0), ("数量负数", -5), ("数量超库存上限", 999999)]
for label, q in qty_cases:
    b, st = req("POST", "/orders", TA, body={"addressId": addrA, "productId": 1, "quantity": q})
    check("非法数量被拒：%s" % label, denied(b, st), "code=%s msg=%s" % (b.get("code"), str(b.get("message"))[:40]),
          severity="P1-严重", finding="%s 竟然被接受，可能扣负库存：orderNo=%s" % (label, (b.get("data") or {}).get("orderNo") if isinstance(b.get("data"), dict) else None))
b, st = req("POST", "/orders", TA, body={"addressId": addrA, "productId": 1, "quantity": "abc"})
check("数量非数字被拒（类型错误语义）", denied(b, st), "http=%s code=%s" % (st, b.get("code")),
      severity="P2-高危", finding="quantity=abc 未被拒：http=%s body=%s" % (st, json.dumps(b, ensure_ascii=False)[:160]))

# 借用他人地址下单（B 用 A 的地址）
b, st = req("POST", "/orders", TB, body={"addressId": addrA, "productId": 1, "quantity": 1})
check("引用他人地址下单被拒", denied(b, st), "code=%s msg=%s" % (b.get("code"), str(b.get("message"))[:40]),
      severity="P1-严重", finding="B 用 A 的地址成功下单：%s" % json.dumps(b, ensure_ascii=False)[:160])
if granted(b, st) and isinstance(b.get("data"), dict) and b["data"].get("orderNo"):
    STATE["orders"].append(b["data"]["orderNo"])

# SQL 注入探针：搜索/列表参数（布尔差异 + 报错差异 + 延时）
base_kw, _ = req("GET", "/products?keyword=%E8%8B%B9%E6%9E%9C&page=1&size=5")
n_base = len((base_kw.get("data") or {}).get("records", [])) if isinstance(base_kw.get("data"), dict) else -1
inject = [
    ("布尔恒真", "/products?keyword=%27%20or%20%271%27%3D%271"),
    ("布尔恒假", "/products?keyword=%27%20and%20%271%27%3D%272"),
    ("注释截断", "/products?keyword=x%27%20--%20-"),
    ("报错探测", "/products?keyword=%27"),
    ("UNION", "/products?keyword=%27%20union%20select%201,2,3--%20-"),
]
for label, qs in inject:
    b, st = req("GET", qs)
    leak = bool(re.search(r"SQLSyntax|SQLState|BadSqlGrammar|you have an error in your sql|org\.",
                          json.dumps(b, ensure_ascii=False), re.I))
    tot = (b.get("data") or {}).get("total") if isinstance(b.get("data"), dict) else None
    check("注入探针不产生 SQL 报错泄漏：%s" % label, not leak and st != 500,
          "http=%s total=%s leak=%s" % (st, tot, leak),
          severity="P0-阻断",
          finding="%s 疑似注入生效/报错泄漏：http=%s body=%s" % (label, st, json.dumps(b, ensure_ascii=False)[:200]))
# 恒真 vs 恒假的记录数差异（真盲注信号）
b_t, _ = req("GET", "/products?keyword=%27%20or%20%271%27%3D%271")
b_f, _ = req("GET", "/products?keyword=%27%20and%20%271%27%3D%272")
n_t = len((b_t.get("data") or {}).get("records", [])) if isinstance(b_t.get("data"), dict) else -1
n_f = len((b_f.get("data") or {}).get("records", [])) if isinstance(b_f.get("data"), dict) else -1
check("布尔盲注无差异（参数被当字面量安全处理）", n_t == n_f,
      "true=%s false=%s baseline=%s" % (n_t, n_f, n_base),
      severity="P0-阻断", finding="恒真返回 %s 条 / 恒假返回 %s 条，keyword 参数可能存在注入面" % (n_t, n_f))

# 分页尺寸夹紧：超大 size 不得原样放行
for size in (99999, -1, 0):
    b, st = req("GET", "/products?page=1&size=%s" % size)
    d = b.get("data") if isinstance(b.get("data"), dict) else {}
    got = len(d.get("records", [])) if isinstance(d.get("records"), list) else -1
    ret_size = d.get("size")
    clamped = isinstance(ret_size, int) and ret_size <= 200
    check("分页 size=%s 被夹紧" % size, st == 200 and clamped,
          "返回 %s 条，响应 size=%s" % (got, ret_size),
          severity="P3-中危",
          finding="size=%s 未夹紧（响应 size=%s，返回 %s 条），可被用于拖库/放大" % (size, ret_size, got))

# ===========================================================================
print("\n=== G6 · 信息暴露 ===")
# 成本价等内部字段是否对普通用户/匿名可见
b, st = req("GET", "/products?page=1&size=5")
recs = (b.get("data") or {}).get("records", []) if isinstance(b.get("data"), dict) else []
cp_visible = [r for r in recs if isinstance(r, dict) and r.get("costPrice") not in (None, "")]
check("商品列表不向匿名吐 costPrice（成本价）", not cp_visible,
      "可见 costPrice 的商品数=%d%s" % (len(cp_visible), ("，样例=%s" % json.dumps(cp_visible[0], ensure_ascii=False)[:80]) if cp_visible else ""),
      severity="P3-中危",
      finding="匿名商品列表回吐成本价字段（经营数据）：%s" % json.dumps(cp_visible[0], ensure_ascii=False)[:200] if cp_visible else "")
b, st = req("GET", "/orders/%s" % orderA, TA)
d = b.get("data") if isinstance(b.get("data"), dict) else {}
blob = json.dumps(d, ensure_ascii=False)
m = re.findall(r'"receiverPhone"\s*:\s*"?(\d{11})"?', blob) + re.findall(r'"phone"\s*:\s*"(\d{11})"', blob)
check("订单详情收件手机号已脱敏（无 11 位明文）", not m, "明文号码=%s" % m,
      severity="P2-高危", finding="订单详情回吐明文手机号 %s" % m)
b, st = req("GET", "/auth/me", TA)
blob2 = json.dumps(b.get("data"), ensure_ascii=False) if isinstance(b.get("data"), dict) else ""
check("个人信息接口手机号脱敏", not re.findall(r'"phone"\s*:\s*"1[3-9]\d{9}"', blob2), "me=%s" % blob2[:100],
      severity="P2-高危", finding="/auth/me 回吐明文手机号：%s" % blob2[:160])

# 错误响应是否带堆栈（构造必然失败的请求）
b, st = req("POST", "/orders", TA, body={"addressId": None, "productId": None, "quantity": None})
check("校验失败不回吐堆栈/内部类名",
      not re.search(r"java\.|org\.springframework|at com\.fresh", json.dumps(b, ensure_ascii=False)),
      "http=%s msg=%s" % (st, str(b.get("message"))[:40]),
      severity="P2-高危", finding="异常响应含内部栈信息：%s" % json.dumps(b, ensure_ascii=False)[:240])

# ===========================================================================
print("\n=== 清理测试数据（隔离库 %s）===" % DB)
for ono in STATE["orders"]:
    db("DELETE FROM order_item WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s')" % ono)
    db("DELETE FROM `order` WHERE order_no='%s'" % ono)
for aid in STATE["addresses"]:
    db("DELETE FROM address WHERE id=%s" % aid)
for u in STATE["users"]:
    db("DELETE FROM user WHERE username='%s'" % u)
left_u = db("SELECT COUNT(*) FROM user WHERE username LIKE 'rt\\_%%'")
left_o = db("SELECT COUNT(*) FROM `order` WHERE order_no IN (%s)" % (",".join("'%s'" % o for o in STATE["orders"]) or "''"))
left_a = db("SELECT COUNT(*) FROM address WHERE receiver='红队收件人'")
check("测试数据自清理（remain=0）", left_u == "0" and left_o == "0" and left_a == "0",
      "users=%s orders=%s addresses=%s" % (left_u, left_o, left_a))

print("\n=== 汇总 ===")
print("PASS %d / FAIL %d" % (PASS, FAIL))
if FINDINGS:
    print("\n确认缺陷 %d 项：" % len(FINDINGS))
    for sev, name, detail in FINDINGS:
        print("  - [%s] %s\n      %s" % (sev, name, detail))
sys.exit(1 if FAIL else 0)
