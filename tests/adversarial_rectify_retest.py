#!/usr/bin/env python3
"""整改回执（audit/存量系统体检报告_2026-10-25.md §10）安全修复对抗复测。

攻击者视角逐项验证本轮修复真实生效（不是只看代码改了）：
  B. SLA 告警处理越权（P2 #2）：商家处置他店告警必须被按「不存在」拒绝
  C. 资金接口绕过审核态（P2 #3）：PENDING 店铺查余额/提现必须被拒
  D. 全局异常回显脱敏（P3 #6）：坏 JSON / 类型错不回显 Jackson 内部细节
  E. 售后凭证 URL 白名单（P3 #7）：javascript:/外链 必须被拒，合法 /evidence/ 路径放行
  F. 图片巡检路径包含校验（P3 #10）：mainImage 带 ../ 时审计不炸、不泄露
  G. 登录失败计数无全局锁死（P3 #4）：随机用户名刷失败不影响正常登录

运行：python tests/adversarial_rectify_retest.py   （BASE 默认 http://localhost:8081）
"""
import json
import os
import subprocess
import time
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + "/api"
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

PASS = FAIL = 0
FINDINGS = []
TS = int(time.time() * 1000)
STATE = {
    "user_ids": [], "order_ids": [], "product_ids": [], "address_ids": [],
    "cart_ids": [], "ticket_ids": [], "usernames": [], "phones": [],
    "sla_ids": [],
}


def req(method, path, token=None, body=None, timeout=30):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=timeout) as x:
            return json.loads(x.read().decode("utf-8")), x.status
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return json.loads(raw), e.code
        except Exception:
            return {"raw": raw[:300]}, e.code
    except Exception as e:
        return {"raw": str(e)}, 0


def db(sql):
    try:
        out = subprocess.run(MYSQL.split() + ["--default-character-set=utf8", "-N", "-e", sql],
                             capture_output=True, timeout=30)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-56s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-56s %s" % (name, detail))


def group(title):
    print("\n" + "=" * 96)
    print("【%s】" % title)


def finding(sev, title, detail):
    FINDINGS.append((sev, title, detail))
    print("  \033[33m[%s] %s\033[0m  %s" % (sev, title, detail))


def login(username, password):
    r, _ = req("POST", "/auth/login", body={"username": username, "password": password})
    return ((r.get("data") or {}).get("token")) or None


def register(username, phone, password="advpass1", role="USER", shop=None):
    body = {"username": username, "nickname": "复测员", "phone": phone,
            "role": role, "password": password}
    if shop:
        body["shopName"] = shop
    r, _ = req("POST", "/auth/register", body=body)
    uid = r.get("data") if isinstance(r.get("data"), int) else None
    if uid:
        STATE["user_ids"].append(uid)
        STATE["usernames"].append(username)
        STATE["phones"].append(phone)
    return uid


def place_and_ship(token, product_id, quantity, phone_tail):
    """完整下单链：地址→购物车→下单→支付→商家发货。返回 (order_id, order_no, order_item_id)"""
    r, _ = req("POST", "/addresses", token, {
        "receiver": "复测收货", "phone": "139%08d" % phone_tail,
        "province": "四川省", "city": "成都市", "district": "高新区",
        "detail": "复测地址 1 号", "inColdZone": 0, "isDefault": 1})
    addr_id = r.get("data")
    if isinstance(addr_id, int):
        STATE["address_ids"].append(addr_id)
    r, _ = req("POST", "/cart", token, {"productId": product_id, "quantity": quantity})
    r, _ = req("GET", "/cart", token)
    cid = None
    for it in (r.get("data") or []):
        if it.get("productId") == product_id:
            cid = it["id"]
            break
    if not cid:
        raise RuntimeError("购物车条目未找到: productId=%s" % product_id)
    STATE["cart_ids"].append(cid)
    r, _ = req("POST", "/orders", token,
               {"addressId": addr_id, "cartItemIds": [cid], "remark": "整改复测单"})
    o = r.get("data") or {}
    order_id, order_no = o.get("id"), o.get("orderNo")
    assert order_id, "下单失败: %s" % r
    STATE["order_ids"].append(order_id)
    r, _ = req("POST", "/payments/create", token, {"orderId": order_id})
    pay_no = (r.get("data") or {}).get("payNo")
    assert pay_no, "支付单创建失败"
    req("POST", "/payments/%s/confirm" % pay_no, token)
    st = db("SELECT status FROM `order` WHERE id=%s;" % order_id)
    if st == "PAID":
        req("POST", "/orders/%s/ship" % order_no, SHOP)
    item_id = db("SELECT id FROM order_item WHERE order_id=%s ORDER BY id LIMIT 1;" % order_id)
    return order_id, order_no, int(item_id) if item_id else None


