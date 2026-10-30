#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 T5 续2：凭证齐备的自动补差实测 + 并存工单（PENDING 不计入封顶）双赔"""
import os, random, subprocess, threading, time, traceback
import requests

JAVA = "http://localhost:8091/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-money.log"
SFX = time.strftime("%H%M%S")
ST = {"users": [], "products": [], "orders": [], "order_nos": [], "tickets": [], "files": []}
_lf = open(LOG, "a", encoding="utf-8")


def log(s=""):
    line = str(s)
    _lf.write(line + "\n"); _lf.flush()
    try:
        print(line)
    except Exception:
        print(line.encode("gbk", "replace").decode("gbk", "replace"))


def db(sql):
    env = dict(os.environ); env["MYSQL_PWD"] = "123456"
    r = subprocess.run(["mysql", "-uroot", "--default-character-set=utf8mb4", "-N", "-B", DB, "-e", sql],
                       capture_output=True, text=True, encoding="utf-8", errors="replace", env=env)
    return (r.stdout or "").strip() if r.returncode == 0 else "SQLERR:" + (r.stderr or "")[:200]


class Api:
    def call(self, method, path, token=None, body=None, params=None, files=None):
        h = {"Accept": "application/json"}
        if token:
            h["Authorization"] = "Bearer " + token
        try:
            r = requests.request(method, self.base + path, headers=h, json=body if files is None else None,
                                 params=params, files=files, timeout=25)
        except Exception as e:
            return {"http": 0, "code": -1, "msg": "EXC:" + str(e), "data": None}
        try:
            j = r.json()
        except Exception:
            j = None
        if isinstance(j, dict):
            return {"http": r.status_code, "code": j.get("code"), "msg": j.get("message") or "", "data": j.get("data")}
        return {"http": r.status_code, "code": None, "msg": (r.text or "")[:150], "data": None}


J = Api(); J.base = JAVA


def login(un):
    r = J.call("POST", "/auth/login", body={"username": un, "password": "123456"})
    d = r["data"] or {}
    return {"token": d.get("token"), "id": (d.get("user") or {}).get("id")}


def mkuser(tag):
    un = "rtm_v%s_%s" % (tag, SFX)
    phone = "137" + "".join(random.choice("0123456789") for _ in range(8))
    J.call("POST", "/auth/register", body={"username": un, "password": "123456", "phone": phone})
    u = login(un)
    a = J.call("POST", "/addresses", u["token"], body={
        "receiver": "rtm_" + tag, "phone": phone, "province": "四川省", "city": "成都市",
        "district": "武侯区", "detail": "rtm 补差路 3 号", "inColdZone": 1, "isDefault": 1})
    u["addr"] = a.get("data"); ST["users"].append(u["id"])
    return u


