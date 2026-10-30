#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T21：退款逆向回退「销售日汇总」时是否按 statDate 精确命中（授权自检）

Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 镜像 :3163。
链路：下单 2 件 → 支付 → 整单退款 → 逐日比对 seed 商品的全部 sales_daily 行。
判据：只有「支付当日」的行应回退 2 件；历史日期行同样减少 = 逆向污染历史销量。
影响面：日均销量/以销定采（本项目主创新）直接读这张表，历史被抽干 → 系统性少采多耗损。
纪律：夹具前缀 rtm8_；probe 前后对 product 与 sales_daily 做快照并还原（只动隔离库 rt14）。
"""
import random
import subprocess
import time

import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
PID = 3  # 丹东 99 草莓：merchant_id=1(shop) 所有，seed 60 天日销行
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-t21-salesdaily.log"
SFX = time.strftime("%H%M%S")
FINDINGS = []
TODAY = time.strftime("%F")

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
    root and log("    根因: %s" % root)
    log("    修法: %s" % fix)


def sql(q):
    r = subprocess.run(["mysql", "-uroot", "-p123456", "--default-character-set=utf8", DB, "-N", "-e", q],
                       capture_output=True)
    if r.returncode != 0:
        log("  SQL 失败: %s" % r.stderr.decode("utf-8", "replace")[:200])
        return ""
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

    def daily(self, admin_tok):
        """该商品全部日销行：{日期: (件数, 金额)}"""
        if self.base == JAVA:
            rows = sql("select concat(stat_date,'|',quantity,'|',amount) from sales_daily where product_id=%s" % PID)
            out = {}
            for line in rows.split("\n"):
                if not line or line.count("|") < 2:
                    continue
                d, q, a = line.split("|", 2)
                out[d] = (int(q), float(a))
            return out
        st = (self.call("GET", "/system/export", admin_tok)["data"] or {})
        out = {}
        for r in (st.get("salesDaily") or []):
            if r.get("productId") == PID:
                out[str(r.get("statDate"))[:10]] = (r.get("qty"), r.get("amount"))
        return out

    def product(self, admin_tok):
        if self.base == JAVA:
            v = sql("select concat(stock,'|',sales) from product where id=%s" % PID)
            s, al = v.split("|")
            return {"stock": int(s), "sales": int(al)}
        st = (self.call("GET", "/system/export", admin_tok)["data"] or {})
        p = next((x for x in (st.get("products") or []) if x.get("id") == PID), None) or {}
        return {"stock": p.get("stock"), "sales": p.get("sales")}


def mkuser(C):
    un = "rtm8_%s" % SFX
    phone = "135" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", json={"username": un, "password": "123456", "phone": phone})
    if r["code"] != 200:
        log("  注册失败 -> %s %s" % (r["code"], r["msg"]))
        return None
    tok = (C.call("POST", "/auth/login", json={"username": un, "password": "123456"})["data"] or {}).get("token")
    addr = C.call("POST", "/addresses", tok, json={
        "receiver": "rtm8", "phone": phone, "province": "北京市", "city": "北京",
        "district": "朝阳区", "detail": "rtm8 测试路 1 号", "inColdZone": 1, "isDefault": 1})["data"]
    return {"token": tok, "addr": addr, "name": un}


def diff_rows(before, after):
    """返回 (变化行列表[(日期, 件数差)], 当日行差, 历史行差合计, 历史金额差合计)"""
    changed, today_delta = [], None
    hist_qty, hist_amt = 0, 0.0
    for d in sorted(before):
        bq, ba = before[d]
        aq, aa = after.get(d, (bq, ba))
        dq = (aq or 0) - (bq or 0)
        da = (aa or 0) - (ba or 0)
        if dq or abs(da) > 0.001:
            changed.append((d, dq, round(da, 2)))
        if d == TODAY:
            today_delta = dq
        elif dq:
            hist_qty += dq
            hist_amt += da
    return changed, today_delta, hist_qty, hist_amt


def run_side(C, label, admin):
    log("")
    log("=" * 78)
    log("%s：T21 退款日销汇总回退范围" % label)
    log("=" * 78)
    shop = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {})
    user = mkuser(C)
    if not shop.get("token") or not user:
        log("  夹具准备失败，跳过 %s" % label)
        return
    snap0 = C.daily(admin["token"])
    prod0 = C.product(admin["token"])
    log("  起点：日销行数=%d（其中 %s 当日行=%s）商品库存/销量=%s" % (
        len(snap0), TODAY, snap0.get(TODAY), prod0))

    o = C.call("POST", "/orders", user["token"],
               json={"addressId": user["addr"], "productId": PID, "quantity": 2})
    if not o["data"]:
        log("  下单失败: %s" % o["msg"])
        return
    oid, ono = o["data"]["id"], o["data"]["orderNo"]
    payno = (C.call("POST", "/payments/create", user["token"], json={"orderId": oid})["data"] or {}).get("payNo")
    log("  下单支付：%s（库存/销量=%s）" % (ono, C.product(admin["token"])))
    C.call("POST", "/payments/%s/confirm" % payno, user["token"])
    snap_pay = C.daily(admin["token"])
    _, today_after_pay, hist_pay, _ = diff_rows(snap0, snap_pay)
    log("  支付后：当日行差=%s 历史行差合计=%s（支付只该动当日行）" % (today_after_pay, hist_pay))

    ap = C.call("POST", "/orders/%s/refund/apply" % ono, user["token"], json={"reason": "rtm8 整单退款"})
    au = C.call("POST", "/merchant/orders/%s/refund/audit" % ono, shop["token"],
                json={"approve": True, "remark": "rtm8 同意"})
    snap_end = C.daily(admin["token"])
    changed, today_delta, hist_qty, hist_amt = diff_rows(snap_pay, snap_end)
    log("  整单退款(申请=%s 审核=%s)后：变动行=%d 当日行差=%s 历史行件数差合计=%s 历史行金额差合计=%.2f" % (
        ap["code"], au["code"], len(changed), today_delta, hist_qty, hist_amt))
    log("  变动明细（前 6 行）: %s" % " / ".join("%s %+d件 %+0.2f元" % (d, q, a) for d, q, a in changed[:6]))
    hist_days = [d for d, q, a in changed if d != TODAY]
    if hist_days:
        finding("P1-严重", "T21", "退款逆向把「销售日汇总」按 productId 全表扣减，历史每日销量被一起抽干",
                "%s｜商品 %d 支付后整单退款 2 件，%d 个历史日期行同步减少（件数合计 %+d、金额合计 %+.2f），"
                "只有 %s 当日行是应回退的；样例：%s" % (
                    label, PID, len(hist_days), hist_qty, hist_amt, TODAY,
                    " / ".join("%s %+d件" % (d, q) for d, q, a in changed[:4])),
                "日均销量/以销定采/动态定价三处都按 statDate 区间聚合这张表：一次退款即把近 60 天历史抽走 2 件，"
                "复购预测与「以销定采」采购量被系统性压低 → 备货不足 → 缺货与损耗双向失真（本项目主创新的数据源头）",
                "backend/src/main/java/com/fresh/service/impl/OrderServiceImpl.java:1320 与 :1452 "
                "salesDailyMapper.update 的 LambdaUpdateWrapper 只 eq(productId)，未 eq(statDate)，"
                "update 命中的是该商品全部日销行",
                "两处 update 补 .eq(SalesDaily::getStatDate, 支付/退款发生日)，与库存回补同一口径；"
                "镜像 lib/refund.js 已按 statDate 命中单行，无需改动")
    else:
        log("  未见历史日期行被扣减（当日行回退=%s）" % today_delta)
    log("  终点：商品库存/销量=%s（起点 %s）" % (C.product(admin["token"]), prod0))
    return {"ono": ono, "user": user}


def restore_java(prod0, snap0):
    log("")
    log("== 隔离库 rt14 种子数据还原（商品 %d 与 sales_daily）==" % PID)
    sql("update product set stock=%s, sales=%s where id=%s" % (prod0["stock"], prod0["sales"], PID))
    for d, (q, a) in snap0.items():
        sql("update sales_daily set quantity=%s, amount=%s where product_id=%s and stat_date='%s'" % (q, a, PID, d))
    left = sql("select count(*) from sales_daily where product_id=%s and quantity<=0" % PID)
    log("  还原后 quantity<=0 的行数=%s" % left)


def cleanup_java(ono=None):
    log("== rtm8_ 夹具清理 ==")
    uids = sql("select group_concat(id) from `user` where username like 'rtm8_%%'")
    stmts = []
    if uids and uids != "NULL":
        oids = sql("select group_concat(id) from `order` where user_id in (%s)" % uids)
        if oids and oids != "NULL":
            stmts += [
                "delete from order_refund_item where refund_id in (select id from order_refund where order_id in (%s))" % oids,
                "delete from order_refund where order_id in (%s)" % oids,
                "delete from payment where order_id in (%s)" % oids,
                "delete from logistics_order where order_id in (%s)" % oids,
                "delete from order_item where order_id in (%s)" % oids,
                "delete from stock_log where biz_no in (select order_no from `order` where id in (%s))" % oids,
                "delete from `order` where id in (%s)" % oids,
            ]
        stmts += [
            "delete from points_ledger where user_id in (%s)" % uids,
            "delete from user_coupon where user_id in (%s)" % uids,
            "delete from notification where user_id in (%s)" % uids,
            "delete from behavior_event where user_id in (%s)" % uids,
            "delete from address where user_id in (%s)" % uids,
            "delete from `user` where id in (%s)" % uids,
        ]
    for s in stmts:
        sql(s)
    log("  rtm8_ 用户残留=%s" % sql("select count(*) from `user` where username like 'rtm8_%%'"))


def main():
    log("# T21 退款日销汇总回退范围探针 %s（当日=%s）" % (time.strftime("%F %T"), TODAY))
    ja = Api(JAVA)
    nd = Api(NODE)
    ja_admin = (ja.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
    nd_admin = (nd.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
    if not ja_admin.get("token") or not nd_admin.get("token"):
        log("  管理员登录失败，终止")
        return
    snap0 = ja.daily(ja_admin["token"])
    prod0 = ja.product(ja_admin["token"])
    log("Java 侧起点快照已留存（日销行=%d 商品=%s）" % (len(snap0), prod0))
    try:
        run_side(ja, "Java :8091", ja_admin)
        time.sleep(10.5)
        run_side(nd, "Node 镜像 :3163", nd_admin)
    finally:
        restore_java(prod0, snap0)
        cleanup_java()
    log("")
    log("=" * 78)
    log("结论：发现 %d 项" % len(FINDINGS))
    for f in FINDINGS:
        log("  %s %s %s" % f)
    _lf.close()


if __name__ == "__main__":
    main()
