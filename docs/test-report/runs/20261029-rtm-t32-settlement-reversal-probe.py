#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T32：已结算订单退款的「商家结算款冲回」双侧对照（授权自检）

Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 演示镜像 :3163。

链路：下单 2 → 支付 → 发货 → 推进配送至已送达 → 确认收货（此时结算入账，商家可提现余额增加）
     → 在售后窗内申请退款 → 商家审核同意 → 读回商家资金与结算流水。

S1 整单（FULL）退款：Java OrderServiceImpl:1483 调 reverseOnRefund（插 REFUND_BACK 负数流水
   + balance=GREATEST(balance-back,0)）；镜像 lib/refund.js 的 FULL 分支只调 restoreAssets，
   没有结算冲回 → 商家白拿货款、平台两头出血。
S2 部分（PARTIAL）退款：镜像 refund.js:232 有冲回，Java OrderServiceImpl:1367 也有 → 对照金额口径。
S3 资金总览 totalSettled 口径：Java 由 merchant_settlement 流水求和得出（净额、随退款下降），
   镜像是结算时累加的计数器（毛额、不随退款下降）→ 同一字段名两种含义。
S4 待审核（PENDING）店铺访问资金端点：Java currentFundMerchantId() 拒绝，镜像 requireMerchant() 是否放行。

纪律：夹具前缀 rtm9_；Java 侧跑完按前缀清理，并把商家 balance/frozen_balance 复位到实验前值，
     删除本次产生的 merchant_settlement 行，避免污染 :8091 的后续回归。
