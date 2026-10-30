#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""T28 差分定价矩阵：同一业务场景在 Java(:8091) 与镜像(:3163) 上的金额构成逐项对比。

思路：镜像是线上演示站的实际后端，任何「同输入不同金额」都是线上真缺陷。
每个场景用**独立新注册用户**下单一笔（下单频控是「同一用户 10 秒 1 单」，换用户即免等待），
只创建订单读取金额构成，随即取消——不支付、不发货，尽量不留副作用。

对比字段：totalAmount / productTotal / freightAmount / couponDiscount / memberDiscount / payAmount
判定：镜像与后端不一致 → FAIL（打印两侧原值）；一侧拒绝一侧放行 → FAIL。
"""
import json
import sys
import time
import urllib.error
import urllib.request

JAVA = "http://localhost:8091"
NODE = "http://localhost:3181"
PWD = "Rtm28Test1"
# 带券场景两侧统一领取这张具名券（两侧种子同名同面额，见 web-preview/data/seed.js couponDefs）
COUPON_NAME = "满99减15 全场券"
MONEY = ["totalAmount", "productTotal", "freightAmount", "couponDiscount",
         "memberDiscount", "discountAmount", "payAmount", "pointsEarned", "usePoints"]


class Api:
    def __init__(self, base):
        self.base = base
        self.token = None
        self.uid = None

    def call(self, method, path, body=None, params=None, token=None):
        url = self.base + path
        if params:
            url += "?" + "&".join("%s=%s" % (k, v) for k, v in params.items())
        data = None if body is None else json.dumps(body).encode("utf-8")
        req = urllib.request.Request(url, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        tok = self.token if token is None else token
        if tok:
            req.add_header("Authorization", "Bearer " + tok)
        try:
            with urllib.request.urlopen(req, timeout=25) as r:
                raw, http = r.read().decode("utf-8", "replace"), r.status
        except urllib.error.HTTPError as e:
            http, raw = e.code, e.read().decode("utf-8", "replace")
        except Exception as e:  # noqa: BLE001
            return {"http": 0, "code": None, "msg": "TRANSPORT %s" % e, "data": None}
        try:
            j = json.loads(raw)
        except Exception:  # noqa: BLE001
            return {"http": http, "code": None, "msg": "NON-JSON", "data": None}
        return {"http": http, "code": j.get("code"), "msg": j.get("message"), "data": j.get("data")}

    def money_ok(self):
        return self.code_ok()

    def code_ok(self):
        return True


def norm(v):
    """金额归一：None→None，数字保留 2 位"""
    if v is None:
        return None
    try:
        return round(float(v), 2)
    except (TypeError, ValueError):
        return v


def new_user(C, name, phone):
    C.call("POST", "/api/auth/register", {"username": name, "password": PWD,
                                         "nickname": "T28差分", "phone": phone})
    r = C.call("POST", "/api/auth/login", {"username": name, "password": PWD})
    C.token = (r["data"] or {}).get("token")
    C.uid = ((r["data"] or {}).get("user") or {}).get("id")
    C.call("POST", "/api/addresses", {"receiver": "T28", "phone": phone,
                                     "province": "四川省", "city": "成都市", "district": "武侯区",
                                     "detail": "科华北路 66 号", "inColdZone": 1, "isDefault": 1})
    r = C.call("GET", "/api/addresses", params={"page": 1, "size": 50})
    d = r["data"] or {}
    addrs = d.get("records") if isinstance(d, dict) else d
    addrs = [a for a in (addrs or []) if "成都" in str(a.get("city") or "")]
    return addrs[0]["id"] if addrs else None


def pick(C, name_part):
    """按名称片段定位商品，返回 {id, name, price, ...}"""
    r = C.call("GET", "/api/products", params={"page": 1, "size": 60})
    for p in (r["data"] or {}).get("records", []):
        if name_part in p["name"]:
            return p
    return None


def scenario(base, side, idx, phone, product_part, qty, use_coupon=False, extra=None, tag=""):
    C = Api(base)
    addr = new_user(C, "rtm28_%s_%02d%s" % (side, idx, tag), phone)
    p = pick(C, product_part)
    if not p:
        return {"err": "商品未找到:" + product_part}
    body = {"productId": p["id"], "quantity": qty, "addressId": addr}
    coupon = None
    if use_coupon:
        # 必须两侧领「同一张具名券」：早期版本取 claimable 的第一张，撞上 Java 的领取频控
        # （连点第二张报「操作过于频繁」）后，Java 侧实际选中的券与镜像不同面额，
        # 差分把「探针选券口径」误报成「金额口径分叉」（S3/S7 假红）。
        r = C.call("GET", "/api/coupons/claimable")
        cl = r["data"] or []
        cl = cl if isinstance(cl, list) else (cl.get("records") or [])
        tpl = next((t for t in cl if COUPON_NAME in str(t.get("name") or "")), None)
        if tpl:
            tid = tpl.get("templateId") or tpl.get("id")
            rr = C.call("POST", "/api/coupons/claim", {"templateId": tid})
            if rr["code"] == 200:
                rmy = C.call("GET", "/api/coupons/my")
                my = rmy["data"] or []
                my = my if isinstance(my, list) else (my.get("records") or [])
                hit = next((c for c in my
                            if c.get("status") == "UNUSED" and (c.get("templateId") == tid
                                                                or COUPON_NAME in str(c.get("name") or ""))),
                           None)
                coupon = (hit or {}).get("id")
        body["couponId"] = coupon
    if extra:
        body.update(extra)
    r = C.call("POST", "/api/orders", body)
    out = {"catalogPrice": norm(p.get("price")), "catalogOriginal": norm(p.get("originalPrice")),
           "dynamicPrice": norm(p.get("dynamicPrice")),
           "http": r["http"], "code": r["code"], "msg": r["msg"]}
    od = r["data"] or {}
    for k in MONEY:
        if k in od:
            out[k] = norm(od.get(k))
    order_no = od.get("orderNo")
    if r["code"] == 200 and order_no:
        C.call("POST", "/api/orders/%s/cancel" % order_no, {"reason": "T28 差分探针清理"})
    out["couponUsed"] = coupon
    return out


def run(idx, label, product_part, qty, use_coupon=False):
    # 每轮用全新账号：Java 的领券有「同一用户短时间内重复领取」频控，且券模板有每人限领数，
    # 复用固定用户名会让第二轮起一侧领不到券 → 差分把「探针账号被限」误报成「金额口径分叉」。
    # 手机号必须 11 位（139 + HHMMSS + 序号），拼错会静默注册失败 → 全场 401。
    tag = time.strftime("%H%M%S")
    a = scenario(JAVA, "jv", idx, "139%s%02d" % (tag, idx), product_part, qty, use_coupon, tag=tag)
    b = scenario(NODE, "nd", idx, "139%s%02d" % (tag, idx), product_part, qty, use_coupon, tag=tag)
    # 两侧同时 401 = 探针自身登录态没建立（注册失败/频控），不是"一致"，判 INVALID 让本轮作废，
    # 否则会像 2026-10-29 那样输出「8 场景 0 不一致」的假绿。
    if a.get("code") == 401 and b.get("code") == 401:
        print("[INVALID] %s  两侧均 401（探针账号未登录成功，本轮作废）" % label)
        return "INVALID", label, ["两侧 401：注册或登录失败"]
    # couponUsed 是「用户券行 id」，各实例自增序列本就不同（Java 已到 19x，镜像个位数），
    # 属身份而非金额；参与差分只会稳定假红，改列入快照行打印供人工核对。
    keys = sorted(set(k for k in list(a) + list(b)
                      if k not in ("http", "code", "msg", "couponUsed")))
    diffs, warns = [], []
    if (a.get("code") == 200) != (b.get("code") == 200):
        diffs.append("放行/拒绝不一致: java=%s(%s) node=%s(%s)"
                     % (a.get("code"), a.get("msg"), b.get("code"), b.get("msg")))
    elif a.get("msg") != b.get("msg"):
        # 两侧同判（同 code）只文案不同 → WARN 而非 FAIL：金额语义一致，提示语措辞属体验口径差异
        warns.append("文案差异（两侧同判 code=%s）: java=%s node=%s"
                     % (a.get("code"), a.get("msg"), b.get("msg")))
    for k in keys:
        if a.get(k) != b.get(k):
            diffs.append("%s: java=%s node=%s" % (k, a.get(k), b.get(k)))
    tag = "FAIL" if diffs else ("WARN" if warns else "PASS")
    print("[%s] %s  java(%s/%s) node(%s/%s)" % (tag, label, a.get("code"), a.get("msg"),
                                                b.get("code"), b.get("msg")))
    for d in diffs:
        print("        · " + d)
    for w in warns:
        print("        ~ " + w)
    if tag != "FAIL":
        snap = {k: a.get(k) for k in ("catalogPrice", "totalAmount", "freightAmount",
                                      "couponDiscount", "payAmount") if k in a}
        snap["coupon(java/node)"] = "%s/%s" % (a.get("couponUsed"), b.get("couponUsed"))
        print("        " + json.dumps(snap, ensure_ascii=False))
    return tag, label, diffs + warns


def main():
    print("### T28 差分定价矩阵（Java :8091 vs 镜像 :3181）\n")
    scenes = [
        (1, "S1 单件常温无券", "土鸡蛋", 1, False),
        (2, "S2 三件常温无券（运费阶梯）", "土鸡蛋", 3, False),
        (3, "S3 满额带券", "土鸡蛋", 6, True),
        (4, "S4 冷链临期草莓", "草莓", 1, False),
        (5, "S5 冷链临期蓝莓", "蓝莓", 2, False),
        (6, "S6 低于起送价", "菠菜", 1, False),
        (7, "S7 高单价冷链白虾带券", "白虾", 2, True),
        (8, "S8 大闸蟹礼盒", "大闸蟹", 1, False),
    ]
    results = [run(i, label, part, qty, coupon) for (i, label, part, qty, coupon) in scenes]
    fails = [r for r in results if r[0] == "FAIL"]
    warns = [r for r in results if r[0] == "WARN"]
    invalids = [r for r in results if r[0] == "INVALID"]
    print("\n汇总：%d 场景，%d 处金额/判定不一致（FAIL），%d 处仅文案差异（WARN），%d 处本轮作废（INVALID）"
          % (len(results), len(fails), len(warns), len(invalids)))
    if invalids:
        print("→ 本轮无效：探针账号登录失败，两侧一致不代表金额一致，须修账号/频控后重跑")
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
