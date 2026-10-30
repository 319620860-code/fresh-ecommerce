#!/usr/bin/env python3
"""签到 / 电子会员卡 / 扫码购 e2e（双侧同源，可重复执行）。

运行：
    BASE=http://127.0.0.1:3197 python tests/p2_member_scan_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p2_member_scan_e2e.py
"""
import json
import os
import re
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


def luhn_check_digit(base):
    s = 0
    dbl = True
    for ch in reversed(base):
        d = int(ch)
        if dbl:
            d *= 2
            if d > 9:
                d -= 9
        s += d
        dbl = not dbl
    return str((10 - s % 10) % 10)


def make_code(pid):
    base = "69" + str(pid % 100000000).zfill(8)
    return base + luhn_check_digit(base)


def luhn_valid(digits):
    s = 0
    dbl = False
    for ch in reversed(digits):
        d = int(ch)
        if dbl:
            d *= 2
            if d > 9:
                d -= 9
        s += d
        dbl = not dbl
    return s % 10 == 0


def main():
    print(f"== target {BASE}")
    st, d = call("POST", "/auth/login", {"username": "user", "password": "123456"})
    tok = (d.get("data") or {}).get("token")
    ok("登录", bool(tok))
    if not tok:
        return

    # ---------- 签到 ----------
    st, d = call("GET", "/member/checkin", None, tok)
    st_data = d.get("data") or {}
    ok("签到状态可读", d.get("code") == 200 and "checkedToday" in st_data, str(d)[:100])
    points_before = st_data.get("points", 0)
    st, d = call("POST", "/member/checkin", {}, tok)
    if st_data.get("checkedToday"):
        ok("今日已签到 → 重复签到被拒",
           d.get("code") != 200 and "签过" in (d.get("message") or ""), str(d)[:100])
    else:
        data = d.get("data") or {}
        ok("首次签到成功 +5", d.get("code") == 200 and data.get("awarded") == 5, str(d)[:120])
        ok("连签天数 ≥1", (data.get("streak") or 0) >= 1, str(data.get("streak")))
        ok("积分随之增加", (data.get("points") or 0) == points_before + 5,
           f"{points_before}->{data.get('points')}")
        st, d2 = call("POST", "/member/checkin", {}, tok)
        ok("重复签到被拒", d2.get("code") != 200 and "签过" in (d2.get("message") or ""), str(d2)[:100])
    st, d = call("GET", "/member/checkin", None, tok)
    ok("签到后状态为已签", (d.get("data") or {}).get("checkedToday") is True)

    # ---------- 电子会员卡 ----------
    st, d = call("GET", "/member/card", None, tok)
    card = d.get("data") or {}
    ok("会员卡可读", d.get("code") == 200, str(d)[:100])
    no = str(card.get("memberNo") or "")
    ok("会员号为 11 位 69 开头", bool(re.match(r"^69\d{9}$", no)), no)
    ok("会员号通过 Luhn 校验", luhn_valid(no) if no else False, no)
    ok("既有等级与权益字段", all(k in card for k in ("levelName", "discountRate", "pointsRate", "validUntil")),
       str(card)[:120])
    st, d = call("GET", "/member/card", None, tok)
    ok("会员号稳定（二次一致）", (d.get("data") or {}).get("memberNo") == no)

    # ---------- 扫码购 ----------
    code = make_code(3)
    st, d = call("GET", f"/products/scan?code={code}")
    p = d.get("data") or {}
    ok("有效条码可查商品", d.get("code") == 200 and p.get("id") == 3, str(d)[:120])
    ok("扫码结果字段完整", all(k in p for k in ("name", "mainImage", "price", "stock", "barcode")))
    bad = code[:-1] + str((int(code[-1]) + 1) % 10)
    st, d = call("GET", f"/products/scan?code={bad}")
    ok("校验位错误 → 条码无效", d.get("code") != 200 and "条码无效" in (d.get("message") or ""), str(d)[:100])
    st, d = call("GET", f"/products/scan?code={make_code(999)}")
    ok("未收录商品 → 未找到", d.get("code") != 200 and "未找到" in (d.get("message") or ""), str(d)[:100])
    st, d = call("GET", "/products/scan?code=")
    ok("空条码 → 条码无效", d.get("code") != 200 and "条码无效" in (d.get("message") or ""), str(d)[:100])

    # ---------- 鉴权 ----------
    for path, name in (("/member/checkin", "签到状态"), ("/member/card", "会员卡")):
        st, d = call("GET", path)
        ok(f"{name}未登录被拒", st == 401 or (d.get("code") in (401, 500) and "登录" in (d.get("message") or "")))
    st, d = call("POST", "/member/checkin", {})
    ok("签到提交未登录被拒", st == 401 or (d.get("code") in (401, 500) and "登录" in (d.get("message") or "")))


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
