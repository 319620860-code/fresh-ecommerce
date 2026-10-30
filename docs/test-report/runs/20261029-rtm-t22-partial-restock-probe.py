#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T22：部分退款回补库存是否尊重「货已出仓」（授权自检，Java 与镜像同查）

Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 镜像 :3163。
A 对照：未发货 + 部分退款 1 件 → 库存应回补 1（合法回仓）。
B 靶点：已发货 + 部分退款 1 件 → 货已在客户手上，库存不应回补（同 R-04 口径）。
判据：B 场景库存高于发货后值 = 虚高库存 → 超卖。
纪律：夹具前缀 rtm9_，商家自建商品，跑完按前缀清理。
"""
import random
import subprocess
import time

import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-t22-partial-restock.log"
SFX = time.strftime("%H%M%S")
INIT_STOCK = 100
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

    def stock(self, admin_tok, pid):
        if self.base == JAVA:
            v = sql("select concat(stock,'|',sales) from product where id=%s" % pid)
            if not v or "|" not in v:
                return (None, None)
            a, b = v.split("|")
            return (int(a), int(b))
        st = (self.call("GET", "/system/export", admin_tok)["data"] or {})
        p = next((x for x in (st.get("products") or []) if x.get("id") == pid), None)
        return (p.get("stock"), p.get("sales")) if p else (None, None)


def mkuser(C, tag):
    un = "rtm9_cx_%s_%s" % (tag, SFX)
    phone = "136" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  注册失败 -> %s %s" % (r["code"], r["msg"]))
        return None
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    addr = C.call("POST", "/addresses", tok, json={
        "receiver": "rtm9", "phone": phone, "province": "北京市", "city": "北京",
        "district": "朝阳区", "detail": "rtm9 测试路 1 号", "inColdZone": 1, "isDefault": 1})["data"]
    return {"token": tok, "addr": addr, "name": un}


def make_product(C, shop, tag):
    m = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm9_部分退_%s_%s" % (tag, SFX), "categoryId": 1, "price": 40, "stock": INIT_STOCK,
        "unit": "份", "mainImage": "/products/apple.jpg"})
    if not m["data"]:
        log("  建商品失败: %s" % m["msg"])
        return None
    pid = m["data"]["id"]
    C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
    return pid


def paid_order(C, user, pid):
    o = C.call("POST", "/orders", user["token"], json={"addressId": user["addr"], "productId": pid, "quantity": 2})
    if not o["data"]:
        log("  下单失败: %s" % o["msg"])
        return None
    oid, ono = o["data"]["id"], o["data"]["orderNo"]
    payno = (C.call("POST", "/payments/create", user["token"], json={"orderId": oid})["data"] or {}).get("payNo")
    C.call("POST", "/payments/%s/confirm" % payno, user["token"])
    return {"id": oid, "no": ono}


def partial_one(C, shop, user, od):
    items = ((C.call("GET", "/orders/%s" % od["no"], user["token"])["data"] or {}).get("items") or [])
    if not items:
        return None, None
    ap = C.call("POST", "/orders/%s/refund/apply" % od["no"], user["token"],
                json={"reason": "rtm9 部分退款 1 件", "lines": [{"orderItemId": items[0]["id"], "quantity": 1}]})
    au = C.call("POST", "/merchant/orders/%s/refund/audit" % od["no"], shop["token"],
                json={"approve": True, "remark": "rtm9 同意部分退款"})
    return ap["code"], au["code"]


def run_case(C, ctx, admin, tag, ship_first):
    user = ctx[tag]
    pid = make_product(C, ctx["shop"], tag)
    if not user or not pid:
        return
    log("  --- %s%s：下单 2 → %s → 部分退款 1 件 ---" % (
        tag, "（靶点：已发货）" if ship_first else "（对照：未发货）", "先发货" if ship_first else "不发货"))
    od = paid_order(C, user, pid)
    if not od:
        return
    if ship_first:
        C.call("POST", "/orders/%s/ship" % od["no"], ctx["shop"]["token"])
    s_before, sales_before = C.stock(admin["token"], pid)
    ap, au = partial_one(C, ctx["shop"], user, od)
    if ap != 200 or au != 200:
        log("    部分退款链路未走通（申请=%s 审核=%s），本场景不判" % (ap, au))
        return
    s_after, sales_after = C.stock(admin["token"], pid)
    expect = s_before if ship_first else s_before + 1
    log("    退款前库存=%s 销量=%s → 退款后库存=%s 销量=%s（理论库存=%s）" % (
        s_before, sales_before, s_after, sales_after, expect))
    if s_after is not None and s_after > expect:
        finding("P1-严重", "T22", "已发货订单部分退款仍回补库存（与整单退款 R-04 口径不一致）",
                "%s｜商品 %s 发货后库存=%s，部分退款 1 件后=%s（应仍为 %s，虚高 %d）" % (
                    tag, pid, s_before, s_after, expect, s_after - expect),
                "货已出仓却凭空多 1 件可售库存；买家实际不会退回生鲜，下一单直接卖掉 → 超卖、缺货履约失败",
                "部分退款分支的库存回补没有 shipTime 门控（整单退款有），同一失效模式在正向/逆向两处只修了一半",
                "库存回补（含批次回补）与销量回退拆开：前者按 shipTime 门控，后者始终回退")
    if sales_after is not None and sales_before is not None and sales_after >= sales_before:
        finding("P2-中等", "T22", "部分退款后销量不回退 → 日均销量与以销定采虚高",
                "%s｜退款前销量=%s，退款后=%s（应 -1）" % (tag, sales_before, sales_after),
                "退款成交仍计入需求口径，采购建议跟着虚高销量走",
                "部分退款分支销量回退缺失或与库存回补同门控",
                "销量/日销汇总按退款发生额恒定回退，不受发货状态影响")


def run_side(C, label):
    log("")
    log("=" * 78)
    log("%s：T22 部分退款回补门控" % label)
    log("=" * 78)
    shop = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {})
    admin = (C.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
    if not shop.get("token") or not admin.get("token"):
        log("  商家/管理员登录失败，跳过 %s" % label)
        return
    ctx = {"shop": shop, "A": mkuser(C, "a"), "B": mkuser(C, "b")}
    if not ctx["A"] or not ctx["B"]:
        return
    run_case(C, ctx, admin, "A", False)
    time.sleep(10.5)
    run_case(C, ctx, admin, "B", True)


def cleanup_java():
    log("")
    log("== Java 夹具清理（rtm9_ 前缀）==")
    uids = sql("select group_concat(id) from `user` where username like 'rtm9_%%'")
    pids = sql("select group_concat(id) from product where name like 'rtm9_%%'")
    oids = sql("select group_concat(o.id) from `order` o join `user` u on u.id=o.user_id where u.username like 'rtm9_%%'")
    stmts = []
    if oids and oids != "NULL":
        stmts += [
            "delete from order_refund_item where refund_id in (select id from order_refund where order_id in (%s))" % oids,
            "delete from order_refund where order_id in (%s)" % oids,
            "delete from aftersale_ticket where order_id in (%s)" % oids,
            "delete from invoice where order_id in (%s)" % oids,
            "delete from payment where order_id in (%s)" % oids,
            "delete from order_item where order_id in (%s)" % oids,
            "delete from stock_log where biz_no in (select order_no from `order` where id in (%s))" % oids,
            "delete from `order` where id in (%s)" % oids,
        ]
    if uids and uids != "NULL":
        stmts += [
            "delete from points_ledger where user_id in (%s)" % uids,
            "delete from user_coupon where user_id in (%s)" % uids,
            "delete from notification where user_id in (%s)" % uids,
            "delete from address where user_id in (%s)" % uids,
            "delete from `user` where id in (%s)" % uids,
        ]
    if pids and pids != "NULL":
        stmts += ["delete from product where id in (%s)" % pids]
    for s in stmts:
        sql(s)
    log("  rtm9_ 用户残留=%s 商品残留=%s" % (
        sql("select count(*) from `user` where username like 'rtm9_%%'"),
        sql("select count(*) from product where name like 'rtm9_%%'")))


def main():
    log("# T22 部分退款回补门控探针 %s" % time.strftime("%F %T"))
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
