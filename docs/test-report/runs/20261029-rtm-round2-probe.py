#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队第二轮：发票净额 / 券叠加口径 / 商家商品字段边界（授权自检）
目标：Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 镜像 :3163
纪律：夹具前缀 rtm2_，结束精确清理；金额断言看 DB 与读回。
"""
import io
import os
import random
import subprocess
import sys
import time

import requests
from PIL import Image

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-round2.log"
SFX = time.strftime("%H%M%S")
STATE = {"users": [], "products": [], "orders": [],
         "users_node": [], "products_node": [], "orders_node": []}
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


def mkuser(C, prefix, track):
    un = "%s_%s" % (prefix, SFX)
    phone = "137" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  注册失败 %s -> %s%s" % (un, r["code"], r["msg"]))
        return None
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    uid = (C.call("GET", "/auth/profile", tok)["data"] or {}).get("id")
    addr = C.call("POST", "/addresses", tok, json={
        "receiver": "rtm2", "phone": phone, "province": "四川省", "city": "成都市",
        "district": "武侯区", "detail": "rtm2 测试路 1 号", "inColdZone": 1, "isDefault": 1})["data"]
    track.append(uid)
    return {"token": tok, "id": uid, "addr": addr, "name": un}


def png200():
    buf = io.BytesIO()
    Image.new("RGB", (200, 200), (200, 80, 60)).save(buf, "PNG")
    return buf.getvalue()


def make_weight_product(C, shop, price, spec, tol, track):
    r = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm2_称重_%s" % SFX, "categoryId": 1, "price": price, "stock": 100,
        "unit": "份", "specWeight": spec, "weightTolerance": tol, "mainImage": "/products/apple.jpg"})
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
        return None
    track.append(o["data"]["id"])
    ono, oid = o["data"]["orderNo"], o["data"]["id"]
    payno = (C.call("POST", "/payments/create", user["token"], json={"orderId": oid})["data"] or {}).get("payNo")
    C.call("POST", "/payments/%s/confirm" % payno, user["token"])
    C.call("POST", "/orders/%s/ship" % ono, shop["token"])
    return {"orderNo": ono, "id": oid, "payAmount": o["data"]["payAmount"]}


def run_side(C, label, users_track, products_track, orders_track):
    log("")
    log("=" * 78)
    log("%s：T11 发票净额 / T12 券叠加 / T13 商家商品字段" % label)
    log("=" * 78)
    shop = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {})
    if not shop.get("token"):
        log("  演示商家登录失败，跳过 %s" % label)
        return

    # T13 商家商品字段：负数价格/库存、0 标重必须被拒
    bad_cases = [
        ("price=-1", {"name": "rtm2_neg", "categoryId": 1, "price": -1, "stock": 5}, "售价"),
        ("stock=-5", {"name": "rtm2_neg", "categoryId": 1, "price": 10, "stock": -5}, "库存"),
        ("specWeight=0", {"name": "rtm2_neg", "categoryId": 1, "price": 10, "stock": 5, "specWeight": 0}, "标重"),
    ]
    for tag, body, expect in bad_cases:
        r = C.call("POST", "/merchant/products", shop["token"], json=body)
        ok = r["code"] != 200 and expect in (r["msg"] or "")
        log("  [%s] %-14s -> code=%s msg=%s %s" % (label, tag, r["code"], (r["msg"] or "")[:36], "[已拦截]" if ok else "[确认缺陷]"))
        if not ok and r["code"] == 200:
            finding("P2", "T13", "%s 商家商品字段 %s 未校验" % (label, tag),
                    "创建成功 id=%s" % ((r["data"] or {}).get("id")), "负价/负库存进入商品池", "MerchantProductForm 缺约束", "补 JSR-303")

    # 正例：合法标重/偏差率必须真正落库（旧实现接受但静默丢弃，WEIGHT 工单退化成整件退款）
    r = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm2_标重落库_%s" % SFX, "categoryId": 1, "price": 10, "stock": 5,
        "specWeight": 500, "weightTolerance": 0.06, "mainImage": "/products/apple.jpg"})
    vo = r["data"] or {}
    if r["code"] == 200 and vo.get("id"):
        products_track.append(vo["id"])
    keep = r["code"] == 200 and int(vo.get("specWeight") or 0) == 500 and abs(float(vo.get("weightTolerance") or 0) - 0.06) < 1e-9
    log("  [%s] 合法标重落库 -> code=%s specWeight=%s tolerance=%s %s" % (
        label, r["code"], vo.get("specWeight"), vo.get("weightTolerance"), "[已拦截]" if keep else "[确认缺陷]"))
    if r["code"] == 200 and not keep:
        finding("P2", "T13", "%s 商家商品标重被接受但未保存" % label,
                "specWeight=500 提交后返回 %s" % vo.get("specWeight"), "缺重赔付基准缺失，WEIGHT 工单退化为整件退款",
                "商品字段映射缺 specWeight/weightTolerance", "补齐字段映射")

    # T11 发票净额：缺重补差后再开票，票面应等于净支付额
    user = mkuser(C, "rtm2_inv", users_track)
    pid = make_weight_product(C, shop, 40, 500, 0.05, products_track)
    if not user or not pid:
        return
    od = buy_pay_ship(C, user, shop, pid, 2, orders_track)
    if not od:
        log("  下单失败，T11 跳过")
        return
    up = C.call("POST", "/aftersale/evidence", user["token"], files={"file": ("rtm2.png", png200(), "image/png")})
    item = (C.call("GET", "/orders/%s" % od["orderNo"], user["token"])["data"].get("items") or [{}])[0].get("id")
    t = C.call("POST", "/aftersale/apply", user["token"], json={
        "orderNo": od["orderNo"], "orderItemId": item, "type": "WEIGHT", "quantity": 1,
        "actualWeight": 1, "reason": "rtm2 缺重实测仅 1g", "evidenceUrls": [up["data"]] if up.get("data") else []})
    if t["code"] != 200:
        log("  缺重工单失败: %s" % t["msg"])
        return
    # Node 是内存态镜像，没有 MySQL 可查；必须从 /aftersale/my 读回工单
    # （之前用 sql() 查空把补偿当 0，发票 42.08 被误报成「虚高」，假 FAIL）
    tno = t["data"]["ticketNo"]
    if C.base == JAVA:
        row = sql("select status,refund_diff,auto_approved from aftersale_ticket where ticket_no='%s'" % tno)
    else:
        mine = C.call("GET", "/aftersale/my", user["token"])["data"] or []
        hit = next((x for x in mine if x.get("ticketNo") == tno), {})
        row = "%s\t%s\t%s" % (hit.get("status"), hit.get("refundDiff"), hit.get("autoApproved"))
    inv = C.call("POST", "/invoices", user["token"], json={"orderNo": od["orderNo"], "type": "PERSONAL", "title": "rtm2个人"})
    amount = (inv["data"] or {}).get("amount")
    paid = float(od["payAmount"] or 0)
    st = (row.split("\t")[0] if "\t" in row else "").strip()
    comp = float((row.split("\t")[1] if "\t" in row and row.split("\t")[1] else 0) or 0)
    net = round(paid - comp, 2)
    log("  [%s] 订单实付=%.2f 工单=%s 发票金额=%s 应有净额=%.2f" % (label, paid, row.replace("\t", " | "), amount, net))
    if st != "REFUNDED":
        log("  [%s] 工单未自动赔付（status=%s），净额断言跳过" % (label, st))
    elif amount is not None and abs(float(amount) - net) > 0.011:
        finding("P3", "T11", "%s 缺重补差后发票金额偏离净支付额" % label,
                "实付 %.2f，补偿 %.2f，发票 %.2f（应 %.2f）" % (paid, comp, float(amount), net),
                "票面与实际净支付不符，可用于超额报销/税前扣除", "InvoiceServiceImpl.apply 只扣 partialRefundAmount",
                "开票金额改取「实付 - 全部退款/补偿」")
    else:
        log("  [%s] T11 [已拦截] 发票金额=净支付额" % label)

    # T12 券叠加：同一张券重复传两次只应抵扣一次
    user2 = mkuser(C, "rtm2_cp", users_track) if C.base == JAVA else mkuser(C, "rtm2_cp", users_track)
    if not user2:
        return
    C.call("POST", "/coupons/claim", user2["token"], json={"templateId": 2})
    mine = C.call("GET", "/coupons/my", user2["token"], params={"status": "UNUSED"})["data"] or []
    if not mine:
        log("  [%s] 无可用券，T12 跳过" % label)
        return
    cid = mine[0]["id"]
    o = C.call("POST", "/orders", user2["token"], json={
        "addressId": user2["addr"], "productId": products_track[-1] if products_track else 1,
        "quantity": 2, "couponIds": [cid, cid]})
    if not o["data"]:
        log("  [%s] 叠单失败: %s" % (label, o["msg"]))
        return
    orders_track.append(o["data"]["id"])
    disc = float(o["data"].get("couponDiscount") or 0)
    log("  [%s] 重复券 [id,%d] 两次 -> discount=%.2f %s" % (label, cid, disc, "[已拦截]" if disc <= 10.01 else "[确认缺陷]"))
    if disc > 10.01:
        finding("P2", "T12", "%s 同一张券重复提交被抵扣两次" % label,
                "couponIds=[%d,%d] discount=%.2f" % (cid, cid, disc), "0 元购/资损", "券未去重", "按 couponId 去重")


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
        sql(s)
    log("  剩余: rtm2用户=%s 订单=%s 商品=%s" % (
        sql("select count(*) from user where username like 'rtm2\\_%%'"),
        sql("select count(*) from `order` where id in (%s)" % onos),
        sql("select count(*) from product where name like 'rtm2\\_%%'")))


def main():
    log("")
    log("#" * 78)
    log("# 红队第二轮 SFX=%s" % SFX)
    log("#" * 78)
    J = Api(JAVA)
    N = Api(NODE)
    run_side(J, "Java", STATE["users"], STATE["products"], STATE["orders"])
    try:
        run_side(N, "Node", STATE["users_node"], STATE["products_node"], STATE["orders_node"])
    except Exception as e:
        log("  Node 侧异常: %s" % e)
    cleanup()
    log("")
    log("=" * 78)
    log("发现汇总（%d 项）" % len(FINDINGS))
    for sev, tid, title in FINDINGS:
        log("  %s [%s] %s" % (tid, sev, title))
    log("=== 第二轮探针结束 ===")


if __name__ == "__main__":
    main()
