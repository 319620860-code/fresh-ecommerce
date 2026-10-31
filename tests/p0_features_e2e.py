#!/usr/bin/env python3
"""P0 新功能端到端验收：退款进度时间线 / 积分流水 / 支付方式管理。

双侧同源：Java(:8091) 与 Node 镜像(:3197) 逐项对照：
  - 退款进度：无退款单 → hasRefund=false；有退款单 → 节点含 APPLY/AUDIT/REFUND，状态与金额一致
  - 积分流水：分页、字段完整、按时间倒序、余额字段存在
  - 支付方式：渠道清单（支付宝置首、无演示支付）、偏好读取/保存、已下线渠道与空渠道拦截
运行：
    BASE=http://127.0.0.1:3197 python tests/p0_features_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p0_features_e2e.py
"""
import json
import os
import sys
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081").rstrip("/")
API = BASE + "/api"
PASS = FAIL = 0
FAILURES = []


def call(method, path, body=None, token=None):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"code": e.code, "message": raw[:120]}


def ok(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"PASS {name}")
    else:
        FAIL += 1
        FAILURES.append(name)
        print(f"FAIL {name} — {detail}")


def login(username):
    st, d = call("POST", "/auth/login", {"username": username, "password": "123456"})
    return (d.get("data") or {}).get("token")


def main():
    print(f"== target {BASE}")
    tok = login("user")
    ok("登录", bool(tok))
    if not tok:
        return

    # ---------- 积分流水 ----------
    st, d = call("GET", "/member/points/ledger?page=1&size=5", None, tok)
    data = d.get("data") or {}
    recs = data.get("records") or []
    ok("积分流水可读", d.get("code") == 200, str(d)[:100])
    ok("流水分页字段完整", data.get("page") == 1 and data.get("size") == 5 and "total" in data)
    ok("流水条数不超过页大小", len(recs) <= 5)
    if recs:
        r0 = recs[0]
        ok("流水字段（类型/变动/余额/时间）",
           all(k in r0 for k in ("changeType", "changeTypeText", "points", "balance", "createdAt")),
           str(r0)[:120])
        times = [r.get("createdAt") for r in recs]
        ok("按时间倒序", times == sorted(times, reverse=True))
    st, d = call("GET", "/member/points/ledger?size=999", None, tok)
    ok("页大小上限钳制", (d.get("data") or {}).get("size", 999) <= 50)
    st, d = call("GET", "/member/points/ledger")
    ok("流水未登录被拒", st == 401 or (d.get("code") in (401, 500) and "登录" in (d.get("message") or "")))

    # ---------- 退款进度 ----------
    st, d = call("GET", "/orders?size=20", None, tok)
    od = d.get("data") or {}
    orders = od.get("records") or od.get("list") or []
    ok("订单列表可读", len(orders) > 0)
    refunded = [o for o in orders if (o.get("refundStatus") or "NONE") != "NONE" and o.get("refundNo")]
    plain = [o for o in orders if (o.get("refundStatus") or "NONE") == "NONE"]
    if refunded:
        ono = refunded[0]["orderNo"]
        st, d = call("GET", f"/orders/{ono}/refund/progress", None, tok)
        p = d.get("data") or {}
        tl = p.get("timeline") or []
        ok("有退款单 → hasRefund", p.get("hasRefund") is True, str(p)[:100])
        ok("时间线首节点为提交申请", tl and tl[0].get("key") == "APPLY" and tl[0].get("state") == "DONE",
           str(tl[:1]))
        ok("时间线含审核/到账节点", {n.get("key") for n in tl} >= {"APPLY", "AUDIT", "REFUND"} or
           {n.get("key") for n in tl} >= {"APPLY", "AUDIT", "PLATFORM"}, str([n.get("key") for n in tl]))
        ok("退款单号/金额回显", bool(p.get("refundNo")) and p.get("amount") is not None)
    if plain:
        st, d = call("GET", f"/orders/{plain[0]['orderNo']}/refund/progress", None, tok)
        p = d.get("data") or {}
        ok("无退款单 → hasRefund=false", p.get("hasRefund") is False and p.get("status") == "NONE",
           str(p)[:100])
    st, d = call("GET", "/orders/NO_SUCH/refund/progress", None, tok)
    ok("不存在订单被拒", d.get("code") != 200 and "不存在" in (d.get("message") or ""))
    if orders:
        other = login("shop")
        st, d = call("GET", f"/orders/{orders[0]['orderNo']}/refund/progress", None, other)
        ok("他人订单被拒", d.get("code") != 200 and "不存在" in (d.get("message") or ""))

    # ---------- 支付方式 ----------
    st, d = call("GET", "/payments/channels", None, tok)
    data = d.get("data") or {}
    chs = data.get("channels") or []
    ok("渠道清单：支付宝第一、无演示支付", [c.get("code") for c in chs] == ["ALIPAY", "WECHAT", "UNIONPAY"],
       str([(c.get("code"), c.get("enabled")) for c in chs]))
    ok("演示渠道（微信/云闪付）始终开通",
       all(c.get("enabled") for c in chs if c.get("code") in ("WECHAT", "UNIONPAY")),
       str([(c.get("code"), c.get("enabled")) for c in chs]))
    pref = data.get("preference") or {}
    first_enabled = ([c.get("code") for c in chs if c.get("enabled")] or [""])[0]
    ok("默认偏好=第一个可用渠道且免密关",
       pref.get("channel") == first_enabled and pref.get("autoPay") is False, str(pref))
    st, d = call("POST", "/payments/preference", {"channel": "WECHAT", "autoPay": True}, tok)
    ok("保存 WECHAT+免密", (d.get("data") or {}).get("channel") == "WECHAT"
       and (d.get("data") or {}).get("autoPay") is True, str(d)[:100])
    st, d = call("GET", "/payments/preference", None, tok)
    ok("偏好回读", (d.get("data") or {}).get("autoPay") is True)
    st, d = call("POST", "/payments/preference", {"channel": "MOCK"}, tok)
    ok("已下线的演示支付被拒", d.get("code") != 200 and "未开通" in (d.get("message") or ""), str(d)[:100])
    st, d = call("POST", "/payments/preference", {}, tok)
    ok("空渠道被拒", d.get("code") != 200 and "支付方式" in (d.get("message") or ""), str(d)[:100])
    st, d = call("GET", "/payments/channels")
    ok("渠道未登录被拒", st == 401 or (d.get("code") in (401, 500) and "登录" in (d.get("message") or "")))


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
