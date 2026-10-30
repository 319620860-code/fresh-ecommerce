#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T19：订单先部分退款（支付单转 PARTIALLY_REFUNDED）后再走售后极速赔，
赔付是否仍记入支付单退款累计（账实一致；授权自检）。
对照三侧：Java :8091（库 fresh_ecommerce_rt14）、Node 镜像修复前 :3172、修复后 :3163。
链路：下单 2 件 → 支付 → 商家发货 → 部分退款 1 件并审核 → 上传凭证 → 售后极速赔第 2 件。
判据：支付单 refundAmount 应 = 部分退款 40 + 赔付 40 = 80；只停在 40 即漏记。
纪律：夹具前缀 rtm6_，Java 侧按前缀清理；Node 侧只读导出，不写盘。
"""
import base64
import random
import subprocess
import time

import requests

JAVA = "http://localhost:8091/api"
OLD = "http://localhost:3172/api"
NEW = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-t19.log"
SFX = time.strftime("%H%M%S")
FINDINGS = []

# 1x1 PNG，凭证上传只校验魔数
PNG = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")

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


def _tk_amount(tk):
    """工单串 status|autoApproved|applyAmount 中取金额，容错非数字"""
    try:
        return float((tk or "").split("|")[2])
    except (IndexError, ValueError):
        return 0.0


def sql(q):
    r = subprocess.run(["mysql", "-uroot", "-p123456", "--default-character-set=utf8", DB, "-N", "-e", q],
                       capture_output=True)
    return r.stdout.decode("utf-8", "replace").strip()


class Api:
    def __init__(self, base, java):
        self.base = base
        self.java = java

    def call(self, method, path, token=None, params=None, **kw):
        h = {"Authorization": "Bearer " + token} if token else {}
        r = requests.request(method, self.base + path, headers=h, params=params, timeout=30, **kw)
        try:
            j = r.json()
        except Exception:
            return {"http": r.status_code, "code": None, "msg": r.text[:120], "data": None}
        return {"http": r.status_code, "code": j.get("code"), "msg": j.get("message") or "", "data": j.get("data")}

    def pay_state(self, oid):
        """支付单累计退款 + 订单侧累计（部分退款/赔付）"""
        if self.java:
            pay = sql("select coalesce(sum(refund_amount),0) from payment where order_id=%s" % oid)
            pr = sql("select coalesce(partial_refund_amount,0), coalesce(refund_amount,0),"
                     " refund_status from `order` where id=%s" % oid)
            return float(pay or 0), pr.replace("\t", " / ")
        admin = (self.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
        st = (self.call("GET", "/system/export", admin.get("token"))["data"] or {})
        pays = [p for p in (st.get("payments") or []) if p.get("orderId") == oid]
        pay_sum = sum(float(p.get("refundAmount") or 0) for p in pays)
        o = next((x for x in (st.get("orders") or []) if x.get("id") == oid), {})
        return pay_sum, "%s / %s / %s" % (o.get("partialRefundAmount"), o.get("compensateAmount"), o.get("refundStatus"))


def mkuser(C):
    un = "rtm6_cx_%s" % SFX
    phone = "136" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  注册失败 -> %s %s" % (r["code"], r["msg"]))
        return None
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    addr = C.call("POST", "/addresses", tok, json={
        "receiver": "rtm6", "phone": phone, "province": "北京市", "city": "北京",
        "district": "朝阳区", "detail": "rtm6 测试路 1 号", "inColdZone": 1, "isDefault": 1})["data"]
    return {"token": tok, "addr": addr, "name": un}


def make_product(C, shop):
    r = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm6_漏记_%s" % SFX, "categoryId": 1, "price": 40, "stock": 100,
        "unit": "份", "mainImage": "/products/apple.jpg"})
    if not r["data"]:
        log("  建商品失败: %s" % r["msg"])
        return None
    pid = r["data"]["id"]
    C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
    return pid


def run_side(C, label):
    log("")
    log("=" * 78)
    log("%s：T19 部分退款后极速赔是否记入支付单累计" % label)
    log("=" * 78)
    shop = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {})
    if not shop.get("token"):
        log("  商家登录失败，跳过 %s" % label)
        return
    user = mkuser(C)
    pid = make_product(C, shop)
    if not user or not pid:
        return
    o = C.call("POST", "/orders", user["token"],
               json={"addressId": user["addr"], "productId": pid, "quantity": 2})
    if not o["data"]:
        log("  下单失败: %s" % o["msg"])
        return
    oid, ono = o["data"]["id"], o["data"]["orderNo"]
    payno = (C.call("POST", "/payments/create", user["token"], json={"orderId": oid})["data"] or {}).get("payNo")
    C.call("POST", "/payments/%s/confirm" % payno, user["token"])
    sh = C.call("POST", "/orders/%s/ship" % ono, shop["token"])
    od = (C.call("GET", "/orders/%s" % ono, user["token"])["data"] or {})
    items = od.get("items") or []
    log("  实付=%.2f 发货=%s 订单状态=%s 明细=%d 行" % (float(o["data"]["payAmount"]), sh["code"], od.get("status"), len(items)))
    if not items:
        log("  明细读回为空，跳过")
        return

    # 1) 退第 1 行 → 支付单转 PARTIALLY_REFUNDED
    pr = C.call("POST", "/orders/%s/refund/apply" % ono, user["token"],
                json={"reason": "rtm6 部分退款", "lines": [{"orderItemId": items[0]["id"], "quantity": 1}]})
    au = C.call("POST", "/merchant/orders/%s/refund/audit" % ono, shop["token"],
                json={"approve": True, "remark": "rtm6 同意部分退款"})
    p1, s1 = C.pay_state(oid)
    log("  部分退款 申请=%s 审核=%s → 支付单累计=%.2f｜订单侧(部分/赔付/状态)=%s" % (pr["code"], au["code"], p1, s1))
    if p1 <= 0:
        log("  部分退款未生效，后续判定无意义，跳过")
        return

    # 2) 对同一行的剩余数量走售后极速赔（≤50 元 + 有凭证）
    ev = C.call("POST", "/aftersale/evidence", user["token"],
                files={"file": ("rtm6_%s.png" % SFX, PNG, "image/png")})
    ap = C.call("POST", "/aftersale/apply", user["token"], json={
        "orderNo": ono, "orderItemId": items[0]["id"], "quantity": 1, "type": "QUALITY",
        "reason": "rtm6 商品变质有异味无法食用", "evidenceUrls": [ev["data"]] if ev["data"] else []})
    p2, s2 = C.pay_state(oid)
    tk = None
    if C.java:
        tk = sql("select concat(status,'|',auto_approved,'|',apply_amount) from aftersale_ticket "
                 "where order_id=%s order by id desc limit 1" % oid)
    else:
        admin = (C.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
        st = (C.call("GET", "/system/export", admin.get("token"))["data"] or {})
        tks = [t for t in (st.get("aftersaleTickets") or []) if t.get("orderId") == oid]
        tk = "|".join(str(t.get("status")) + "|" + str(t.get("autoApproved")) + "|" + str(t.get("applyAmount"))
                      for t in tks) if tks else None
    log("  极速赔 上传=%s 申请=%s → 工单=%s" % (ev["code"], ap["code"], (tk or "").replace("\n", " / ")))
    log("  赔付后：支付单累计=%.2f｜订单侧(部分/赔付/状态)=%s" % (p2, s2))

    # 判据：工单确实自动赔付成功（status=REFUNDED 且金额>0）时，支付单累计必须同步增长
    auto_ok = bool(tk) and "REFUNDED|1" in tk
    if auto_ok:
        gained = p2 - p1
        if gained <= 0.005:
            finding("P3-一般", "T19", "支付单已转 PARTIALLY_REFUNDED 后，售后极速赔不再记入支付单退款累计",
                    "%s｜order=%s 部分退款后支付单累计=%.2f，极速赔 %.2f 后仍=%.2f（订单侧已计赔：%s）"
                    % (label, ono, p1, _tk_amount(tk), p2, s2),
                    "对账/发票/客服口径读支付单退款额时少算一笔已发生的退款，账实不一致；"
                    "资金天花板走订单侧字段，故不构成资损，但会造成退款漏记与后续争议",
                    "web-preview/routes/order.js 售后内联赔付分支按 x.status === 'SUCCESS' 找支付单，"
                    "部分退款后支付单已是 PARTIALLY_REFUNDED，查不到即静默跳过记账",
                    "两处支付单查找放宽为 ['SUCCESS','PARTIALLY_REFUNDED']（同 lib/refund.js:123/229 口径）")
        else:
            log("    [%s] 记账一致：赔付后支付单累计 %.2f（+%.2f）与订单侧同步" % (label, p2, gained))
    else:
        log("    [%s] 工单未走自动赔付（转人工/被拒），本场景不判记账" % label)


def cleanup_java():
    log("")
    log("== Java 夹具清理（rtm6_ 前缀）==")
    uids = sql("select group_concat(id) from `user` where username like 'rtm6_%%'")
    pids = sql("select group_concat(id) from product where name like 'rtm6_%%'")
    oids = sql("select group_concat(o.id) from `order` o join `user` u on u.id=o.user_id where u.username like 'rtm6_%%'")
    stmts = []
    if oids and oids != "NULL":
        stmts += [
            "delete from order_refund_item where refund_id in (select id from order_refund where order_id in (%s))" % oids,
            "delete from order_refund where order_id in (%s)" % oids,
            "delete from aftersale_evidence where ticket_id in (select id from aftersale_ticket where order_id in (%s))" % oids,
            "delete from aftersale_ticket where order_id in (%s)" % oids,
            "delete from invoice where order_id in (%s)" % oids,
            "delete from payment where order_id in (%s)" % oids,
            "delete from logistics_order where order_id in (%s)" % oids,
            "delete from order_item where order_id in (%s)" % oids,
            "delete from `order` where id in (%s)" % oids,
        ]
    if uids and uids != "NULL":
        stmts += [
            "delete from points_ledger where user_id in (%s)" % uids,
            "delete from user_coupon where user_id in (%s)" % uids,
            "delete from notification where user_id in (%s)" % uids,
            "delete from address where user_id in (%s)" % uids,
            "delete from behavior_event where user_id in (%s)" % uids,
            "delete from `user` where id in (%s)" % uids,
        ]
    if pids and pids != "NULL":
        stmts += ["delete from product where id in (%s)" % pids]
    for s in stmts:
        sql(s)
    log("  rtm6_ 用户残留=%s 商品残留=%s" % (
        sql("select count(*) from `user` where username like 'rtm6_%%'"),
        sql("select count(*) from product where name like 'rtm6_%%'")))


def reachable(base):
    try:
        requests.post(base + "/auth/login", json={"username": "shop", "password": "123456"}, timeout=3)
        return True
    except Exception:
        return False


def main():
    log("# T19 部分退款后极速赔支付单记账探针 %s" % time.strftime("%F %T"))
    try:
        run_side(Api(JAVA, True), "Java :8091")
        time.sleep(11)
        # 修复前对照实例(:3172)是临时进程，不在时沿用 20261029-redteam-t19.log 的修复前实证
        if reachable(OLD):
            run_side(Api(OLD, False), "Node 镜像（修复前）:3172")
        else:
            log("\n[跳过] :3172 修复前对照实例未运行——修复前实证见 20261029-redteam-t19.log")
        run_side(Api(NEW, False), "Node 镜像（修复后）:3163")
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
