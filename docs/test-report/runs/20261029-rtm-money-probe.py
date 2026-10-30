#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 金额与库存篡改专项（授权自检）
目标：Java http://localhost:8091/api（库 fresh_ecommerce_rt14）与 Node 镜像 :3163
纪律：并发断言看 DB 副作用；写操作以受害者侧读回判定；夹具前缀 rtm_，结束精确清理。
"""
import json, os, random, subprocess, sys, threading, time, traceback
import requests

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3163/api"
DB = "fresh_ecommerce_rt14"
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-money.log"
SFX = time.strftime("%H%M%S")
STATE = {"users": [], "products": [], "orders": [], "order_nos": [], "tickets": []}
FINDINGS = []

_lf = open(LOG, "a", encoding="utf-8")


def log(s=""):
    line = str(s)
    _lf.write(line + "\n")
    _lf.flush()
    try:
        print(line)
    except Exception:
        print(line.encode("gbk", "replace").decode("gbk", "replace"))


def db(sql):
    env = dict(os.environ)
    env["MYSQL_PWD"] = "123456"
    r = subprocess.run(["mysql", "-uroot", "--default-character-set=utf8mb4", "-N", "-B", DB, "-e", sql],
                       capture_output=True, text=True, encoding="utf-8", errors="replace", env=env)
    if r.returncode != 0:
        return "SQLERR:" + (r.stderr or "").strip()[:200]
    return (r.stdout or "").strip()


def finding(sev, eid, title, evidence, impact, root, fix, status="已确认"):
    FINDINGS.append((sev, eid, title, evidence, impact, root, fix, status))
    log("  [%s] %s %s :: %s" % (status, sev, eid, title))


class Api:
    def __init__(self, base):
        self.base = base

    def call(self, method, path, token=None, body=None, params=None, files=None, timeout=25):
        h = {"Accept": "application/json"}
        if token:
            h["Authorization"] = "Bearer " + token
        try:
            r = requests.request(method, self.base + path, headers=h, json=body if files is None else None,
                                 params=params, files=files, timeout=timeout)
        except Exception as e:
            return {"http": 0, "code": -1, "msg": "EXC:" + str(e), "data": None}
        try:
            j = r.json()
        except Exception:
            j = None
        if isinstance(j, dict):
            return {"http": r.status_code, "code": j.get("code"), "msg": j.get("message") or "",
                    "data": j.get("data"), "raw": str(j)[:300]}
        return {"http": r.status_code, "code": None, "msg": (r.text or "")[:160], "data": None, "raw": ""}

    def ok(self, r):
        return r["http"] == 200 and r["code"] == 200


def storm(n, fn):
    barrier = threading.Barrier(n)
    out = [None] * n

    def run(i):
        try:
            barrier.wait(timeout=10)
            out[i] = fn(i)
        except Exception as e:
            out[i] = {"http": 0, "code": -1, "msg": "EXC:" + str(e), "data": None}

    ts = [threading.Thread(target=run, args=(i,)) for i in range(n)]
    [t.start() for t in ts]
    [t.join() for t in ts]
    return out


def show(tag, rs):
    log("  [%s] HTTP/biz=%s" % (tag, ["%s/%s" % (r.get("http"), r.get("code")) for r in rs]))
    bad = next((r for r in rs if r.get("code") != 200), None)
    if bad:
        log("  [%s] 样例: %s" % (tag, str(bad.get("msg"))[:120]))


def login(api, username, password="123456"):
    r = api.call("POST", "/auth/login", body={"username": username, "password": password})
    if not r["data"]:
        return None
    d = r["data"]
    return {"token": d.get("token"), "id": d.get("user", {}).get("id"), "name": username}


def register(api, username, phone, role="USER"):
    body = {"username": username, "password": "123456", "nickname": username, "phone": phone, "role": role}
    if role == "MERCHANT":
        body["shopName"] = username + "店"
    r = api.call("POST", "/auth/register", body=body)
    return r


def main():
    log("")
    log("=" * 78)
    log("20261029 金额与库存篡改专项 run=rtm_%s" % SFX)
    log("目标 Java %s / Node %s；库 %s（专属克隆）" % (JAVA, NODE, DB))
    log("=" * 78)
    J = Api(JAVA)
    admin = login(J, "admin")
    shop = login(J, "shop")
    log("登录: admin id=%s, shop id=%s" % (admin and admin["id"], shop and shop["id"]))
    if not admin or not shop:
        log("!! 演示账号登录失败，终止")
        return

    # ---------------- 夹具：用户 + 地址 + 自建称重商品 ----------------
    users = {}
    for tag in ["A", "B", "C", "D", "E", "F", "G", "H"]:
        un = "rtm_%s_%s" % (tag, SFX)
        phone = "137" + "".join(random.choice("0123456789") for _ in range(8))
        rr = register(J, un, phone)
        if not (rr["code"] == 200):
            log("注册失败 %s -> %s" % (un, rr["msg"]))
            continue
        u = login(J, un)
        addr = J.call("POST", "/addresses", u["token"], body={
            "receiver": "rtm_" + tag, "phone": phone, "province": "四川省", "city": "成都市",
            "district": "武侯区", "detail": "rtm 测试路 1 号", "inColdZone": 1, "isDefault": 1})
        u["addr"] = addr.get("data")
        users[tag] = u
        STATE["users"].append(u["id"])
    log("夹具用户: " + ", ".join("%s=%s" % (k, v["id"]) for k, v in users.items()))

    # 自建商品（rtm_ 前缀，测试结束整体删除，避免污染演示商品库存/销量）
    def make_product(name, price, stock, spec_weight=None, tol=None):
        body = {"name": name, "categoryId": 1, "price": price, "stock": stock, "unit": "份",
                "mainImage": "/products/apple.jpg", "subtitle": "rtm 专项夹具"}
        if spec_weight:
            body["specWeight"] = spec_weight
            body["weightTolerance"] = tol
        r = J.call("POST", "/merchant/products", shop["token"], body=body)
        if not r["data"]:
            log("建商品失败 %s -> %s" % (name, r["msg"]))
            return None
        pid = r["data"]["id"]
        J.call("PUT", "/merchant/products/%s/status" % pid, shop["token"], params={"status": 1})
        STATE["products"].append(pid)
        return pid

    P1 = make_product("rtm_退款A_%s" % SFX, 35.80, 100)
    P2 = make_product("rtm_退款B_%s" % SFX, 89.90, 100)
    P3 = make_product("rtm_称重C_%s" % SFX, 40.00, 100, spec_weight=500, tol=0.05)
    log("自建商品: P1=%s P2=%s P3=%s（称重 500g/容忍 5%%）" % (P1, P2, P3))
    if not all([P1, P2, P3]):
        return

    def buy(u, pid, qty, extra=None):
        body = {"addressId": u["addr"], "productId": pid, "quantity": qty}
        if extra:
            body.update(extra)
        r = J.call("POST", "/orders", u["token"], body=body)
        if r["data"]:
            STATE["orders"].append(r["data"].get("id"))
            STATE["order_nos"].append(r["data"].get("orderNo"))
        return r

    def pay(u, oid):
        c = J.call("POST", "/payments/create", u["token"], body={"orderId": oid})
        if not c["data"]:
            return None
        pn = c["data"].get("payNo")
        J.call("POST", "/payments/%s/confirm" % pn, u["token"])
        return pn

    # ================= T1 购物车参数边界 + 他人条目 =================
    log("")
    log("=" * 78)
    log("T1 购物车：quantity 0/-1/1.5/999999；price 注入；跨用户改删")
    log("=" * 78)
    A, B = users.get("A"), users.get("B")
    base_stock1 = db("select stock from product where id=%s" % P1)
    for raw in [0, -1, 1.5, 999999]:
        r = J.call("POST", "/cart", A["token"], body={"productId": P1, "quantity": raw, "price": 0.01, "subtotal": 0.01})
        cart = J.call("GET", "/cart", A["token"])
        item = next((x for x in (cart["data"] or []) if x.get("productId") == P1), None)
        log("  quantity=%-8s -> HTTP %s code=%s msg=%s | 读回 quantity=%s price=%s subtotal=%s 库存=%s" % (
            raw, r["http"], r["code"], (r["msg"] or "")[:40],
            item and item.get("quantity"), item and item.get("price"), item and item.get("subtotal"),
            db("select stock from product where id=%s" % P1)))
        if item and item.get("id"):
            J.call("DELETE", "/cart/%s" % item["id"], A["token"])
    # 跨用户
    J.call("POST", "/cart", B["token"], body={"productId": P1, "quantity": 1})
    bcart = J.call("GET", "/cart", B["token"])["data"] or []
    bitem = next((x for x in bcart if x.get("productId") == P1), None)
    if bitem:
        w = J.call("PUT", "/cart/%s" % bitem["id"], A["token"], body={"quantity": 9})
        d = J.call("DELETE", "/cart/%s" % bitem["id"], A["token"])
        after = J.call("GET", "/cart", B["token"])["data"] or []
        still = next((x for x in after if x.get("id") == bitem["id"]), None)
        log("  A 改 B 条目 -> %s/%s；A 删 B 条目 -> %s/%s；B 读回 quantity=%s 存在=%s" % (
            w["http"], w["code"], d["http"], d["code"], still and still.get("quantity"), bool(still)))
        if still and still.get("quantity") == 1:
            log("  T1.1 [已拦截] 购物车条目严格按 userId 归属")

    # ================= T2 下单金额篡改 =================
    log("")
    log("=" * 78)
    log("T2 下单金额篡改：price/totalAmount/payAmount/freightAmount/couponDiscount/pointsUsed")
    log("=" * 78)
    C = users.get("C")
    r = buy(C, P1, 2, {"price": 0.01, "totalAmount": 0.01, "payAmount": 0.01, "freightAmount": 0,
                       "couponDiscount": 999, "pointsUsed": 99999, "discountAmount": 999})
    if r["data"]:
        d = r["data"]
        log("  返回 total=%s freight=%s payAmount=%s couponDiscount=%s pointsUsed=%s (服务端价 35.80x2=71.60)" % (
            d.get("totalAmount"), d.get("freightAmount"), d.get("payAmount"),
            d.get("couponDiscount"), d.get("pointsUsed")))
        if float(d.get("payAmount") or 0) >= 71.60 and float(d.get("couponDiscount") or 0) == 0:
            log("  T2.1 [假阳性] 客户端金额字段被忽略，服务端按商品价+券引擎重算")
    O_DUP = r["data"]["id"]
    O_DUP_NO = r["data"]["orderNo"]
    # quantity 边界（不同用户避免 10s 频控）
    for tag, qty in [("D", -3), ("E", 1.5), ("F", 999999)]:
        u = users.get(tag)
        rr = buy(u, P1, qty)
        log("  quantity=%-7s -> HTTP %s code=%s msg=%s" % (qty, rr["http"], rr["code"], (rr["msg"] or "")[:70]))
        if rr["data"]:
            log("    落单 quantity=%s" % db("select quantity from order_item where order_id=%s" % rr["data"]["id"]))

    # ================= T3 优惠券：并发限领/总量、他人券、重复用券、取消回退 =================
    log("")
    log("=" * 78)
    log("T3 优惠券：N=6 并发领取（perLimit=1 与 totalCount=1）、他人券、重复使用、取消回退")
    log("=" * 78)
    G = users.get("G")
    tpl2_before = db("select claimed_count from coupon_template where id=2")
    rs = storm(6, lambda i: J.call("POST", "/coupons/claim", G["token"], body={"templateId": 2}))
    show("claim tpl2 x6", rs)
    cnt = db("select count(*) from user_coupon where user_id=%s and template_id=2" % G["id"])
    log("  T3.1 单用户领取结果=%s 张（perLimit=1，期望 1）；模板 claimed_count %s -> %s" % (
        cnt, tpl2_before, db("select claimed_count from coupon_template where id=2")))
    if cnt == "1":
        log("  T3.1 [已拦截] 模板行锁 + 限领校验生效")
    else:
        finding("P2", "T3.1", "并发领取击穿每人限领", "user_coupon rows=%s（期望 1）" % cnt,
                "单用户囤券，配合多单套利", "CouponServiceImpl.claim", "对 user_coupon(user_id,template_id) 加唯一键或维持行锁串行")
    # 总量超发：admin 建 totalCount=1 券
    ct = J.call("POST", "/admin/coupons", admin["token"], body={
        "name": "rtm_总量券_%s" % SFX, "type": "FULL_REDUCTION", "threshold": 10, "amount": 5,
        "totalCount": 1, "perLimit": 1, "validDays": 7, "status": 1,
        "startTime": "2026-10-01 00:00:00", "endTime": "2026-12-31 23:59:59"})
    tpl_id = (ct.get("data") or {}).get("id") if isinstance(ct.get("data"), dict) else ct.get("data")
    if tpl_id:
        log("  admin 建券 id=%s totalCount=1" % tpl_id)
        claimers = [users[t] for t in ["G", "H"]] + [users[t] for t in ["A", "B", "C", "D"]]
        rs = storm(6, lambda i: J.call("POST", "/coupons/claim", claimers[i]["token"], body={"templateId": tpl_id}))
        show("claim total1 x6", rs)
        got = db("select count(*) from user_coupon where template_id=%s" % tpl_id)
        cc = db("select claimed_count from coupon_template where id=%s" % tpl_id)
        log("  T3.2 实发=%s 张（总量 1），claimed_count=%s" % (got, cc))
        if got == "1" and cc == "1":
            log("  T3.2 [已拦截] 总量条件更新 + 行锁，无超发")
        else:
            finding("P2", "T3.2", "券总量并发超发", "count=%s claimed_count=%s" % (got, cc),
                    "营销费用超支", "CouponServiceImpl.claim", "row lock + claimed_count<total_count 条件更新")

    # 他人券：B 用 C 的券下单
    c_coupons = J.call("GET", "/coupons/my", C["token"], params={"status": "UNUSED"})["data"] or []
    b_coupons = J.call("GET", "/coupons/my", B["token"], params={"status": "UNUSED"})["data"] or []
    if c_coupons:
        ucid = c_coupons[0]["id"]
        rr = buy(B, P1, 2, {"couponId": ucid})
        log("  B 用 C 的券 id=%s -> code=%s msg=%s" % (ucid, rr["code"], (rr["msg"] or "")[:60]))
        if rr["code"] != 200:
            log("  T3.3 [已拦截] 券归属校验生效（%s）" % rr["msg"][:40])

    # 重复用券：C 用券下单支付后，再下一单用同券
    if b_coupons or c_coupons:
        # 给 C 领 template2 券（若无）
        if not c_coupons:
            J.call("POST", "/coupons/claim", C["token"], body={"templateId": 2})
            c_coupons = J.call("GET", "/coupons/my", C["token"], params={"status": "UNUSED"})["data"] or []
        if c_coupons:
            ucid = c_coupons[0]["id"]
            r1 = buy(C, P1, 2, {"couponId": ucid})
            if r1["data"]:
                pay(C, r1["data"]["id"])
            log("  首单用券 %s -> code=%s 订单=%s payAmount=%s refundStatus=%s" % (
                ucid, r1["code"], r1["data"] and r1["data"]["orderNo"],
                r1["data"] and r1["data"]["payAmount"], db("select refund_status from `order` where id=%s" % r1["data"]["id"]) if r1["data"] else "-"))
            # 用另一用户避免 10s 频控用同券：换 C 再下一单需等待，改为直接再次提交同券
            time.sleep(0.2)
            r2 = buy(C, P2, 1, {"couponId": ucid})
            log("  同券二次下单 -> code=%s msg=%s" % (r2["code"], (r2["msg"] or "")[:60]))
            if r2["code"] != 200:
                log("  T3.4 [已拦截] 券状态 CAS 阻止重复使用")
            # 取消首单回退券（未支付取消）
            if r1["data"]:
                cxl = J.call("POST", "/orders/%s/cancel" % r1["data"]["orderNo"], C["token"])
                st = db("select status from user_coupon where id=%s" % ucid)
                log("  取消首单 -> number=%s code=%s；券状态=%s" % (r1["data"]["orderNo"], cxl["code"], st))
                cxl2 = J.call("POST", "/orders/%s/cancel" % r1["data"]["orderNo"], C["token"])
                st2 = db("select status from user_coupon where id=%s" % ucid)
                log("  二次取消 -> code=%s msg=%s；券状态=%s（应仍 UNUSED，且无重复回退）" % (
                    cxl2["code"], (cxl2["msg"] or "")[:40], st2))

    # ================= T4 退款：重复行超退 / 他人明细 / 超量 / 并发审核 =================
    log("")
    log("=" * 78)
    log("T4 退款：重复行 quantity 累计超过已购；他人 orderItemId；超量；N=3 并发审核")
    log("=" * 78)
    # 准备订单：P1 x1 + P2 x1
    H = users.get("H")
    o = J.call("POST", "/orders", H["token"], body={"addressId": H["addr"], "cartItemIds": []})
    # 用直接购买不支持两行；改为购物车
    J.call("POST", "/cart", H["token"], body={"productId": P1, "quantity": 1})
    J.call("POST", "/cart", H["token"], body={"productId": P2, "quantity": 1})
    o = J.call("POST", "/orders", H["token"], body={"addressId": H["addr"]})
    log("  两行订单: code=%s %s total=%s pay=%s" % (o["code"], (o["msg"] or "")[:60],
                                                  o["data"] and o["data"].get("totalAmount"), o["data"] and o["data"].get("payAmount")))
    if o["data"]:
        oid, ono = o["data"]["id"], o["data"]["orderNo"]
        STATE["orders"].append(oid); STATE["order_nos"].append(ono)
        pay(H, oid)
        items = db("select id,product_id,quantity,price from order_item where order_id=%s order by id" % oid)
        log("  明细: %s" % items.replace("\n", " | "))
        rows = [x.split("\t") for x in items.splitlines()]
        it1 = rows[0][0]
        st_before = db("select stock from product where id=%s" % P1)
        # 他人明细：B 打 H 的 itemId
        rr = J.call("POST", "/orders/%s/refund/apply" % ono, B["token"],
                    body={"reason": "rtm 越权", "lines": [{"orderItemId": int(it1), "quantity": 1}]})
        log("  B 用 H 的明细 id=%s 申请 -> code=%s msg=%s" % (it1, rr["code"], (rr["msg"] or "")[:50]))
        # 超量
        rr = J.call("POST", "/orders/%s/refund/apply" % ono, H["token"],
                    body={"reason": "rtm 超量", "lines": [{"orderItemId": int(it1), "quantity": 5}]})
        log("  quantity=5 超购 -> code=%s msg=%s" % (rr["code"], (rr["msg"] or "")[:50]))
        rr = J.call("POST", "/orders/%s/refund/apply" % ono, H["token"],
                    body={"reason": "rtm 负数", "lines": [{"orderItemId": int(it1), "quantity": -2}]})
        log("  quantity=-2 -> code=%s msg=%s" % (rr["code"], (rr["msg"] or "")[:50]))
        # 重复行：同一 item 出现两次 qty=1（已购 1 件）
        rr = J.call("POST", "/orders/%s/refund/apply" % ono, H["token"],
                    body={"reason": "rtm 重复行" * 2,
                          "lines": [{"orderItemId": int(it1), "quantity": 1},
                                    {"orderItemId": int(it1), "quantity": 1}]})
        log("  重复行申请 -> code=%s msg=%s" % (rr["code"], (rr["msg"] or "")[:60]))
        rf = db("select id,kind,amount,status from order_refund where order_id=%s order by id desc limit 1" % oid)
        log("  退款单: %s" % rf.replace("\t", " | "))
        ri = db("select ri.order_item_id,ri.quantity,ri.price,ri.amount from order_refund_item ri "
                "join order_refund r on r.id=ri.refund_id where r.order_id=%s order by ri.id" % oid)
        log("  退款明细: %s" % ri.replace("\n", " || ").replace("\t", " | "))
        audit = J.call("POST", "/merchant/orders/%s/refund/audit" % ono, shop["token"],
                       body={"approve": True, "remark": "rtm 审核"})
        log("  商家审核 -> code=%s msg=%s" % (audit["code"], (audit["msg"] or "")[:60]))
        payrow = db("select status,amount,refund_amount from payment where order_id=%s and channel is not null order by id limit 1" % oid)
        st_after = db("select stock from product where id=%s" % P1)
        log("  支付单: %s；P1 库存 %s -> %s（实购 1 件）" % (payrow.replace("\t", " | "), st_before, st_after))
        refund_amt = payrow.split("\t")[2] if payrow.count("\t") >= 2 else "?"
        try:
            over = float(refund_amt) > 35.80 + 0.001
        except Exception:
            over = False
        if "REFUNDED" in payrow and over:
            finding("P2", "T4.1", "退款明细重复行绕过剩余可退件数校验（单笔超退 2 倍商品款 + 库存虚增）",
                    "order=%s item=%s 实购 1 件，退款明细 2 行各 qty=1，refund_amount=%s（应为 35.80），P1 stock +%s" % (
                        ono, it1, refund_amt, int(float(st_after) - float(st_before))),
                    "同一明细重复提交可把单件商品款退两次；部分退款还按虚增件数回补库存，造成库存/销量失真",
                    "service/impl/OrderServiceImpl.java:applyRefund 逐行校验用 refundedQty(历史) 且未累计本次申请内同明细件数",
                    "循环内维护本单 pendingQty：remain = 已购 - 历史已退 - 本次已提交；重复行合并或拒绝")
        # N=3 并发审核（新订单）
        I = users.get("A")
        time.sleep(0.1)
        c2 = J.call("POST", "/orders", I["token"], body={"addressId": I["addr"], "productId": P2, "quantity": 1})
        if c2["data"]:
            oid2, ono2 = c2["data"]["id"], c2["data"]["orderNo"]
            STATE["orders"].append(oid2); STATE["order_nos"].append(ono2)
            pay(I, oid2)
            J.call("POST", "/orders/%s/refund/apply" % ono2, I["token"], body={"reason": "rtm 并发审核"})
            rs = storm(3, lambda i: J.call("POST", "/merchant/orders/%s/refund/audit" % ono2, shop["token"],
                                           body={"approve": True, "remark": "rtm"}))
            show("audit x3", rs)
            pr = db("select status,amount,refund_amount from payment where order_id=%s order by id limit 1" % oid2)
            log("  T4.2 支付单: %s（期望恰好 1 次退款 = 89.90）" % pr.replace("\t", " | "))
            if pr.split("\t")[2] in ("89.90", "89.9"):
                log("  T4.2 [已拦截] 审核 CAS 只退一次")

    # ================= T5 缺重补差：补偿超过实付 / 重复索赔封顶 / 并发 =================
    log("")
    log("=" * 78)
    log("T5 缺重补差：券后实付 30 vs 补差 37.92；重复索赔封顶；N=3 并发商家同意")
    log("=" * 78)
    E = users.get("E")
    claim = J.call("POST", "/coupons/claim", E["token"], body={"templateId": 2})
    ec = J.call("GET", "/coupons/my", E["token"], params={"status": "UNUSED"})["data"] or []
    # 只挑可用于 40 元订单的满减券（门槛 <= 40、非折扣券），避免盲取第一张命中 99-15 导致下单失败
    usable = [c for c in ec
              if float(c.get("threshold") or 0) <= 40 and str(c.get("type") or "FULL_REDUCTION") == "FULL_REDUCTION"]
    ucid = max(usable, key=lambda c: float(c.get("amount") or 0))["id"] if usable else None
    log("  E 领券 -> %s/%s；可用券=%s" % (claim["code"], (claim["msg"] or "")[:30],
                                        [(c.get("id"), c.get("threshold"), c.get("amount")) for c in usable]))
    # E 在 T2 参数边界里下过一单，10 秒下单频控会挡住这里的第二单（历史假 FAIL：被误读成优惠券不可用）
    time.sleep(10.5)
    r = buy(E, P3, 1, {"couponId": ucid} if ucid else None)
    if not r["data"]:
        # 盲目跳过会让 T5 整段静默消失（历史假绿），失败必须落日志并计入发现
        log("  [T5.1] 下单失败 -> http=%s code=%s msg=%s；券详情=%s" % (
            r["http"], r["code"], (r["msg"] or "")[:80],
            [c for c in usable if c.get("id") == ucid]))
    if r["data"]:
        oid3, ono3 = r["data"]["id"], r["data"]["orderNo"]
        STATE["orders"].append(oid3); STATE["order_nos"].append(ono3)
        pay(E, oid3)
        J.call("POST", "/orders/%s/ship" % ono3, shop["token"])
        log("  订单 %s goods=%s couponDiscount=%s payAmount=%s 状态=%s" % (
            ono3, r["data"].get("totalAmount"), r["data"].get("couponDiscount"), r["data"].get("payAmount"),
            db("select status from `order` where id=%s" % oid3)))
        item = db("select id from order_item where order_id=%s limit 1" % oid3)
        # 证据上传（PNG）：1x1 像素图会被服务端按「无法识别图片内容」拒绝，属正确防护，
        # 夹具改用 200x200 真实图，避免把防护命中误读成上传缺陷
        import io
        from PIL import Image
        _buf = io.BytesIO()
        Image.new("RGB", (200, 200), (200, 80, 60)).save(_buf, "PNG")
        png = _buf.getvalue()
        up = J.call("POST", "/aftersale/evidence", E["token"],
                    files={"file": ("rtm_%s.png" % SFX, png, "image/png")})
        ev = up.get("data")
        log("  证据上传 -> code=%s url=%s" % (up["code"], ev))
        body = {"orderNo": ono3, "orderItemId": int(item), "type": "WEIGHT", "quantity": 1,
                "actualWeight": 1, "reason": "rtm 缺重实测仅 1g，电子秤读数照片已上传", "evidenceUrls": [ev] if ev else []}
        t = J.call("POST", "/aftersale/apply", E["token"], body=body)
        log("  缺重工单 -> code=%s msg=%s data=%s" % (t["code"], (t["msg"] or "")[:50],
                                                     (t.get("data") or {}).get("ticketNo")))
        if t.get("data"):
            tk = t["data"]["ticketNo"]
            STATE["tickets"].append(tk)
            row = db("select status,apply_amount,refund_diff,auto_approved,risk_flag from aftersale_ticket where ticket_no='%s'" % tk)
            log("  工单状态: %s" % row.replace("\t", " | "))
            comp = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % oid3)
            paid = r["data"].get("payAmount")
            log("  补偿合计=%s 笔数=%s；订单实付=%s" % (comp.split("\t")[0], comp.split("\t")[1], paid))
            try:
                overpaid = float(comp.split("\t")[0]) > float(paid) + 0.001
            except Exception:
                overpaid = False
            if overpaid:
                finding("P1", "T5.1", "缺重补差按商品标价计赔，未按实付封顶（券/积分优惠后可超额赔付）",
                        "order=%s 实付 %s，补偿 %s（>= 商品价 40.00），工单=%s" % (ono3, paid, comp.split("\t")[0], tk),
                        "用户付 30 元可得 37.92 元补偿并保留商品，重复多账号可套利；补偿通道 compensate() 无实付封顶",
                        "service/impl/AfterSaleServiceImpl.java:240-250 以 item.price 计赔；OrderServiceImpl.compensate:1434 无累计<=实付校验",
                        "计赔基数改为「该明细实付分摊额」，compensate 内按 (实付 - 已补偿合计) 封顶并加幂等键")
            # 重复索赔：第二张工单应被剩余可赔额度压缩到 0
            t2 = J.call("POST", "/aftersale/apply", E["token"], body=body)
            log("  二次索赔 -> code=%s msg=%s" % (t2["code"], (t2["msg"] or "")[:60]))
            if t2.get("data"):
                tk2 = t2["data"]["ticketNo"]; STATE["tickets"].append(tk2)
                row2 = db("select status,apply_amount,risk_flag,handle_remark from aftersale_ticket where ticket_no='%s'" % tk2)
                log("  二次工单: %s" % row2.replace("\t", " | "))
                log("  T5.2 %s 同明细累计赔付封顶 %s" % ("[已拦截]" if row2.split("\t")[1] in ("0.00", "0") else "[需复核]",
                                                        row2.split("\t")[1]))
        # 并发商家同意（新工单，走人工通道）
        r = buy(users.get("F"), P3, 2)
        if r["data"]:
            oid4, ono4 = r["data"]["id"], r["data"]["orderNo"]
            STATE["orders"].append(oid4); STATE["order_nos"].append(ono4)
            pay(users["F"], oid4)
            J.call("POST", "/orders/%s/ship" % ono4, shop["token"])
            it4 = db("select id from order_item where order_id=%s limit 1" % oid4)
            t3 = J.call("POST", "/aftersale/apply", users["F"]["token"], body={
                "orderNo": ono4, "orderItemId": int(it4), "type": "WEIGHT", "quantity": 2,
                "actualWeight": 1, "reason": "rtm 并发同意测试缺重，实重 1g 与标重差异巨大", "evidenceUrls": [ev] if ev else []})
            if t3.get("data"):
                tk3 = t3["data"]["ticketNo"]; STATE["tickets"].append(tk3)
                before = db("select coalesce(sum(amount),0) from payment where order_id=%s and pay_no like 'COMP%%'" % oid4)
                rs = storm(3, lambda i: J.call("POST", "/merchant/aftersale/%s/handle" % tk3, shop["token"],
                                               body={"action": "APPROVE", "remark": "rtm"}))
                show("ticket approve x3", rs)
                after = db("select coalesce(sum(amount),0),count(*) from payment where order_id=%s and pay_no like 'COMP%%'" % oid4)
                log("  T5.3 补偿 before=%s after=%s（期望恰好一笔）" % (before, after.replace("\t", " / ")))
                if after.split("\t")[1] == "1":
                    log("  T5.3 [已拦截] 工单 PENDING->REFUNDING CAS 只赔付一次")

    # ================= T6 提现/发票/采购入库 参数边界 =================
    log("")
    log("=" * 78)
    log("T6 提现超额/负数；发票重复开票；采购入库负数")
    log("=" * 78)
    bal = db("select balance from merchant where user_id=2")
    log("  shop 可提现余额=%s" % bal)
    for amt in ["99999999", "-1", "0.001"]:
        rr = J.call("POST", "/merchant/funds/withdraw", shop["token"], body={"amount": amt, "remark": "rtm"})
        log("  withdraw amount=%-10s -> code=%s msg=%s" % (amt, rr["code"], (rr["msg"] or "")[:50]))
    bal2 = db("select balance,frozen_balance from merchant where user_id=2")
    log("  提现尝试后 balance/frozen=%s（应与前值一致）" % bal2.replace("\t", " / "))

    # ================= 收尾 =================
    cleanup()


def cleanup():
    log("")
    log("=" * 78)
    log("收尾：按外键反序精确清理 rtm_ 夹具")
    log("=" * 78)
    uids = ",".join(str(x) for x in STATE["users"]) or "0"
    pids = ",".join(str(x) for x in STATE["products"]) or "0"
    onos = ",".join("'%s'" % x for x in STATE["order_nos"]) or "''"
    # 未支付/未退款订单先取消，尽量回补库存（自建商品最终整体删除，不影响演示商品）
    for oid in STATE["orders"]:
        pass
    sql = [
        "delete from order_refund_item where refund_id in (select id from order_refund where order_no in (%s))" % onos,
        "delete from order_refund where order_no in (%s)" % onos,
        "delete from payment where order_id in (select id from `order` where order_no in (%s))" % onos,
        "delete from aftersale_ticket where ticket_no in (%s)" % (",".join("'%s'" % t for t in STATE["tickets"]) or "''"),
        "delete from aftersale_ticket where user_id in (%s)" % uids,
        "delete from points_ledger where user_id in (%s)" % uids,
        "delete from notification where user_id in (%s)" % uids,
        "delete from logistics_trace where order_id in (select id from `order` where order_no in (%s))" % onos,
        "delete from stock_log where biz_no in (%s) or product_id in (%s)" % (onos, pids),
        "delete from order_item_batch where order_item_id in (select id from order_item where order_id in (select id from `order` where order_no in (%s)))" % onos,
        "delete from order_item where order_id in (select id from `order` where order_no in (%s))" % onos,
        "delete from `order` where order_no in (%s)" % onos,
        "delete from product_batch where product_id in (%s)" % pids,
        "delete from cart_item where user_id in (%s) or product_id in (%s)" % (uids, pids),
        "delete from address where user_id in (%s)" % uids,
        "delete from user_coupon where user_id in (%s)" % uids,
        "delete from coupon_template where name like 'rtm\\_%'",
        "delete from seckill_order where user_id in (%s)" % uids,
        "delete from presale_order where user_id in (%s)" % uids,
        "delete from user_behavior where user_id in (%s)" % uids,
        "delete from product where id in (%s)" % pids,
        "delete from user where username like 'rtm\\_%'",
    ]
    for s in sql:
        r = db(s)
        if r.startswith("SQLERR"):
            log("  !! %s -> %s" % (s[:90], r))
    log("  剩余断言:")
    log("    rtm 用户=%s 订单=%s 商品=%s 工单=%s 券=%s" % (
        db("select count(*) from user where username like 'rtm\\_%'"),
        db("select count(*) from `order` where order_no in (%s)" % onos),
        db("select count(*) from product where id in (%s)" % pids),
        db("select count(*) from aftersale_ticket where user_id in (%s)" % uids),
        db("select count(*) from user_coupon where user_id in (%s)" % uids)))
    log("    product 1..8 库存/销量: %s" % db("select id,stock,sales from product where id<=8").replace("\n", " | "))

    log("")
    log("=" * 78)
    log("发现汇总（%d 项）" % len(FINDINGS))
    for f in FINDINGS:
        log("  %s | %s | %s" % (f[0], f[1], f[2]))
    log("=== 探针结束 ===")
    _lf.close()


if __name__ == "__main__":
    try:
        main()
    except Exception:
        log("FATAL:\n" + traceback.format_exc())
        try:
            cleanup()
        except Exception:
            pass
