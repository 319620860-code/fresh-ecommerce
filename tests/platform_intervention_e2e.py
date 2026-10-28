#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 平台介入工单闭环 端到端回归（stdlib only）。

覆盖：
  PT01 商家驳回退款后，用户可用「商家拒绝退款」发起介入，金额由服务端核算
  PT02 同一订单处理中工单不可重复提交；工单列表透出 active
  PT03 平台待办列表带商家/订单/收货人脱敏信息
  PT04 用户与商家分别收到受理站内信
  PT05 平台「责令商家限时处理」→ PROCESSING，用户/商家各收到通知且不被幂等吞掉
  PT06 平台判退 → RESOLVED_REFUND，订单取消并原路退款，双方收到结果通知
  PT07 已处理工单不可重复操作
  PT08 类型/描述/超时门槛的服务端校验
  PT09 「其他问题」工单可驳回，驳回理由必填
  PT10 售后被拒可发起介入，平台赔付不改订单状态、售后单标记已退
  PT11 严重超时工单按运费保底赔付，订单状态不变（仅补偿）

依赖环境变量：BASE_URL（默认 http://127.0.0.1:3131，仅验证隔离实例）。
注意：会下单/退款/写站内信，请勿指向演示端口 3000/3100 或持久化实例。
"""
import json
import math
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
from datetime import date

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://127.0.0.1:3131"
PW = "123456"
results = []


def req(method, path, body=None, token=None, params=None):
    url = BASE + path
    if params:
        url += "?" + urllib.parse.urlencode(params)
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            return resp.status, json.loads(resp.read().decode())
    except urllib.error.HTTPError as e:
        try:
            b = json.loads(e.read().decode())
        except Exception:
            b = {"raw": "http %d" % e.code}
        return e.code, b


def check(name, cond, detail=""):
    results.append((name, bool(cond), detail))
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", name, (" :: " + str(detail)) if detail else ""))


def login(username):
    st, d = req("POST", "/api/auth/login", {"username": username, "password": PW})
    data = d.get("data") or {}
    if not data.get("token"):
        raise RuntimeError("login %s failed: %s %s" % (username, st, d))
    return data["token"], data.get("user") or {}


def summary():
    passed = sum(1 for _, c, _ in results if c)
    print("\nPASS=%d FAIL=%d" % (passed, len(results) - passed))
    sys.exit(0 if passed == len(results) else 1)


def err_text(d):
    return str(d.get("message") or d)


def notifications(token, keyword):
    st, d = req("GET", "/api/notifications", token=token, params={"limit": 100})
    return [n for n in (d.get("data") or []) if keyword in str(n.get("title") or "")]


def order_detail(token, order_no):
    st, d = req("GET", "/api/orders/%s" % order_no, token=token)
    return d.get("data") or {}


def main():
    user, user_info = login("user")
    shop, _ = login("shop")
    admin, _ = login("admin")

    st, d = req("GET", "/api/addresses", token=user)
    addrs = d.get("data") or []
    if not addrs:
        print("!! 演示用户没有收货地址，无法验证")
        return summary()
    addr = addrs[0]
    st, d = req("GET", "/api/delivery-zones")
    city = addr.get("city") or ""
    zones = [z for z in (d.get("data") or []) if z.get("city") and (z["city"] in city or city in z["city"])]
    min_order = max([float(z.get("minOrderAmount") or 0) for z in zones] or [0])

    today = date.today().isoformat()
    st, d = req("GET", "/api/products", params={"size": 100})
    goods = [p for p in ((d.get("data") or {}).get("records") or [])
             if p.get("merchantId") == 1 and p.get("stock", 0) > 0
             and not p.get("coldChainRequired")
             and (not p.get("expiryDate") or p["expiryDate"] >= today)]

    def qty_for(p):
        price = float(p.get("price") or 0)
        if price <= 0:
            return 1
        return max(1, int(math.ceil(min_order * 1.2 / price)))

    goods = [p for p in goods if qty_for(p) <= int(p.get("stock") or 0)]
    if not goods:
        print("!! 可用普通商品不足，跳过")
        return summary()

    def new_paid_order(tag):
        p = goods[0]
        st, d = req("POST", "/api/orders", {"addressId": addr["id"], "productId": p["id"],
                                            "quantity": qty_for(p), "remark": tag}, token=user)
        o = d.get("data") or {}
        if not o.get("orderNo"):
            raise RuntimeError("create order failed: %s" % d)
        st, d = req("POST", "/api/payments/create", {"orderId": o["id"]}, token=user)
        pay_no = (d.get("data") or {}).get("payNo")
        if not pay_no:
            raise RuntimeError("payment create failed: %s" % d)
        req("POST", "/api/payments/%s/confirm" % pay_no, token=user)
        detail = order_detail(user, o["orderNo"])
        if detail.get("status") != "PAID":
            raise RuntimeError("order %s not PAID: %s" % (o["orderNo"], detail.get("status")))
        return detail

    # ============ A. 商家拒绝退款 → 平台介入判退 ============
    oa = new_paid_order("pt-refund-rejected")
    req("POST", "/api/orders/%s/refund/apply" % oa["orderNo"],
        {"reason": "商品明显不新鲜，申请整单退款"}, token=user)
    st, d = req("POST", "/api/merchant/orders/%s/refund/audit" % oa["orderNo"],
                {"approve": False, "remark": "出库温控正常，不支持整单退款"}, token=shop)
    oa = order_detail(user, oa["orderNo"])
    check("PT01a 商家驳回退款后订单状态为 REJECTED", oa.get("refundStatus") == "REJECTED", oa.get("refundStatus"))

    # R-15 口径复验（镜像侧）：同订单再次申请并驳回，站内信只留最新一条
    req("POST", "/api/orders/%s/refund/apply" % oa["orderNo"],
        {"reason": "已补充照片，商品确实变质"}, token=user)
    st, d = req("POST", "/api/merchant/orders/%s/refund/audit" % oa["orderNo"],
                {"approve": False, "remark": "补充照片仍无法证明到货即变质"}, token=shop)
    rejects = notifications(user, "退款申请已驳回")
    check("PT01a2 二次驳回通知被替换而非叠加",
          len(rejects) == 1 and "补充照片仍无法证明" in str(rejects[0].get("content")),
          [n.get("content") for n in rejects])
    oa = order_detail(user, oa["orderNo"])

    reason = "商品到货已明显变质，照片已上传，商家仍拒绝退款，请平台核实处理"
    st, d = req("POST", "/api/platform-tickets",
                {"orderNo": oa["orderNo"], "type": "REFUND_REJECTED", "reason": reason,
                 "contactPhone": "13800001234"}, token=user)
    ta = d.get("data") or {}
    check("PT01b 可发起「商家拒绝退款」介入", d.get("code") == 200 and ta.get("status") == "PENDING",
          err_text(d) if d.get("code") != 200 else ta.get("ticketNo"))
    check("PT01c 退款金额由服务端按剩余可退额度核算",
          abs(float(ta.get("refundAmount") or 0) - float(oa.get("payAmount") or 0)) < 0.01,
          "ticket=%s order=%s" % (ta.get("refundAmount"), oa.get("payAmount")))
    check("PT01d 工单带 24h SLA 截止时间", bool(ta.get("slaDeadline")), ta.get("slaDeadline"))
    check("PT01e 商家驳回退款通知带平台介入入口",
          any("退款申请已驳回" in n.get("title", "") and "escalate=1" in str(n.get("link"))
              for n in notifications(user, "退款申请已驳回")))

    st, d = req("POST", "/api/platform-tickets",
                {"orderNo": oa["orderNo"], "type": "REFUND_REJECTED", "reason": reason}, token=user)
    check("PT02a 同一订单不可重复提交处理中工单", d.get("code") != 200 and "处理中" in err_text(d), err_text(d))

    st, d = req("GET", "/api/platform-tickets", token=user, params={"orderNo": oa["orderNo"]})
    mine = d.get("data") or []
    check("PT02b 用户工单列表按订单过滤且标记 active",
          len(mine) == 1 and mine[0].get("active") is True, mine[:1])

    st, d = req("GET", "/api/admin/platform-tickets", token=admin, params={"status": "ACTIVE"})
    pend = [t for t in (d.get("data") or []) if t.get("ticketNo") == ta.get("ticketNo")]
    check("PT03a 平台待办可见该工单且带订单状态", len(pend) == 1 and bool(pend[0].get("orderStatusText")), pend[:1])
    check("PT03b 平台待办带商家名与脱敏收货电话",
          bool(pend and pend[0].get("merchantName")) and bool(pend and "*" in str(pend[0].get("receiverPhone"))),
          pend[0].get("receiverPhone") if pend else None)

    check("PT04a 用户收到受理通知", len(notifications(user, "平台已受理")) >= 1)
    check("PT04b 商家收到介入提醒", len(notifications(shop, "平台介入提醒")) >= 1)

    st, d = req("POST", "/api/admin/platform-tickets/%s/handle" % ta["ticketNo"],
                {"action": "URGE", "remark": "请商家 24 小时内联系用户协商退款"}, token=admin)
    tb = d.get("data") or {}
    check("PT05a 责令商家后工单为 PROCESSING", d.get("code") == 200 and tb.get("status") == "PROCESSING",
          err_text(d) if d.get("code") != 200 else tb.get("status"))
    check("PT05b 用户收到「责令商家」通知", len(notifications(user, "平台已责令商家限时处理")) >= 1)
    check("PT05c 商家收到「责令商家」通知（不被幂等吞掉）",
          len(notifications(shop, "平台责令限时处理")) >= 1,
          [n.get("title") for n in notifications(shop, "平台")])

    st, d = req("POST", "/api/admin/platform-tickets/%s/handle" % ta["ticketNo"],
                {"action": "REFUND", "remark": "商家举证不足，平台判定全额退款"}, token=admin)
    tc = d.get("data") or {}
    check("PT06a 平台判退后工单为 RESOLVED_REFUND 且有退款单号",
          d.get("code") == 200 and tc.get("status") == "RESOLVED_REFUND" and bool(tc.get("refundNo")),
          err_text(d) if d.get("code") != 200 else tc.get("refundNo"))
    oa2 = order_detail(user, oa["orderNo"])
    check("PT06b 订单已取消且退款到账",
          oa2.get("status") == "CANCELLED" and oa2.get("refundStatus") == "REFUNDED",
          "%s/%s" % (oa2.get("status"), oa2.get("refundStatus")))
    check("PT06c 用户收到退款完成通知", len(notifications(user, "平台介入处理完成：已退款")) >= 1)
    check("PT06d 商家收到处理结果通知", len(notifications(shop, "平台介入处理完成")) >= 1)

    st, d = req("POST", "/api/admin/platform-tickets/%s/handle" % ta["ticketNo"],
                {"action": "REFUND", "remark": "重复处理"}, token=admin)
    check("PT07 已完成工单不可重复处理", d.get("code") != 200 and "已处理" in err_text(d), err_text(d))

    # ============ B. 校验与「其他问题」驳回 ============
    ob = new_paid_order("pt-validation")
    st, d = req("POST", "/api/platform-tickets",
                {"orderNo": ob["orderNo"], "reason": "字太少"}, token=user)
    check("PT08a 问题描述少于 10 字被拒", d.get("code") != 200 and "10" in err_text(d), err_text(d))
    st, d = req("POST", "/api/platform-tickets",
                {"orderNo": ob["orderNo"], "type": "NOT_EXIST", "reason": "这是一段足够长的问题描述内容"}, token=user)
    check("PT08b 无效介入类型被拒", d.get("code") != 200 and "无效" in err_text(d), err_text(d))
    st, d = req("POST", "/api/platform-tickets",
                {"orderNo": ob["orderNo"], "type": "DELAY", "reason": "这是一段足够长的问题描述内容"}, token=user)
    check("PT08c 未达严重超时不可按超时介入", d.get("code") != 200 and "超时" in err_text(d), err_text(d))

    st, d = req("POST", "/api/platform-tickets",
                {"orderNo": ob["orderNo"], "type": "OTHER", "reason": "想咨询发票开具与配送时间的问题"}, token=user)
    tbx = d.get("data") or {}
    check("PT09a 可发起「其他问题」工单", d.get("code") == 200 and tbx.get("status") == "PENDING", err_text(d))
    st, d = req("POST", "/api/admin/platform-tickets/%s/handle" % tbx.get("ticketNo"),
                {"action": "REJECT", "remark": "无"}, token=admin)
    check("PT09b 驳回介入必须填写足够理由", d.get("code") != 200 and "理由" in err_text(d), err_text(d))
    st, d = req("POST", "/api/admin/platform-tickets/%s/handle" % tbx.get("ticketNo"),
                {"action": "REJECT", "remark": "咨询类问题已电话回复用户，不构成赔付"}, token=admin)
    check("PT09c 驳回后工单为 REJECTED", d.get("code") == 200 and (d.get("data") or {}).get("status") == "REJECTED",
          err_text(d) if d.get("code") != 200 else "")
    check("PT09d 用户收到驳回结果通知", len(notifications(user, "平台介入结果：未支持本次申请")) >= 1)

    # ============ C. 售后被拒 → 平台赔付 ============
    oc = new_paid_order("pt-aftersale")
    st, d = req("POST", "/api/orders/%s/ship" % oc["orderNo"], token=shop)
    if d.get("code") != 200:
        print("!! 发货失败，跳过售后链路：%s" % err_text(d))
    else:
        item = (order_detail(user, oc["orderNo"]).get("items") or [{}])[0]
        st, d = req("POST", "/api/aftersale/apply",
                    {"orderNo": oc["orderNo"], "orderItemId": item.get("id"), "quantity": 1,
                     "type": "QUALITY", "reason": "收到的水果有明显腐烂，包装内积水"}, token=user)
        as_ticket = d.get("data") or {}
        check("PT10a 无凭证售后转人工待商家处理", d.get("code") == 200 and as_ticket.get("status") == "PENDING",
              err_text(d) if d.get("code") != 200 else as_ticket.get("status"))
        st, d = req("POST", "/api/merchant/aftersale/%s/handle" % as_ticket.get("ticketNo"),
                    {"action": "REJECT", "remark": "签收时外观完好，无法确认腐烂"}, token=shop)
        check("PT10b 商家可拒绝售后工单", d.get("code") == 200, err_text(d))
        check("PT10c 售后被拒通知带平台介入入口",
              any("escalate=1" in str(n.get("link")) for n in notifications(user, "售后工单处理结果")))
        st, d = req("POST", "/api/platform-tickets",
                    {"orderNo": oc["orderNo"], "type": "AFTERSALE_REJECTED",
                     "reason": "售后工单已被商家拒绝，凭证照片已提交，请平台复核"}, token=user)
        tas = d.get("data") or {}
        check("PT10d 可发起「售后被拒」介入且金额大于 0",
              d.get("code") == 200 and float(tas.get("refundAmount") or 0) > 0, err_text(d))
        st, d = req("POST", "/api/admin/platform-tickets/%s/handle" % tas.get("ticketNo"),
                    {"action": "REFUND", "remark": "凭证有效，平台判定赔付"}, token=admin)
        check("PT10e 平台赔付后售后单标记已退", d.get("code") == 200 and (d.get("data") or {}).get("status") == "RESOLVED_REFUND",
              err_text(d) if d.get("code") != 200 else "")
        oc2 = order_detail(user, oc["orderNo"])
        check("PT10f 赔付不改订单履约状态", oc2.get("status") == "SHIPPED", oc2.get("status"))
        check("PT10g 订单累计补偿金额已记账", float(oc2.get("compensateAmount") or 0) > 0,
              oc2.get("compensateAmount"))

    # ============ D. 严重超时 → 运费保底补偿 ============
    st, d = req("GET", "/api/orders", token=user, params={"size": 100})
    demo = [o for o in ((d.get("data") or {}).get("records") or [])
            if o.get("orderNo") == "FDEMO0001SHIP"]
    if not demo:
        print("!! 未找到演示超时订单 FDEMO0001SHIP，跳过超时链路")
    else:
        od = demo[0]
        if od.get("refundStatus") != "NONE":
            print("!! 演示超时订单退款态已变更（%s），跳过" % od.get("refundStatus"))
        else:
            st, d = req("POST", "/api/platform-tickets",
                        {"orderNo": od["orderNo"], "type": "DELAY",
                         "reason": "订单已超过预计送达时间两小时仍未收到，请平台处理"}, token=user)
            td = d.get("data") or {}
            expect = max(float(od.get("freightAmount") or 0), 5)
            check("PT11a 严重超时可发起介入且按运费保底核算",
                  d.get("code") == 200 and abs(float(td.get("refundAmount") or 0) - expect) < 0.01,
                  "%s vs %s" % (td.get("refundAmount"), expect))
            check("PT11b 工单记录超时分钟数", int(td.get("delayMinutes") or 0) >= 60, td.get("delayMinutes"))
            st, d = req("POST", "/api/admin/platform-tickets/%s/handle" % td.get("ticketNo"),
                        {"action": "REFUND", "remark": "超时属实，按运费补偿用户"}, token=admin)
            check("PT11c 平台超时补偿成功", d.get("code") == 200 and (d.get("data") or {}).get("status") == "RESOLVED_REFUND",
                  err_text(d) if d.get("code") != 200 else "")
            od2 = order_detail(user, od["orderNo"])
            check("PT11d 超时补偿不改订单履约状态", od2.get("status") == od.get("status"),
                  "%s -> %s" % (od.get("status"), od2.get("status")))
            check("PT11e 订单累计补偿金额已记账", float(od2.get("compensateAmount") or 0) >= expect - 0.01,
                  od2.get("compensateAmount"))

    summary()


if __name__ == "__main__":
    main()
