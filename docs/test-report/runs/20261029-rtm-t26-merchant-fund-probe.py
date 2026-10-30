#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""T26 探针：自助入驻商家缺少资金账户字段（镜像 m.fund undefined vs Java nz() 兜底）。

链路：注册 MERCHANT → 管理员审核通过 → 上架商品 → 消费者下单支付 → 确认收货（触发结算）
判定：每一步记录 HTTP 层与业务 code，重点是「提现」「确认收货/结算」两处资金写入。
只打隔离实例（Java :8091 / 镜像 :3163，PERSIST=0），绝不碰演示站 :3000/:3100。
"""
import json
import sys
import time
import urllib.error
import urllib.request

SLEEP = 11.0  # 同一用户下单频控


class Api:
    def __init__(self, base, tag):
        self.base = base
        self.tag = tag
        self.token = None

    def call(self, method, path, body=None, params=None, token=None, quiet=False):
        url = self.base + path
        if params:
            url += "?" + "&".join("%s=%s" % (k, v) for k, v in params.items())
        data = None if body is None else json.dumps(body).encode("utf-8")
        req = urllib.request.Request(url, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        tok = token if token is not None else self.token
        if tok:
            req.add_header("Authorization", "Bearer " + tok)
        try:
            with urllib.request.urlopen(req, timeout=25) as r:
                raw = r.read().decode("utf-8", "replace")
                http = r.status
        except urllib.error.HTTPError as e:
            http = e.code
            raw = e.read().decode("utf-8", "replace")
        except Exception as e:  # noqa: BLE001
            return {"http": 0, "code": None, "msg": "TRANSPORT %s" % e, "data": None, "raw": ""}
        try:
            j = json.loads(raw)
        except Exception:  # noqa: BLE001
            return {"http": http, "code": None, "msg": "NON-JSON", "data": None, "raw": raw[:300]}
        return {"http": http, "code": j.get("code"), "msg": j.get("message") or j.get("msg"),
                "data": j.get("data"), "raw": raw[:400]}

    def ok(self, path, body=None, params=None, token=None):
        r = self.call("POST", path, body, params, token)
        return r


def log(s):
    print(s, flush=True)


def cleanup_java_fixtures():
    """下架探针自建商品。

    回归套件（tests/scenario_business.py）从公开目录按「非冷链 + 单价降序」选靶子商品，
    本探针 88 元的夹具商品会被选走，而它的商家不是套件登录的 shop → 发货报「无权操作该订单」，
    连带确认收货/取消共 3 条假红（2026-10-29 T29 复跑时踩到）。
    """
    import subprocess
    q = ("update product set status=0 where name='T26结算探针菜' and merchant_id in "
         "(select id from merchant where user_id in "
         "(select id from user where username like 'rtm12_t26%'))")
    r = subprocess.run(["mysql", "-uroot", "-p123456", "--default-character-set=utf8",
                        "fresh_ecommerce_rt14", "-N", "-e", q], capture_output=True)
    log("[cleanup] 下架探针夹具商品: %s" % (r.stdout.decode("utf-8", "replace").strip() or r.stderr.decode("utf-8", "replace")[:120]))


def run_side(label, base, node_mode):
    C = Api(base, label)
    tag = "t26" + label
    user = "rtm12_%s_mch" % tag
    phone = "1390001%04d" % (71 if node_mode else 72)
    res = {}

    # 1. 商家自助入驻
    r = C.call("POST", "/api/auth/register", {"username": user, "password": "Rtm123456",
                                             "nickname": "T26测试店", "phone": phone,
                                             "role": "MERCHANT", "shopName": "T26新店"})
    res["register"] = (r["http"], r["code"], r["msg"])
    r = C.call("POST", "/api/auth/login", {"username": user, "password": "Rtm123456"})
    if r["code"] != 200 and r["http"] != 200:
        res["login"] = (r["http"], r["code"], r["msg"])
        log("[%s] 商家登录失败，终止：%s" % (label, res["login"]))
        return res
    mch_token = (r["data"] or {}).get("token")
    mch_user = (r["data"] or {}).get("user") or {}
    res["login"] = "ok userId=%s" % mch_user.get("id")

    # 2. 管理员审核通过
    admin = Api(base, label + "-admin")
    r = admin.call("POST", "/api/auth/login", {"username": "admin", "password": "123456"})
    admin_token = (r["data"] or {}).get("token")
    admin.token = admin_token
    res["admin_login"] = "ok" if admin_token else (r["http"], r["code"], r["msg"])
    if not admin_token:
        log("[%s] 管理员登录失败，终止" % label)
        return res
    r = admin.call("GET", "/api/admin/merchants", params={"page": 1, "size": 500})
    mid = None
    recs = ((r["data"] or {}).get("records") if isinstance(r["data"], dict) else r["data"]) or []
    for m in recs:
        if m.get("userId") == mch_user.get("id"):
            mid = m.get("id")
            break
    res["merchant_id"] = mid
    if mid is None:
        log("[%s] 未定位到新商家记录，终止" % label)
        return res
    r = admin.call("PUT", "/api/admin/merchants/%s/audit" % mid, params={"action": "approve"})
    res["audit"] = (r["http"], r["code"], r["msg"])

    # 3. 资金账户读写
    C.token = mch_token
    r = C.call("GET", "/api/merchant/funds")
    res["GET_funds"] = (r["http"], r["code"], r["msg"], r["data"] if r["code"] == 200 else None)
    r = C.call("POST", "/api/merchant/funds/withdraw", {"amount": 1})
    res["POST_withdraw"] = (r["http"], r["code"], r["msg"], r["raw"][:200])

    # 4. 上架一个商品，走完整成交→结算
    r = C.call("GET", "/api/categories")
    cats = r["data"] or []
    cid = (cats[0].get("id") if cats else 1)
    r = C.call("POST", "/api/merchant/products", {
        "name": "T26结算探针菜", "categoryId": cid, "price": 88, "stock": 50,
        "unit": "份", "mainImage": "/products/apple.jpg", "description": "探针商品"})
    pid = (r["data"] or {}).get("id") if isinstance(r["data"], dict) else r["data"]
    res["create_product"] = (r["http"], r["code"], r["msg"], pid)
    if pid:
        r = C.call("PUT", "/api/merchant/products/%s/status" % pid, params={"status": 1})
        res["on_shelf"] = (r["http"], r["code"], r["msg"])

    # 5. 消费者下单 → 支付 → 发货 → 确认收货（结算写入点）
    buyer = Api(base, label + "-buyer")
    buser = "rtm12_%s_byr" % tag
    bphone = "1390002%04d" % (71 if node_mode else 72)
    r = buyer.call("POST", "/api/auth/register", {"username": buser, "password": "Rtm123456",
                                                 "nickname": "T26买家", "phone": bphone})
    r = buyer.call("POST", "/api/auth/login", {"username": buser, "password": "Rtm123456"})
    buyer.token = (r["data"] or {}).get("token")
    buyer.call("POST", "/api/addresses", {"receiver": "T26", "phone": bphone,
                                         "province": "四川省", "city": "成都市", "district": "武侯区",
                                         "detail": "科华北路 66 号", "inColdZone": 1, "isDefault": 1})
    r = buyer.call("GET", "/api/addresses", params={"page": 1, "size": 50})
    addrs = ((r["data"] or {}).get("records") if isinstance(r["data"], dict) else r["data"]) or []
    addrs = [a for a in addrs if "成都" in str(a.get("city") or "")]
    res["address"] = "ok id=%s" % (addrs[0]["id"] if addrs else None)
    if not addrs or not pid:
        log("[%s] 前置条件不足，跳过成交链路" % label)
        return res

    time.sleep(SLEEP)
    r = buyer.call("POST", "/api/orders", {
        "productId": pid, "quantity": 1, "addressId": addrs[0]["id"],
        "remark": "T26 探针"})
    res["create_order"] = (r["http"], r["code"], r["msg"])
    od = r["data"] or {}
    order_id = od.get("id")
    order_no = od.get("orderNo")
    res["order_no"] = order_no
    if not order_id:
        return res
    r = buyer.call("POST", "/api/payments/create", {"orderId": order_id})
    res["pay_create"] = (r["http"], r["code"], r["msg"])
    pay_no = (r["data"] or {}).get("payNo")
    if pay_no:
        r = buyer.call("POST", "/api/payments/%s/confirm" % pay_no)
        res["pay_confirm"] = (r["http"], r["code"], r["msg"])

    # 商家发货
    C.token = mch_token
    r = C.call("POST", "/api/orders/%s/ship" % order_no, {})
    res["ship"] = (r["http"], r["code"], r["msg"])

    # 推进配送到「已送达」
    steps = []
    for _ in range(5):
        r = C.call("POST", "/api/orders/%s/simulate-delivery" % order_no)
        steps.append((r["http"], r["code"], r["msg"]))
        if r["code"] != 200:
            break
    res["simulate_delivery"] = steps

    # 买家确认收货 = 结算触发点
    C.token = buyer.token
    r = buyer.call("POST", "/api/orders/%s/receive" % order_no)
    res["receive(触发结算)"] = (r["http"], r["code"], r["msg"], r["raw"][:200])

    C.token = mch_token
    r = C.call("GET", "/api/merchant/funds")
    res["GET_funds_after"] = (r["http"], r["code"], r["msg"], r["data"] if r["code"] == 200 else None)
    r = C.call("POST", "/api/merchant/funds/withdraw", {"amount": 1})
    res["POST_withdraw_after"] = (r["http"], r["code"], r["msg"], r["raw"][:200])
    return res


def main():
    out = {}
    out["java:8091"] = run_side("jv", "http://localhost:8091", False)
    cleanup_java_fixtures()
    out["node:3163"] = run_side("nd", "http://localhost:3163", True)
    log("\n" + "=" * 78)
    log("### T26 汇总")
    for side, res in out.items():
        log("--- %s ---" % side)
        for k, v in res.items():
            log("  %-22s %s" % (k, v))


if __name__ == "__main__":
    sys.exit(main())
