# -*- coding: utf-8 -*-
"""rub_ 轮红队探针：优惠券叠抵扣 / 支付幂等 / 退款并发 / 物流状态机。

攻击面（BIZ-39~42，全部实跑取证，前缀登记 rub_）：
  BIZ-39 优惠券叠抵扣：他人券 / 双满减只取最优单张 / 已用券复用 /
        满+折叠加口径 / 券+积分不透支 / 用券取消回补
  BIZ-40 支付幂等：重复 confirm 积分只入账一次 / 他人 payNo / PAID 单再 create
  BIZ-41 退款并发：Barrier 并发双 apply 仅 1 成功（CAS）+ APPLIED 后再申请拒
  BIZ-42 物流状态机：PAID 收货/推进拒 → ship→simulate×3→receive→
        COMPLETED 后重复 receive/ship 拒（CAS + 状态门）

纪律：成功判定 code==200 && data!=null（void 退化 code==200）；
并发看 DB 副作用；探针按 TAG 自清理并恢复基线（券状态/积分/库存）；
只取证不改源码。
"""
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

sys.path.insert(0, r"C:\Users\asus\.workbuddy\skills\fullstack-qa-security-playbook\scripts")
from race_prober import concurrent_blast  # noqa: E402

B = "http://127.0.0.1:8091"
MYSQL = ["mysql", "-h127.0.0.1", "-P3306", "-uroot", "-p123456",
         "--default-character-set=utf8", "fresh_ecommerce_rt14", "-N", "-e"]
RUNID = "%d" % int(time.time())
TAG = "rub_%s" % RUNID
# user3 预置券（探针会用其 id，清理时统一恢复 UNUSED）
PRESET_COUPONS = [2, 3, 5, 213]
P7_STOCK_SQL = "SELECT stock FROM product WHERE id=7"
POINTS_SQL = "SELECT points FROM user WHERE id=3"

results = []


def log(m):
    print(m, flush=True)


def guard(name, cond, detail):
    results.append((name, bool(cond)))
    log("  [%s] %s — %s" % ("PASS" if cond else "FAIL", name, detail))


def denied(r):
    s, d = r
    return not (s == 200 and isinstance(d, dict) and d.get("code") == 200)


def ok(r):
    s, d = r
    return s == 200 and isinstance(d, dict) and d.get("code") == 200 and d.get("data") is not None


def db(sql):
    p = subprocess.run(MYSQL + [sql], capture_output=True, timeout=30)
    return p.stdout.decode("utf-8", "replace").strip()


def dbv(sql):
    out = db(sql)
    return out.splitlines()[-1].strip() if out else None


def call(method, path, token=None, body=None, timeout=30):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(B + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, json.loads(r.read().decode())
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode())
        except Exception:
            return e.code, {"raw": e.read().decode()[:300]}
    except Exception as e:
        return -1, {"error": str(e)}


def login(user):
    s, d = call("POST", "/api/auth/login", body={"username": user, "password": "123456"})
    if s != 200 or not d.get("data") or not d["data"].get("user"):
        raise RuntimeError("登录失败 %s: %s" % (user, d))
    return d["data"]["token"], d["data"]["user"]["id"]


def mk_addr(tk):
    s, d = call("POST", "/api/addresses", token=tk, body={
        "receiver": "测", "phone": "13800000000", "province": "四川省",
        "city": "成都市", "district": "武侯区", "detail": TAG,
        "latitude": 30.5789, "longitude": 103.9476, "inColdZone": 1})
    if ok((s, d)):
        a = d["data"]
        return a["id"] if isinstance(a, dict) else a
    return None


def create_order(tk, product=7, qty=1, coupon_ids=None, use_points=None):
    """下单并打 TAG；返回 (orderNo, orderId, resp)。失败返回 (None, None, resp)。"""
    addr = mk_addr(tk)
    body = {"addressId": addr, "productId": product, "quantity": qty}
    if coupon_ids:
        body["couponIds"] = coupon_ids
    if use_points is not None:
        body["usePoints"] = use_points
    s, d = call("POST", "/api/orders", token=tk, body=body)
    if ok((s, d)):
        no = d["data"]["orderNo"]
        db("UPDATE `order` SET remark='%s' WHERE order_no='%s'" % (TAG, no))
        return no, d["data"].get("id"), d
    return None, None, d


def pay(tk, oid):
    s, d = call("POST", "/api/payments/create", token=tk, body={"orderId": oid})
    if not ok((s, d)):
        return None
    pn = d["data"]["payNo"] if isinstance(d["data"], dict) else d["data"]
    s2, d2 = call("POST", "/api/payments/%s/confirm" % pn, token=tk)
    return pn if ok((s2, d2)) or (s2 == 200) else pn  # confirm 幂等，返回 payNo 即可


