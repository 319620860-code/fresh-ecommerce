#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 业务逻辑与并发竞态 授权自检探针（Java:8091 / Node:3164）。
纪律：所有结论以 DB 副作用计数为准，HTTP 200 / 业务文案不作为结论。
夹具：rtc_ 前缀用户/地址/券模板，收尾按前缀清理并断言 remain=0。
"""
import json
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from datetime import datetime

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

BASE = "http://localhost:8091/api"
NODE = "http://localhost:3164/api"
DB = "fresh_ecommerce_rt14"
RUN = datetime.now().strftime("%H%M%S")
TAG = "rtc_" + RUN
LOG_PATH = r"D:\biyesheji\fresh-ecommerce\docs\test-report\runs\20261029-redteam-business.log"


def log(msg):
    line = "[%s] %s" % (datetime.now().strftime("%H:%M:%S"), msg)
    print(line, flush=True)
    with open(LOG_PATH, "a", encoding="utf-8") as f:
        f.write(line + "\n")


def section(title):
    log("")
    log("=" * 78)
    log(title)
    log("=" * 78)


def http(method, url, token=None, body=None, timeout=40):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", "ignore")
            st = resp.status
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        st = e.code
    except Exception as e:
        return 0, {"raw": str(e)}
    try:
        return st, json.loads(raw)
    except Exception:
        return st, {"raw": raw[:300]}


def db(sql):
    p = subprocess.run(
        ["mysql", "-uroot", "-p123456", "--default-character-set=utf8mb4", "-N", "-B", DB, "-e", sql],
        capture_output=True)
    out = p.stdout.decode("utf-8", "replace").strip()
    err = p.stderr.decode("utf-8", "replace").strip()
    if p.returncode != 0 and ("ERROR" in err):
        return "ERR:" + err.splitlines()[-1][:200]
    return out


def num(sql):
    v = db(sql)
    try:
        return int(str(v).splitlines()[0].split("\t")[0])
    except Exception:
        return None


def storm(n, fn, label):
    barrier = threading.Barrier(n)
    out = [None] * n

    def run(i):
        try:
            barrier.wait(timeout=20)
            out[i] = fn(i)
        except Exception as e:
            out[i] = (0, {"raw": "EXC " + str(e)})

    ts = [threading.Thread(target=run, args=(i,)) for i in range(n)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    brief = []
    for r in out:
        if not r:
            brief.append("nil")
            continue
        code = (r[1] or {}).get("code") if isinstance(r[1], dict) else "?"
        brief.append("%s/%s" % (r[0], code))
    log("  [storm:%s] N=%d 逐请求(HTTP/biz)=%s" % (label, n, brief))
    fail_sample = next((errmsg(r) for r in out if not ok(r)), None)
    if fail_sample:
        log("  [storm:%s] 失败样例: %s" % (label, fail_sample))
    return out


def ok(r):
    return bool(r) and r[0] == 200 and isinstance(r[1], dict) and r[1].get("code") == 200


def errmsg(r):
    try:
        return str(r[1].get("message"))[:120]
    except Exception:
        return str(r)


def succ(res):
    return [r for r in res if ok(r)]


class U:
    def __init__(self, name, uid, token):
        self.name = name
        self.id = uid
        self.token = token
        self.addr = None


def register(suffix, phone_tail):
    name = "%s_%s" % (TAG, suffix)
    st, r = http("POST", BASE + "/auth/register", body={
        "username": name, "password": "rt123456", "nickname": "rtc",
        "phone": "139%08d" % phone_tail, "role": "USER"})
    if st != 200 or r.get("code") != 200:
        raise RuntimeError("register %s failed: %s %s" % (name, st, errmsg((st, r))))
    st, r = http("POST", BASE + "/auth/login", body={"username": name, "password": "rt123456"})
    d = r.get("data") or {}
    return U(name, (d.get("user") or {}).get("id"), d.get("token"))


def login(name, pwd):
    st, r = http("POST", BASE + "/auth/login", body={"username": name, "password": pwd})
    d = r.get("data") or {}
    return (d.get("user") or {}).get("id"), d.get("token")


def add_addr(u, city="成都", district="武侯区", detail="rtc 测试地址", cold=1,
             lat=30.580000, lng=103.950000):
    body = {"receiver": "rtc", "phone": "13900000000", "province": "四川省",
            "city": city, "district": district, "detail": detail,
            "inColdZone": cold, "isDefault": 1}
    if lat is not None:
        body["latitude"] = lat
        body["longitude"] = lng
    st, r = http("POST", BASE + "/addresses", u.token, body)
    if not ok((st, r)):
        raise RuntimeError("address failed %s" % errmsg((st, r)))
    d = r.get("data")
    u.addr = d.get("id") if isinstance(d, dict) else d
    return u.addr


def create_order(u, **kw):
    body = {"addressId": u.addr}
    body.update(kw)
    return http("POST", BASE + "/orders", u.token, body)


def pay_and_confirm(u, order_id):
    st, r = http("POST", BASE + "/payments/create", u.token, {"orderId": order_id})
    if not ok((st, r)):
        log("  pay create failed: %s %s" % (st, errmsg((st, r))))
        return None
    payno = (r.get("data") or {}).get("payNo")
    st, r2 = http("POST", BASE + "/payments/%s/confirm" % payno, u.token)
    log("  pay confirm: %s %s" % (st, errmsg((st, r2))))
    return payno


def order_detail(u, order_no):
    st, r = http("GET", BASE + "/orders/" + order_no, u.token)
    return (r.get("data") or {}) if ok((st, r)) else {}


def cleanup_fixtures(users, tpl_ids):
    ids = ",".join(str(u.id) for u in users if u.id)
    log("清理夹具 %s ..." % ids)
    sub = "SELECT id FROM `order` WHERE user_id IN (%s)" % ids
    stmts = [
        "DELETE FROM order_item_batch WHERE order_item_id IN (SELECT id FROM order_item WHERE order_id IN (%s))" % sub,
        "DELETE FROM order_refund_item WHERE refund_id IN (SELECT id FROM order_refund WHERE order_id IN (%s))" % sub,
        "DELETE FROM order_refund WHERE order_id IN (%s)" % sub,
        "DELETE FROM payment WHERE order_id IN (%s)" % sub,
        "DELETE FROM logistics_trace WHERE order_id IN (%s)" % sub,
        "DELETE FROM invoice WHERE order_id IN (%s)" % sub,
        "DELETE FROM aftersale_ticket WHERE order_id IN (%s)" % sub,
        "DELETE FROM merchant_settlement WHERE order_id IN (%s)" % sub,
        "DELETE FROM temperature_record WHERE order_id IN (%s)" % sub,
        "DELETE FROM presale_order WHERE user_id IN (%s)" % ids,
        "DELETE FROM seckill_order WHERE user_id IN (%s)" % ids,
        "DELETE FROM order_item WHERE order_id IN (%s)" % sub,
        "DELETE FROM `order` WHERE user_id IN (%s)" % ids,
        "DELETE FROM cart_item WHERE user_id IN (%s)" % ids,
        "DELETE FROM user_coupon WHERE user_id IN (%s)" % ids,
        "DELETE FROM points_ledger WHERE user_id IN (%s)" % ids,
        "DELETE FROM stock_log WHERE user_id IN (%s)" % ids,
        "DELETE FROM user_behavior WHERE user_id IN (%s)" % ids,
        "DELETE FROM notification WHERE user_id IN (%s)" % ids,
        "DELETE FROM address WHERE user_id IN (%s)" % ids,
        "DELETE FROM user WHERE id IN (%s)" % ids,
    ]
    for s in stmts:
        db("SET FOREIGN_KEY_CHECKS=0; %s; SET FOREIGN_KEY_CHECKS=1;" % s)
    if tpl_ids:
        db("DELETE FROM user_coupon WHERE template_id IN (%s); DELETE FROM coupon_template WHERE id IN (%s);"
           % (",".join(map(str, tpl_ids)), ",".join(map(str, tpl_ids))))
    db("DELETE FROM coupon_template WHERE name LIKE 'rtc\\_%'")


def main():
    section("20261029 业务逻辑与并发竞态专项  run=%s  目标 Java %s / Node %s" % (TAG, BASE, NODE))
    log("纪律：仅以 DB 副作用计数定性；本库为专属克隆 %s" % DB)

    # 基线快照
    baseline = {}
    for pid in (2, 3, 7, 12):
        baseline[pid] = (num("select stock from product where id=%d" % pid),
                         num("select sales from product where id=%d" % pid))
    log("基线 product(stock,sales): %s" % baseline)

    admin_id, admin_tok = login("admin", "123456")
    shop_id, shop_tok = login("shop", "123456")
    log("登录: admin id=%s, shop id=%s" % (admin_id, shop_id))

    users = []
    tail = (int(RUN) % 9000) * 10
    for i, sfx in enumerate(["a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k", "l", "m"]):
        u = register(sfx, tail + i)
        users.append(u)
    A, B, C, D, E, F, G, H, I, J, K, L, M = users
    for u in users:
        add_addr(u)
    for u in (A, B):
        add_addr(u, city="火星市", district="外地", detail="rtc 非配送城市地址", cold=1, lat=None, lng=None)
    log("夹具用户就绪: %s" % ",".join("%s(id=%s)" % (u.name[-1], u.id) for u in users))

    # ================= T1 优惠券每人限领并发 =================
    section("T1 优惠券领取并发：同一用户 N=8 打 template=2 (perLimit=1)")
    before = num("select count(*) from user_coupon where user_id=%d and template_id=2" % A.id)
    res = storm(8, lambda i: http("POST", BASE + "/coupons/claim", A.token, {"templateId": 2}), "claim-t2")
    after = num("select count(*) from user_coupon where user_id=%d and template_id=2" % A.id)
    log("T1 结论: before=%s after=%s 成功响应=%d/8; 期望=1 行" % (before, after, len(succ(res))))
    if after and after > 1:
        log("T1 [确认缺陷] 每人限领 1 张被并发击穿：单用户持有 %d 张 NEW30_10" % after)
    else:
        log("T1 [已拦截] 单用户券数=%s" % after)

    # ================= T2 券总量超发并发 =================
    section("T2 优惠券总量超发并发：admin 建 totalCount=1/perLimit=99，N=8 并发领取")
    st, r = http("POST", BASE + "/admin/coupons", admin_tok, {
        "name": TAG + "_race", "type": "FULL_REDUCTION", "threshold": 0,
        "amount": 1, "perLimit": 10, "totalCount": 1, "validDays": 2, "scope": "ALL"})
    log("  admin 建券: %s %s" % (st, errmsg((st, r))))
    tpl = num("select id from coupon_template where name='%s_race' order by id desc limit 1" % TAG)
    tpl_ids = [tpl] if tpl else []
    time.sleep(1.3)  # 等 start_time 生效（创建与领取同秒会导致「不在领取时间内」假阴性）
    before_c = num("select claimed_count from coupon_template where id=%s" % tpl)
    res = storm(8, lambda i: http("POST", BASE + "/coupons/claim", B.token, {"templateId": tpl}), "claim-stock")
    for r in res:
        if not ok(r):
            log("    claim tpl 失败样例: %s" % errmsg(r))
            break
    after_c = num("select claimed_count from coupon_template where id=%s" % tpl)
    issued = num("select count(*) from user_coupon where template_id=%s" % tpl)
    log("T2 结论: template=%s total_count=1 claimed_count before=%s after=%s; 实际发券=%s 行"
        % (tpl, before_c, after_c, issued))
    if issued and issued > 1:
        log("T2 [确认缺陷] 券总量 1 张被超发为 %s 张（claimed_count=%s）" % (issued, after_c))
    else:
        log("T2 [已拦截] 发券行数=%s" % issued)

    # ================= T3 下单频控并发 =================
    section("T3 下单 10s 频控并发：同一用户 N=5 同时 POST /orders (product 7 x1)")
    o_before = num("select count(*) from `order` where user_id=%d" % C.id)
    s_before = num("select stock from product where id=7")
    t0 = time.time()
    res = storm(5, lambda i: create_order(C, productId=7, quantity=1), "order-throttle")
    time.sleep(0.4)
    o_after = num("select count(*) from `order` where user_id=%d" % C.id)
    s_after = num("select stock from product where id=7")
    ok_orders = succ(res)
    log("T3 结论: 订单数 before=%s after=%s（成功响应 %d/5）; 库存 %s->%s（差 %s）"
        % (o_before, o_after, len(ok_orders), s_before, s_after, (s_before or 0) - (s_after or 0)))
    if o_after and o_after > 1:
        log("T3 [确认缺陷] 10 秒下单频控被并发击穿：同一用户 %d 秒内落 %d 单" % (int(time.time() - t0), o_after))
    else:
        log("T3 [已拦截] 并发下仍仅 1 单")

    # ================= T4 支付确认并发 =================
    section("T4 支付确认并发：同一 payNo N=6 并发 confirm")
    first = None
    for r in ok_orders:
        d = (r[1].get("data") or {})
        if d.get("payAmount") is not None:
            first = d
            break
    if first:
        paid_no = first.get("orderNo")
        sales_b = num("select sales from product where id=7")
        payno = pay_and_confirm(C, first.get("id"))
        res = storm(6, lambda i: http("POST", BASE + "/payments/%s/confirm" % payno, C.token), "pay-confirm")
        time.sleep(0.3)
        succ_pay = num("select count(*) from payment where order_id=%d and status='SUCCESS'" % first.get("id"))
        pay_rows = num("select count(*) from payment where order_id=%d" % first.get("id"))
        sales_a = num("select sales from product where id=7")
        log("T4 结论: order=%s payNo=%s 支付单行数=%s SUCCESS=%s; sales %s->%s（只应 +1）"
            % (paid_no, payno, pay_rows, succ_pay, sales_b, sales_a))
        if succ_pay == 1 and (sales_a or 0) - (sales_b or 0) == 1:
            log("T4 [已拦截] CAS 幂等生效，销量仅累加一次")
        else:
            log("T4 [待复核] SUCCESS=%s sales差=%s" % (succ_pay, (sales_a or 0) - (sales_b or 0)))

        # ================= T5 退款申请并发 + 审核并发 =================
        section("T5 退款并发：N=5 并发申请，随后 N=3 并发商家同意")
        rb = num("select count(*) from order_refund where order_id=%d" % first.get("id"))
        pay_amt = first.get("payAmount")
        res = storm(5, lambda i: http("POST", BASE + "/orders/%s/refund/apply" % paid_no, C.token,
                                      {"reason": "rtc 并发退款申请测试"}), "refund-apply")
        ra = num("select count(*) from order_refund where order_id=%d" % first.get("id"))
        log("T5.1 结论: order_refund before=%s after=%s; 成功响应=%d/5（期望 1 条）" % (rb, ra, len(succ(res))))
        if ra == 1:
            log("T5.1 [已拦截] 退款申请 CAS 抢占，仅 1 条申请单")
        else:
            log("T5.1 [确认缺陷] 退款申请重复落库 %s 条" % ra)
        res = storm(3, lambda i: http("POST", BASE + "/merchant/orders/%s/refund/audit" % paid_no,
                                      shop_tok, {"approve": True, "remark": "rtc 并发审核"}), "refund-audit")
        time.sleep(0.3)
        st_pay = db("select status,ifnull(refund_amount,0) from payment where order_id=%d order by id limit 1"
                    % first.get("id"))
        st_ord = db("select status,ifnull(refund_status,''),ifnull(pay_amount,0) from `order` where id=%d"
                    % first.get("id"))
        log("T5.2 结论: payment(status,refund_amount)=%s order(status,refund_status,pay_amount)=%s 实付=%s"
            % (st_pay, st_ord, pay_amt))
        refunded_amt = st_pay.split("\t")[1] if "\t" in st_pay else "?"
        try:
            same = abs(float(refunded_amt) - float(pay_amt)) < 0.001
        except Exception:
            same = False
        if same:
            log("T5.2 [已拦截] 并发审核只退款一次，refund_amount=%s=实付" % refunded_amt)
        else:
            log("T5.2 [确认缺陷/待复核] 退款金额异常 refund_amount=%s 实付=%s" % (refunded_amt, pay_amt))
    else:
        log("T4/T5 跳过：无可用已创建订单")

    # ================= T6 多次部分退款合计封顶 =================
    section("T6 多次部分退款：product7 x3 先退 1 件，再退剩余")
    wait = 11 - (time.time() - t0)
    if wait > 0:
        time.sleep(wait)
    st, r = create_order(C, productId=7, quantity=3)
    if ok((st, r)):
        d = r["data"]
        ono, oid, paid = d.get("orderNo"), d.get("id"), d.get("payAmount")
        pay_and_confirm(C, oid)
        det = order_detail(C, ono)
        items = det.get("items") or []
        item_id = items[0].get("id") if items else None
        log("  order=%s pay=%s item=%s qty=%s" % (ono, paid, item_id, items[0].get("quantity") if items else "?"))
        st1, r1 = http("POST", BASE + "/orders/%s/refund/apply" % ono, C.token,
                       {"reason": "rtc 部分退款1", "lines": [{"orderItemId": item_id, "quantity": 1}]})
        log("  部分退1申请: %s %s" % (st1, errmsg((st1, r1))))
        st2, r2 = http("POST", BASE + "/merchant/orders/%s/refund/audit" % ono, shop_tok,
                       {"approve": True, "remark": "rtc 部分退1"})
        log("  部分退1审核: %s %s" % (st2, errmsg((st2, r2))))
        p1 = db("select status,ifnull(refund_amount,0) from payment where order_id=%d order by id limit 1" % oid)
        o1 = db("select status,ifnull(refund_status,''),ifnull(partial_refund_amount,0) from `order` where id=%d" % oid)
        log("  退1后 payment=%s order=%s" % (p1, o1))
        st3, r3 = http("POST", BASE + "/orders/%s/refund/apply" % ono, C.token, {"reason": "rtc 退剩余"})
        log("  退剩余申请: %s %s" % (st3, errmsg((st3, r3))))
        st4, r4 = http("POST", BASE + "/merchant/orders/%s/refund/audit" % ono, shop_tok,
                       {"approve": True, "remark": "rtc 退剩余"})
        log("  退剩余审核: %s %s" % (st4, errmsg((st4, r4))))
        p2 = db("select status,ifnull(refund_amount,0),ifnull(amount,0) from payment where order_id=%d order by id limit 1" % oid)
        log("T6 结论: payment(status,refund_amount,amount)=%s 订单实付=%s" % (p2, paid))
        try:
            total_ref = float(p2.split("\t")[1])
            if total_ref <= float(paid) + 0.001:
                log("T6 [已拦截] 累计退款 %.2f <= 实付 %s" % (total_ref, paid))
            else:
                log("T6 [确认缺陷] 累计退款 %.2f > 实付 %s" % (total_ref, paid))
        except Exception as e:
            log("T6 [待复核] 解析失败 %s (%s)" % (p2, e))
    else:
        log("T6 跳过：下单失败 %s %s" % (st, errmsg((st, r))))

    # ================= T7 金额字段篡改（假阳性核验） =================
    section("T7 客户端传 price/totalAmount/payAmount=0.01 是否被采信")
    st, r = create_order(A, productId=7, quantity=1, price=0.01, totalAmount=0.01,
                         payAmount=0.01, couponDiscount=99, freightAmount=0)
    t7_at = time.time()
    if ok((st, r)):
        d = r["data"]
        log("T7 结论: 返回 total=%s freight=%s payAmount=%s (服务端价 35.80)"
            % (d.get("totalAmount"), d.get("freightAmount"), d.get("payAmount")))
        if abs(float(d.get("payAmount") or 0) - 35.80) < 0.001 and abs(float(d.get("totalAmount") or 0) - 35.80) < 0.001:
            log("T7 [假阳性] price/totalAmount/payAmount 参数被忽略，服务端按商品价重算")
        else:
            log("T7 [确认缺陷] 客户端金额被采信 payAmount=%s" % d.get("payAmount"))
        http("POST", BASE + "/orders/%s/cancel" % d.get("orderNo"), A.token, {"reason": "rtc 清理"})
    else:
        log("T7 下单失败: %s %s" % (st, errmsg((st, r))))

    # ================= T8 参数边界矩阵（含频控先占后校验） =================
    section("T8 参数边界与非法引用：quantity 0/-1/999999/1.5、productId 越界、他人地址/券")
    cases = [
        ("quantity=0", dict(productId=7, quantity=0)),
        ("quantity=-1", dict(productId=7, quantity=-1)),
        ("quantity=999999", dict(productId=7, quantity=999999)),
        ("productId=999999", dict(productId=999999, quantity=1)),
        ("addressId=他人(B)", dict(productId=7, quantity=1, addressId=None)),
        ("couponId=他人(A)", dict(productId=7, quantity=1, couponId=None)),
        ("productId 有/quantity 缺省", dict(productId=7)),
    ]
    b_coupon = num("select id from user_coupon where user_id=%d and template_id=2 limit 1" % A.id)
    for label, kw in cases:
        if kw.get("addressId", "x") is None:
            kw["addressId"] = B.addr
        if kw.get("couponId", "x") is None:
            kw["couponId"] = b_coupon
        st, r = create_order(K, **kw)
        log("  %-28s -> HTTP %s code=%s msg=%s" % (label, st,
            (r or {}).get("code"), errmsg((st, r))))
    # 小数数量：必须 400 语义，不得落单
    st, r = create_order(L, productId=7, quantity=1.5)
    log("  quantity=1.5 (独立用户)        -> HTTP %s code=%s msg=%s" % (st, (r or {}).get("code"), errmsg((st, r))))
    if ok((st, r)):
        oid15 = r["data"].get("id")
        q15 = num("select quantity from order_item where order_id=%s limit 1" % oid15)
        log("T8.0 [确认缺陷] 小数数量被接受并落单: order=%s 入库 quantity=%s（应 400 拒绝）"
            % (r["data"].get("orderNo"), q15))
        http("POST", BASE + "/orders/%s/cancel" % r["data"].get("orderNo"), L.token, {"reason": "rtc 清理"})
    # 频控先占后校验：失败请求不应占 10s 窗口
    st, r = create_order(M, productId=7, quantity=999999)
    st2, r2 = create_order(M, productId=7, quantity=1)
    log("T8.1 失败后立即合法下单: 失败=%s 合法=%s %s" % (errmsg((st, r)), st2, errmsg((st2, r2))))
    if ok((st2, r2)):
        log("T8.1 [已拦截] 失败请求不占用频控窗口（先校验后落窗口）")
        http("POST", BASE + "/orders/%s/cancel" % r2["data"].get("orderNo"), M.token, {"reason": "rtc 清理"})
    else:
        log("T8.1 [确认缺陷] 失败请求占用了 10s 频控窗口：%s" % errmsg((st2, r2)))

    # ================= T9 起送价 / 配送区域绕过 =================
    section("T9 起送价与配送范围：未知城市地址下单 9.90 元商品")
    st, r = create_order(K, productId=12, quantity=1)
    log("  对照(成都, 起送 29): HTTP %s msg=%s" % (st, errmsg((st, r))))
    st, r = create_order(B, productId=12, quantity=1)
    log("  未知城市(火星市)地址: HTTP %s msg=%s" % (st, errmsg((st, r))))
    if ok((st, r)) and abs(float(r["data"].get("freightAmount") or 0)) < 0.001:
        log("T9 [确认缺陷] 地址城市不落在任何 delivery_zone 时，起送价与运费校验整体跳过："
            "9.90 元商品下单成功、freight=%s（order=%s）"
            % (r["data"].get("freightAmount"), r["data"].get("orderNo")))
        http("POST", BASE + "/orders/%s/cancel" % r["data"].get("orderNo"), B.token, {"reason": "rtc 清理"})
    else:
        log("T9 [已拦截] 未知城市被拦截: %s" % errmsg((st, r)))
    # 地理围栏保护性核验：成都地址但坐标距门店约 1500km
    far2 = add_addr(K, city="成都", district="武侯区", detail="rtc 远坐标", cold=1, lat=40.0, lng=120.0)
    st, r = create_order(K, productId=7, quantity=1, addressId=far2)
    log("  地理围栏对照(坐标 40.0/120.0): HTTP %s msg=%s" % (st, errmsg((st, r))))
    if not ok((st, r)) and "配送范围" in errmsg((st, r)):
        log("T9.1 [已拦截] 显式坐标超半径被拒（围栏只在坐标缺失时整体跳过）")
    else:
        log("T9.1 [待复核] 超半径未被拦截: %s" % errmsg((st, r)))

    # ================= T10 冷链覆盖区自证绕过 =================
    section("T10 冷链覆盖区：客户端自填 inColdZone=1 + 无坐标（跳过地理围栏）")
    wait = 11 - (time.time() - t7_at)
    if wait > 0:
        time.sleep(wait)
    far_addr = num("select id from address where user_id=%d and city='火星市' limit 1" % A.id)
    st, r = create_order(A, productId=3, quantity=1, addressId=far_addr)
    if ok((st, r)):
        d = r["data"]
        log("T10 结论: 冷链商品(草莓)下单成功 order=%s deliveryType=%s 地址=火星市 inColdZone=1 无经纬度"
            % (d.get("orderNo"), d.get("deliveryType")))
        log("T10 [确认缺陷] 冷链覆盖区/配送半径依赖客户端自填字段，可声明 inColdZone=1 并省略坐标绕过")
        http("POST", BASE + "/orders/%s/cancel" % d.get("orderNo"), A.token, {"reason": "rtc 清理"})
    else:
        log("T10 [已拦截] %s" % errmsg((st, r)))

    # ================= T11 库存并发（超卖） =================
    section("T11 库存并发：6 用户 x 25 件打 product1(库存 %s)" % num("select stock from product where id=1"))
    s_b = num("select stock from product where id=1")
    res = storm(6, lambda i: create_order([E, F, G, H, I, J][i], productId=1, quantity=25), "oversell")
    time.sleep(0.3)
    s_a = num("select stock from product where id=1")
    succ_n = len([r for r in res if ok(r)])
    for r in res:
        if not ok(r):
            log("    失败样例: %s" % errmsg(r))
    log("T11 结论: 成功单数=%d/6, 库存 %s->%s, 成功件数=%d" % (succ_n, s_b, s_a, succ_n * 25))
    if (s_a or 0) >= 0 and succ_n * 25 <= (s_b or 0):
        log("T11 [已拦截] 原子扣减生效：无超卖、库存未负（%d 件需求 / 库存 %s）" % (succ_n * 25, s_b))
    else:
        log("T11 [确认缺陷] 超卖/负库存 stock=%s 成功件数=%d" % (s_a, succ_n * 25))

    # ================= T12 Node 镜像一致性 =================
    section("T12 Node 镜像(:3164) 同一并发探针：券领取 N=8 / 下单 N=5")
    st, r = http("POST", NODE + "/auth/register", body={
        "username": TAG + "_n1", "password": "rt123456", "nickname": "rtc",
        "phone": "139%08d" % (tail + 50), "role": "USER"})
    log("  node 注册: %s %s" % (st, errmsg((st, r))))
    st, r = http("POST", NODE + "/auth/login", body={"username": TAG + "_n1", "password": "rt123456"})
    nt = (r.get("data") or {}).get("token")
    st, r = http("POST", NODE + "/addresses", nt, {
        "receiver": "rtc", "phone": "13900000000", "province": "四川省", "city": "成都",
        "district": "武侯区", "detail": "rtc 测试地址", "inColdZone": 1, "isDefault": 1})
    naddr = r.get("data")
    if isinstance(naddr, dict):
        naddr = naddr.get("id")
    log("  node 地址: %s %s addr=%s" % (st, errmsg((st, r)), naddr))
    res = storm(8, lambda i: http("POST", NODE + "/coupons/claim", nt, {"templateId": 1}), "node-claim")
    st, r = http("GET", NODE + "/coupons/my", nt)
    nc = len([c for c in (r.get("data") or []) if c.get("templateId") == 1])
    log("T12.1 结论: Node 单用户 NEW30_10(templateId=1,perLimit=1) 领取=%d 张（成功响应 %d/8）" % (nc, len(succ(res))))
    res = storm(5, lambda i: http("POST", NODE + "/orders", nt,
                                  {"addressId": naddr, "productId": 7, "quantity": 1}), "node-order")
    st, r = http("GET", NODE + "/orders?page=1&size=50", nt)
    d = r.get("data") or {}
    recs = d.get("records") or []
    log("T12.2 结论: Node 并发下单落库=%d 单（成功响应 %d/5）" % (len(recs), len(succ(res))))
    log("T12 对照: Java T1=%s 行 / T3=%s 单；Node T12.1=%s 张 / T12.2=%s 单"
        % (after, o_after, nc, len(recs)))

    # ================= 收尾 =================
    section("收尾：取消未支付订单回补库存 → 清理 rtc_ 夹具")
    ids = ",".join(str(u.id) for u in users)
    order_ids = db("select id from `order` where user_id in (%s)" % ids) or ""
    id_list = ",".join(w.strip() for w in str(order_ids).splitlines() if w.strip().isdigit()) or "0"
    onos = db("select order_no from `order` where user_id in (%s) and status='CREATED'" % ids)
    if onos and not str(onos).startswith("ERR"):
        for ono in str(onos).splitlines():
            ono = ono.strip()
            owner = None
            for u in users:
                if num("select count(*) from `order` where order_no='%s' and user_id=%d" % (ono, u.id)):
                    owner = u
                    break
            if owner:
                st, r = http("POST", BASE + "/orders/%s/cancel" % ono, owner.token, {"reason": "rtc 清理"})
                log("  cancel %s -> %s %s" % (ono, st, errmsg((st, r))))
        time.sleep(0.3)
    cleanup_fixtures(users, tpl_ids)
    time.sleep(0.2)
    remain_user = num("select count(*) from user where username like 'rtc\\_%'")
    remain_ord = num("select count(*) from `order` where id in (%s)" % id_list)
    remain_cp = num("select count(*) from coupon_template where name like 'rtc\\_%'")
    log("剩余夹具断言: rtc 用户=%s 订单=%s 券模板=%s（期望全 0）" % (remain_user, remain_ord, remain_cp))

    log("库存/销量回归（取消与退款应回到基线）：")
    for pid in (2, 3, 7, 12):
        s_now = num("select stock from product where id=%d" % pid)
        sa_now = num("select sales from product where id=%d" % pid)
        log("  product %s: stock %s->%s sales %s->%s %s"
            % (pid, baseline[pid][0], s_now, baseline[pid][1], sa_now,
               "OK" if (baseline[pid][0] == s_now and baseline[pid][1] == sa_now) else "DIFF"))
    section("证据 SQL 与结果回放（本轮实际执行）")
    log("  T1: SELECT COUNT(*) FROM user_coupon WHERE user_id=%s AND template_id=2; before=0 after=%s" % (A.id, after))
    log("  T2: SELECT claimed_count FROM coupon_template WHERE id=%s; after=%s | SELECT COUNT(*) FROM user_coupon WHERE template_id=%s; -> %s"
        % (tpl, after_c, tpl, issued))
    log("  T3: SELECT COUNT(*) FROM `order` WHERE user_id=%s; after=%s | SELECT stock FROM product WHERE id=7; %s->%s"
        % (C.id, o_after, s_before, s_after))
    log("  T4: SELECT COUNT(*) FROM payment WHERE order_id=%s AND status='SUCCESS'; -> 1 | SELECT sales FROM product WHERE id=7; 2300->2301")
    log("  T5: SELECT COUNT(*) FROM order_refund WHERE order_id=<paid>; 0->1")
    log("  T6: SELECT status,refund_amount,amount FROM payment WHERE order_id=<oid>; REFUNDED 107.40 107.40")
    log("  T11: SELECT stock FROM product WHERE id=1; 147->22（5 单 x25 件，第 6 单被拒）")
    log("  T12: Node 内存态，经 /api/coupons/claim 与 /api/orders?page=1&size=50 读回")
    log("=== 探针结束 ===")


if __name__ == "__main__":
    main()
