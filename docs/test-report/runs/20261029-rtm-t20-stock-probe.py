#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T20：库存回补是否扣除「已退数量」并尊重「货已出仓」（授权自检）
Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 镜像 :3163。
A 未发货：下单 2 → 支付 → 部分退款 1 件 → 再整单退款 → 库存应回到初值（只回补剩余 1 件）。
B 已发货：下单 2 → 支付 → 发货 → 整单退款 → 库存不应回补（生鲜仅退款不退货）。
判据：终值库存 > 理论值即库存虚高（可直接导致超卖）。
纪律：夹具前缀 rtm7_，Java 侧按前缀清理。
"""
import random
import subprocess
import time

import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-t20-stock.log"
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
        """返回 (库存, 销量)"""
        if self.base == JAVA:
            v = sql("select concat(stock,'|',sales) from product where id=%s" % pid)
            if not v or "|" not in v:
                return (None, None)
            a, b = v.split("|")
            return (int(a), int(b))
        st = (self.call("GET", "/system/export", admin_tok)["data"] or {})
        p = next((x for x in (st.get("products") or []) if x.get("id") == pid), None)
        return (p.get("stock"), p.get("sales")) if p else (None, None)

    def stock_logs(self, admin_tok, ono):
        """库存流水明细（判回补次数与数量）"""
        if self.base == JAVA:
            rows = sql("select concat(change_type,'|',quantity) from stock_log where biz_no='%s' order by id" % ono)
            return rows.split("\n") if rows else []
        st = (self.call("GET", "/system/export", admin_tok)["data"] or {})
        return ["%s|%s" % (l.get("changeType"), l.get("quantity"))
                for l in (st.get("stockLogs") or []) if l.get("bizNo") == ono]


def mkuser(C, tag):
    un = "rtm7_cx_%s_%s" % (tag, SFX)
    phone = "136" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  注册失败 -> %s %s" % (r["code"], r["msg"]))
        return None
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    addr = C.call("POST", "/addresses", tok, json={
        "receiver": "rtm7", "phone": phone, "province": "北京市", "city": "北京",
        "district": "朝阳区", "detail": "rtm7 测试路 1 号", "inColdZone": 1, "isDefault": 1})["data"]
    return {"token": tok, "addr": addr, "name": un}


def make_product(C, shop, tag):
    r = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm7_库存_%s_%s" % (tag, SFX), "categoryId": 1, "price": 40, "stock": INIT_STOCK,
        "unit": "份", "mainImage": "/products/apple.jpg"})
    if not r["data"]:
        log("  建商品失败: %s" % r["msg"])
        return None
    pid = r["data"]["id"]
    C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
    return pid


def new_paid_order(C, user, shop, pid):
    o = C.call("POST", "/orders", user["token"],
               json={"addressId": user["addr"], "productId": pid, "quantity": 2})
    if not o["data"]:
        log("  下单失败: %s" % o["msg"])
        return None
    oid, ono = o["data"]["id"], o["data"]["orderNo"]
    payno = (C.call("POST", "/payments/create", user["token"], json={"orderId": oid})["data"] or {}).get("payNo")
    C.call("POST", "/payments/%s/confirm" % payno, user["token"])
    return {"id": oid, "no": ono}


def full_refund(C, shop, user, ono):
    ap = C.call("POST", "/orders/%s/refund/apply" % ono, user["token"], json={"reason": "rtm7 整单退款"})
    au = C.call("POST", "/merchant/orders/%s/refund/audit" % ono, shop["token"],
                json={"approve": True, "remark": "rtm7 同意整单退款"})
    return ap["code"], au["code"]


def scenario_a(C, ctx):
    """未发货：部分退款 1 件 + 整单退款，库存只应净回补「剩余 1 件」"""
    user, shop, admin = ctx["user"], ctx["shop"], ctx["admin"]
    pid = make_product(C, shop, "A")
    if not user or not pid:
        return
    log("  --- A 未发货叠加退款（初值库存=%d，下单 2 件）---" % INIT_STOCK)
    od = new_paid_order(C, user, shop, pid)
    if not od:
        return
    s_after_pay, _sales_after_pay = C.stock(admin["token"], pid)
    items = ((C.call("GET", "/orders/%s" % od["no"], user["token"])["data"] or {}).get("items") or [])
    if not items:
        log("    明细读回为空，跳过")
        return
    pr = C.call("POST", "/orders/%s/refund/apply" % od["no"], user["token"],
                json={"reason": "rtm7 部分退款", "lines": [{"orderItemId": items[0]["id"], "quantity": 1}]})
    pa = C.call("POST", "/merchant/orders/%s/refund/audit" % od["no"], shop["token"],
                json={"approve": True, "remark": "rtm7 同意部分退款"})
    s1, _s1sales = C.stock(admin["token"], pid)
    log("    支付后=%s 部分退款(%s/%s)后=%s（理论 %s）" % (
        s_after_pay, pr["code"], pa["code"], s1, INIT_STOCK - 1))
    if s1 is None or s1 != INIT_STOCK - 1:
        log("    部分退款阶段库存口径已不符，后续判定仅供参考")
    fc, ac = full_refund(C, shop, user, od["no"])
    s2, sales2 = C.stock(admin["token"], pid)
    st = (C.call("GET", "/orders/%s" % od["no"], user["token"])["data"] or {})
    logs = C.stock_logs(admin["token"], od["no"])
    log("    整单退款(申请=%s 审核=%s)后=%s 订单状态=%s refundStatus=%s" % (fc, ac, s2, st.get("status"), st.get("refundStatus")))
    log("    库存流水: %s" % " / ".join(logs))
    log("    理论终值：库存=%d（下单扣 2，部分退 +1，整单退只补剩余 1）销量=%s（支付后 %s − 回退 2）"
        "实测：库存=%s 销量=%s" % (INIT_STOCK, _sales_after_pay - 2, _sales_after_pay, s2, sales2))
    if sales2 is not None and _sales_after_pay is not None and sales2 > _sales_after_pay - 2:
        finding("P2-中等", "T20", "退款后销量（sales/salesDaily）不回退 → 商家看板与以销定采虚高",
                "A 场景｜支付后销量=%s，部分退 1 件 + 整单退款后销量=%s（应回退 2 件到 %s）"
                % (_sales_after_pay, sales2, _sales_after_pay - 2),
                "销量是需求口径：退款成交不该再计一次。虚高销量喂给日均销量/以销定采推荐 → 系统性多采购，正是本项目主创新链路的数据源头",
                "web-preview/lib/refund.js:restoreAssets 只回补库存，从不回退 p.sales 与 salesDaily"
                "（Java executeRefundCore 第 5 步有 GREATEST 回退）",
                "回退量与回补量同源：按「原始数量 − 已退数量」扣减 p.sales 与当日 salesDaily（下限 0）")
    if s2 is not None and s2 > INIT_STOCK:
        finding("P2-中等", "T20", "整单退款回补库存不扣除「已部分退款数量」→ 库存虚高",
                "A 场景｜商品 %s 初值 %d，部分退款 1 件 + 整单退款后库存=%d（多出 %d），流水=%s"
                % (pid, INIT_STOCK, s2, s2 - INIT_STOCK, " / ".join(logs)),
                "回补量按订单原始数量而非「剩余可退数量」，2 件订单回补 3 件；虚高库存会被下一个订单卖掉 → 超卖/缺货履约失败",
                "web-preview/lib/refund.js:restoreAssets 逐条 orderItems 全量 pushStockLog(+it.quantity)，"
                "未按该明细已退数量过滤（Java executeRefundCore 有 refundedQty 过滤，R-01）",
                "回补量改为 quantity - 已退数量；已退满的明细不再回补")


def scenario_b(C, ctx):
    """已发货：整单退款不应回补库存（货已出仓，仅退款不退货）"""
    user, shop, admin = ctx["user2"], ctx["shop"], ctx["admin"]
    pid = make_product(C, shop, "B")
    if not user or not pid:
        return
    log("  --- B 已发货整单退款（初值库存=%d，下单 2 件）---" % INIT_STOCK)
    od = new_paid_order(C, user, shop, pid)
    if not od:
        return
    sh = C.call("POST", "/orders/%s/ship" % od["no"], shop["token"])
    s_after_ship, _sales_after_ship = C.stock(admin["token"], pid)
    odx = (C.call("GET", "/orders/%s" % od["no"], user["token"])["data"] or {})
    log("    发货=%s 发货后库存=%s 订单状态=%s shipTime=%s" % (
        sh["code"], s_after_ship, odx.get("status"), bool(odx.get("shipTime"))))
    if not odx.get("shipTime"):
        log("    发货未生效，本场景不判")
        return
    fc, ac = full_refund(C, shop, user, od["no"])
    s2, sales2 = C.stock(admin["token"], pid)
    logs = C.stock_logs(admin["token"], od["no"])
    st = (C.call("GET", "/orders/%s" % od["no"], user["token"])["data"] or {})
    log("    整单退款(申请=%s 审核=%s)后库存=%s 销量=%s 订单状态=%s" % (fc, ac, s2, sales2, st.get("status")))
    log("    库存流水: %s" % " / ".join(logs))
    log("    理论终值：库存=%d（货已出仓不回仓）销量=%s（发货后 %s − 回退 2）实测：库存=%s 销量=%s"
        % (INIT_STOCK - 2, _sales_after_ship - 2, _sales_after_ship, s2, sales2))
    if sales2 is not None and _sales_after_ship is not None and sales2 > _sales_after_ship - 2:
        finding("P2-中等", "T20", "已发货订单退款后销量不回退（Java 逆向不随发货门控）→ 双侧口径漂移",
                "B 场景｜发货后销量=%s，整单退款后=%s（Java 同场景回退到 %s）"
                % (_sales_after_ship, sales2, _sales_after_ship - 2),
                "销量口径与 Java 不一致：同一笔退款两侧算出的日均销量不同，镜像演示与后端给出矛盾的采购建议",
                "web-preview/lib/refund.js:restoreAssets 销量回退与库存回补写在同一 shipTime 门控内，"
                "把「库存不回仓」误当成「销量不回退」（Java 第 3 步门控、第 5 步不门控）",
                "销量回退移出 shipTime 门控，与库存回补各自独立判定")
    if s2 is not None and s2 > INIT_STOCK - 2:
        finding("P2-中等", "T20", "已发货订单整单退款仍回补库存（生鲜仅退款不退货）→ 库存凭空虚高",
                "B 场景｜商品 %s 发货后库存=%s，整单退款后=%d（应仍为 %d，虚高 %d）"
                % (pid, s_after_ship, s2, INIT_STOCK - 2, s2 - (INIT_STOCK - 2)),
                "退款回仓假设商品回流，但生鲜/已发货订单货不会退回仓库；虚高库存直接被后续订单卖光 → 超卖",
                "web-preview/lib/refund.js:restoreAssets 无 shipTime 门控（Java executeRefundCore 显式 "
                "`if (order.getShipTime() == null)` 才回补，R-04）",
                "restoreAssets 增加 shipTime 门控：已发货只退资金，不回补库存/销量")


def run_side(C, label):
    log("")
    log("=" * 78)
    log("%s：T20 库存回补量与发货门控" % label)
    log("=" * 78)
    shop = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {})
    admin = (C.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
    if not shop.get("token") or not admin.get("token"):
        log("  商家/管理员登录失败，跳过 %s" % label)
        return
    ctx = {"shop": shop, "admin": admin, "user": mkuser(C, "a")}
    ctx["user2"] = mkuser(C, "b")
    if not ctx["user"] or not ctx["user2"]:
        return
    scenario_a(C, ctx)
    time.sleep(10.5)
    scenario_b(C, ctx)


def cleanup_java():
    log("")
    log("== Java 夹具清理（rtm7_ 前缀）==")
    uids = sql("select group_concat(id) from `user` where username like 'rtm7_%%'")
    pids = sql("select group_concat(id) from product where name like 'rtm7_%%'")
    oids = sql("select group_concat(o.id) from `order` o join `user` u on u.id=o.user_id where u.username like 'rtm7_%%'")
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
            "delete from stock_log where biz_no in (select order_no from `order` where id in (%s))" % oids,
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
    log("  rtm7_ 用户残留=%s 商品残留=%s" % (
        sql("select count(*) from `user` where username like 'rtm7_%%'"),
        sql("select count(*) from product where name like 'rtm7_%%'")))


def main():
    log("# T20 库存回补量与发货门控探针 %s" % time.strftime("%F %T"))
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
