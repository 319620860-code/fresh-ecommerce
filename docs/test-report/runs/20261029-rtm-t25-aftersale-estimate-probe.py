#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T25：非缺重售后「预估退款额」分摊口径（授权自检，Java 与镜像同查）

假设：同一笔多行订单，售后一行的整行金额应＝该行货款 × min(1, 实付/货款总额)。
  Java  AfterSaleServiceImpl#estimateRefund  ratio = payAmount / goodsTotal（clamp ≤ 1）
  镜像  routes/order.js:925                  ratio = 本行货款 / 货款总额（行集中度）
两个 ratio 只在「整单只有一行」时相等 ⇒ 多行订单镜像必然少算。

判据（不是 HTTP 200，而是落库金额）：
  同一夹具在两侧各跑一遍，applyAmount 与 Java 口径的差 = 缺陷量化值。
纪律：夹具前缀 rtm11_，商家自建商品；跑完按前缀清理；两侧各用独立用户。
"""
import random
import subprocess
import time

import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-t25-aftersale-estimate.log"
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
    def __init__(self, base, tag):
        self.base = base
        self.tag = tag

    def call(self, method, path, token=None, params=None, **kw):
        h = {"Authorization": "Bearer " + token} if token else {}
        r = requests.request(method, self.base + path, headers=h, params=params, timeout=30, **kw)
        try:
            j = r.json()
        except Exception:
            return {"http": r.status_code, "code": None, "msg": r.text[:120], "data": None}
        return {"http": r.status_code, "code": j.get("code"), "msg": j.get("message") or "", "data": j.get("data")}

    def ok(self, method, path, token=None, **kw):
        r = self.call(method, path, token, **kw)
        if r["code"] != 200:
            raise RuntimeError("%s %s -> %s %s" % (method, path, r["code"], r["msg"]))
        return r["data"]


def mkuser(C):
    un = "rtm11_%s_%s" % (C.tag, SFX)
    phone = "136" + "".join(random.choice("0123456789") for _ in range(8))
    C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    if not tok:
        raise RuntimeError("无法登录夹具用户 " + un)
    C.ok("POST", "/addresses", tok, json={
        "receiver": "rtm11", "phone": phone, "province": "北京市", "city": "北京",
        "district": "朝阳区", "detail": "rtm11 测试路 1 号", "inColdZone": 1, "isDefault": 1})
    return {"token": tok, "name": un, "phone": phone}


def shop_token(C):
    return C.ok("POST", "/auth/login", json={"username": "shop", "password": "123456"})["token"]


def mkproduct(C, shop, name, price):
    pid = C.ok("POST", "/merchant/products", shop, json={
        "name": "rtm11_%s_%s" % (name, SFX), "categoryId": 1, "price": price, "stock": 50,
        "unit": "份", "mainImage": "/products/apple.jpg"})["id"]
    # 新商品默认下架，售后夹具需要可下单状态（两侧都以 query 传 status）
    C.ok("PUT", "/merchant/products/%s/status" % pid, shop, params={"status": 1})
    return pid


def order_two_lines(C, user, p1, p2, coupon_ids=None):
    """两行订单：行A ¥70 ×1（售后靶点）、行B ¥30 ×1；返回订单快照与两行明细。"""
    C.ok("POST", "/cart", user["token"], json={"productId": p1, "quantity": 1})
    C.ok("POST", "/cart", user["token"], json={"productId": p2, "quantity": 1})
    addrs = C.ok("GET", "/addresses", user["token"])
    addr_id = (addrs[0] if isinstance(addrs, list) else addrs.get("records", [{}])[0]).get("id")
    body = {"addressId": addr_id}
    if coupon_ids:
        body["couponIds"] = coupon_ids
    o = C.ok("POST", "/orders", user["token"], json=body)
    order_no = o["orderNo"]
    pay = C.ok("POST", "/payments/create", user["token"], json={"orderId": o["id"]})
    C.ok("POST", "/payments/%s/confirm" % pay["payNo"], user["token"], json={"channel": "MOCK"})
    return o, order_no


def detail(C, user, order_no):
    return C.ok("GET", "/orders/%s" % order_no, user["token"])


def cleanup(C):
    """镜像为 PERSIST=0 隔离实例，进程内数据随进程消失；仅 Java(rt14) 需要按前缀清库。"""
    if C.base != JAVA:
        return
    uids = sql("select group_concat(id) from `user` where username like 'rtm11_%%'")
    pids = sql("select group_concat(id) from product where name like 'rtm11_%%'")
    oids = sql("select group_concat(o.id) from `order` o join `user` u on u.id=o.user_id where u.username like 'rtm11_%%'")
    stmts = []
    if oids and oids != "NULL":
        stmts += [
            "delete from aftersale_evidence where ticket_id in (select id from aftersale_ticket where order_id in (%s))" % oids,
            "delete from aftersale_ticket where order_id in (%s)" % oids,
            "delete from order_refund_item where refund_id in (select id from order_refund where order_id in (%s))" % oids,
            "delete from order_refund where order_id in (%s)" % oids,
            "delete from invoice where order_id in (%s)" % oids,
            "delete from payment where order_id in (%s)" % oids,
            "delete from stock_log where biz_no in (select order_no from `order` where id in (%s))" % oids,
            "delete from order_item where order_id in (%s)" % oids,
            "delete from `order` where id in (%s)" % oids,
        ]
    if uids and uids != "NULL":
        stmts += [
            "delete from points_ledger where user_id in (%s)" % uids,
            "delete from user_coupon where user_id in (%s)" % uids,
            "delete from notification where user_id in (%s)" % uids,
            "delete from cart_item where user_id in (%s)" % uids,
            "delete from address where user_id in (%s)" % uids,
            "delete from `user` where id in (%s)" % uids,
        ]
    if pids and pids != "NULL":
        stmts += [
            "delete from batch_stock where product_id in (%s)" % pids,
            "delete from stock_log where product_id in (%s)" % pids,
            "delete from product where id in (%s)" % pids,
        ]
    for s in stmts:
        sql(s)
    resid = sql("select concat('用户=',(select count(*) from `user` where username like 'rtm11_%%'),"
                 " ' 商品=',(select count(*) from product where name like 'rtm11_%%'),"
                 " ' 工单=',(select count(*) from aftersale_ticket where reason like 'rtm11%%'))")
    log("  rtm11_ 残留: %s" % resid)


def pick_coupon(C, user, need_threshold):
    """领一张「满减券」，门槛低于订单货款，用于制造 payAmount < 货款合计 的折扣单。"""
    claimable = C.ok("GET", "/coupons/claimable", user["token"]) or []
    cands = [t for t in claimable
             if (t.get("amount") or 0) > 0 and (t.get("threshold") or 0) <= need_threshold
             and not t.get("levelLocked") and (t.get("claimableLeft") or 0) > 0]
    cands.sort(key=lambda t: -t["amount"])
    if not cands:
        return None
    t = cands[0]
    C.ok("POST", "/coupons/claim", user["token"], json={"templateId": t["id"]})
    mine = C.ok("GET", "/coupons/my", user["token"]) or []
    got = [uc for uc in (mine if isinstance(mine, list) else mine.get("records", []))
          if uc.get("templateId") == t["id"] and uc.get("status") == "UNUSED"]
    if not got:
        return None
    return {"tpl": t, "uc": got[0]}


def aftersale_estimate(C, user, shop, order_no, line_a, tag, note):
    C.ok("POST", "/orders/%s/ship" % order_no, shop)
    t = C.ok("POST", "/aftersale/apply", user["token"], json={
        "orderNo": order_no, "orderItemId": line_a["id"], "quantity": int(line_a["quantity"]),
        "type": "QUALITY", "reason": "rtm11 %s 到货已变质，需按整行退款核赔 %s" % (note, SFX),
        "evidenceUrls": []})
    return float(t.get("applyAmount") or 0), t


def snapshot_order(C, user, order_no):
    d = detail(C, user, order_no)
    order = d.get("order") or d
    items = d.get("items") or d.get("orderItems") or []
    goods_total = round(sum(float(i["price"]) * int(i["quantity"]) for i in items), 2)
    line_a = next(i for i in items if abs(float(i["price"]) - 70) < 0.001)
    return order, items, goods_total, line_a


def run_side(base, tag):
    C = Api(base, tag)
    log("\n" + "=" * 78)
    log("### %s  (%s)" % (tag, base))
    user = mkuser(C)
    shop = shop_token(C)
    p1 = mkproduct(C, shop, "行A70", 70)
    p2 = mkproduct(C, shop, "行B30", 30)
    res = {}
    try:
        # 对照组 A：无券（pay == 货款合计）→ 两侧应同为 ¥70
        o, order_no = order_two_lines(C, user, p1, p2)
        order, items, goods_total, line_a = snapshot_order(C, user, order_no)
        pay_amount = float(order.get("payAmount") or 0)
        log("  [A 无券] %s 货款=%.2f 运费=%.2f 实付=%.2f" % (order_no, goods_total,
            float(order.get("freightAmount") or 0), pay_amount))
        expect = round(min(1.0, pay_amount / goods_total) * float(line_a["price"]) * int(line_a["quantity"]), 2)
        got, _t = aftersale_estimate(C, user, shop, order_no, line_a, tag, "A")
        log("  [A 无券] applyAmount=%.2f  Java 口径应为=%.2f" % (got, expect))
        res["A"] = (got, expect)

        time.sleep(11)  # 同一用户下单频控

        # 靶点 B：满减券让实付低于货款 → 应按「实付/货款」分摊，镜像把该系数当成恒 1
        cp = pick_coupon(C, user, 100)
        if not cp:
            log("  [B 折扣单] 无可领满减券，跳过（改用有券账号）")
            return res
        log("  [B 折扣单] 用券「%s」满 %.2f 减 %.2f" % (cp["tpl"]["name"], cp["tpl"]["threshold"], cp["tpl"]["amount"]))
        o2, order_no2 = order_two_lines(C, user, p1, p2, coupon_ids=[cp["uc"]["id"]])
        order2, items2, goods2, line_a2 = snapshot_order(C, user, order_no2)
        pay2 = float(order2.get("payAmount") or 0)
        log("  [B 折扣单] %s 货款=%.2f 券抵=%.2f 运费=%.2f 实付=%.2f" % (order_no2, goods2,
            float(order2.get("couponDiscount") or 0), float(order2.get("freightAmount") or 0), pay2))
        # 该行的真实实付（分摊后）
        line_paid = round(float(line_a2["price"]) * int(line_a2["quantity"]) * min(1.0, pay2 / goods2), 2)
        got2, t2 = aftersale_estimate(C, user, shop, order_no2, line_a2, tag, "B")
        log("  [B 折扣单] applyAmount=%.2f  应=%.2f（=行货¥70 × 实付%.2f/货款%.2f）  工单状态=%s"
            % (got2, line_paid, pay2, goods2, t2.get("status")))
        res["B"] = (got2, line_paid, pay2, goods2)
        if abs(got2 - line_paid) > 0.02:
            finding("P1", tag,
                    "非缺重售后预估额未按实付分摊，折扣单多赔 ¥%.2f" % (got2 - line_paid),
                    "折扣单 %s：货款=%.2f 实付=%.2f，售后 ¥70 行 applyAmount=%.2f，按实付应为 %.2f"
                    % (order_no2, goods2, pay2, got2, line_paid),
                    "预估额即极速赔/平台介入的赔付依据：多赔部分等于把券/积分抵扣的货款也退给客户，"
                    "同一张券折扣越大虚增越多，最终由商家结算或平台承担",
                    "routes/order.js 读 order.productTotal，而订单对象只有 totalAmount："
                    "undefined || paidTotal 使分摊系数恒为 1（死字段静默降级）",
                    "改为与 Java estimateRefund 同口径：ratio=min(1, payAmount/货款合计)，applyAmount=行货×ratio")
        return res
    finally:
        cleanup(C)


def main():
    log("# T25 售后预估金额分摊口径探针 %s" % time.strftime("%F %T"))
    res = {}
    for base, key in ((JAVA, "Java :8091"), (NODE, "Node 镜像 :3163")):
        try:
            res[key] = run_side(base, "java" if base == JAVA else "node")
        except Exception as e:
            log("%s 侧异常: %r" % (key, e))
    if len(res) == 2:
        log("\n" + "-" * 78)
        log("双侧同夹具对照（B 折扣单：实测 applyAmount / 按实付应为 / 实付 / 货款）")
        for k, v in res.items():
            log("  %-14s %s" % (k, v.get("B") or ("跳过-无券" if "B" not in v else v.get("A"))))
    log("=" * 78)
    log("结论：发现 %d 项" % len(FINDINGS))
    for f in FINDINGS:
        log("  %s %s %s" % f)
    _lf.close()


if __name__ == "__main__":
    main()
