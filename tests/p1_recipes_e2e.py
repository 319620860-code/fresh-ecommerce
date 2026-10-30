#!/usr/bin/env python3
"""菜谱推荐 e2e（双侧同源）：订单/商品上下文匹配、缺料可加购、AI RECIPE 意图。

运行：
    BASE=http://127.0.0.1:3197 python tests/p1_recipes_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p1_recipes_e2e.py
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
    ono = with_items[0]["orderNo"]

    # 订单上下文
    st, d = call("GET", f"/recipes/recommend?orderNo={ono}&limit=3", None, tok)
    data = d.get("data") or {}
    recipes = data.get("recipes") or []
    ok("订单菜谱可读", d.get("code") == 200 and data.get("source") == "ORDER", str(d)[:100])
    ok("命中菜谱至少 1 道", len(recipes) >= 1, f"{len(recipes)}")
    if recipes:
        r0 = recipes[0]
        ok("菜谱字段完整（名称/时长/难度/步骤/用到/缺料）",
           all(k in r0 for k in ("id", "name", "emoji", "scene", "timeMinutes", "difficulty",
                                 "matched", "missing", "steps")), str(r0)[:120])
        ok("命中菜谱用到了本单食材", len(r0.get("matched") or []) >= 1, str(r0.get("matched")))
        buyable = [m for m in r0.get("missing") or [] if m.get("productId")]
        textonly = [m for m in r0.get("missing") or [] if not m.get("productId")]
        ok("缺料可区分可加购/仅调料", len(buyable) + len(textonly) >= 1,
           f"buyable={len(buyable)} textonly={len(textonly)}")

    # 单商品上下文
    st, d = call("GET", "/recipes/recommend?productId=7&limit=2", None, tok)
    data = d.get("data") or {}
    names = [r.get("name") for r in data.get("recipes") or []]
    ok("按商品匹配（鸡蛋 → 含蛋菜谱）",
       data.get("source") == "PRODUCT" and len(names) >= 1 and
       all(any("蛋" in n or "蛋" in m for m in (r.get("matched") or []))
           for r, n in zip(data.get("recipes") or [], names)),
       str(names))
    ok("limit 生效", len(names) <= 2)

    # 无上下文
    st, d = call("GET", "/recipes/recommend?limit=3", None, tok)
    data = d.get("data") or {}
    ok("无上下文 → ALL 精选", data.get("source") == "ALL" and len(data.get("recipes") or []) == 3,
       str(data.get("source")))
    st, d = call("GET", "/recipes/recommend?limit=99", None, tok)
    ok("limit 上限钳制", len((d.get("data") or {}).get("recipes") or []) <= 6)

    # 越权与参数
    shop = login("shop")
    st, d = call("GET", f"/recipes/recommend?orderNo={ono}", None, shop)
    ok("他人订单被拒", d.get("code") != 200 and "不存在" in (d.get("message") or ""), str(d)[:100])
    st, d = call("GET", "/recipes/recommend?productId=99999", None, tok)
    ok("不存在商品被拒", d.get("code") != 200 and "不存在" in (d.get("message") or ""), str(d)[:100])
    st, d = call("GET", "/recipes/recommend")
    ok("未登录被拒", st == 401 or (d.get("code") in (401, 500) and "登录" in (d.get("message") or "")))

    # AI RECIPE 意图（三件套联动）
    st, d = call("POST", "/ai/ask", {"question": "今晚吃什么", "orderNo": ono}, tok)
    ai = d.get("data") or {}
    ok("AI RECIPE 意图（带订单）", ai.get("intent") == "RECIPE", str(ai)[:100])
    ok("AI 推荐回答含推荐菜名", "推荐" in (ai.get("answer") or "") and
       (recipes[0]["name"] in (ai.get("answer") or "") if recipes else True), (ai.get("answer") or "")[:80])
    st, d = call("POST", "/ai/ask", {"question": "番茄炒蛋怎么做"}, tok)
    ai = d.get("data") or {}
    ok("AI 指定菜名 → 给分步做法",
       ai.get("intent") == "RECIPE" and "做法" in (ai.get("answer") or "") and
       "西红柿" in (ai.get("answer") or ""), (ai.get("answer") or "")[:80])
    st, d = call("POST", "/ai/ask", {"question": "晚饭吃点啥"}, tok)
    ai = d.get("data") or {}
    ok("AI RECIPE 无上下文兜底", ai.get("intent") == "RECIPE" and "推荐" in (ai.get("answer") or ""),
       (ai.get("answer") or "")[:60])


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
