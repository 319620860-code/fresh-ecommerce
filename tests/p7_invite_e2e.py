#!/usr/bin/env python3
"""邀请有礼 e2e（双侧同源，可重复执行）：邀请码格式与稳定、注册绑定、双向积分、
非法/商家码拒绝、未登录拦截。

运行：
    BASE=http://127.0.0.1:3197 python tests/p7_invite_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p7_invite_e2e.py
"""
import json
import os
import re
import sys
import time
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


def login(username, password="123456"):
    st, d = call("POST", "/auth/login", {"username": username, "password": password})
    return (d.get("data") or {}).get("token"), d


def main():
    print(f"== target {BASE}")
    user_tok, _ = login("user")
    shop_tok, _ = login("shop")
    ok("用户/商家登录", bool(user_tok) and bool(shop_tok))
    if not user_tok:
        return

    st, d = call("GET", "/invite/my", None, user_tok)
    info = d.get("data") or {}
    ok("邀请信息可读", d.get("code") == 200 and "code" in info, str(d)[:120])
    code = str(info.get("code") or "")
    ok("邀请码格式 FD+base36", bool(re.match(r"^FD[0-9A-Z]{1,8}$", code)), code)
    ok("奖励说明含双方各得", "双方各得" in (info.get("rewardText") or ""), info.get("rewardText"))
    reward = int(info.get("rewardPoints") or 0)
    base_count = int(info.get("invitedCount") or 0)
    base_points_earned = int(info.get("pointsEarned") or 0)

    st, d = call("GET", "/member/info", None, user_tok)
    inviter_points_before = int((d.get("data") or {}).get("points") or 0)

    # ---------- 新用户带邀请码注册（小写也应识别）：注册即不发放，首单后到账 ----------
    uname = f"inv_{int(time.time())}"
    st, d = call("POST", "/auth/register", {
        "username": uname, "password": "test123456", "nickname": "受邀好友", "inviteCode": code.lower()
    })
    ok("带邀请码注册成功", d.get("code") == 200 and bool(d.get("data")), str(d)[:120])

    new_tok, nd = login(uname, "test123456")
    ok("受邀用户可登录", bool(new_tok))
    st, d = call("GET", "/member/info", None, new_tok)
    invitee_points_0 = int((d.get("data") or {}).get("points") or 0)
    ok("注册阶段不发放邀请积分", invitee_points_0 == 0, str(invitee_points_0))
    st, d = call("GET", "/member/info", None, user_tok)
    ok("注册阶段邀请人积分不变", int((d.get("data") or {}).get("points") or 0) == inviter_points_before)

    # ---------- 受邀好友完成首单支付 → 双向奖励到账 ----------
    st, ad = call("POST", "/addresses", {
        "receiver": "受邀好友", "phone": "13800001111", "province": "四川省",
        "city": "成都市", "district": "武侯区", "detail": "首单路 1 号", "isDefault": 1
    }, new_tok)
    ok("受邀人新建收货地址", ad.get("code") == 200, str(ad)[:100])
    st, pl = call("GET", "/products?size=60")
    pd = pl.get("data") or {}
    products = pd.get("records") or pd.get("list") or []
    st, ps = call("GET", "/presales")
    presale_ids = {p.get("productId") for p in (ps.get("data") or [])}
    pick = next((p for p in products if p.get("id") not in presale_ids
                 and (p.get("stock") or 0) >= 1 and float(p.get("price") or 0) > 0), None)
    ok("可取到首单商品", bool(pick), "none")
    if pick:
        st, adl = call("GET", "/addresses", None, new_tok)
        mine = adl.get("data") or []
        addr_id = (mine[0] or {}).get("id") if mine else None
        st, od = call("POST", "/orders", {"addressId": addr_id,
                                          "productId": pick["id"], "quantity": 1}, new_tok)
        order = od.get("data") or {}
        ok("受邀人首单创建", od.get("code") == 200, str(od)[:120])
        if order:
            st, pp = call("POST", "/payments/create", {"orderId": order["id"]}, new_tok)
            pay = pp.get("data") or {}
            if pay.get("payNo"):
                call("POST", f"/payments/{pay['payNo']}/confirm", {}, new_tok)
        st, d = call("GET", "/member/info", None, new_tok)
        ok(f"首单后受邀人获得 {reward} 积分", int((d.get("data") or {}).get("points") or 0) >= reward,
           str((d.get("data") or {}).get("points")))
        st, d = call("GET", "/member/info", None, user_tok)
        inviter_points_after = int((d.get("data") or {}).get("points") or 0)
        ok(f"首单后邀请人获得 {reward} 积分", inviter_points_after == inviter_points_before + reward,
           f"{inviter_points_before} -> {inviter_points_after}")
        st, d = call("GET", "/invite/my", None, user_tok)
        info2 = d.get("data") or {}
        ok("邀请战绩 +1 且已计入奖励", int(info2.get("invitedCount") or 0) == base_count + 1
           and int(info2.get("pointsEarned") or 0) >= base_points_earned + reward,
           f"invited={info2.get('invitedCount')} earned={info2.get('pointsEarned')}")

    # ---------- 非法邀请码 ----------
    bad_name = f"invb_{int(time.time())}"
    st, d = call("POST", "/auth/register", {
        "username": bad_name, "password": "test123456", "inviteCode": "FDZZZZZZ"
    })
    ok("不存在邀请码被拒", d.get("code") != 200 and "邀请码不存在" in (d.get("message") or ""), str(d)[:100])
    t_bad, _ = login(bad_name)
    ok("非法码注册未建号", not t_bad)

    # ---------- 商家邀请码不可用 ----------
    st, d = call("GET", "/invite/my", None, shop_tok)
    shop_code = (d.get("data") or {}).get("code")
    st, d = call("POST", "/auth/register", {
        "username": f"invm_{int(time.time())}", "password": "test123456", "inviteCode": shop_code
    })
    ok("商家邀请码被拒（仅消费者可邀）", d.get("code") != 200 and "邀请码不可用" in (d.get("message") or ""),
       str(d)[:100])

    # ---------- 鉴权 ----------
    st, d = call("GET", "/invite/my")
    ok("未登录被拒", st == 401 or (d.get("code") in (401, 500) and "登录" in (d.get("message") or "")))


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
