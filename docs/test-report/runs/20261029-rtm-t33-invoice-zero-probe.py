#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T33：可开票金额归零后的发票申请（授权自检）

Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 镜像 :3163。
链路：下单 2（¥80）→ 支付 → 用户部分退款 ¥40 → 平台补差 ¥40（remainingRefundable 归零，
     订单仍是 COMPLETED/SHIPPED 等可开票状态）→ 用户申请发票。
判据：Java apply 里 amount<=0 显式拒绝（InvoiceServiceImpl:60-62）；镜像 user.js:413-441
     没有 amount<=0 拒绝分支 → 预期开出 ¥0 的 APPLIED 票并通知管理员，还能被开具。
纪律：夹具前缀 rtm13_（避开与 T22/T32 撞号的 rtm9_，见报告踩坑 9）；Java 侧按前缀清理。
"""
import random
import subprocess
import time

import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-t33-invoice-zero.log"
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


def check_item(title, evidence):
    log("  [检查项] %s ｜ %s" % (title, evidence))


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


def mkuser(C, tag):
    un = "rtm13_cx_%s_%s" % (tag, SFX)
    phone = "138" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  注册失败 -> %s %s" % (r["code"], r["msg"]))
        return None
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    addr = C.call("POST", "/addresses", tok, json={
        "receiver": "rtm13", "phone": phone, "province": "北京市", "city": "北京",
        "district": "朝阳区", "detail": "rtm13 测试路 1 号", "inColdZone": 1, "isDefault": 1})["data"]
    return {"token": tok, "addr": addr, "name": un}


def run_side(C, label):
    log("")
    log("=" * 78)
    log("%s：T33 可开票金额归零后的发票申请" % label)
    log("=" * 78)
    shop = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {})
    admin = (C.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
    user = mkuser(C, "a")
    if not shop.get("token") or not admin.get("token") or not user:
        log("  登录/注册失败，跳过 %s" % label)
        return
    pr = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm13_零票_%s_%s" % (SFX, label[:2]), "categoryId": 1, "price": 40, "stock": 100,
        "unit": "份", "mainImage": "/products/apple.jpg"})
    pid = (pr["data"] or {}).get("id")
    if not pid:
        log("  建商品失败: %s" % pr["msg"])
        return
    C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
    o = C.call("POST", "/orders", user["token"],
               json={"addressId": user["addr"], "productId": pid, "quantity": 2})
    if not o["data"]:
        log("  下单失败: %s" % o["msg"])
        return
    oid, ono = o["data"]["id"], o["data"]["orderNo"]
    payno = (C.call("POST", "/payments/create", user["token"], json={"orderId": oid})["data"] or {}).get("payNo")
    C.call("POST", "/payments/%s/confirm" % payno, user["token"])
    items = ((C.call("GET", "/orders/%s" % ono, user["token"])["data"] or {}).get("items") or [])
    pay_amount = (C.call("GET", "/orders/%s" % ono, user["token"])["data"] or {}).get("payAmount")

    # 部分退款 1 件（≈ ¥40），再部分退款剩余 1 件 → 累计退款 = 实付，remainingRefundable 归零
    # （PARTIAL 分支不改变订单状态，状态仍停在可开票列表内，正好隔离「状态门」只测「金额门」）
    r1 = C.call("POST", "/orders/%s/refund/apply" % ono, user["token"],
                json={"reason": "rtm13 部分退款", "lines": [{"orderItemId": items[0]["id"], "quantity": 1}]})
    a1 = C.call("POST", "/merchant/orders/%s/refund/audit" % ono, shop["token"],
                json={"approve": True, "remark": "rtm13 同意部分退款1"})
    r2 = C.call("POST", "/orders/%s/refund/apply" % ono, user["token"],
                json={"reason": "rtm13 部分退款剩余", "lines": [{"orderItemId": items[0]["id"], "quantity": 1}]})
    a2 = C.call("POST", "/merchant/orders/%s/refund/audit" % ono, shop["token"],
                json={"approve": True, "remark": "rtm13 同意部分退款2"})
    detail = (C.call("GET", "/orders/%s" % ono, user["token"])["data"] or {})
    remain = round(float(pay_amount or 0) - float(detail.get("partialRefundAmount") or 0), 2)
    log("  两次部分退款(%s/%s %s/%s) → payAmount=%s partialRefund=%s 剩余可退=%s 状态=%s"
        % (r1["code"], a1["code"], r2["code"], a2["code"],
           pay_amount, detail.get("partialRefundAmount"), remain, detail.get("status")))
    if remain > 0:
        log("  净额未归零，本场景不判")
        C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 0})
        return

    inv = C.call("POST", "/invoices", user["token"],
                 json={"orderNo": ono, "type": "PERSONAL", "title": "rtm13 个人抬头"})
    log("  发票申请：code=%s msg=%s" % (inv["code"], (inv.get("msg") or "")[:30]))
    if inv["code"] == 200 and inv["data"] is not None:
        inv_id = inv["data"].get("id")
        log("  开出的票：amount=%s status=%s id=%s" % (inv["data"].get("amount"), inv["data"].get("status"), inv_id))
        iss = C.call("POST", "/admin/invoices/%s/issue" % inv_id, admin["token"])
        log("  管理员开具：code=%s msg=%s" % (iss["code"], (iss.get("msg") or "")[:30]))
        back = C.call("GET", "/invoices/order/%s" % ono, user["token"])
        log("  读回：amount=%s status=%s" % ((back["data"] or {}).get("amount"), (back["data"] or {}).get("status")))
        amt = float(inv["data"].get("amount") or 0)
        if amt <= 0:
            finding("P3-低危", "T33",
                    "可开票金额归零（全额退款/补偿）后镜像仍受理发票申请并开出 ¥0 票",
                    "%s 侧｜订单 %s 实付 ¥%s，部分退 + 补差后净额=0（状态 %s 仍可开票），"
                    "申请 code=200、票面 amount=%s，管理员开具 code=%s"
                    % (label, ono, pay_amount, detail.get("status"), inv["data"].get("amount"), iss["code"]),
                    "¥0 票进入待开列表并通知管理员，票面金额与交易实质不符（税务口径噪声）；"
                    "Java 同场景在申请时即拒绝（amount<=0 → 「该订单已全额退款，无可开票金额」），两侧行为分叉",
                    "web-preview/routes/user.js:/api/invoices（:413-441）计算 amount 后没有 <=0 拒绝分支，"
                    "直接落库；Java InvoiceServiceImpl:60-62 有显式拒绝",
                    "镜像 apply 补上 `if (amount <= 0) throw biz('该订单已全额退款，无可开票金额')`，文案与 Java 一致")
    else:
        log("  %s 侧按净额归零拒绝开票（防护有效）：%s" % (label, (inv.get("msg") or "")[:40]))

    # 清理镜像侧探针商品（下架即可，PERSIST=0 实例本身一次性）
    C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 0})


def cleanup_java():
    log("")
    log("== Java 夹具清理（rtm13_ 前缀）==")
    uids = sql("select group_concat(id) from `user` where username like 'rtm13_%%'")
    pids = sql("select group_concat(id) from product where name like 'rtm13_%%'")
    oids = sql("select group_concat(o.id) from `order` o join `user` u on u.id=o.user_id where u.username like 'rtm13_%%'")
    stmts = []
    if oids and oids != "NULL":
        stmts += [
            "delete from invoice where order_id in (%s)" % oids,
            "delete from order_refund_item where refund_id in (select id from order_refund where order_id in (%s))" % oids,
            "delete from order_refund where order_id in (%s)" % oids,
            "delete from aftersale_evidence where ticket_id in (select id from aftersale_ticket where order_id in (%s))" % oids,
            "delete from aftersale_ticket where order_id in (%s)" % oids,
            "delete from payment where order_id in (%s)" % oids,
            "delete from logistics_order where order_id in (%s)" % oids,
            "delete from order_item where order_id in (%s)" % oids,
            "delete from stock_log where biz_no in (select order_no from `order` where id in (%s))" % oids,
            "delete from sales_daily where stat_date=curdate() and product_id in (select distinct product_id from order_item where order_id in (%s))" % oids,
            "delete from `order` where id in (%s)" % oids,
        ]
    if uids and uids != "NULL":
        stmts += [
            "delete from points_ledger where user_id in (%s)" % uids,
            "delete from user_coupon where user_id in (%s)" % uids,
            "delete from notification where user_id in (%s)" % uids,
            "delete from behavior_event where user_id in (%s)" % uids,
            "delete from address where user_id in (%s)" % uids,
            "delete from `user` where id in (%s)" % uids,
        ]
    if pids and pids != "NULL":
        stmts += ["delete from product where id in (%s)" % pids,
                  "delete from sales_daily where product_id in (%s)" % pids]
    for s in stmts:
        sql(s)
    log("  rtm13_ 用户残留=%s 商品残留=%s" % (
        sql("select count(*) from `user` where username like 'rtm13_%%'"),
        sql("select count(*) from product where name like 'rtm13_%%'")))


def main():
    log("# T33 零票面发票申请探针 %s" % time.strftime("%F %T"))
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
