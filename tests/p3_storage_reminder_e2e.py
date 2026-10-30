#!/usr/bin/env python3
"""保鲜提醒（创新点）e2e：主动站内信 + 菜谱联动 + 按订单幂等。

运行：
    BASE=http://127.0.0.1:3197 python tests/p3_storage_reminder_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p3_storage_reminder_e2e.py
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
    st, d = call("GET", "/orders?size=20", None, tok)
    recs = (d.get("data") or {}).get("records") or (d.get("data") or {}).get("list") or []
    with_items = [o for o in recs if o.get("items")]
    ok("取到带商品的订单", len(with_items) > 0)
    if not with_items:
        return
    # 可重复执行：优先选「还没发过保鲜提醒」的订单，全部发过则只验证幂等分支
    st, dn = call("GET", "/notifications?limit=100", None, tok)
    sent = {(n.get("bizNo") or "") for n in (dn.get("data") or [])}
    fresh = [o for o in with_items if f"STORAGE_REMINDER:{o['orderNo']}" not in sent]
    ono = (fresh or with_items)[0]["orderNo"]
    first_expected = bool(fresh)

    st, d = call("POST", f"/orders/{ono}/storage-reminder", {}, tok)
    data = d.get("data") or {}
    ok("首次提醒可发送", d.get("code") == 200 and "保鲜提醒" in (data.get("title") or ""), str(d)[:120])
    ok("提醒含先吃商品名", bool(data.get("productName")))
    ok("提醒联动菜谱（可能为空但不报错）", "recipeName" in data, str(data)[:120])
    ok("提醒内容带订单号", ono in (data.get("content") or ""))
    if first_expected:
        ok("首次 created=true", data.get("created") is True and data.get("duplicate") is False, str(data)[:120])
    else:
        ok("首次 created=true", data.get("created") is False and data.get("duplicate") is True,
           "SKIP: 该订单已提醒过（实例多次执行）")

    st, d2 = call("POST", f"/orders/{ono}/storage-reminder", {}, tok)
    d2d = d2.get("data") or {}
    ok("重复提醒幂等（created=false, duplicate=true）",
       d2.get("code") == 200 and d2d.get("created") is False and d2d.get("duplicate") is True, str(d2)[:120])

    st, d3 = call("GET", "/notifications?limit=20", None, tok)
    titles = [n.get("title") for n in (d3.get("data") or [])]
    ok("站内信中出现保鲜提醒", any("保鲜提醒" in (t or "") for t in titles), "|".join(titles[:5]))

    shop = login("shop")
    st, d4 = call("POST", f"/orders/{ono}/storage-reminder", {}, shop)
    ok("他人订单被拒", d4.get("code") != 200 and "不存在" in (d4.get("message") or ""), str(d4)[:100])
    st, d5 = call("POST", "/orders/NO_SUCH/storage-reminder", {}, tok)
    ok("不存在订单被拒", d5.get("code") != 200 and "不存在" in (d5.get("message") or ""), str(d5)[:100])
    st, d6 = call("POST", f"/orders/{ono}/storage-reminder", {})
    ok("未登录被拒", st == 401 or (d6.get("code") in (401, 500) and "登录" in (d6.get("message") or "")))


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
