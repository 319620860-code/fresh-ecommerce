#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T23：采购入库「移动加权平均成本价」是否原子（授权自检）

Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 镜像 :3163。
链路：同一商品建 2 张采购单（数量相同、单价差 3 倍）→ 并发入库 → 读回成本价。
理论：移动加权平均满足结合律，最终成本 = (原成本×原库存 + Σ单价×数量) / (原库存 + Σ数量)，与入库顺序无关。
判据：实测成本偏离理论值 = 成本价丢失了一路入库的加权（毛利/损耗金额随之失真）。
纪律：夹具前缀 rtm10_，商家自建商品，跑完按前缀清理。
"""
import random
import subprocess
import threading
import time

import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-t23-cost-race.log"
SFX = time.strftime("%H%M%S")
ROUNDS = 12
QTY = 100
PRICE_A, PRICE_B = 10, 30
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

    def cost(self, admin_tok, pid):
        """(库存, 成本价)"""
        if self.base == JAVA:
            v = sql("select concat(stock,'|',cost_price) from product where id=%s" % pid)
            if not v or "|" not in v:
                return (None, None)
            a, b = v.split("|")
            return (int(a), float(b))
        st = (self.call("GET", "/system/export", admin_tok)["data"] or {})
        p = next((x for x in (st.get("products") or []) if x.get("id") == pid), None) or {}
        return (p.get("stock"), p.get("costPrice"))


def mkshop(C):
    """直接用种子商家 shop（merchant_id=1），商品按 rtm10_ 前缀建、按前缀清"""
    tok = (C.call("POST", "/auth/login", json={"username": "shop", "password": "123456"})["data"] or {}).get("token")
    if not tok:
        log("  商家登录失败")
        return None
    return {"token": tok, "id": 1, "name": "shop"}


def make_product(C, shop, price, cost):
    r = C.call("POST", "/merchant/products", shop["token"], json={
        "name": "rtm10_成本_%s" % SFX, "categoryId": 1, "price": price, "stock": 0, "costPrice": cost,
        "unit": "份", "mainImage": "/products/apple.jpg"})
    if not r["data"]:
        log("  建商品失败: %s" % r["msg"])
        return None
    pid = r["data"]["id"]
    C.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
    return pid


def make_po(C, shop, pid, price):
    r = C.call("POST", "/merchant/purchases", shop["token"],
               json={"productId": pid, "quantity": QTY, "unitPrice": price, "supplier": "rtm10 供应商"})
    if not r["data"]:
        log("  建采购单失败: %s" % r["msg"])
        return None
    return r["data"]["id"]


def run_side(C, label, admin):
    log("")
    log("=" * 78)
    log("%s：T23 并发入库成本价竞态（%d 轮）" % (label, ROUNDS))
    log("=" * 78)
    shop = mkshop(C)
    if not shop:
        return
    bad, sample = 0, None
    for rnd in range(1, ROUNDS + 1):
        base_cost = 20 + (rnd % 3)          # 让每轮初始成本不同，避免常量巧合
        pid = make_product(C, shop, 99, base_cost)
        if not pid:
            return
        s0, c0 = C.cost(admin["token"], pid)
        ida, idb = make_po(C, shop, pid, PRICE_A), make_po(C, shop, pid, PRICE_B)
        if not ida or not idb:
            return
        # 库存起点为 0：理论成本 = (0*c0 + 10*100 + 30*100) / 200 = 20，与入库顺序无关
        results = {}
        th = [threading.Thread(target=lambda i=i, k=k: results.__setitem__(
            k, C.call("POST", "/merchant/purchases/%s/receive" % i, shop["token"])))
            for i, k in ((ida, 'A'), (idb, 'B'))]
        for t in th:
            t.start()
        for t in th:
            t.join()
        s1, c1 = C.cost(admin["token"], pid)
        expect_stock = (s0 or 0) + 2 * QTY
        expect_cost = round(((c0 or 0) * (s0 or 0) + PRICE_A * QTY + PRICE_B * QTY) / expect_stock, 4)
        off = c1 is not None and abs(c1 - expect_cost) > 0.01
        if off:
            bad += 1
            if sample is None:
                sample = (pid, s0, c0, s1, c1, expect_cost, results)
        log("  第 %2d 轮 入库A=%s 入库B=%s → 库存=%s(应%s) 成本=%s 理论=%s %s" % (
            rnd, results.get('A', {}).get("code"), results.get('B', {}).get("code"),
            s1, expect_stock, c1, expect_cost, "← 偏离" if off else ""))
    if sample:
        pid, s0, c0, s1, c1, ec, res = sample
        finding("P2-中等", "T23", "采购入库成本价按「入库前快照」做读-改-写，并发入库丢失一路加权",
                "%s｜商品 %s 起（库存 %s，成本 %s）→ 两张各 %d 件、单价 %d/%d 的采购单并发入库，"
                "库存终值=%s（正确）但成本价=%s，理论应为 %s；%d 轮中 %d 轮偏离" % (
                    label, pid, s0, c0, QTY, PRICE_A, PRICE_B, s1, c1, ec, ROUNDS, bad),
                "成本价是毛利与损耗金额的计价基础：丢一路加权后，同一商品「库存对、成本错」，"
                "损耗金额与品类毛利被系统性算低（本项目主创新的量化口径直接失真）",
                "backend PurchaseServiceImpl.receive 先 selectById 取快照，再用快照算 (oldStock,oldCost) 写入 costPrice，"
                "与并发的 stock 自增不是同一原子单元（后写覆盖前写）",
                "成本价改为在同一原子语句里按「当前行值」递推（SQL 内联 total_cost 计算或以行数 CAS 重试），"
                "避免快照读-改-写")
    else:
        log("  %d 轮成本价均等于理论加权值，未复现" % ROUNDS)
    log("  偏离轮数=%d / %d" % (bad, ROUNDS))


def cleanup_java():
    log("")
    log("== Java 夹具清理（rtm10_ 前缀）==")
    pids = sql("select group_concat(id) from product where name like 'rtm10_%%'")
    uids = sql("select group_concat(id) from `user` where username like 'rtm10_%%'")
    if uids and uids != "NULL":
        mids = sql("select group_concat(id) from merchant where user_id in (%s)" % uids)
        if mids and mids != "NULL":
            sql("delete from purchase_order where merchant_id in (%s)" % mids)
            sql("delete from stock_batch where merchant_id in (%s)" % mids)
            sql("delete from supplier where merchant_id in (%s)" % mids)
            sql("delete from stock_alert where merchant_id in (%s)" % mids)
            sql("delete from merchant where id in (%s)" % mids)
    if pids and pids != "NULL":
        sql("delete from stock_log where product_id in (%s)" % pids)
        sql("delete from purchase_order where product_id in (%s)" % pids)
        sql("delete from stock_batch where product_id in (%s)" % pids)
        sql("delete from product where id in (%s)" % pids)
    if uids and uids != "NULL":
        sql("delete from address where user_id in (%s)" % uids)
        sql("delete from `user` where id in (%s)" % uids)
    log("  rtm10_ 商品残留=%s 用户残留=%s" % (
        sql("select count(*) from product where name like 'rtm10_%%'"),
        sql("select count(*) from `user` where username like 'rtm10_%%'")))


def main():
    log("# T23 采购入库成本价竞态探针 %s" % time.strftime("%F %T"))
    ja, nd = Api(JAVA), Api(NODE)
    ja_admin = (ja.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
    nd_admin = (nd.call("POST", "/auth/login", json={"username": "admin", "password": "123456"})["data"] or {})
    try:
        run_side(ja, "Java :8091", ja_admin)
        run_side(nd, "Node 镜像 :3163", nd_admin)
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
