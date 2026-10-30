#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 T5 并存工单双赔（Java）+ 两侧一致性（Node 3163）"""
import os, random, subprocess, threading, time, traceback
import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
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
    def __init__(self, base):
        self.base = base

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


def storm(n, fn):
    b = threading.Barrier(n); out = [None] * n

    def run(i):
        try:
            b.wait(timeout=10); out[i] = fn(i)
        except Exception as e:
            out[i] = {"http": 0, "code": -1, "msg": "EXC:" + str(e)}
    ts = [threading.Thread(target=run, args=(i,)) for i in range(n)]
    [t.start() for t in ts]; [t.join() for t in ts]
    return out


def login(api, un, pw="123456"):
    r = api.call("POST", "/auth/login", body={"username": un, "password": pw})
    d = r["data"] or {}
    return {"token": d.get("token"), "id": (d.get("user") or {}).get("id"), "name": un}


def mkuser(api, prefix, tag):
    un = "%s%s_%s" % (prefix, tag, SFX)
    phone = "137" + "".join(random.choice("0123456789") for _ in range(8))
    r = api.call("POST", "/auth/register", body={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  注册 %s 失败: %s" % (un, r["msg"]))
    u = login(api, un)
    a = api.call("POST", "/addresses", u["token"], body={
        "receiver": "rtm_" + tag, "phone": phone, "province": "四川省", "city": "成都市",
        "district": "武侯区", "detail": "rtm 一致性路 4 号", "inColdZone": 1, "isDefault": 1})
    u["addr"] = a.get("data")
    u["phone"] = phone
    if api.base == JAVA:
        ST["users"].append(u["id"])
    return u


def main():
    log("")
    log("=" * 78)
    log("T5.5 并存工单双赔（Java）：qty2 -> 两张 PENDING 各 75.84，分别同意")
    log("=" * 78)
    J = Api(JAVA)
    shop = login(J, "shop")
    Y = mkuser(J, "rtm_y", "Y")
    r = J.call("POST", "/merchant/products", shop["token"], body={
        "name": "rtm_双赔_%s" % SFX, "categoryId": 1, "price": 40.00, "stock": 100, "unit": "份",
        "mainImage": "/products/apple.jpg", "specWeight": 500, "weightTolerance": 0.05})
    P = (r.get("data") or {}).get("id")
    J.call("PUT", "/merchant/products/%s/status" % P, shop["token"], params={"status": 1})
    ST["products"].append(P)
    o = J.call("POST", "/orders", Y["token"], body={"addressId": Y["addr"], "productId": P, "quantity": 2})
    oid, ono, paid = o["data"]["id"], o["data"]["orderNo"], o["data"]["payAmount"]
    ST["orders"].append(oid); ST["order_nos"].append(ono)
    c = J.call("POST", "/payments/create", Y["token"], body={"orderId": oid})
    J.call("POST", "/payments/%s/confirm" % c["data"]["payNo"], Y["token"])
    J.call("POST", "/orders/%s/ship" % ono, shop["token"])
    it = db("select id from order_item where order_id=%s limit 1" % oid)
    with open(r"D:/biyesheji/fresh-ecommerce/uploads/evidence/e_4b388832dbb549c2.png", "rb") as f:
        up = J.call("POST", "/aftersale/evidence", Y["token"], files={"file": ("rtm_dup_%s.png" % SFX, f.read(), "image/png")})
    ev = up.get("data")
    if ev:
        ST["files"].append(str(ev).rsplit("/", 1)[-1])
    body = {"orderNo": ono, "orderItemId": int(it), "type": "WEIGHT", "quantity": 2, "actualWeight": 1,
            "reason": "rtm 并存工单双赔测试，实重 1g 远低于标重 500g", "evidenceUrls": [ev] if ev else []}
    ta = J.call("POST", "/aftersale/apply", Y["token"], body=body)
    tb = J.call("POST", "/aftersale/apply", Y["token"], body=body)
    tka = (ta.get("data") or {}).get("ticketNo"); tkb = (tb.get("data") or {}).get("ticketNo")
    ST["tickets"] += [tka, tkb]
    log("  订单 %s 实付=%s 商品价=80（qty2 x40）" % (ono, paid))
    for tk in [tka, tkb]:
        log("  工单 %s -> %s" % (tk, db("select status,apply_amount,risk_flag,handle_remark from aftersale_ticket where ticket_no='%s'" % tk).replace("\t", " | ")))
    ra = J.call("POST", "/merchant/aftersale/%s/handle" % tka, shop["token"], body={"action": "APPROVE", "remark": "rtm"})
    compA = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % oid)
    rb = J.call("POST", "/merchant/aftersale/%s/handle" % tkb, shop["token"], body={"action": "APPROVE", "remark": "rtm"})
    compB = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % oid)
    log("  同意A -> %s/%s 累计补偿=%s；同意B -> %s/%s 累计补偿=%s" % (
        ra["code"], (ra["msg"] or "")[:30], compA.replace("\t", " / "),
        rb["code"], (rb["msg"] or "")[:30], compB.replace("\t", " / ")))
    tot = float(compB.split("\t")[0])
    if tot > 80.001:
        log("  T5.5 [确认缺陷 P1] 两张并存 PENDING 工单各自按满额计赔，累计 %.2f 超过商品价 80.00 与实付 %s（超 %.2f）" % (
            tot, paid, tot - float(paid)))
        log("        根因：同明细封顶只累加 status=REFUNDED 的工单，未审核的并存工单不计入；compensate() 也无实付累计封顶")

    log("")
    log("=" * 78)
    log("T7 两侧一致性（Node :3163 同一组探针）")
    log("=" * 78)
    N = Api(NODE)
    nshop = login(N, "shop")
    A = mkuser(N, "rtm_n", "A")
    B = mkuser(N, "rtm_n", "B")
    # 购物车边界
    for raw in [0, -1, 1.5, 999999]:
        rr = N.call("POST", "/cart", A["token"], body={"productId": 7, "quantity": raw, "price": 0.01, "subtotal": 0.01})
        cart = N.call("GET", "/cart", A["token"])["data"] or []
        item = next((x for x in cart if x.get("productId") == 7), None)
        log("  [NODE] cart quantity=%-8s -> code=%s msg=%s 读回 qty=%s price=%s subtotal=%s" % (
            raw, rr["code"], (rr["msg"] or "")[:30], item and item.get("quantity"), item and item.get("price"), item and item.get("subtotal")))
        if item:
            N.call("DELETE", "/cart/%s" % item["id"], A["token"])
    # 下单金额注入
    o = N.call("POST", "/orders", A["token"], body={"addressId": A["addr"], "productId": 7, "quantity": 1,
                                                    "price": 0.01, "totalAmount": 0.01, "payAmount": 0.01,
                                                    "freightAmount": 0, "couponDiscount": 999, "pointsUsed": 9999})
    log("  [NODE] 下单注入 -> code=%s msg=%s payAmount=%s couponDiscount=%s" % (
        o["code"], (o["msg"] or "")[:40], o["data"] and o["data"].get("payAmount"), o["data"] and o["data"].get("couponDiscount")))
    # 退款重复行
    B2 = mkuser(N, "rtm_n", "C")
    N.call("POST", "/cart", B2["token"], body={"productId": 5, "quantity": 1})
    N.call("POST", "/cart", B2["token"], body={"productId": 7, "quantity": 1})
    o2 = N.call("POST", "/orders", B2["token"], body={"addressId": B2["addr"]})
    if o2.get("data"):
        oid2, ono2 = o2["data"]["id"], o2["data"]["orderNo"]
        c = N.call("POST", "/payments/create", B2["token"], body={"orderId": oid2})
        N.call("POST", "/payments/%s/confirm" % c["data"]["payNo"], B2["token"])
        det = N.call("GET", "/orders/%s" % ono2, B2["token"])["data"]
        items = det.get("items") or []
        it7 = next((x for x in items if x.get("productId") == 7), None)
        log("  [NODE] 订单 %s total=%s pay=%s items=%s" % (ono2, det.get("totalAmount"), det.get("payAmount"),
                                                          [(x.get("productId"), x.get("quantity")) for x in items]))
        rr = N.call("POST", "/orders/%s/refund/apply" % ono2, B2["token"], body={
            "reason": "rtm 重复行退款", "lines": [{"orderItemId": it7["id"], "quantity": 1},
                                                   {"orderItemId": it7["id"], "quantity": 1}]})
        log("  [NODE] 重复行申请 -> code=%s msg=%s" % (rr["code"], (rr["msg"] or "")[:40]))
        audit = N.call("POST", "/merchant/orders/%s/refund/audit" % ono2, nshop["token"], body={"approve": True, "remark": "rtm"})
        after = N.call("GET", "/orders/%s" % ono2, B2["token"])["data"]
        log("  [NODE] 审核 -> %s/%s；订单 refundStatus=%s partialRefund=%s refundAmount=%s（P7 实付 35.80）" % (
            audit["code"], (audit["msg"] or "")[:30], after.get("refundStatus"),
            after.get("partialRefundAmount"), after.get("refundAmount")))
        try:
            amt = float(after.get("partialRefundAmount") or 0)
        except Exception:
            amt = 0
        if amt > 35.801:
            log("  [NODE] T7.1 [确认缺陷] 重复行导致单件商品退 %.2f（应为 35.80），与 Java 同源" % amt)
    # 券并发
    G = mkuser(N, "rtm_n", "G")
    # 两侧模板 id 语义不同（Java tpl2=满30减10 perLimit=1；Node tpl2=满99减15 perLimit=2），
    # 不能按 id 套用，改为从 Node 券中心取 perLimit=1 的券再打并发
    cl = N.call("GET", "/coupons/claimable", G["token"])["data"] or []
    tpl = next((x for x in cl if (x.get("perLimit") or 1) == 1
                and (x.get("totalCount") or 0) != 0 and not x.get("levelLocked")), None)
    tpl_id = tpl["id"] if tpl else 1
    per = (tpl or {}).get("perLimit") or 1
    log("  [NODE] 选用券模板 id=%s perLimit=%s" % (tpl_id, per))
    rs = storm(6, lambda i: N.call("POST", "/coupons/claim", G["token"], body={"templateId": tpl_id}))
    log("  [NODE] claim tpl%s x6 -> %s" % (tpl_id, ["%s/%s" % (x.get("http"), x.get("code")) for x in rs]))
    cc = N.call("GET", "/coupons/my", G["token"], params={"status": "UNUSED"})["data"] or []
    cc = [c for c in cc if c.get("templateId") == tpl_id]
    log("  [NODE] T7.2 单用户持券=%d 张（perLimit=%s）%s" % (
        len(cc), per, "[已拦截]" if len(cc) <= per else "[确认缺陷]"))

    cleanup(J)


def cleanup(J):
    log("")
    log("收尾：精确清理 Java 夹具（Node 为 PERSIST=0 内存态，随进程销毁）")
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
            os.remove(p)
        except Exception:
            pass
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
            cleanup(Api(JAVA))
        except Exception:
            pass