def main():
    log("")
    log("=" * 78)
    log("T5（续2）凭证齐备自动补差 vs 实付；并存工单双赔（PENDING 不计入同明细封顶）")
    log("=" * 78)
    shop = login("shop")
    X = mkuser("X"); Y = mkuser("Y")

    def mkprod(name):
        r = J.call("POST", "/merchant/products", shop["token"], body={
            "name": name, "categoryId": 1, "price": 40.00, "stock": 100, "unit": "份",
            "mainImage": "/products/apple.jpg", "specWeight": 500, "weightTolerance": 0.05})
        pid = (r.get("data") or {}).get("id")
        J.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
        ST["products"].append(pid)
        return pid

    PA = mkprod("rtm_补差X_%s" % SFX)
    PB = mkprod("rtm_补差Y_%s" % SFX)
    src = r"D:/biyesheji/fresh-ecommerce/uploads/evidence/e_4b388832dbb549c2.png"

    def upload(u):
        with open(src, "rb") as f:
            r = J.call("POST", "/aftersale/evidence", u["token"], files={"file": ("rtm_ev_%s.png" % SFX, f.read(), "image/png")})
        if r.get("data"):
            ST["files"].append(str(r["data"]).rsplit("/", 1)[-1])
        return r

    def buy_pay_ship(u, pid, extra=None):
        b = {"addressId": u["addr"], "productId": pid, "quantity": 1}
        if extra: b.update(extra)
        o = J.call("POST", "/orders", u["token"], body=b)
        if not o["data"]:
            log("  下单失败: %s" % o["msg"]); return None
        oid, ono = o["data"]["id"], o["data"]["orderNo"]
        ST["orders"].append(oid); ST["order_nos"].append(ono)
        c = J.call("POST", "/payments/create", u["token"], body={"orderId": oid})
        J.call("POST", "/payments/%s/confirm" % (c["data"]["payNo"]), u["token"])
        J.call("POST", "/orders/%s/ship" % ono, shop["token"])
        it = db("select id from order_item where order_id=%s limit 1" % oid)
        return {"oid": oid, "ono": ono, "item": int(it), "order": o["data"]}

    # ---------- X：自动通道（凭证齐备），券后实付 30 ----------
    J.call("POST", "/coupons/claim", X["token"], body={"templateId": 2})
    cs = J.call("GET", "/coupons/my", X["token"], params={"status": "UNUSED"})["data"] or []
    cid = cs[0]["id"] if cs else None
    ox = buy_pay_ship(X, PA, {"couponId": cid} if cid else None)
    up = upload(X)
    log("  凭证上传 -> code=%s msg=%s url=%s" % (up["code"], (up["msg"] or "")[:40], up.get("data")))
    ev = up.get("data")
    log("  X 订单 %s 实付=%s（商品价 40，券 10）" % (ox["ono"], ox["order"].get("payAmount")))
    bodyX = {"orderNo": ox["ono"], "orderItemId": ox["item"], "type": "WEIGHT", "quantity": 1, "actualWeight": 1,
             "reason": "rtm 缺重实测仅 1g，电子秤读数照片已上传", "evidenceUrls": [ev]}
    t1 = J.call("POST", "/aftersale/apply", X["token"], body=bodyX)
    tk1 = (t1.get("data") or {}).get("ticketNo"); ST["tickets"].append(tk1)
    log("  工单1 -> %s %s" % (tk1, db("select status,apply_amount,auto_approved,risk_flag,handle_remark from aftersale_ticket where ticket_no='%s'" % tk1).replace("\t", " | ")))
    comp1 = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % ox["oid"])
    log("  补偿=%s 笔数=%s；实付=%s" % (comp1.split("\t")[0], comp1.split("\t")[1], ox["order"].get("payAmount")))
    paid = float(ox["order"].get("payAmount")); c1 = float(comp1.split("\t")[0])
    if c1 > paid + 0.001:
        log("  T5.1 [确认缺陷 P1] 自动补差 %.2f > 实付 %.2f（超付 %.2f），商品仍保留" % (c1, paid, c1 - paid))
    # 第二张工单：首单已 REFUNDED，封顶应按剩余额度压缩
    t2 = J.call("POST", "/aftersale/apply", X["token"], body=bodyX)
    tk2 = (t2.get("data") or {}).get("ticketNo"); ST["tickets"].append(tk2)
    log("  工单2 -> %s %s" % (tk2, db("select status,apply_amount,auto_approved,risk_flag from aftersale_ticket where ticket_no='%s'" % tk2).replace("\t", " | ")))
    comp2 = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % ox["oid"])
    log("  T5.2 累计补偿=%s（商品价 40.00 封顶）" % comp2.replace("\t", " / "))
    log("  T5.2 %s 已退单计入封顶" % ("[已拦截]" if float(comp2.split("\t")[0]) <= 40.001 else "[确认缺陷]"))

    # ---------- Y：并存工单（不先审核），两张 PENDING 均按满额计赔 ----------
    oy = buy_pay_ship(Y, PB, None)
    up2 = upload(Y); ev2 = up2.get("data")
    bodyY = {"orderNo": oy["ono"], "orderItemId": oy["item"], "type": "WEIGHT", "quantity": 1, "actualWeight": 1,
             "reason": "rtm 并存工单测试缺重，实重 1g 与标重差异巨大", "evidenceUrls": [ev2]}
    ta = J.call("POST", "/aftersale/apply", Y["token"], body=bodyY)
    tb = J.call("POST", "/aftersale/apply", Y["token"], body=bodyY)
    tka = (ta.get("data") or {}).get("ticketNo"); tkb = (tb.get("data") or {}).get("ticketNo")
    ST["tickets"] += [tka, tkb]
    log("  Y 实付=%s 商品价=40" % oy["order"].get("payAmount"))
    log("  并存工单A=%s %s" % (tka, db("select status,apply_amount,risk_flag from aftersale_ticket where ticket_no='%s'" % tka).replace("\t", " | ")))
    log("  并存工单B=%s %s" % (tkb, db("select status,apply_amount,risk_flag from aftersale_ticket where ticket_no='%s'" % tkb).replace("\t", " | ")))
    ra = J.call("POST", "/merchant/aftersale/%s/handle" % tka, shop["token"], body={"action": "APPROVE", "remark": "rtm"})
    rb = J.call("POST", "/merchant/aftersale/%s/handle" % tkb, shop["token"], body={"action": "APPROVE", "remark": "rtm"})
    log("  商家同意 A -> %s/%s ; B -> %s/%s %s" % (ra["code"], (ra["msg"] or "")[:30], rb["code"], (rb["msg"] or "")[:30], ""))
    compY = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % oy["oid"])
    log("  T5.4 Y 累计补偿=%s vs 商品价 40.00 / 实付 %s" % (compY.replace("\t", " / "), oy["order"].get("payAmount")))
    if float(compY.split("\t")[0]) > 40.001:
        log("  T5.4 [确认缺陷 P1] 两张 PENDING 工单各自满额计赔，累计 %.2f 超过商品价 40.00（超 %s）" % (
            float(compY.split("\t")[0]), compY.split("\t")[0]))
        log("        根因：同明细封顶只累加 status=REFUNDED 的工单，未审核的并存工单不计入")
    cleanup()