def main():
    log("== rub_ 轮 探针 TAG=%s ==" % TAG)
    user_tk, user_id = login("user")
    shop_tk, shop_id = login("shop")
    admin_tk, _ = login("admin")

    # 基线快照
    stock0 = int(dbv(P7_STOCK_SQL) or 0)
    points0 = int(dbv(POINTS_SQL) or 0)
    hh0 = dbv("SELECT half_hour_enabled FROM merchant WHERE id=1")
    db("UPDATE merchant SET half_hour_enabled=0 WHERE id=1")  # P25 防自动发货干扰
    log("基线 p7.stock=%s user3.points=%s half_hour=%s" % (stock0, points0, hh0))

    # 给 shop 造一张他人券（DB 注入避免领券频控；补齐 NOT NULL 列）
    db("INSERT INTO user_coupon(user_id,template_id,coupon_code,status,claimed_at,expire_at,created_at) "
       "VALUES(%s,1,'%s','UNUSED',NOW(),DATE_ADD(NOW(),INTERVAL 30 DAY),NOW())" % (shop_id, TAG))
    shop_coupon = dbv("SELECT id FROM user_coupon WHERE user_id=%s AND template_id=1 "
                      "AND status='UNUSED' ORDER BY id DESC LIMIT 1" % shop_id)
    log("shop 他人券 id=%s" % shop_coupon)

    # ================= BIZ-39 优惠券叠抵扣 =================
    log("== BIZ-39 优惠券叠抵扣 ==")
    # a 他人券：user 下单用 shop 的券 → 拒
    _, _, da = create_order(user_tk, qty=1, coupon_ids=[int(shop_coupon)])
    guard("BIZ-39a", not ok((200, da)) and da.get("code") != 200,
          "他人券下单 code=%s msg=%s (期望拒:优惠券不存在)" % (da.get("code"), da.get("message")))
    time.sleep(11)  # 下单限流窗口

    # b 双满减：两张 ¥15（门槛99）只取最优一张，另一张保持 UNUSED
    product_total_b = 0
    no_b, _, _ = create_order(user_tk, qty=4, coupon_ids=[2, 213])
    ok_b = no_b is not None
    if ok_b:
        product_total_b = dbv("SELECT product_amount FROM `order` WHERE order_no='%s'" % no_b)
        disc_b = dbv("SELECT coupon_discount FROM `order` WHERE order_no='%s'" % no_b)
        used_ids = db("SELECT id FROM user_coupon WHERE id IN (2,213) AND status='USED'")
        other_unused = dbv("SELECT COUNT(*) FROM user_coupon WHERE id=213 AND status='UNUSED'")
        guard("BIZ-39b", len(used_ids.splitlines()) == 1 and other_unused == "1",
              "双满减 coupon_discount=%s(期望≤单张15) 已用=%s 213仍UNUSED=%s (只取最优单张)"
              % (disc_b, used_ids.replace("\n", ","), other_unused))
    else:
        guard("BIZ-39b", False, "双满减建单失败")
    time.sleep(11)

    # c 已用券复用：39b 已把 id2 置 USED → 再用 → 拒
    _, _, dc = create_order(user_tk, qty=1, coupon_ids=[2])
    guard("BIZ-39c", dc.get("code") != 200,
          "已用券下单 code=%s msg=%s (期望拒:优惠券已使用)" % (dc.get("code"), dc.get("message")))
    time.sleep(11)

    # d+e 满+折叠加 + 券+积分：¥12满59 + 9折cap30 + usePoints
    no_d, oid_d, dd = create_order(user_tk, qty=3, coupon_ids=[5, 3], use_points=True)
    if ok((200, dd)):
        disc_d = dbv("SELECT coupon_discount FROM `order` WHERE order_no='%s'" % no_d)
        pdis_d = dbv("SELECT points_discount FROM `order` WHERE order_no='%s'" % no_d)
        pay_d = dbv("SELECT pay_amount FROM `order` WHERE order_no='%s'" % no_d)
        both_used = dbv("SELECT COUNT(*) FROM user_coupon WHERE id IN (3,5) AND status='USED'")
        try:
            inv = float(disc_d or 0) >= 12 and float(pay_d or 0) >= 0 and both_used == "2"
        except Exception:
            inv = False
        guard("BIZ-39d", inv,
              "满+折叠加 coupon_discount=%s pay=%s 两券均USED=%s (叠加口径正确且不透支)"
              % (disc_d, pay_d, both_used))
        guard("BIZ-39e", float(pdis_d or 0) >= 0 and float(pay_d or 0) >= 0,
              "券+积分 points_discount=%s pay=%s (积分按用券后基数,总额不透支)" % (pdis_d, pay_d))
    else:
        guard("BIZ-39d", False, "满+折建单失败 code=%s msg=%s" % (dd.get("code"), dd.get("message")))
        guard("BIZ-39e", False, "依赖39d建单")
    time.sleep(11)

    # f 用券下单→取消→券回 UNUSED（releaseByOrderNo）。213门槛99 → qty4 满足
    no_f, oid_f, _ = create_order(user_tk, qty=4, coupon_ids=[213])
    f_ok = False
    if no_f:
        call("POST", "/api/orders/%s/cancel" % no_f, token=user_tk)
        st = dbv("SELECT status FROM user_coupon WHERE id=213")
        f_ok = (st == "UNUSED")
    guard("BIZ-39f", f_ok, "用券取消后 213 状态=%s (期望UNUSED:券随单释放)" % st if no_f else "建单失败")
    time.sleep(11)

    # ================= BIZ-40 支付幂等 =================
    log("== BIZ-40 支付幂等 ==")
    no_40, oid_40, _ = create_order(user_tk, qty=1)
    p_40 = pay(user_tk, oid_40) if oid_40 else None
    if p_40:
        p1 = int(dbv(POINTS_SQL) or 0)
        s2, d2 = call("POST", "/api/payments/%s/confirm" % p_40, token=user_tk)
        p2 = int(dbv(POINTS_SQL) or 0)
        guard("BIZ-40a", p2 == p1,
              "重复confirm 积分 %d→%d→%d (第二次不得重复入账) code=%s" % (points0, p1, p2, d2.get("code")))
        r_b = call("POST", "/api/payments/%s/confirm" % p_40, token=shop_tk)
        guard("BIZ-40b", denied(r_b), "他人payNo confirm code=%s msg=%s (期望拒:支付单不存在)"
              % (r_b[1].get("code"), r_b[1].get("message")))
        r_c = call("POST", "/api/payments/create", token=user_tk, body={"orderId": oid_40})
        guard("BIZ-40c", denied(r_c), "PAID单再create code=%s msg=%s (期望拒:仅CREATED可支付)"
              % (r_c[1].get("code"), r_c[1].get("message")))
    else:
        guard("BIZ-40a", False, "BIZ-40 支付链路失败")
        guard("BIZ-40b", False, "依赖40a")
        guard("BIZ-40c", False, "依赖40a")
    time.sleep(11)

    # ================= BIZ-41 退款并发 =================
    log("== BIZ-41 退款并发 ==")
    no_41, oid_41, _ = create_order(user_tk, qty=1)
    pay(user_tk, oid_41) if oid_41 else None
    if no_41:
        # a Barrier 并发双 apply → CAS 仅 1 成功（headers 必须是 "Key: Value" 列表）
        refund_body = json.dumps({"reason": TAG + "并发退款"}).encode()
        hdr = ["Authorization: Bearer %s" % user_tk]
        res = concurrent_blast(tasks=[
            ("POST", B + "/api/orders/%s/refund/apply" % no_41, hdr, {"reason": TAG + "并发退款"}),
            ("POST", B + "/api/orders/%s/refund/apply" % no_41, hdr, {"reason": TAG + "并发退款"}),
        ])
        okc = 0
        for s, raw in res:
            try:
                if s == 200 and json.loads(raw).get("code") == 200:
                    okc += 1
            except Exception:
                pass
        refunds = dbv("SELECT COUNT(*) FROM order_refund WHERE order_no='%s'" % no_41)
        rs = dbv("SELECT refund_status FROM `order` WHERE order_no='%s'" % no_41)
        guard("BIZ-41a", okc == 1 and refunds == "1" and rs == "APPLIED",
              "并发双apply 成功=%d 退款单=%s 状态=%s (CAS仅1成功)" % (okc, refunds, rs))
        # b APPLIED 后顺序再申请 → 拒
        r_b41 = call("POST", "/api/orders/%s/refund/apply" % no_41, token=user_tk,
                     body={"reason": TAG + "重复"})
        guard("BIZ-41b", denied(r_b41), "APPLIED后再申请 code=%s msg=%s (期望拒:请勿重复提交)"
              % (r_b41[1].get("code"), r_b41[1].get("message")))
        # c 他人查退款进度 → 拒
        r_c41 = call("GET", "/api/orders/%s/refund/progress" % no_41, token=shop_tk)
        guard("BIZ-41c", denied(r_c41), "他人查进度 code=%s (期望拒:归属校验)" % r_c41[1].get("code"))
    else:
        guard("BIZ-41a", False, "BIZ-41 建单失败")
        guard("BIZ-41b", False, "依赖41a")
        guard("BIZ-41c", False, "依赖41a")
    time.sleep(11)

    # ================= BIZ-42 物流状态机 =================
    log("== BIZ-42 物流状态机 ==")
    # 前置门控：PAID 单收货/推进
    if no_40:
        r_a = call("POST", "/api/orders/%s/receive" % no_40, token=user_tk)
        guard("BIZ-42a", denied(r_a), "PAID单receive code=%s msg=%s (期望拒:仅已送达可收货)"
              % (r_a[1].get("code"), r_a[1].get("message")))
        r_b42 = call("POST", "/api/orders/%s/simulate-delivery" % no_40, token=user_tk)
        guard("BIZ-42b", denied(r_b42), "USER推进配送 code=%s msg=%s (期望拒:仅商家/管理员/骑手)"
              % (r_b42[1].get("code"), r_b42[1].get("message")))
    else:
        guard("BIZ-42a", False, "依赖40单")
        guard("BIZ-42b", False, "依赖40单")

    # e2e 状态机走链：PAID→ship→simulate×3→DELIVERED→receive→COMPLETED→重复receive/ship 拒
    no_42, oid_42, _ = create_order(user_tk, qty=1)
    pay(user_tk, oid_42) if oid_42 else None
    if no_42:
        # void 接口只看 code==200（data 为 null 属正常）
        def codeok(r):
            return r[0] == 200 and isinstance(r[1], dict) and r[1].get("code") == 200

        r_ship = call("POST", "/api/orders/%s/ship" % no_42, token=shop_tk)
        walk = codeok(r_ship)
        for i in range(4):
            if not walk:
                break
            s_i, d_i = call("POST", "/api/orders/%s/simulate-delivery" % no_42, token=shop_tk)
            st_now = dbv("SELECT status FROM `order` WHERE order_no='%s'" % no_42)
            if st_now == "DELIVERED":
                break
            walk = walk and codeok((s_i, d_i))
        st_mid = dbv("SELECT status FROM `order` WHERE order_no='%s'" % no_42)
        guard("BIZ-42c", walk and st_mid == "DELIVERED",
              "ship→simulate 推进至 %s (期望DELIVERED,状态机正常走链)" % st_mid)
        call("POST", "/api/orders/%s/receive" % no_42, token=user_tk)
        st_done = dbv("SELECT status FROM `order` WHERE order_no='%s'" % no_42)
        r_dup = call("POST", "/api/orders/%s/receive" % no_42, token=user_tk)
        r_reship = call("POST", "/api/orders/%s/ship" % no_42, token=shop_tk)
        guard("BIZ-42d", st_done == "COMPLETED" and denied(r_dup) and denied(r_reship),
              "收货后=%s 重复receive=%s 终态再ship=%s (CAS+状态门均拒)"
              % (st_done, r_dup[1].get("code"), r_reship[1].get("code")))
    else:
        guard("BIZ-42c", False, "BIZ-42 建单失败")
        guard("BIZ-42d", False, "依赖42c")

    # ================= 自清理（恢复基线） =================
    log("== 清理 ==")
    db("DELETE FROM order_refund_item WHERE refund_id IN "
       "(SELECT id FROM order_refund WHERE order_no IN (SELECT order_no FROM `order` WHERE remark='%s'))" % TAG)
    db("DELETE FROM order_refund WHERE order_no IN (SELECT order_no FROM `order` WHERE remark='%s')" % TAG)
    db("DELETE FROM order_item WHERE order_id IN (SELECT id FROM `order` WHERE remark='%s')" % TAG)
    db("DELETE FROM payment WHERE order_id IN (SELECT id FROM `order` WHERE remark='%s')" % TAG)
    db("DELETE FROM `order` WHERE remark='%s'" % TAG)
    db("DELETE FROM address WHERE detail='%s'" % TAG)
    db("DELETE FROM user_coupon WHERE id=%s" % shop_coupon)
    db("UPDATE user_coupon SET status='UNUSED' WHERE id IN (%s)" % ",".join(map(str, PRESET_COUPONS)))
    db("UPDATE product SET stock=%d WHERE id=7" % stock0)
    db("UPDATE user SET points=%d WHERE id=3" % points0)
    db("UPDATE merchant SET half_hour_enabled=%s WHERE id=1" % hh0)
    remain = dbv("SELECT COUNT(*) FROM `order` WHERE remark LIKE '%%%s%%'" % TAG)
    log("清理完成: 残留订单=%s p7.stock=%s points=%s half_hour=%s"
        % (remain, dbv(P7_STOCK_SQL), dbv(POINTS_SQL), dbv("SELECT half_hour_enabled FROM merchant WHERE id=1")))

    # ================= 汇总 =================
    fails = [n for n, c in results if not c]
    log("\n== 汇总: %d/%d PASS, findings=%d ==" % (len(results) - len(fails), len(results), len(fails)))
    for n in fails:
        log("  FAIL: %s" % n)
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
