#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 T5 缺重补差专项（续跑）：补偿超过实付 / 重复索赔封顶 / 并发同意 / 参数边界"""
import json, os, random, subprocess, threading, time, traceback
import requests

JAVA = "http://localhost:8091/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-money.log"
SFX = time.strftime("%H%M%S")
ST = {"users": [], "products": [], "orders": [], "order_nos": [], "tickets": []}
FINDINGS = []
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


def finding(sev, eid, title, ev, impact, root, fix):
    FINDINGS.append((sev, eid, title))
    log("  [已确认] %s %s :: %s" % (sev, eid, title))


class Api:
    base = JAVA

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


J = Api()


def login(un, pw="123456"):
    r = J.call("POST", "/auth/login", body={"username": un, "password": pw})
    d = r["data"] or {}
    return {"token": d.get("token"), "id": (d.get("user") or {}).get("id"), "name": un}


def mkuser(tag):
    un = "rtm_w%s_%s" % (tag, SFX)
    phone = "137" + "".join(random.choice("0123456789") for _ in range(8))
    r = J.call("POST", "/auth/register", body={"username": un, "password": "123456", "phone": phone})
    u = login(un)
    a = J.call("POST", "/addresses", u["token"], body={
        "receiver": "rtm_" + tag, "phone": phone, "province": "四川省", "city": "成都市",
        "district": "武侯区", "detail": "rtm 称重路 2 号", "inColdZone": 1, "isDefault": 1})
    u["addr"] = a.get("data")
    ST["users"].append(u["id"])
    return u