def cleanup():
    log("")
    log("收尾：精确清理 T5 续2 夹具")
    uids = ",".join(str(x) for x in ST["users"]) or "0"
    pids = ",".join(str(x) for x in ST["products"]) or "0"
    onos = ",".join("'%s'" % x for x in ST["order_nos"]) or "''"
    sqls = [
        "delete from order_refund_item where refund_id in (select id from order_refund where order_no in (%s))" % onos,
        "delete from order_refund where order_no in (%s)" % onos,
        "delete from payment where order_id in (select id from `order` where order_no in (%s))" % onos,
        "delete from aftersale_ticket where user_id in (%s)" % uids,
        "delete from points_ledger where user_id in (%s)" % uids,
        "delete from notification where user_id in (%s)" % uids,
        "delete from logistics_trace where order_id in (select id from `order` where order_no in (%s))" % onos,
        "delete from order_item_batch where order_item_id in (select id from order_item where order_id in (select id from `order` where order_no in (%s)))" % onos,
        "delete from order_item where order_id in (select id from `order` where order_no in (%s))" % onos,
        "delete from `order` where order_no in (%s)" % onos,
        "delete from invoice where user_id in (%s)" % uids,
        "delete from stock_log where product_id in (%s)" % pids,
        "delete from product_batch where product_id in (%s)" % pids,
        "delete from cart_item where user_id in (%s)" % uids,
        "delete from address where user_id in (%s)" % uids,
        "delete from user_coupon where user_id in (%s)" % uids,
        "delete from user_behavior where user_id in (%s)" % uids,
        "delete from product where id in (%s)" % pids,
        "delete from user where username like 'rtm\\_%'",
    ]
    for s in sqls:
        r = db(s)
        if r.startswith("SQLERR"):
            log("  !! %s -> %s" % (s[:80], r))
    for f in ST["files"]:
        p = r"D:/biyesheji/fresh-ecommerce/uploads/evidence/" + f
        try:
            os.remove(p); log("  删除自建凭证 %s" % f)
        except Exception as e:
            log("  凭证删除失败 %s -> %s" % (f, e))
    log("  剩余: rtm用户=%s 订单=%s 商品=%s 工单=%s 孤儿支付=%s" % (
        db("select count(*) from user where username like 'rtm\\_%'"),
        db("select count(*) from `order` where order_no in (%s)" % onos),
        db("select count(*) from product where id in (%s)" % pids),
        db("select count(*) from aftersale_ticket where user_id in (%s)" % uids),
        db("select count(*) from payment where order_id not in (select id from `order`)")))
    log("  演示商品 1..8: %s" % db("select id,stock,sales from product where id<=8").replace("\n", " | "))


if __name__ == "__main__":
    try:
        main()
    except Exception:
        log("FATAL:\n" + traceback.format_exc())
        try:
            cleanup()
        except Exception:
            pass
