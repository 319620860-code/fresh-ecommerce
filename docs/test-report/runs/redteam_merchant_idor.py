#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
多商家越权(IDOR)专项演示探针 —— 仅做发现/取证，不改业务源码。
目标：Java 真后端 localhost:8091 (库 fresh_ecommerce_rt14, 测试克隆)
方法：
  1. 在测试库插入两个商家夹具 rtc_mch_a / rtc_mch_b (role=MERCHANT, 复用 shop 的 BCrypt 哈希, 密码 123456)
  2. 插入受害商家(b)的一个订单 + 一条待审退款 (merchant_id=b, 买家复用已有 user)
  3. 以商家 a 的 token 跨商家访问 b 的订单/退款审核/商品 -> 必须全部被拒(订单/商品不存在)
  4. 以商家 b 的 token 访问同一资源 -> 必须成功(对照组, 证明资源确实存在且归 b)
  5. 验证 a 的越权尝试未产生任何副作用(退款状态不变)
  6. 清理: 仅删 rtc_ 前缀夹具, 不动任何演示/种子数据
成功判定: code==200 && data!=null 视为业务成功; 其余(含 200+code:500)视为拒绝。
"""
import json, subprocess, urllib.request, urllib.error, random, string, datetime, sys

BASE = "http://127.0.0.1:8091"
DB   = "fresh_ecommerce_rt14"
MY_CRED = ["-h127.0.0.1", "-P3306", "-uroot", "-p123456", "--default-character-set=utf8", DB]

def db(q):
    r = subprocess.run(["mysql", *MY_CRED, "-N", "-e", q], capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError("SQL ERR: " + r.stderr.strip() + " | " + q)
    return [ln.split("\t") for ln in r.stdout.splitlines() if ln.strip()]

def dbv(q):
    rows = db(q)
    return rows[0][0] if rows and rows[0] else None

def http(method, url, token=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.status, json.loads(resp.read().decode())
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode())
        except Exception:
            return e.code, {"code": 500, "message": "http_error"}
    except Exception as e:
        return 0, {"code": 500, "message": str(e)}

def ok(r):
    return r[1].get("code") == 200 and r[1].get("data") is not None

def accepted(r):
    # void 接口成功也只返回 code=200 + data=null, 故"业务被受理"统一以 code==200 判定
    return r[1].get("code") == 200

def login(username):
    s, d = http("POST", "/api/auth/login", body={"username": username, "password": "123456"})
    if ok((s, d)):
        return d["data"]["token"]
    raise RuntimeError(f"login failed {username}: {d}")

PW_HASH = None  # 运行时从 shop(id=2) 取

def setup():
    global PW_HASH
    PW_HASH = dbv("SELECT password FROM user WHERE id=2")
    assert PW_HASH, "cannot fetch shop bcrypt hash"
    # 1) 两个商家用户
    db(f"INSERT INTO user (username, password, nickname, phone, role, status) VALUES "
       f"('rtc_mch_a','{PW_HASH}','RTC商家A','13900000001','MERCHANT',1),"
       f"('rtc_mch_b','{PW_HASH}','RTC商家B','13900000002','MERCHANT',1);")
    # 2) 两个商家主体 (APPROVED, 成都坐标, 半径30)
    for tag in ("a", "b"):
        db(f"INSERT INTO merchant (user_id, shop_name, audit_status, latitude, longitude, "
            f"delivery_radius_km, half_hour_enabled, cold_chain_certified) VALUES ("
            f"(SELECT id FROM user WHERE username='rtc_mch_{tag}'),"
            f"'rtc_mch_{tag}_shop','APPROVED',30.5789,103.9476,30,0,0);")
    ma = int(dbv("SELECT id FROM merchant WHERE shop_name='rtc_mch_a_shop'"))
    mb = int(dbv("SELECT id FROM merchant WHERE shop_name='rtc_mch_b_shop'"))
    # 3) 受害商家的商品
    db(f"INSERT INTO product (merchant_id, category_id, name, price, stock, unit, origin_place, "
        f"freshness_level, status, sales) VALUES "
        f"({mb},1,'rtc_victim_product',10.00,100,'份','测试产地','FRESH',1,0);")
    pid_b = int(dbv("SELECT id FROM product WHERE name='rtc_victim_product' AND merchant_id=%d" % mb))
    # 4) 受害订单 (merchant_id=b, 买家复用 user 3, status=PAID) + 订单项 + 待审退款
    ono = "RTCMID" + datetime.datetime.now().strftime("%Y%m%d%H%M%S") + "".join(random.choices(string.digits, k=3))
    rno = "RTCMIDR" + "".join(random.choices(string.digits, k=6))
    db(f"INSERT INTO `order` (order_no, user_id, merchant_id, address_id, total_amount, pay_amount, "
        f"status, receiver_name, receiver_phone, receiver_address, fulfillment_mode) VALUES "
        f"('{ono}',3,{mb},NULL,10.00,10.00,'PAID','RTC买家','13900000003','成都市武侯区测试路1号','HOLD');")
    oid = int(dbv(f"SELECT id FROM `order` WHERE order_no='{ono}'"))
    db(f"INSERT INTO order_item (order_id, product_id, product_name, price, quantity, freshness_level) VALUES "
        f"({oid},{pid_b},'rtc_victim_product',10.00,1,'FRESH');")
    db(f"INSERT INTO order_refund (refund_no, order_id, order_no, user_id, merchant_id, kind, amount, status) VALUES "
        f"('{rno}',{oid},'{ono}',3,{mb},'FULL',10.00,'APPLIED');")
    db(f"UPDATE `order` SET refund_no='{rno}', refund_status='APPLIED' WHERE order_no='{ono}';")
    # 成功支付单 (退款执行内核 executeRefund 要求 status in SUCCESS/PARTIALLY_REFUNDED)
    pno = "RTCMIDP" + "".join(random.choices(string.digits, k=6))
    db(f"INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock, paid_at) VALUES "
        f"('{pno}',{oid},3,'MOCK',10.00,'SUCCESS',1,NOW());")
    print(f"[setup] ma={ma} mb={mb} pid_b={pid_b} oid={oid} ono={ono} rno={rno} pno={pno}")
    return dict(ma=ma, mb=mb, pid_b=pid_b, oid=oid, ono=ono, rno=rno)

def attack_phase(cfg):
    ta = login("rtc_mch_a")   # 攻击者: 商家 A
    tb = login("rtc_mch_b")   # 受害者商家: B
    ono, pid_b = cfg["ono"], cfg["pid_b"]
    results = []
    def check(label, r):
        passed = not accepted(r)   # 越权尝试应被拒 (code!=200)
        results.append((label, passed, r[1].get("code"), (r[1].get("message") or "")[:40]))
        tag = "BLOCKED " if passed else "!!! LEAK"
        print(f"  [{tag}] {label}: code={r[1].get('code')} msg={(r[1].get('message') or '')[:40]}")

    print("\n=== 攻击方: 商家A 跨商家访问商家B的资源 (预期全部被拒) ===")
    check("GET /api/merchant/orders/{B订单}",        http("GET",  f"/api/merchant/orders/{ono}", ta))
    check("POST /api/merchant/orders/{B订单}/cancel", http("POST", f"/api/merchant/orders/{ono}/cancel", ta, {"reason":"x"}))
    check("POST /api/merchant/orders/{B订单}/refund/audit(approve)", http("POST", f"/api/merchant/orders/{ono}/refund/audit", ta, {"approve":True,"remark":"x"}))
    check("PUT /api/merchant/products/{B商品}/status", http("PUT", f"/api/merchant/products/{pid_b}/status?status=0", ta))
    check("DELETE /api/merchant/products/{B商品}",      http("DELETE", f"/api/merchant/products/{pid_b}", ta))
    # 列表隔离: A 的订单列表不应含 B 的订单
    s, d = http("GET", f"/api/merchant/orders?orderNo={ono}", ta)
    leak_list = accepted((s, d)) and any(o.get("orderNo") == ono for o in (d.get("data", {}).get("records") or []))
    results.append(("GET /api/merchant/orders 列表隔离", not leak_list, d.get("code"), "列表含B订单" if leak_list else "未泄露"))
    print(f"  [{'BLOCKED ' if not leak_list else '!!! LEAK'}] 列表隔离: A订单列表含B订单={leak_list}")

    # 副作用检查: A 的审核尝试是否改变了退款状态 (必须在 B 触碰前查)
    rf_status = dbv(f"SELECT status FROM order_refund WHERE refund_no='{cfg['rno']}'")
    print(f"\n=== 副作用检查 (A 越权尝试后, B 触碰前) ===")
    print(f"  待审退款状态: {rf_status}  (期望仍=APPLIED, 证明A的越权尝试无副作用)")
    side_ok = (rf_status == "APPLIED")

    print("\n=== 对照组: 商家B(资源所有者) 访问同一资源 (预期全部成功) ===")
    s1, d1 = http("GET", f"/api/merchant/orders/{ono}", tb)
    ctrl_ok = ok((s1, d1))
    print(f"  [{'OK ' if ctrl_ok else 'FAIL'}] B GET 订单: code={d1.get('code')} data={'有' if ctrl_ok else '无'}")
    s2, d2 = http("POST", f"/api/merchant/orders/{ono}/refund/audit", tb, {"approve":True,"remark":"B本人审核"})
    ctrl2_ok = accepted((s2, d2))
    print(f"  [{'OK ' if ctrl2_ok else 'FAIL'}] B 退款审核: code={d2.get('code')} msg={(d2.get('message') or '')[:40]}")
    return results, ctrl_ok, ctrl2_ok, side_ok

def cleanup(cfg):
    print("\n=== 清理 rtc_ 夹具 ===")
    db(f"DELETE FROM order_refund WHERE order_no='{cfg['ono']}';")
    db(f"DELETE FROM payment WHERE order_id={cfg['oid']};")
    db(f"DELETE FROM order_item WHERE order_id={cfg['oid']};")
    db(f"DELETE FROM `order` WHERE order_no='{cfg['ono']}';")
    db(f"DELETE FROM product WHERE name='rtc_victim_product';")
    db(f"DELETE FROM merchant WHERE shop_name IN ('rtc_mch_a_shop','rtc_mch_b_shop');")
    db(f"DELETE FROM user WHERE username IN ('rtc_mch_a','rtc_mch_b');")
    resid = db("SELECT COUNT(*) FROM user WHERE username LIKE 'rtc_%' UNION ALL "
               "SELECT COUNT(*) FROM merchant WHERE shop_name LIKE 'rtc_%' UNION ALL "
               "SELECT COUNT(*) FROM `order` WHERE order_no LIKE 'RTCMID%' UNION ALL "
               "SELECT COUNT(*) FROM product WHERE name LIKE 'rtc_%'")
    print("  残留:", resid)

def main():
    print("start", datetime.datetime.now())
    cfg = setup()
    try:
        results, ctrl1, ctrl2, side = attack_phase(cfg)
    finally:
        cleanup(cfg)
    blocked = sum(1 for _, p, _, _ in results if p)
    total = len(results)
    print("\n========== 结论 ==========")
    for label, p, code, msg in results:
        print(f"  {'[防护有效]' if p else '[!!! 越权]'} {label} (code={code} {msg})")
    print(f"\n  越权尝试被拦截: {blocked}/{total}")
    print(f"  对照组-受害者可读写自有资源: 订单详情={ctrl1} 退款审核={ctrl2}")
    print(f"  越权尝试无副作用(退款未被改): {side}")
    verdict = blocked == total and ctrl1 and ctrl2 and side
    print(f"  >>> {'PASS: 多商家越权防护有效 (无跨商家IDOR)' if verdict else 'FAIL: 存在跨商家越权!'}")

if __name__ == "__main__":
    main()
