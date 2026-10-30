#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T15：订单抵扣积分的退还累计是否超过占用（授权自检）
Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 镜像 :3163。
路径：攒积分 → 用积分下 B 单 → 部分退款 → 再整单退款 → 读积分流水。
判据：同一订单 REFUND 类积分回退合计 ≤ 该单 pointsUsed（超出即资损：积分可凭空增发）。
纪律：夹具前缀 rtm4_，Java 侧精确清理；Node 侧用后重启隔离实例。
"""
import random
import subprocess
import time

import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-points.log"
SFX = time.strftime("%H%M%S")
STATE = {"users": [], "products": [], "orders": [], "order_nos": []}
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


def points_of(C, token):
    """积分余额读 /member/info（/auth/profile 不含 points 字段）"""
    d = C.call("GET", "/member/info", token)["data"] or {}
    return int(d.get("points") or 0), d.get("pointsRate")


def mkuser(C):
    un = "rtm4_pt_%s" % SFX
    phone = "137" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  注册失败 -> %s %s" % (r["code"], r["msg"]))
        return None
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    prof = C.call("GET", "/auth/profile", tok)["data"] or {}
    addr = C.call("POST", "/addresses", tok, json={
        "receiver": "rtm4", "phone": phone, "province": "四川省", "city": "成都市",
        "district": "武侯区", "detail": "rtm4 测试路 1 号", "inColdZone": 1, "isDefault": 1})["data"]
    STATE["users"].append(prof.get("id"))
    return {"token": tok, "id": prof.get("id"), "addr": addr, "name": un, "points": prof.get("points") or 0}


def make_product(C, shop):
    r = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm4_积分_%s" % SFX, "categoryId": 1, "price": 40, "stock": 100,
        "unit": "份", "mainImage": "/products/apple.jpg"})
    if not r["data"]:
        log("  建商品失败: %s" % r["msg"])
        return None
    pid = r["data"]["id"]
    C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
    STATE["products"].append(pid)
    return pid


def buy_pay_ship(C, user, shop, pid, qty, use_points=False):
    body = {"addressId": user["addr"], "productId": pid, "quantity": qty}
    if use_points:
        body["usePoints"] = True
    o = C.call("POST", "/orders", user["token"], json=body)
    if not o["data"]:
        log("  下单失败: %s" % o["msg"])
        return None
    d = o["data"]
    STATE["orders"].append(d["id"])
    STATE["order_nos"].append(d["orderNo"])
    oid, ono = d["id"], d["orderNo"]
    payno = (C.call("POST", "/payments/create", user["token"], json={"orderId": oid})["data"] or {}).get("payNo")
    C.call("POST", "/payments/%s/confirm" % payno, user["token"])
    C.call("POST", "/orders/%s/ship" % ono, shop["token"])
    return d


def points_back(C, admin_tok, uid, order_no):
    """该订单的积分回退合计（Java 查库；镜像读管理员导出快照）"""
    if C.base == JAVA:
        s = sql("select coalesce(sum(points),0) from points_ledger where user_id=%s "
                "and change_type='REFUND' and biz_no like 'REFUND:%s%%'" % (uid, order_no))
        rows = sql("select concat(change_type,'=',points,'@',biz_no) from points_ledger "
                   "where user_id=%s and biz_no like '%%%s%%' order by id" % (uid, order_no))
        return float(s or 0), rows
    st = (C.call("GET", "/system/export", admin_tok)["data"] or {})
    logs = [l for l in (st.get("pointsLogs") or []) if l.get("bizNo") == order_no]
    back = sum(l.get("points", 0) for l in logs if l.get("type") == "REFUND")
    rows = "\n".join("%s=%s@%s" % (l.get("type"), l.get("points"), l.get("bizNo")) for l in logs)
    return float(back), rows


def refund_state(C, admin_tok, order_no):
    """退款是否真的执行（读回订单侧状态，避免审核被静默驳回造成假绿）"""
    if C.base == JAVA:
        return sql("select concat(o.status,'|',o.refund_status,'|refunded=',"
                   "coalesce((select sum(refund_amount) from payment where order_id=o.id),0)) "
                   "from `order` o where o.order_no='%s'" % order_no)
    st = (C.call("GET", "/system/export", admin_tok)["data"] or {})
    o = next((x for x in (st.get("orders") or []) if x.get("orderNo") == order_no), None)
    if not o:
        return "(订单缺失)"
    pays = [p for p in (st.get("payments") or []) if p.get("orderId") == o["id"]]
    ref = sum(float(p.get("refundAmount") or 0) for p in pays)
    return "%s|%s|refunded=%.2f" % (o.get("status"), o.get("refundStatus"), ref)


def run_side(C, label):
    log("")
    log("=" * 78)
    log("%s：T15 部分退款 + 整单退款的积分回退累计是否超过本单抵扣量" % label)
    log("=" * 78)
    shop = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {})
    admin = (C.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
    if not shop.get("token") or not admin.get("token"):
        log("  商家/管理员登录失败，跳过 %s" % label)
        return
    user = mkuser(C)
    pid = make_product(C, shop)
    if not user or not pid:
        return

    # 1) 先攒积分（消费赠分，等级倍率 >=1 时一单约 80 分）
    for i in range(2):
        buy_pay_ship(C, user, shop, pid, 2)
        time.sleep(10.5)
    p0, rate = points_of(C, user["token"])
    log("  攒分后余额=%d（积分倍率=%s）" % (p0, rate))
    if p0 < 10:
        log("  积分余额过低（会员倍率 0），本侧跳过")
        return

    # 2) 用积分下 B 单
    b = buy_pay_ship(C, user, shop, pid, 2, use_points=True)
    if not b:
        return
    used = int(b.get("pointsUsed") or 0)
    pdisc = float(b.get("pointsDiscount") or 0)
    p1, _ = points_of(C, user["token"])
    log("  B单 %s 抵扣 pointsUsed=%d (=%.2f 元) 实付=%.2f 下单后余额=%d（应=%d）"
        % (b["orderNo"], used, pdisc, float(b["payAmount"]), p1, p0 - used))
    if used <= 0:
        log("  本单未使用积分，跳过（业务口径：抵扣额为 0）")
        return

    items = (C.call("GET", "/orders/%s" % b["orderNo"], user["token"])["data"] or {}).get("items") or []
    if not items:
        log("  B单明细读回为空，跳过")
        return

    # 3) 部分退款 1 件 → 商家审核通过
    pr = C.call("POST", "/orders/%s/refund/apply" % b["orderNo"], user["token"],
                json={"reason": "rtm4 部分退款测试", "lines": [{"orderItemId": items[0]["id"], "quantity": 1}]})
    log("  部分退款申请 -> code=%s %s" % (pr["code"], (pr["msg"] or "")[:50]))
    au1 = C.call("POST", "/merchant/orders/%s/refund/audit" % b["orderNo"], shop["token"],
                 json={"approve": True, "remark": "rtm4 同意部分退款"})
    log("  部分退款审核 -> code=%s %s" % (au1["code"], (au1["msg"] or "")[:50]))
    log("  审核后订单侧: %s" % refund_state(C, admin["token"], b["orderNo"]))
    back1, _ = points_back(C, admin["token"], user["id"], b["orderNo"])
    log("  第一次回退后积分回退合计=%d" % back1)

    time.sleep(10.5)
    # 4) 再整单退款 → FULL 分支
    fr = C.call("POST", "/orders/%s/refund/apply" % b["orderNo"], user["token"],
                json={"reason": "rtm4 整单退款测试"})
    log("  整单退款申请 -> code=%s %s" % (fr["code"], (fr["msg"] or "")[:60]))
    if fr["code"] != 200:
        log("  整单退款申请未受理，后续断言跳过（避免假绿）")
        return
    au2 = C.call("POST", "/merchant/orders/%s/refund/audit" % b["orderNo"], shop["token"],
                 json={"approve": True, "remark": "rtm4 同意整单退款"})
    log("  整单退款审核 -> code=%s %s" % (au2["code"], (au2["msg"] or "")[:60]))
    log("  审核后订单侧: %s" % refund_state(C, admin["token"], b["orderNo"]))
    back2, rows = points_back(C, admin["token"], user["id"], b["orderNo"])
    p3, _ = points_of(C, user["token"])
    log("  第二次回退后积分回退合计=%d（本单抵扣=%d）当前余额=%d" % (back2, used, p3))
    log("  流水:\n%s" % (rows or "(无)"))

    if back2 > used:
        finding("P2-高危", "T15", "部分退款按比例退分后，整单退款再退全额 → 积分凭空增发",
                "order=%s pointsUsed=%d，REFUND 累计回退=%d（超出 %d）" % (b["orderNo"], used, back2, back2 - used),
                "多退的积分可在新订单抵扣现金，等价于按单套现；镜像每单可稳定增发一次",
                "镜像三处全额退分（lib/refund.js:28 restoreAssets、routes/order.js:82 restoreOrderAssets、"
                "routes/admin.js:250 平台介入 FULL）直接 `u.points += order.pointsUsed`，"
                "未按该单已退基线只补差额；Java 侧 refundPoints(R-01) 有基线封顶",
                "镜像新增单一实现 refundPointsUsed(order, target, remark)：以 pointsLogs 中该单 REFUND 合计为基线，"
                "只补 delta 且上限为 pointsUsed；三处全额退分与按比例退分全部改走该函数（并补 admin.js 漏写的流水）")
    else:
        log("  [%s] 防护有效：积分回退累计 %d ≤ 本单抵扣 %d" % (label, back2, used))


def cleanup_java():
    log("")
    log("== Java 夹具清理（按 rtm4_ 前缀，崩溃残留也能扫掉）==")
    uids = sql("select group_concat(id) from `user` where username like 'rtm4_%%'")
    pids = sql("select group_concat(id) from product where name like 'rtm4_%%'")
    oids = sql("select group_concat(o.id) from `order` o join `user` u on u.id=o.user_id "
               "where u.username like 'rtm4_%%'")
    if STATE["orders"]:
        extra = ",".join(str(o) for o in STATE["orders"] if o)
        oids = ",".join(x for x in [oids, extra] if x and x != "NULL")
    if STATE["products"]:
        extra = ",".join(str(p) for p in STATE["products"] if p)
        pids = ",".join(x for x in [pids, extra] if x and x != "NULL")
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
    remain = sql("select count(*) from `user` where username like 'rtm4_%%'")
    log("  rtm4_ 用户残留=%s 商品残留=%s" % (
        remain, sql("select count(*) from product where name like 'rtm4_%%'")))


def main():
    log("# T15 积分回退累计探针 %s" % time.strftime("%F %T"))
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
