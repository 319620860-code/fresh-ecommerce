#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T14：开票后发生退款/赔付，票面必须跟随净支付额（授权自检）
Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 镜像 :3163。
场景 A：先开票（APPLIED）→ 缺重补差 → 原票应作废、重开按净额、开具按净额。
场景 B：先开票（APPLIED）→ 整单退款 → 原票作废、不可再开、管理端不得按原额开出。
纪律：夹具前缀 rtm3_，结束精确清理。
"""
import io
import random
import subprocess
import time

import requests
from PIL import Image

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-t14.log"
SFX = time.strftime("%H%M%S")
STATE = {"users": [], "products": [], "orders": []}
FINDINGS = []

_lf = open(LOG, "a", encoding="utf-8")


def log(msg):
    print(msg)
    _lf.write(msg + "\n")
    _lf.flush()


def finding(sev, tid, title, evidence, impact, root, fix):
    FINDINGS.append((sev, tid, title))
    log("  %s [确认缺陷 %s] %s" % (tid, sev, title))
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
        r = requests.request(method, self.base + path, headers=h, params=params, timeout=25, **kw)
        try:
            j = r.json()
        except Exception:
            return {"http": r.status_code, "code": None, "msg": r.text[:120], "data": None}
        return {"http": r.status_code, "code": j.get("code"), "msg": j.get("message") or "", "data": j.get("data")}


def png200():
    buf = io.BytesIO()
    Image.new("RGB", (200, 200), (200, 80, 60)).save(buf, "PNG")
    return buf.getvalue()


def mkuser(C, track):
    un = "rtm3_inv_%s" % SFX
    phone = "138" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  注册失败 %s -> %s%s" % (un, r["code"], r["msg"]))
        return None
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    uid = (C.call("GET", "/auth/profile", tok)["data"] or {}).get("id")
    addr = C.call("POST", "/addresses", tok, json={
        "receiver": "rtm3", "phone": phone, "province": "四川省", "city": "成都市",
        "district": "武侯区", "detail": "rtm3 测试路 1 号", "inColdZone": 1, "isDefault": 1})["data"]
    track.append(uid)
    return {"token": tok, "id": uid, "addr": addr, "name": un}


def make_weight_product(C, shop, track):
    r = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm3_称重_%s" % SFX, "categoryId": 1, "price": 40, "stock": 100,
        "unit": "份", "specWeight": 500, "weightTolerance": 0.05, "mainImage": "/products/apple.jpg"})
    if not r["data"]:
        log("  建称重商品失败: %s" % r["msg"])
        return None
    pid = r["data"]["id"]
    C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
    track.append(pid)
    return pid


def buy_pay_ship(C, user, shop, pid, qty, track):
    o = C.call("POST", "/orders", user["token"], json={"addressId": user["addr"], "productId": pid, "quantity": qty})
    if not o["data"]:
        log("  下单失败: %s" % o["msg"])
        return None
    track.append(o["data"]["id"])
    ono, oid = o["data"]["orderNo"], o["data"]["id"]
    payno = (C.call("POST", "/payments/create", user["token"], json={"orderId": oid})["data"] or {}).get("payNo")
    C.call("POST", "/payments/%s/confirm" % payno, user["token"])
    C.call("POST", "/orders/%s/ship" % ono, shop["token"])
    return {"orderNo": ono, "id": oid, "payAmount": float(o["data"]["payAmount"] or 0)}


def inv_list(C, user, order_no):
    for inv in C.call("GET", "/invoices/my", user["token"])["data"] or []:
        if inv.get("orderNo") == order_no:
            return inv
    return None


def run_side(C, label, users, products, orders):
    log("")
    log("=" * 78)
    log("%s：T14 开票后退款/赔付，票面必须为净支付额" % label)
    log("=" * 78)
    shop = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {})
    admin = (C.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
    if not shop.get("token") or not admin.get("token"):
        log("  演示商家/管理员登录失败，跳过 %s" % label)
        return
    user = mkuser(C, users)
    pid = make_weight_product(C, shop, products)
    if not user or not pid:
        return

    # ---------- 场景 A：先开票 → 缺重补差 ----------
    od = buy_pay_ship(C, user, shop, pid, 2, orders)
    if not od:
        return
    inv = C.call("POST", "/invoices", user["token"], json={
        "orderNo": od["orderNo"], "type": "PERSONAL", "title": "rtm3个人"})
    amt0 = float((inv["data"] or {}).get("amount") or 0)
    log("  [%s] A1 先开票：实付=%.2f 票面=%.2f %s" % (label, od["payAmount"], amt0, "[一致]" if abs(amt0 - od["payAmount"]) < 0.011 else "[异常]"))
    up = C.call("POST", "/aftersale/evidence", user["token"], files={"file": ("rtm3.png", png200(), "image/png")})
    item = (C.call("GET", "/orders/%s" % od["orderNo"], user["token"])["data"].get("items") or [{}])[0].get("id")
    t = C.call("POST", "/aftersale/apply", user["token"], json={
        "orderNo": od["orderNo"], "orderItemId": item, "type": "WEIGHT", "quantity": 1,
        "actualWeight": 1, "reason": "rtm3 缺重实测仅 1g", "evidenceUrls": [up["data"]] if up.get("data") else []})
    if t["code"] != 200:
        log("  A2 缺重工单失败: %s" % t["msg"])
        return
    tno = (t["data"] or {}).get("ticketNo")
    if C.base == JAVA:
        row = sql("select status,refund_diff from aftersale_ticket where ticket_no='%s'" % tno)
        st, comp = (row.split("\t") + ["", ""])[:2]
    else:
        mine = C.call("GET", "/aftersale/my", user["token"])["data"] or []
        hit = next((x for x in mine if x.get("ticketNo") == tno), {})
        st, comp = hit.get("status"), str(hit.get("refundDiff") or 0)
    comp = float(comp or 0)
    net = round(od["payAmount"] - comp, 2)
    log("  [%s] A2 缺重工单 status=%s 补差=%.2f 净支付额=%.2f" % (label, st, comp, net))

    old = inv_list(C, user, od["orderNo"])
    stat = (old or {}).get("status") or "NULL"
    ok_cancel = stat == "CANCELLED"
    log("  [%s] A3 补差后原票状态=%s %s" % (label, stat, "[已作废]" if ok_cancel else "[确认缺陷]"))
    if not ok_cancel:
        finding("P3", "T14", "%s 退款/赔付后待开发票未作废" % label,
                "发票 id=%s status=%s（补差 %.2f 后应作废）" % ((old or {}).get("id"), stat, comp),
                "管理端可沿用原金额开具，票面高于净支付额", "cancelInvoicesOnRefund 只红冲 ISSUED / 赔付未作废",
                "退款与赔付路径都作废 APPLIED+ISSUED，开具时二次核算净额")

    inv2 = C.call("POST", "/invoices", user["token"], json={
        "orderNo": od["orderNo"], "type": "PERSONAL", "title": "rtm3重开"})
    amt2 = float((inv2["data"] or {}).get("amount") or 0)
    ok2 = inv2["code"] == 200 and abs(amt2 - net) < 0.011
    log("  [%s] A4 重新开票：票面=%.2f 净额=%.2f %s" % (label, amt2, net, "[一致]" if ok2 else "[确认缺陷]"))
    if not ok2:
        finding("P3", "T14", "%s 重开发票金额未按净支付额" % label,
                "重开票面 %.2f，应为 %.2f（msg=%s）" % (amt2, net, inv2["msg"][:60]),
                "票面与实际净支付不符", "开票金额取值口径", "按实付 - 全部退款/补偿")
    iid = (inv2["data"] or {}).get("id")
    if not iid:
        log("  [%s] A5 跳过：重开票未成功，无法验证开具（见 A4）" % label)
    else:
        iss = C.call("POST", "/admin/invoices/%s/issue" % iid, admin["token"])
        issued = iss["data"] or {}
        ok3 = iss["code"] == 200 and abs(float(issued.get("amount") or 0) - net) < 0.011
        log("  [%s] A5 管理端开具：code=%s 票面=%s 净额=%.2f %s" % (
            label, iss["code"], issued.get("amount"), net, "[一致]" if ok3 else "[确认缺陷]"))
        if not ok3:
            finding("P3", "T14", "%s 管理端开具金额未二次核算净额" % label,
                    "开具返回 amount=%s，应为 %.2f" % (issued.get("amount"), net),
                    "退款后仍可按申请时金额开票", "issue 不复核净支付额", "开具时重算并落库净额")

    # ---------- 场景 B：先开票 → 整单退款 ----------
    # 同用户 10 秒下单频控：不等待会让第二单被频控拦截（历史假 FAIL）
    time.sleep(10.5)
    od2 = buy_pay_ship(C, user, shop, pid, 1, orders)
    if not od2:
        return
    C.call("POST", "/invoices", user["token"], json={
        "orderNo": od2["orderNo"], "type": "PERSONAL", "title": "rtm3整单"})
    C.call("POST", "/orders/%s/refund/apply" % od2["orderNo"], user["token"], json={"reason": "rtm3 整单退款验证"})
    aud = C.call("POST", "/merchant/orders/%s/refund/audit" % od2["orderNo"], shop["token"],
                 json={"approve": True, "remark": "rtm3 同意整单退款"})
    full = inv_list(C, user, od2["orderNo"])
    fstat = (full or {}).get("status") or "NULL"
    log("  [%s] B1 整单退款 audit=%s/%s 后原票状态=%s %s" % (
        label, aud["code"], aud["msg"][:24], fstat, "[已作废]" if fstat == "CANCELLED" else "[确认缺陷]"))
    if fstat != "CANCELLED":
        finding("P2", "T14", "%s 整单退款后发票仍有效" % label,
                "发票 id=%s status=%s" % ((full or {}).get("id"), fstat),
                "已全额退款的订单仍可开出原额发票", "退款只红冲 ISSUED / 赔付未作废", "退款后作废 APPLIED+ISSUED")
    if full:
        # 已作废的票不得再开具（无论做了几层状态判断，管理端都必须在开票口拦下）
        iss2 = C.call("POST", "/admin/invoices/%s/issue" % full["id"], admin["token"])
        log("  [%s] B2 对已作废发票开具 code=%s %s" % (
            label, iss2["code"], "[已拦截]" if iss2["code"] != 200 else "[确认缺陷]"))
        if iss2["code"] == 200:
            finding("P2", "T14", "%s 已退款作废的发票仍可开具" % label,
                    "issue 返回 code=200 amount=%s" % (iss2["data"] or {}).get("amount"),
                    "零支付订单产出可报销发票", "issue 不复核净支付额", "开具时重算净额，<=0 或非 APPLIED 拒绝")
    reapply = C.call("POST", "/invoices", user["token"], json={
        "orderNo": od2["orderNo"], "type": "PERSONAL", "title": "rtm3整单重开"})
    log("  [%s] B3 已取消订单重开票 code=%s %s" % (
        label, reapply["code"], "[已拦截]" if reapply["code"] != 200 else "[确认缺陷]"))


def cleanup():
    log("")
    log("收尾：精确清理 Java 夹具（Node 为 PERSIST=0 内存态，随进程销毁）")
    uids = ",".join(str(x) for x in STATE["users"] if x) or "0"
    pids = ",".join(str(x) for x in STATE["products"] if x) or "0"
    onos = ",".join(str(x) for x in STATE["orders"] if x) or "0"
    stmts = [
        "delete from invoice where user_id in (%s)" % uids,
        "delete from order_refund_item where refund_id in (select id from order_refund where order_no in (select order_no from `order` where id in (%s)))" % onos,
        "delete from order_refund where order_no in (select order_no from `order` where id in (%s))" % onos,
        "delete from aftersale_ticket where user_id in (%s)" % uids,
        "delete from payment where order_id in (%s)" % onos,
        "delete from logistics_trace where order_id in (%s)" % onos,
        "delete from order_item_batch where order_item_id in (select id from order_item where order_id in (%s))" % onos,
        "delete from order_item where order_id in (%s)" % onos,
        "delete from `order` where id in (%s)" % onos,
        "delete from cart_item where user_id in (%s)" % uids,
        "delete from user_coupon where user_id in (%s)" % uids,
        "delete from points_ledger where user_id in (%s)" % uids,
        "delete from notification where user_id in (%s)" % uids,
        "delete from address where user_id in (%s)" % uids,
        "delete from product where id in (%s)" % pids,
        "delete from user where id in (%s)" % uids,
    ]
    for s in stmts:
        subprocess.run(["mysql", "-uroot", "-p123456", "--default-character-set=utf8", DB, "-e", s],
                       capture_output=True)
    left_u = sql("select count(*) from user where username like 'rtm3_%'")
    left_p = sql("select count(*) from product where name like 'rtm3_%'")
    log("  剩余: rtm3用户=%s 商品=%s" % (left_u, left_p))


def main():
    log("")
    log("#" * 78)
    log("# 红队 T14 探针 SFX=%s" % SFX)
    log("#" * 78)
    run_side(Api(JAVA), "Java", STATE["users"], STATE["products"], STATE["orders"])
    run_side(Api(NODE), "Node", STATE["users"], STATE["products"], STATE["orders"])
    cleanup()
    log("")
    log("=" * 78)
    log("发现汇总（%d 项）" % len(FINDINGS))
    for sev, tid, title in FINDINGS:
        log("  %s [%s] %s" % (tid, sev, title))
    log("=== T14 探针结束 ===")
    _lf.close()


if __name__ == "__main__":
    main()