"""
import random
import subprocess
import time

import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-t32-settlement.log"
SFX = time.strftime("%H%M%S")
FINDINGS = []
RATE = 0.05  # 双侧当前一致的平台佣金率
MERCHANT_SNAPSHOT = []  # Java 侧实验前商家余额，跑完复位（rt14 还要给后续回归用）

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

    def funds(self, tok):
        r = self.call("GET", "/merchant/funds", tok)
        return r if r["code"] != 200 else {"code": 200, "msg": "", "data": r["data"] or {}}

    def settlements_for(self, tok, ono):
        rows = self.call("GET", "/merchant/funds/settlements", tok, params={"limit": 200})["data"] or []
        return [x for x in rows if x.get("orderNo") == ono]


def mkuser(C, tag):
    un = "rtm9_cx_%s_%s" % (tag, SFX)
    phone = "136" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  消费者注册失败 -> %s %s" % (r["code"], r["msg"]))
        return None
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    addr = C.call("POST", "/addresses", tok, json={
        "receiver": "rtm9", "phone": phone, "province": "北京市", "city": "北京",
        "district": "朝阳区", "detail": "rtm9 测试路 1 号", "inColdZone": 1, "isDefault": 1})["data"]
    return {"token": tok, "addr": addr, "name": un, "phone": phone}


def make_product(C, shop, tag):
    r = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm9_结算_%s_%s" % (tag, SFX), "categoryId": 1, "price": 40, "stock": 100,
        "unit": "份", "mainImage": "/products/apple.jpg"})
    if not r["data"]:
        log("  建商品失败: %s" % r["msg"])
        return None
    pid = r["data"]["id"]
    C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
    return pid


def settle_chain(C, user, shop, pid, tag):
    """下单 2 → 支付 → 发货 → 推进配送 → 确认收货，返回订单概要 + 结算后资金快照"""
    o = C.call("POST", "/orders", user["token"],
               json={"addressId": user["addr"], "productId": pid, "quantity": 2})
    if not o["data"]:
        log("    %s 下单失败: %s" % (tag, o["msg"]))
        return None
    oid, ono = o["data"]["id"], o["data"]["orderNo"]
    payno = (C.call("POST", "/payments/create", user["token"], json={"orderId": oid})["data"] or {}).get("payNo")
    C.call("POST", "/payments/%s/confirm" % payno, user["token"])
    sh = C.call("POST", "/orders/%s/ship" % ono, shop["token"])
    if sh["code"] != 200:
        log("    %s 发货失败: %s" % (tag, sh["msg"]))
        return None
    for _ in range(6):
        st = (C.call("GET", "/orders/%s" % ono, user["token"])["data"] or {})
        if st.get("status") == "DELIVERED":
            break
        d = C.call("POST", "/orders/%s/simulate-delivery" % ono, shop["token"])
        if d["code"] != 200:
            log("    %s 配送推进受阻: %s" % (tag, d["msg"]))
            break
    st = (C.call("GET", "/orders/%s" % ono, user["token"])["data"] or {})
    if st.get("status") != "DELIVERED":
        log("    %s 未达「已送达」（当前 %s），本场景不判" % (tag, st.get("status")))
        return None
    rc = C.call("POST", "/orders/%s/receive" % ono, user["token"])
    if rc["code"] != 200:
        log("    %s 确认收货失败: %s" % (tag, rc["msg"]))
        return None
    st = (C.call("GET", "/orders/%s" % ono, user["token"])["data"] or {})
    rows = C.settlements_for(shop["token"], ono)
    return {"no": ono, "payAmount": st.get("payAmount"), "status": st.get("status"),
            "settleRows": rows, "funds": (C.funds(shop["token"])["data"] or {})}


def row_sum(rows, typ):
    return round(sum(float(x.get("amount") or 0) for x in rows if x.get("type") == typ), 2)


def s1_full_refund(C, ctx):
    """已结算订单整单退款：商家结算款是否冲回"""
    user, shop = ctx["user"], ctx["shop"]
    pid = make_product(C, shop, "FULL")
    if not pid:
        return
    log("  --- S1 已结算订单整单退款 ---")
    snap = settle_chain(C, user, shop, pid, "S1")
    if not snap:
        return
    f0 = snap["funds"]
    bal0 = float(f0.get("balance") or 0)
    settle_row_amt = row_sum(snap["settleRows"], "SETTLE")
    log("    结算后：payAmount=%s 状态=%s SETTLE 流水=%s（合计 %s）"
        % (snap["payAmount"], snap["status"], [(r.get("type"), r.get("amount")) for r in snap["settleRows"]], settle_row_amt))
    log("    结算后资金：balance=%s totalSettled=%s totalCommission=%s"
        % (bal0, f0.get("totalSettled"), f0.get("totalCommission")))

    ap = C.call("POST", "/orders/%s/refund/apply" % snap["no"], user["token"], json={"reason": "rtm9 收货后整单退款"})
    au = C.call("POST", "/merchant/orders/%s/refund/audit" % snap["no"], shop["token"],
                json={"approve": True, "remark": "rtm9 同意整单退款"})
    log("    整单退款：申请=%s(%s) 审核=%s(%s)" % (ap["code"], ap["msg"][:24], au["code"], au["msg"][:24]))
    if au["code"] != 200:
        log("    审核未通过，本场景不判")
        return

    rows = C.settlements_for(shop["token"], snap["no"])
    f1 = (C.funds(shop["token"])["data"] or {})
    bal1 = float(f1.get("balance") or 0)
    back = row_sum(rows, "REFUND_BACK")
    refund_amt = float(snap["payAmount"] or 0)
    theory_back = round(refund_amt * (1 - RATE), 2)
    log("    退款后流水类型=%s REFUND_BACK 合计=%s" % ([r.get("type") for r in rows], back))
    log("    退款后资金：balance=%s（较结算后 %+.2f）totalSettled=%s totalCommission=%s"
        % (bal1, bal1 - bal0, f1.get("totalSettled"), f1.get("totalCommission")))
    log("    理论：应产生 REFUND_BACK 约 -%.2f 且商家余额同步扣减；实测冲回=%s 余额变化=%+.2f"
        % (theory_back, back, bal1 - bal0))

    st = (C.call("GET", "/orders/%s" % snap["no"], user["token"])["data"] or {})
    label = "Java" if C.base == JAVA else "镜像"
    if back == 0 and bal1 == bal0:
        if label == "镜像":
            finding("P1-严重", "T32",
                    "已结算订单整单退款不回冲商家结算款（镜像）→ 商家白拿货款，平台两头出血",
                    "%s 侧｜商品 %s 订单 %s：确认收货已结算 SETTLE=%s（余额 %s）→ 售后窗内整单退款 ¥%.2f "
                    "审核通过（code=%s），退款后 REFUND_BACK 流水=无、商家余额 %s → %s（变化 0.00），订单状态=%s"
                    % (label, pid, snap["no"], settle_row_amt, bal0, refund_amt, au["code"], bal0, bal1,
                       st.get("status")),
                    "用户已全额收到退款，商家账面还留着这笔货款（净额 95%%）可继续提现：一单两头出钱，"
                    "平台净亏 ≈ 结算净额 ¥%.2f；且这是演示站口径，评审看到的资金流水与真实后端相反"
                    % (refund_amt * (1 - RATE)),
                    "web-preview/lib/refund.js:executeApprovedRefund 的 FULL 分支（:172-193）只调 restoreAssets，"
                    "把「结算冲回」写在 PARTIAL 分支（:232）里；Java 两条入口（OrderServiceImpl:1367 部分 / :1483 整单）都调 reverseOnRefund",
                    "冲回逻辑提为单一实现（reverseSettlementOnRefund），FULL 与 PARTIAL 分支共同调用，"
                    "余额扣减下限 0 对齐 Java GREATEST")
        else:
            check_item("Java 整单退款未冲回（预期应有）", "实测 REFUND_BACK=%s 余额变化=%+.2f" % (back, bal1 - bal0))
    else:
        log("    %s 侧冲回已发生，判为防护有效" % label)
        if abs(back + theory_back) > 0.02:
            check_item("冲回金额与理论差异", "%s REFUND_BACK=%s 理论=-%.2f（佣金率口径或四舍五入差异）"
                       % (label, back, theory_back))
    ctx.setdefault("s3", {})[label] = {"before": f0, "after": f1, "refund": refund_amt,
                                       "back": back, "settle": settle_row_amt}


def s2_partial_refund(C, ctx):
    """已结算订单部分退款 1 件：双侧冲回金额口径对照"""
    user, shop = ctx["user2"], ctx["shop"]
    pid = make_product(C, shop, "PART")
    if not pid:
        return
    log("  --- S2 已结算订单部分退款 1 件 ---")
    snap = settle_chain(C, user, shop, pid, "S2")
    if not snap:
        return
    bal0 = float((C.funds(shop["token"])["data"] or {}).get("balance") or 0)
    items = ((C.call("GET", "/orders/%s" % snap["no"], user["token"])["data"] or {}).get("items") or [])
    if not items:
        log("    明细为空，跳过")
        return
    ap = C.call("POST", "/orders/%s/refund/apply" % snap["no"], user["token"],
                json={"reason": "rtm9 部分退款", "lines": [{"orderItemId": items[0]["id"], "quantity": 1}]})
    au = C.call("POST", "/merchant/orders/%s/refund/audit" % snap["no"], shop["token"],
                json={"approve": True, "remark": "rtm9 同意部分退款"})
    rows = C.settlements_for(shop["token"], snap["no"])
    bal1 = float((C.funds(shop["token"])["data"] or {}).get("balance") or 0)
    back = row_sum(rows, "REFUND_BACK")
    refund_amt = round(float((C.call("GET", "/orders/%s" % snap["no"], user["token"])["data"] or {})
                             .get("partialRefundAmount") or 0), 2)
    theory = round(refund_amt * (1 - RATE), 2)
    log("    部分退款：申请=%s 审核=%s 退款额=%s" % (ap["code"], au["code"], refund_amt))
    log("    流水=%s REFUND_BACK=%s 余额 %s → %s（%+.2f）理论冲回=-%.2f"
        % ([r.get("type") for r in rows], back, bal0, bal1, bal1 - bal0, theory))
    label = "Java" if C.base == JAVA else "镜像"
    ctx.setdefault("s2", {})[label] = {"back": back, "delta": round(bal1 - bal0, 2), "refund": refund_amt}
    if au["code"] == 200 and refund_amt > 0 and back == 0:
        finding("P1-严重", "T32", "已结算订单部分退款也不冲回（镜像）",
                "%s 侧｜订单 %s 部分退 ¥%s 后 REFUND_BACK=无，余额变化 %+.2f" % (label, snap["no"], refund_amt, bal1 - bal0),
                "同 S1", "同 S1", "同 S1")


def s3_overview_basis(ctx):
    log("  --- S3 资金总览 totalSettled 口径 ---")
    d = ctx.get("s3", {})
    for label, v in d.items():
        b, a = v["before"], v["after"]
        log("    %s｜结算后 totalSettled=%s totalCommission=%s → 整单退款后 totalSettled=%s totalCommission=%s"
            % (label, b.get("totalSettled"), b.get("totalCommission"), a.get("totalSettled"), a.get("totalCommission")))
    if "Java" in d and "镜像" in d:
        j, n = d["Java"], d["镜像"]
        j_delta = round(float(j["before"].get("totalSettled") or 0) - float(j["after"].get("totalSettled") or 0), 2)
        n_delta = round(float(n["before"].get("totalSettled") or 0) - float(n["after"].get("totalSettled") or 0), 2)
        log("    整单退款使「累计结算」下降：Java %+.2f ｜ 镜像 %+.2f" % (-j_delta, -n_delta))
        log("    口径注记：Java totalSettled = merchant_settlement 流水求和（净额、含负数冲回）；"
            "镜像 = 结算时累加的毛额计数器（payAmount 口径，不含佣金扣减，也不随退款下降）")
        if j_delta > 0 and n_delta == 0:
            finding("P2-高危", "T32",
                    "同名字段 totalSettled 两侧含义不同：Java 按流水求和（净额、随退款回退），镜像按毛额累加计数器（永不回退）",
                    "Java｜累计结算随整单退款 %+.2f（流水求和）；镜像｜同一动作累计结算纹丝不动（%.2f → %.2f），"
                    "且镜像的数按 payAmount 毛额累加（Java 按扣佣后净额）"
                    % (-j_delta, float(n["before"].get("totalSettled") or 0), float(n["after"].get("totalSettled") or 0)),
                    "商家/平台看到的「累计结算」在演示站与真实后端是两个数：演示站虚高（毛额）且退款不回落，"
                    "做经营分析与对账时会得出相反结论",
                    "web-preview/routes/merchant.js:588 /funds 直接回显 fund.totalSettled 计数器；"
                    "Java MerchantFundServiceImpl:144-153 由 settlementMapper 求和得出",
                    "镜像 /funds 的 totalSettled/totalCommission 改为按 settlements 流水求和（与 Java 同源同口径）")


def s4_pending_merchant(C, ctx):
    log("  --- S4 待审核店铺访问资金端点 ---")
    label = "Java" if C.base == JAVA else "镜像"
    un = "rtm9_mch_%s_%s" % (SFX, label[:2])
    phone = "137" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register",
               json={"username": un, "password": "123456", "phone": phone,
                     "role": "MERCHANT", "shopName": "rtm9_待审核店_%s" % SFX})
    if r["code"] != 200:
        log("    %s 商家入驻注册失败: %s" % (label, r["msg"]))
        return
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    f = C.funds(tok)
    w = C.call("POST", "/merchant/funds/withdraw", tok, json={"amount": 1})
    s = C.call("GET", "/merchant/funds/settlements", tok)
    log("    %s｜PENDING 店铺 /funds=%s(%s) /funds/settlements=%s /funds/withdraw=%s(%s)"
        % (label, f["code"], (f.get("msg") or "")[:20], s["code"], w["code"], (w.get("msg") or "")[:20]))
    ctx.setdefault("s4", {})[label] = {"funds": f["code"], "withdraw": w["code"], "msg": (f.get("msg") or "")[:24]}
    if f["code"] == 200 and label == "镜像":
        check_item("镜像 PENDING 店铺可读资金总览（Java 拒绝）",
                   "/funds code=200 而 Java 侧同请求被 currentFundMerchantId() 拒绝；"
                   "余额为 0 时无资损，但演示站与后端在「未过审能否看资金」上给出矛盾答复")


def run_side(C, label):
    log("")
    log("=" * 78)
    log("%s：T32 已结算订单退款的结算冲回与资金口径" % label)
    log("=" * 78)
    shop = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {})
    if not shop.get("token"):
        log("  商家登录失败，跳过 %s" % label)
        return
    ctx = {"shop": shop, "user": mkuser(C, "a"), "user2": mkuser(C, "b")}
    if not ctx["user"] or not ctx["user2"]:
        return
    s1_full_refund(C, ctx)
    time.sleep(10.5)
    s2_partial_refund(C, ctx)
    s3_overview_basis(ctx)
    s4_pending_merchant(C, ctx)


def snapshot_java_merchants():
    rows = sql("select concat(id,'|',balance,'|',frozen_balance) from merchant")
    MERCHANT_SNAPSHOT.extend([r for r in rows.split("\n") if r])


def restore_java_merchants():
    for r in MERCHANT_SNAPSHOT:
        mid, bal, froz = r.split("|")
        sql("update merchant set balance=%s, frozen_balance=%s where id=%s" % (bal, froz, mid))


def cleanup_java():
    log("")
    log("== Java 夹具清理（rtm9_ 前缀）==")
    restore_java_merchants()
    uids = sql("select group_concat(id) from `user` where username like 'rtm9_%%'")
    pids = sql("select group_concat(id) from product where name like 'rtm9_%%'")
    oids = sql("select group_concat(o.id) from `order` o join `user` u on u.id=o.user_id where u.username like 'rtm9_%%'")
    onos = sql("select group_concat(concat(char(39),o.order_no,char(39))) from `order` o join `user` u on u.id=o.user_id where u.username like 'rtm9_%%'")
    mids = sql("select group_concat(id) from merchant where shop_name like 'rtm9_%%'")
    stmts = []
    if onos and onos != "NULL":
        stmts.append("delete from merchant_settlement where order_no in (%s)" % onos)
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
            "delete from sales_daily where product_id in (select distinct oi.product_id from order_item oi where oi.order_id in (%s)) and stat_date=curdate()" % oids,
            "delete from `order` where id in (%s)" % oids,
        ]
    if uids and uids != "NULL":
        stmts += [
            "delete from points_ledger where user_id in (%s)" % uids,
            "delete from user_coupon where user_id in (%s)" % uids,
            "delete from notification where user_id in (%s)" % uids,
            "delete from behavior_event where user_id in (%s)" % uids,
        ]
    if mids and mids != "NULL":
        stmts.append("delete from merchant where id in (%s)" % mids)
    if uids and uids != "NULL":
        stmts.append("delete from `user` where id in (%s)" % uids)
    if pids and pids != "NULL":
        stmts += ["delete from product where id in (%s)" % pids,
                  "delete from sales_daily where product_id in (%s)" % pids]
    for s in stmts:
        sql(s)
    log("  rtm9_ 用户残留=%s 商品残留=%s 店铺残留=%s 结算流水残留=%s" % (
        sql("select count(*) from `user` where username like 'rtm9_%%'"),
        sql("select count(*) from product where name like 'rtm9_%%'"),
        sql("select count(*) from merchant where shop_name like 'rtm9_%%'"),
        sql("select count(*) from merchant_settlement ms join `order` o on o.order_no=ms.order_no "
            "join `user` u on u.id=o.user_id where u.username like 'rtm9_%%'")))
    log("  shop(merchant id=%s) 余额现值=%s" % (
        sql("select id from merchant where id=1"), sql("select balance from merchant where id=1")))


def main():
    log("# T32 已结算订单退款冲回探针 %s" % time.strftime("%F %T"))
    snapshot_java_merchants()
    log("商家余额快照（Java rt14，实验前）: %s" % " / ".join(MERCHANT_SNAPSHOT))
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