def cleanup():
    print("\n" + "=" * 96)
    print("【清理测试数据】")
    uids = ",".join(str(i) for i in STATE["user_ids"]) or "0"
    oids = ",".join(str(i) for i in STATE["order_ids"]) or "0"
    pids = ",".join(str(i) for i in STATE["product_ids"]) or "0"
    sla_ids = ",".join(str(i) for i in STATE["sla_ids"]) or "0"
    steps = [
        ("DELETE FROM sla_alert WHERE id IN (%s);" % sla_ids),
        ("DELETE FROM aftersale_ticket WHERE order_id IN (%s);" % oids),
        ("DELETE FROM order_item_batch WHERE order_item_id IN "
         "(SELECT id FROM order_item WHERE order_id IN (%s));" % oids),
        ("DELETE FROM payment WHERE order_id IN (%s);" % oids),
        ("DELETE FROM order_item WHERE order_id IN (%s);" % oids),
        ("DELETE FROM sla_alert WHERE order_id IN (%s);" % oids),
        ("DELETE FROM `order` WHERE id IN (%s);" % oids),
        ("DELETE FROM cart WHERE user_id IN (%s);" % uids),
        ("DELETE FROM address WHERE user_id IN (%s);" % uids),
        ("DELETE FROM stock_log WHERE product_id IN (%s);" % pids),
        ("DELETE FROM product_batch WHERE product_id IN (%s);" % pids),
        ("DELETE FROM stock_alert WHERE product_id IN (%s);" % pids),
        ("DELETE FROM product WHERE id IN (%s);" % pids),
        ("DELETE FROM merchant WHERE user_id IN (%s);" % uids),
        ("DELETE FROM user WHERE id IN (%s);" % uids),
    ]
    for sql in steps:
        out = db(sql)
        if out:
            print("  [warn] %s -> %s" % (sql[:60], out[:80]))


