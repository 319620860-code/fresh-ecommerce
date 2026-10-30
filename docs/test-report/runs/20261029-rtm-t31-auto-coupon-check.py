#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""T31 定点核查：镜像下单是否会自动套用「请求里没有指定」的优惠券。

起因：T28 矩阵把选券改成「两侧领同一张具名券」后出现
      `couponDiscount: java=0.0 node=15.0`，而两侧 couponUsed 都是 None
      （= 两侧都没能给出券 id）。Java 无券即 0 减，镜像却减 15 → 两种可能：
      (a) 镜像在 computePromotion 之外另有自动选券路径（资损向：未选券也给减）
      (b) 具名券在镜像上其实领到了，是探针的取 id 逻辑漏了（判据向）
      本探针把「领券 / 不领券 × 带 couponId / 不带 couponId」四格跑一遍，逐格打印实付。
"""
import json
import urllib.error
import urllib.request

B = "http://localhost:3181"
J = "http://localhost:8091"
NAME = "满99减15 全场券"
PROD = 1  # 单价 39.9，×6 = 239.4 过 满99 门槛


def req(url, method="GET", body=None, tok=None):
    data = None if body is None else json.dumps(body).encode()
    r = urllib.request.Request(url, data=data, method=method,
                               headers={"Content-Type": "application/json"})
    if tok:
        r.add_header("Authorization", "Bearer " + tok)
    try:
        with urllib.request.urlopen(r, timeout=25) as f:
            raw = f.read().decode()
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
    return json.loads(raw)


def setup(base, name, phone):
    req(base + "/api/auth/register", "POST",
        {"username": name, "password": "Rtm31Probe1", "nickname": "T31", "phone": phone})
    tok = (req(base + "/api/auth/login", "POST",
               {"username": name, "password": "Rtm31Probe1"}).get("data") or {}).get("token")
    req(base + "/api/addresses", "POST",
        {"receiver": "T31", "phone": phone, "province": "四川省", "city": "成都市",
         "district": "武侯区", "detail": "科华北路 66 号", "inColdZone": 1, "isDefault": 1}, tok)
    ad = req(base + "/api/addresses?page=1&size=50", tok=tok)["data"]
    ad = ad.get("records") if isinstance(ad, dict) else ad
    return tok, [a for a in ad if "成都" in str(a.get("city") or "")][0]["id"]


def claim(tok, base):
    """按名称领取具名券，返回 (userCouponId or None, 领取响应 code, my 列表里 UNUSED 券)"""
    cl = req(base + "/api/coupons/claimable", tok=tok)["data"]
    cl = cl if isinstance(cl, list) else (cl.get("records") or [])
    tpl = next((t for t in cl if NAME in str(t.get("name") or "")), None)
    if not tpl:
        return None, "NO_TEMPLATE_IN_CLAIMABLE", []
    tid = tpl.get("templateId") or tpl.get("id")
    rr = req(base + "/api/coupons/claim", "POST", {"templateId": tid}, tok)
    my = req(base + "/api/coupons/my", tok=tok)["data"]
    my = my if isinstance(my, list) else (my.get("records") or [])
    un = [(c.get("id"), c.get("templateId"), c.get("name"), c.get("amount"))
          for c in my if c.get("status") == "UNUSED"]
    hit = next((c for c in my if c.get("status") == "UNUSED"
                and (c.get("templateId") == tid or NAME in str(c.get("name") or ""))), None)
    return (hit or {}).get("id"), rr.get("code"), un


def order(base, tok, addr, coupon_id):
    body = {"productId": PROD, "quantity": 6, "addressId": addr}
    if coupon_id is not None:
        body["couponId"] = coupon_id
    r = req(base + "/api/orders", "POST", body, tok)
    d = r.get("data") or {}
    out = {"code": r.get("code"), "msg": r.get("message"),
           "total": d.get("totalAmount"), "couponDiscount": d.get("couponDiscount"),
           "couponIdOnOrder": d.get("couponId"), "couponIdsOnOrder": d.get("couponIds"),
           "pay": d.get("payAmount")}
    if d.get("orderNo"):
        req(base + "/api/orders/%s/cancel" % d["orderNo"], "POST", {"reason": "T31 探针清理"}, tok)
    return out


def cell(label, base, user, phone):
    tok, addr = setup(base, user, phone)
    print("  [%s] 不领券后下单 → %s" % (label, json.dumps(order(base, tok, addr, None), ensure_ascii=False)))
    cid, code, un = claim(tok, base)
    print("  [%s] 具名券领取 code=%s 得到 userCouponId=%s ｜ UNUSED 券列表=%s" % (label, code, cid, un))
    print("  [%s] 领券后不带 couponId 下单 → %s" % (label, json.dumps(order(base, tok, addr, None), ensure_ascii=False)))
    if cid:
        print("  [%s] 领券后带 couponId=%s 下单 → %s" % (label, cid, json.dumps(order(base, tok, addr, cid), ensure_ascii=False)))


print("\n======== T31 镜像自动选券核查（对照 Java） ========")
print("JAVA :8091")
cell("java", J, "rtm31_jv_1", "13910060001")
print("NODE :3181")
cell("node", B, "rtm31_nd_1", "13910060002")
