# -*- coding: utf-8 -*-
"""R-15 专项验证：同订单多次驳回，站内信只留最新一条（口径：2026-10-24 产品确认）。

流程：
  1) 创建支付一笔订单（apple）
  2) 申请退款 → 商家驳回（备注 A）→ 断言 bizNo=REFUND_REJECT:{ono} 的通知恰 1 条且内容含 A
  3) 再次申请 → 再驳回（备注 B）→ 断言仍恰 1 条且内容含 B（旧 A 已被替换，readFlag=0）
  4) 清理：删通知/退款单/订单/支付单，还原库存
"""
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

# 此前写死 :8081，指向别的后端只能改代码；与其余套件统一读 BASE（BASE_URL 为旧别名）
BASE = (os.environ.get("BASE") or os.environ.get("BASE_URL")
        or "http://localhost:8081").rstrip("/") + "/api"
# 库名同理跟着 run_all 下发的 MYSQL 命令串走：写死 fresh_ecommerce 会让 BASE 指到隔离后端时
# db() 仍读主库，站内信断言全空、报成业务失败（2026-10-28 实测到 5 条假 FAIL）。
DB = (os.environ.get("MYSQL_DB")
      or (os.environ["MYSQL"].split()[-1] if os.environ.get("MYSQL") else "fresh_ecommerce"))

opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with opener.open(r, timeout=30) as x:
            return json.loads(x.read())
    except urllib.error.HTTPError as e:
        return json.loads(e.read())


def db(sql):
    out = subprocess.run(
        ["mysql", "-uroot", "-p123456", "--default-character-set=utf8mb4",
         DB, "-N", "-e", sql],
        capture_output=True).stdout.decode("utf-8", "replace").strip()
    return out


PASS = 0
FAIL = 0


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  PASS  %s" % name)
    else:
        FAIL += 1
        print("  FAIL  %s  %s" % (name, detail))


def main():
    ut = req("POST", "/auth/login", None, {"username": "user", "password": "123456"})["data"]["token"]
    st = req("POST", "/auth/login", None, {"username": "shop", "password": "123456"})["data"]["token"]

    print("== R-15 同订单多次驳回：站内信只留最新一条 ==")
    # 准备：试算上限内的地址（沿用演示地址 1）
    addr = req("GET", "/addresses", ut)["data"]
    addr_id = (addr[0] if isinstance(addr, list) else addr["list"][0])["id"]

    ono = None
    for attempt in range(4):
        req("POST", "/cart", ut, {"productId": 1, "quantity": 1})
        cart = req("GET", "/cart", ut)["data"]
        items = cart if isinstance(cart, list) else cart.get("items", [])
        cid = [c["id"] for c in items if c.get("productId") == 1][0]
        r = req("POST", "/orders", ut, {"addressId": addr_id, "cartItemIds": [cid], "remark": "R15"})
        if r.get("code") == 200:
            ono = r["data"]["orderNo"]
            oid = r["data"]["id"]
            break
        if "频繁" in (r.get("message") or "") or "刚刚已提交成功" in (r.get("message") or ""):
            time.sleep(11)
    if not ono:
        print("  [中止] 订单创建失败")
        sys.exit(1)
    p = req("POST", "/payments/create", ut, {"orderId": oid})
    pn = p["data"]["payNo"]
    req("POST", "/payments/%s/confirm" % pn, ut)

    biz = "REFUND_REJECT:" + ono

    def notif_rows():
        return db("SELECT content, read_flag FROM notification WHERE biz_no='%s'" % biz)

    # 第一轮：申请 → 驳回 A
    r = req("POST", "/orders/%s/refund/apply" % ono, ut, {"reason": "商品不够新鲜"})
    check("第1次申请退款", r.get("code") == 200, r.get("message") or "")
    r = req("POST", "/merchant/orders/%s/refund/audit" % ono, st, {"approve": False, "remark": "备注A-请补照片"})
    check("第1次驳回", r.get("code") == 200, r.get("message") or "")
    rows = notif_rows()
    check("第1次驳回后通知恰 1 条", len(rows.splitlines()) == 1, repr(rows))
    check("内容含备注A", "备注A" in rows, repr(rows))

    # 第二轮：再申请 → 驳回 B
    r = req("POST", "/orders/%s/refund/apply" % ono, ut, {"reason": "已补充照片，确实不新鲜"})
    check("第2次申请退款", r.get("code") == 200, r.get("message") or "")
    r = req("POST", "/merchant/orders/%s/refund/audit" % ono, st, {"approve": False, "remark": "备注B-照片模糊"})
    check("第2次驳回", r.get("code") == 200, r.get("message") or "")
    rows = notif_rows()
    check("第2次驳回后仍恰 1 条（旧通知被替换）", len(rows.splitlines()) == 1, repr(rows))
    check("内容为最新备注B（非旧A）", "备注B" in rows and "备注A" not in rows, repr(rows))
    check("替换后保持未读", "\t0" in rows or rows.endswith("0"), repr(rows))

    # 清理：删通知、退款单、订单、支付单，还原库存
    db("DELETE FROM notification WHERE biz_no='%s'" % biz)
    db("DELETE FROM order_refund WHERE order_no='%s'" % ono)
    oid_row = db("SELECT id FROM `order` WHERE order_no='%s'" % ono)
    if oid_row:
        db("DELETE FROM payment WHERE order_id=%s" % oid_row)
        db("DELETE FROM order_item WHERE order_id=%s" % oid_row)
        db("DELETE FROM `order` WHERE id=%s" % oid_row)
        db("UPDATE product SET stock=stock+1 WHERE id=1")
    db("DELETE FROM cart WHERE user_id=(SELECT id FROM user WHERE username='user') AND product_id=1")

    print("\n结果：PASS=%d FAIL=%d" % (PASS, FAIL))
    sys.exit(0 if FAIL == 0 else 1)


if __name__ == "__main__":
    main()