try:
    # ============================================================
    group("准备：账号与基础数据")
    ADMIN = login("admin", "123456")
    SHOP = login("shop", "123456")
    check("管理员/商家(已审核)登录", bool(ADMIN) and bool(SHOP))
    shop_mid = db("SELECT id FROM merchant WHERE user_id=(SELECT id FROM user WHERE username='shop');")
    other_mid = db("SELECT id FROM merchant WHERE id<>%s ORDER BY id LIMIT 1;" % (shop_mid or "0"))
    check("定位 shop 商家与另一商家", bool(shop_mid) and bool(other_mid),
          "shop_mid=%s other_mid=%s" % (shop_mid, other_mid))

    # ============================================================
    group("B. SLA 告警处理越权（修复 P2 #2 对抗复测）")
    # 他店告警：构造一条挂在 other_mid 名下的 PENDING 告警（假订单号，uk_order 用超大唯一 id）
    fake_order_id = 990000000 + (TS % 1000000)
    db("INSERT INTO sla_alert (order_id, order_no, merchant_id, expected_arrival_time, "
       "overdue_minutes, status) VALUES (%s, 'ADVRETEST-%d', %s, NOW(), 30, 'PENDING');"
       % (fake_order_id, TS % 1000000, other_mid))
    foreign_alert_id = db("SELECT id FROM sla_alert WHERE order_no='ADVRETEST-%d';" % (TS % 1000000))
    if foreign_alert_id:
        STATE["sla_ids"].append(int(foreign_alert_id))
    check("构造他店 PENDING 告警", bool(foreign_alert_id), "alert_id=%s merchant_id=%s" % (foreign_alert_id, other_mid))

    r, code = req("PUT", "/merchant/sla-alerts/%s/handle" % foreign_alert_id, SHOP, {})
    st_after = db("SELECT status FROM sla_alert WHERE id=%s;" % foreign_alert_id)
    check("商家处置他店告警被拒", (r.get("code") != 200), "http=%s code=%s msg=%s" % (code, r.get("code"), str(r.get("message"))[:40]))
    check("他店告警状态未被改动(仍PENDING)", st_after == "PENDING", "after=%s" % st_after)

    # 越权须按「不存在」口径拒绝（防枚举），不应回显「他人资产」
    leak = ("不存在" in str(r.get("message"))) or ("无权" in str(r.get("message"))) or (code in (403, 404))
    check("拒绝口径为不存在/无权(非内部泄露)", leak, "msg=%s" % str(r.get("message"))[:60])

    # 阳性对照：自己店的告警可以处理
    db("INSERT INTO sla_alert (order_id, order_no, merchant_id, expected_arrival_time, "
       "overdue_minutes, status) VALUES (%s, 'ADVRETEST-OWN-%d', %s, NOW(), 30, 'PENDING');"
       % (fake_order_id + 1, TS % 1000000, shop_mid))
    own_alert_id = db("SELECT id FROM sla_alert WHERE order_no='ADVRETEST-OWN-%d';" % (TS % 1000000))
    if own_alert_id:
        STATE["sla_ids"].append(int(own_alert_id))
    r, code = req("PUT", "/merchant/sla-alerts/%s/handle" % own_alert_id, SHOP, {})
    st_own = db("SELECT status FROM sla_alert WHERE id=%s;" % own_alert_id)
    check("处置本店告警正常(阳性对照)", (r.get("code") == 200 and st_own == "HANDLED"),
          "code=%s status=%s" % (r.get("code"), st_own))

    # 消费者令牌打商家接口 → 角色拦截
    u1 = register("adv_r1_%d" % (TS % 10000000), "137%08d" % (TS % 100000000))
    TOK1 = login("adv_r1_%d" % (TS % 10000000), "advpass1")
    check("注册测试消费者", bool(u1) and bool(TOK1))
    r, code = req("PUT", "/merchant/sla-alerts/%s/handle" % (own_alert_id or 1), TOK1, {})
    check("消费者令牌打商家SLA接口被拒", (r.get("code") != 200), "http=%s code=%s" % (code, r.get("code")))

    # ============================================================
    group("C. 资金接口绕过审核态（修复 P2 #3 对抗复测）")
    m_uid = register("adv_r2m_%d" % (TS % 10000000), "138%08d" % (TS % 100000000), role="MERCHANT", shop="复测未审店铺%d" % (TS % 100000))
    MTOK = login("adv_r2m_%d" % (TS % 10000000), "advpass1")
    audit = db("SELECT audit_status FROM merchant WHERE user_id=%s;" % (m_uid or 0))
    check("新商家注册(审核态=%s，须为PENDING)" % audit, bool(m_uid) and bool(MTOK) and audit == "PENDING")
    for ep, method in [("/merchant/funds", "GET"), ("/merchant/funds/settlements", "GET"),
                       ("/merchant/funds/withdrawals", "GET")]:
        r, code = req(method, ep, MTOK)
        check("PENDING店铺 %s 被拒" % ep.replace("/merchant", ""), (r.get("code") != 200),
              "http=%s code=%s msg=%s" % (code, r.get("code"), str(r.get("message"))[:36]))
    r, code = req("POST", "/merchant/funds/withdraw", MTOK, {"amount": 1.00})
    check("PENDING店铺 申请提现被拒", (r.get("code") != 200),
          "http=%s code=%s msg=%s" % (code, r.get("code"), str(r.get("message"))[:36]))
    r, code = req("GET", "/merchant/funds", SHOP)
    check("APPROVED店铺查资金正常(阳性对照)", (r.get("code") == 200), "code=%s" % r.get("code"))
    # /shop/status 不应被误伤（本店状态页对未审核店铺须可用）
    r, code = req("GET", "/merchant/shop/status", MTOK)
    check("未审店铺仍可查本店状态(/shop/status 不误伤)", (r.get("code") == 200), "code=%s" % r.get("code"))

    # ============================================================
    group("D. 全局异常脱敏（P3 #6 对抗复测）")
    # 坏 JSON → HttpMessageNotReadableException
    bad = urllib.request.Request(API + "/auth/login", data=b"{invalid-json", method="POST")
    bad.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(bad, timeout=15) as x:
            d_body, d_code = x.read().decode("utf-8", "ignore"), x.status
    except urllib.error.HTTPError as e:
        d_body, d_code = e.read().decode("utf-8", "ignore"), e.code
    except Exception as e:
        d_body, d_code = str(e), 0
    leaky = ("com.fasterxml" in d_body) or ("java.lang" in d_body) or ("Cannot deserialize" in d_body) \
        or ("Serde" in d_body) or ("JsonParser" in d_body)
    check("坏JSON不回显Jackson内部细节", (not leaky), "http=%s body=%s" % (d_code, d_body[:80]))

    # 类型不匹配（query 参数）
    r, code = req("GET", "/products?page=abc&size=1")
    leaky2 = ("com.fasterxml" in json.dumps(r, ensure_ascii=False)) or ("java.lang" in json.dumps(r, ensure_ascii=False)) \
        or ("MethodArgumentTypeMismatch" in json.dumps(r, ensure_ascii=False))
    check("类型错参数不回显框架类名", (not leaky2), "http=%s code=%s msg=%s" % (code, r.get("code"), str(r.get("message"))[:50]))

    # ============================================================
    group("E. 售后凭证 URL 白名单（P3 #7 对抗复测）")
    r, _ = req("POST", "/merchant/products", SHOP, {
        "name": "复测-售后凭证-%d" % TS, "categoryId": 1, "price": 30.00,
        "stock": 50, "coldChainRequired": 0})
    pid_ev = (r.get("data") or {}).get("id")
    if pid_ev:
        STATE["product_ids"].append(pid_ev)
        req("PUT", "/merchant/products/%s/status?status=1" % pid_ev, SHOP, {})
    check("创建测试商品并上架", bool(pid_ev), "id=%s" % pid_ev)
    oid, ono, oiid = place_and_ship(TOK1, pid_ev, 1, TS % 100000000)
    check("下单支付发货链路(阳性前置)", bool(oid and oiid), "order=%s" % oid)

    r, code = req("POST", "/aftersale/apply", TOK1, {
        "orderNo": ono, "orderItemId": oiid, "quantity": 1, "type": "OTHER",
        "reason": "对抗测试-商品存在质量问题凭证注入攻击验证白名单逻辑", "evidenceUrls": ["javascript:alert(1)", "http://evil.com/x.exe"]})
    check("javascript:/外链凭证被白名单拒绝", (r.get("code") != 200),
          "http=%s code=%s msg=%s" % (code, r.get("code"), str(r.get("message"))[:40]))
    r, code = req("POST", "/aftersale/apply", TOK1, {
        "orderNo": ono, "orderItemId": oiid, "quantity": 1, "type": "OTHER",
        "reason": "对抗测试-商品存在质量问题合法凭证路径阳性对照测试", "evidenceUrls": ["/evidence/e_test01.jpg"]})
    tid = (r.get("data") or {}).get("id") if isinstance(r.get("data"), dict) else None
    if tid:
        STATE["ticket_ids"].append(tid)
    check("合法 /evidence/ 路径放行(阳性对照)", (r.get("code") == 200), "code=%s ticket=%s" % (r.get("code"), tid))

    # ============================================================
    group("F. 图片巡检路径包含校验（P3 #10 对抗复测）")
    r, _ = req("PUT", "/merchant/products/%s" % pid_ev, SHOP, {
        "name": "复测-售后凭证-%d" % TS, "categoryId": 1, "price": 20.00,
        "stock": 50, "mainImage": "../../etc/escape_test.jpg", "coldChainRequired": 0})
    r, code = req("GET", "/admin/images/audit", ADMIN)
    body_s = json.dumps(r, ensure_ascii=False)
    leaky3 = ("java." in body_s) or ("FileNotFoundException" in body_s) or ("\\Users\\" in body_s)
    check("巡检端点对 ../ 图片不炸不泄露", (r.get("code") == 200 and not leaky3),
          "http=%s code=%s" % (code, r.get("code")))

    # ============================================================
    group("G. 登录失败计数（P3 #4 对抗复测）")
    for i in range(25):
        req("POST", "/auth/login", body={"username": "nosuchuser_%d_%d" % (TS, i), "password": "wrong"})
    r, code = req("POST", "/auth/login", body={"username": "admin", "password": "123456"})
    check("随机用户名刷25次失败后正常登录不受影响", (r.get("code") == 200 and r.get("data", {}).get("token")),
          "code=%s" % r.get("code"))

finally:
    cleanup()

print("\n" + "=" * 96)
print("【汇总】PASS=%d FAIL=%d" % (PASS, FAIL))
if FINDINGS:
    print("【发现】")
    for sev, t, d in FINDINGS:
        print("  [%s] %s — %s" % (sev, t, d))
raise SystemExit(1 if FAIL else 0)
