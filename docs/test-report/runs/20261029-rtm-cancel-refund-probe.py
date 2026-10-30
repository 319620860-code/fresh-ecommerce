#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T17：已部分退款的已支付订单再取消，是否按「剩余可退」封顶（授权自检）
Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 镜像 :3163。
路径：下单 → 支付（不发货）→ 部分退款 1 件并审核 → 用户取消整单（PAID 未发货分支）。
判据：该单累计退款额（payment 侧 + 退款单侧）≤ 订单实付；超出即双倍退款资损。
纪律：夹具前缀 rtm5_，Java 侧按前缀清理。
"""
import random
import subprocess
import time

import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-cancel-refund.log"
SFX = time.strftime("%H%M%S")
FINDINGS = []

_lf = open(LOG, "a", encoding="utf-8")


def log(msg):
    print(msg)
    _lf.write(msg + "\n")
    _lf.flush()


def finding(sev, tid, title, evidence, impact, root, fix):
    FINDINGS.append((sev, tid, title))
    log("  [确认缺陷 %s %s] %s" % (sev, tid, title))
    log("    实证: %s" % evidence)
    log("    影响: %s" % impact)
    log("    根因: %s" % root)
    log("    修法: %s" % fix)


def sql(q):
    r = subprocess.run(["mysql", "-uroot", "-p123456", "--default-character-set=utf8", DB, "-N", "-e", q],
                       capture_output=True)
    return r.stdout.decode("utf-8", "replace").strip()


class Api:
    def __init__(self, base):
        self.base = base

    def call(self, method, path, token=None, params=None, **kw):
        h = {"Authorization": "Bearer " + token} if token else {}
        r = requests.request(method, self.base + path, headers=h, params=params, timeout=30, **kw)
        try:
            j = r.json()
        except Exception:
            return {"http": r.status_code, "code": None, "msg": r.text[:120], "data": None}
        return {"http": r.status_code, "code": j.get("code"), "msg": j.get("message") or "", "data": j.get("data")}


def mkuser(C):
    un = "rtm5_cx_%s" % SFX
    phone = "136" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  注册失败 -> %s %s" % (r["code"], r["msg"]))
        return None
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    uid = (C.call("GET", "/auth/profile", tok)["data"] or {}).get("id")
    addr = C.call("POST", "/addresses", tok, json={
        "receiver": "rtm5", "phone": phone, "province": "北京市", "city": "北京",
        "district": "朝阳区", "detail": "rtm5 测试路 1 号", "inColdZone": 1, "isDefault": 1})["data"]
    return {"token": tok, "id": uid, "addr": addr, "name": un}


def make_product(C, shop):
    r = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm5_取消_%s" % SFX, "categoryId": 1, "price": 40, "stock": 100,
        "unit": "份", "mainImage": "/products/apple.jpg"})
    if not r["data"]:
        log("  建商品失败: %s" % r["msg"])
        return None
    pid = r["data"]["id"]
    C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
    return pid


def refunds_of(C, admin_tok, oid, order_no):
    """该单的退款流水：返回 (payment 累计退款, 退款单累计金额, 明细文本)"""
    if C.base == JAVA:
        pay = sql("select coalesce(sum(refund_amount),0) from payment where order_id=%s" % oid)
        rows = sql("select concat(refund_no,'|',kind,'|',amount,'|',status) from order_refund where order_id=%s order by id" % oid)
        return float(pay or 0), sum(float(x.split("|")[2]) for x in rows.split("\n") if x), rows
    st = (C.call("GET", "/system/export", admin_tok)["data"] or {})
    pays = [p for p in (st.get("payments") or []) if p.get("orderId") == oid]
    pay_sum = sum(float(p.get("refundAmount") or 0) for p in pays)
    rf = [x for x in (st.get("refunds") or []) if x.get("orderId") == oid]
    rows = "\n".join("%s|%s|%s|%s" % (x.get("refundNo"), x.get("kind"), x.get("amount"), x.get("status")) for x in rf)
    return pay_sum, sum(float(x.get("amount") or 0) for x in rf), rows


def scenario(C, label, shop, admin, user, pid, who, cancel_fn):
    """下单→支付→部分退款→（用户/商家）取消，核对累计退款是否超出实付"""
    log("  --- 场景 %s ---" % who)
    o = C.call("POST", "/orders", user["token"], json={"addressId": user["addr"], "productId": pid, "quantity": 2})
    if not o["data"]:
        log("    下单失败: %s" % o["msg"])
        return
    d = o["data"]
    oid, ono, pay_amount = d["id"], d["orderNo"], float(d["payAmount"])
    payno = (C.call("POST", "/payments/create", user["token"], json={"orderId": oid})["data"] or {}).get("payNo")
    C.call("POST", "/payments/%s/confirm" % payno, user["token"])
    od = (C.call("GET", "/orders/%s" % ono, user["token"])["data"] or {})
    log("    实付=%.2f deliveryMode=%s pickingStarted=%s shipTime=%s（取消分支%s）"
        % (pay_amount, od.get("deliveryMode"), od.get("pickingStarted"), od.get("shipTime"),
           "可达" if (od.get("status") == "PAID" and not od.get("shipTime") and not od.get("pickingStarted")) else "被业务态拦住"))
    items = od.get("items") or []
    if not items:
        log("    明细读回为空，跳过")
        return
    pr = C.call("POST", "/orders/%s/refund/apply" % ono, user["token"],
                json={"reason": "rtm5 部分退款", "lines": [{"orderItemId": items[0]["id"], "quantity": 1}]})
    au = C.call("POST", "/merchant/orders/%s/refund/audit" % ono, shop["token"],
                json={"approve": True, "remark": "rtm5 同意部分退款"})
    p1, r1, _ = refunds_of(C, admin["token"], oid, ono)
    log("    部分退款 申请=%s 审核=%s → payment累计=%.2f 退款单累计=%.2f" % (pr["code"], au["code"], p1, r1))

    time.sleep(10.5)
    cx = cancel_fn(ono)
    log("    取消 -> code=%s %s" % (cx["code"], (cx["msg"] or "")[:60]))
    p2, r2, rows2 = refunds_of(C, admin["token"], oid, ono)
    st = (C.call("GET", "/orders/%s" % ono, user["token"])["data"] or {})
    log("    取消后订单状态=%s refundStatus=%s order.refundAmount=%s" % (
        st.get("status"), st.get("refundStatus"), st.get("refundAmount")))
    log("    退款流水:\n%s" % (rows2 or "(无)"))
    log("    累计：payment=%.2f 退款单=%.2f 实付=%.2f" % (p2, r2, pay_amount))

    over = max(p2, r2) - pay_amount
    if over > 0.005:
        finding("P1-严重", "T17", "部分退款后再取消仍按全额实付退款 → 累计退款超出实付",
                "%s｜order=%s 实付=%.2f，取消后 payment 累计退款=%.2f、退款单累计=%.2f（超出 %.2f）"
                % (who, ono, pay_amount, p2, r2, over),
                "同一订单退两次全额，直接资损；该分支还按 status='SUCCESS' 找支付单，"
                "部分退款后支付单已是 PARTIALLY_REFUNDED，导致支付单永远不停在已退款态",
                "web-preview/routes/order.js 用户取消 PAID 分支与 routes/merchant.js 商家缺货关单分支，"
                "退款额硬取 o.payAmount，未走 R.remainingRefundable 封顶（Java OrderServiceImpl 已有 R-01 口径）",
                "两处改为 refundAmount = R.remainingRefundable(o)，≤0 时拒绝取消；支付单查找放宽到 "
                "['SUCCESS','PARTIALLY_REFUNDED'] 并累加 refundAmount")
    elif st.get("status") == "CANCELLED":
        log("    [%s] 防护有效：累计退款 %.2f ≤ 实付 %.2f" % (label, max(p2, r2), pay_amount))
    else:
        log("    [%s] 本场景未触达取消分支（被业务态拦截），不判防护" % label)


def run_side(C, label):
    log("")
    log("=" * 78)
    log("%s：T17 部分退款后取消整单，退款额是否按剩余可退封顶" % label)
    log("=" * 78)
    shop = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {})
    admin = (C.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
    if not shop.get("token") or not admin.get("token"):
        log("  商家/管理员登录失败，跳过 %s" % label)
        return
    user = mkuser(C)
    pid = make_product(C, shop)
    if not user or not pid:
        return
    scenario(C, label, shop, admin, user, pid, "用户取消已支付订单",
             lambda ono: C.call("POST", "/orders/%s/cancel" % ono, user["token"], params={"reason": "rtm5 部分退款后取消"}))
    time.sleep(10.5)
    scenario(C, label, shop, admin, user, pid, "商家缺货关单",
             lambda ono: C.call("POST", "/merchant/orders/%s/cancel" % ono, shop["token"], json={"reason": "rtm5 缺货关单"}))


def cleanup_java():
    log("")
    log("== Java 夹具清理（rtm5_ 前缀）==")
    uids = sql("select group_concat(id) from `user` where username like 'rtm5_%%'")
    pids = sql("select group_concat(id) from product where name like 'rtm5_%%'")
    oids = sql("select group_concat(o.id) from `order` o join `user` u on u.id=o.user_id where u.username like 'rtm5_%%'")
    for s in ([
        "delete from order_refund_item where refund_id in (select id from order_refund where order_id in (%s))" % oids,
        "delete from order_refund where order_id in (%s)" % oids,
        "delete from aftersale_evidence where ticket_id in (select id from aftersale_ticket where order_id in (%s))" % oids,
        "delete from aftersale_ticket where order_id in (%s)" % oids,
        "delete from invoice where order_id in (%s)" % oids,
        "delete from payment where order_id in (%s)" % oids,
        "delete from logistics_order where order_id in (%s)" % oids,
        "delete from order_item where order_id in (%s)" % oids,
        "delete from `order` where id in (%s)" % oids] if oids and oids != "NULL" else []) + ([
        "delete from points_ledger where user_id in (%s)" % uids,
        "delete from user_coupon where user_id in (%s)" % uids,
        "delete from notification where user_id in (%s)" % uids,
        "delete from address where user_id in (%s)" % uids,
        "delete from behavior_event where user_id in (%s)" % uids,
        "delete from `user` where id in (%s)" % uids] if uids and uids != "NULL" else []) + ([
        "delete from product where id in (%s)" % pids] if pids and pids != "NULL" else []):
        sql(s)
    log("  rtm5_ 用户残留=%s 商品残留=%s" % (
        sql("select count(*) from `user` where username like 'rtm5_%%'"),
        sql("select count(*) from product where name like 'rtm5_%%'")))


def main():
    log("# T17 部分退款后取消退款封顶探针 %s" % time.strftime("%F %T"))
    try:
        run_side(Api(JAVA), "Java :8091")
        run_side(Api(NODE), "Node 镜像 :3163")
    finally:
        cleanup_java()
    log("")
    log("=" * 78)
    log("结论：发现 %d 项" % len(FINDINGS))
    for f in FINDINGS:
        log("  %s %s %s" % f)
    _lf.close()


if __name__ == "__main__":
    main()