def main():
    log("")
    log("=" * 78)
    log("T5（续）缺重补差：券后实付 vs 补差金额、重复索赔封顶、并发同意、参数边界")
    log("=" * 78)
    admin = login("admin"); shop = login("shop")
    E = mkuser("E2"); F = mkuser("F2")
    log("夹具用户 E2=%s F2=%s" % (E["id"], F["id"]))
    r = J.call("POST", "/merchant/products", shop["token"], body={
        "name": "rtm_称重W_%s" % SFX, "categoryId": 1, "price": 40.00, "stock": 100, "unit": "份",
        "mainImage": "/products/apple.jpg", "specWeight": 500, "weightTolerance": 0.05})
    P = (r.get("data") or {}).get("id")
    J.call("PUT", "/merchant/products/%s/status" % P, shop["token"], params={"status": 1})
    ST["products"].append(P)
    log("称重商品 P=%s price=40 specWeight=500 tol=0.05" % P)

    def buy(u, qty, extra=None):
        b = {"addressId": u["addr"], "productId": P, "quantity": qty}
        if extra: b.update(extra)
        rr = J.call("POST", "/orders", u["token"], body=b)
        if rr["data"]:
            ST["orders"].append(rr["data"]["id"]); ST["order_nos"].append(rr["data"]["orderNo"])
        return rr

    def pay(u, oid):
        c = J.call("POST", "/payments/create", u["token"], body={"orderId": oid})
        pn = (c.get("data") or {}).get("payNo")
        J.call("POST", "/payments/%s/confirm" % pn, u["token"])
        return pn

    png = bytes.fromhex("89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c4890000000d4944415478da63f8ffff3f0005fe02fea735c9c50000000049454e44ae426082")
    def evidence(u, tag):
        up = J.call("POST", "/aftersale/evidence", u["token"], files={"file": ("rtm_%s_%s.png" % (tag, SFX), png, "image/png")})
        return up.get("data")

    # ---- 自动通道：券后实付 30，补差 37.92 ----
    J.call("POST", "/coupons/claim", E["token"], body={"templateId": 2})
    cs = J.call("GET", "/coupons/my", E["token"], params={"status": "UNUSED"})["data"] or []
    ucid = cs[0]["id"] if cs else None
    o = buy(E, 1, {"couponId": ucid} if ucid else None)
    log("  下单: code=%s msg=%s order=%s total=%s couponDiscount=%s pay=%s" % (
        o["code"], (o["msg"] or "")[:40], o["data"] and o["data"]["orderNo"],
        o["data"] and o["data"].get("totalAmount"), o["data"] and o["data"].get("couponDiscount"),
        o["data"] and o["data"].get("payAmount")))
    if not o["data"]:
        return
    oid, ono = o["data"]["id"], o["data"]["orderNo"]
    pay(E, oid)
    sh = J.call("POST", "/orders/%s/ship" % ono, shop["token"])
    log("  发货 -> code=%s msg=%s 状态=%s" % (sh["code"], (sh["msg"] or "")[:40], db("select status from `order` where id=%s" % oid)))
    ev = evidence(E, "auto")
    item = db("select id from order_item where order_id=%s limit 1" % oid)
    body = {"orderNo": ono, "orderItemId": int(item), "type": "WEIGHT", "quantity": 1, "actualWeight": 1,
            "reason": "rtm 缺重实测仅 1g，电子秤读数照片已上传", "evidenceUrls": [ev] if ev else []}
    t = J.call("POST", "/aftersale/apply", E["token"], body=body)
    log("  缺重申请 -> code=%s msg=%s ticket=%s" % (t["code"], (t["msg"] or "")[:50], (t.get("data") or {}).get("ticketNo")))
    if t.get("data"):
        tk = t["data"]["ticketNo"]; ST["tickets"].append(tk)
        log("  工单: %s" % db("select status,apply_amount,refund_diff,auto_approved,risk_flag from aftersale_ticket where ticket_no='%s'" % tk).replace("\t", " | "))
        comp = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % oid)
        paid = float(o["data"].get("payAmount"))
        cs_amt = float(comp.split("\t")[0])
        log("  补偿合计=%s 笔数=%s；实付=%s；商品标价=40.00" % (cs_amt, comp.split("\t")[1], paid))
        if cs_amt > paid + 0.001:
            finding("P1", "T5.1", "缺重补差按标价计赔，未按实付封顶：实付 30.00 补差 %.2f（超付 %.2f）" % (cs_amt, cs_amt - paid),
                    "order=%s 券后实付 %.2f，COMP 补偿 %.2f（商品价 40.00）；工单自动通过（auto_approved=1），无需商家介入" % (ono, paid, cs_amt),
                    "用户支付 30 元可获赔 37.92 元并保留商品；多账号 × 每 7 日 3 次可批量套利",
                    "AfterSaleServiceImpl:240 以 item.price 计赔；OrderServiceImpl.compensate:1434 无『已赔合计<=实付』封顶",
                    "计赔基数改为实付分摊额；compensate 加累计封顶 + 幂等键（order_no+item_id）")
        # 二次索赔封顶
        t2 = J.call("POST", "/aftersale/apply", E["token"], body=body)
        log("  二次索赔 -> code=%s msg=%s" % (t2["code"], (t2["msg"] or "")[:50]))
        if t2.get("data"):
            tk2 = t2["data"]["ticketNo"]; ST["tickets"].append(tk2)
            row2 = db("select status,apply_amount,auto_approved,risk_flag from aftersale_ticket where ticket_no='%s'" % tk2)
            log("  二次工单: %s" % row2.replace("\t", " | "))
            comp2 = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % oid)
            tot = float(comp2.split("\t")[0])
            log("  T5.2 二次后累计补偿=%s（商品价 40.00 为封顶）" % tot)
            log("  T5.2 %s 同明细累计赔付封顶 %s" % ("[已拦截]" if tot <= 40.001 else "[确认缺陷]", "%.2f" % tot))

    # ---- 人工通道 + 并发同意 ----
    o2 = buy(F, 2)
    if o2["data"]:
        oid2, ono2 = o2["data"]["id"], o2["data"]["orderNo"]
        pay(F, oid2)
        J.call("POST", "/orders/%s/ship" % ono2, shop["token"])
        it2 = db("select id from order_item where order_id=%s limit 1" % oid2)
        t3 = J.call("POST", "/aftersale/apply", F["token"], body={
            "orderNo": ono2, "orderItemId": int(it2), "type": "WEIGHT", "quantity": 2, "actualWeight": 1,
            "reason": "rtm 并发同意测试缺重，实重 1g 与标重差异巨大", "evidenceUrls": [ev] if ev else []})
        log("  人工通道申请 -> code=%s ticket=%s" % (t3["code"], (t3.get("data") or {}).get("ticketNo")))
        if t3.get("data"):
            tk3 = t3["data"]["ticketNo"]; ST["tickets"].append(tk3)
            log("  工单(风控): %s" % db("select status,apply_amount,risk_flag,handle_remark from aftersale_ticket where ticket_no='%s'" % tk3).replace("\t", " | "))
            before = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % oid2)
            rs = storm(3, lambda i: J.call("POST", "/merchant/aftersale/%s/handle" % tk3, shop["token"], body={"action": "APPROVE", "remark": "rtm"}))
            log("  [approve x3] HTTP/biz=%s msg样例=%s" % (
                ["%s/%s" % (x.get("http"), x.get("code")) for x in rs],
                next(((x.get("msg") or "")[:40] for x in rs if x.get("code") != 200), "")))
            after = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % oid2)
            log("  T5.3 补偿 before=%s after=%s（期望恰好 1 笔）" % (before.replace("\t", " / "), after.replace("\t", " / ")))
            log("  T5.3 %s 工单 PENDING->REFUNDING CAS" % ("[已拦截]" if after.split("\t")[1] == "1" else "[确认缺陷]"))
            paid2 = float(o2["data"].get("payAmount"))
            tot2 = float(after.split("\t")[0])
            log("  人工通道合计补偿=%.2f vs 实付=%.2f（标价 80.00）" % (tot2, paid2))

    # ---- 参数边界 ----
    log("  -- 参数边界（同一订单继续打） --")
    base = {"orderNo": ono, "orderItemId": int(item), "type": "WEIGHT", "quantity": 1, "reason": "rtm 边界测试原因十个字以上"}
    for label, patch in [("actualWeight=0", {"actualWeight": 0}), ("actualWeight=-5", {"actualWeight": -5}),
                         ("actualWeight=999999", {"actualWeight": 999999}), ("actualWeight=1.5", {"actualWeight": 1.5}),
                         ("orderItemId=他人", {"orderItemId": int(item) + 99999}), ("quantity=99", {"quantity": 99})]:
        b = dict(base); b.update(patch)
        rr = J.call("POST", "/aftersale/apply", F["token"], body=b)
        log("    %-22s -> HTTP %s code=%s msg=%s" % (label, rr["http"], rr["code"], (rr["msg"] or "")[:60]))

    # ---- 发票重复开具 ----
    inv1 = J.call("POST", "/invoices", F["token"], body={"orderNo": ono2, "type": "PERSONAL", "title": "rtm个人", "email": "rtm@example.com"})
    inv2 = J.call("POST", "/invoices", F["token"], body={"orderNo": ono2, "type": "PERSONAL", "title": "rtm个人", "email": "rtm@example.com"})
    log("  发票首开 -> code=%s msg=%s；重复开 -> code=%s msg=%s；DB=%s" % (
        inv1["code"], (inv1["msg"] or "")[:40], inv2["code"], (inv2["msg"] or "")[:50],
        db("select count(*),max(amount) from invoice where user_id=%s" % F["id"])))

    cleanup()


def cleanup():
    log("")
    log("收尾：精确清理 T5 夹具")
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
    log("  剩余: rtm用户=%s 订单=%s 商品=%s 工单=%s 支付=%s" % (
        db("select count(*) from user where username like 'rtm\\_%'"),
        db("select count(*) from `order` where order_no in (%s)" % onos),
        db("select count(*) from product where id in (%s)" % pids),
        db("select count(*) from aftersale_ticket where user_id in (%s)" % uids),
        db("select count(*) from payment where order_id not in (select id from `order`)")))
    log("  演示商品 1..8: %s" % db("select id,stock,sales from product where id<=8").replace("\n", " | "))
    log("发现汇总: %s" % ("; ".join("%s %s" % (f[0], f[1]) for f in FINDINGS) or "无新增"))


if __name__ == "__main__":
    try:
        main()
    except Exception:
        log("FATAL:\n" + traceback.format_exc())
        try:
            cleanup()
        except Exception:
            pass
