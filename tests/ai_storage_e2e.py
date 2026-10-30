#!/usr/bin/env python3
"""新功能端到端验收：订单「保鲜与食用建议」+ 站内 AI 问答（规则引擎）。

覆盖两侧同源实现（Java :8091 / Node 镜像 :3197）：
  - 登录态与越权：未登录拒绝、他人订单按「订单不存在」处理
  - 保鲜建议：条目数、先吃顺序单调、字段完整、eatFirst 与排序一致
  - AI 问答：意图分派（REFUND/STORAGE/DELIVERY/PROMO/PRODUCT/FALLBACK）、
    上下文回显（entry/productId/orderNo/sessionId/questionId）、空问题与超长问题拦截

运行：
    BASE=http://127.0.0.1:3197 python tests/ai_storage_e2e.py    # Node 镜像
    BASE=http://127.0.0.1:8091 python tests/ai_storage_e2e.py    # Java 后端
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


def login(username, password="123456"):
    st, d = call("POST", "/auth/login", {"username": username, "password": password})
    return (d.get("data") or {}).get("token"), d


def pick_order(token):
    st, d = call("GET", "/orders?size=20", None, token)
    data = d.get("data") or {}
    recs = data.get("records") or data.get("list") or []
    for o in recs:
        if o.get("items"):
            return o
    return recs[0] if recs else None


def ask(token, **kw):
    body = {k: v for k, v in kw.items() if v is not None}
    st, d = call("POST", "/ai/ask", body, token)
    return (d.get("data") or {}), d


def run():
    print(f"== target {BASE}")
    user_tok, _ = login("user")
    ok("用户登录", bool(user_tok))
    shop_tok, _ = login("shop")
    ok("商家登录", bool(shop_tok))
    if not user_tok:
        return

    # ---------- 保鲜建议 ----------
    order = pick_order(user_tok)
    ok("取到带商品的订单", bool(order and order.get("items")))
    if not order:
        return
    order_no = order["orderNo"]

    st, d = call("GET", f"/orders/{order_no}/storage-advice", None, user_tok)
    data = d.get("data") or {}
    items = data.get("items") or []
    ok("本人订单可取保鲜建议", d.get("code") == 200, str(d)[:120])
    ok("条目数与订单商品数一致", len(items) == len(order["items"]),
       f"{len(items)} vs {len(order['items'])}")
    ok("eatOrder 为 1..n 连续", [i.get("eatOrder") for i in items] == list(range(1, len(items) + 1)),
       str([i.get("eatOrder") for i in items]))
    keys = [i.get("shelfLifeDays", 0) * 10 + {"FROZEN": 0, "COLD": 1}.get(i.get("freshnessLevel"), 2)
            for i in items]
    ok("先吃顺序按保质期单调不减", keys == sorted(keys), str(keys))
    ok("字段完整（品类/保质期/温层/提示）",
       all(i.get("categoryName") and i.get("shelfLifeDays") and i.get("freshnessLevel")
           and i.get("storageTip") for i in items))
    ok("eatFirst 与排序首个一致", data.get("eatFirst") == (items[0].get("productName") if items else None))

    st, d = call("GET", "/orders/NO_SUCH_ORDER/storage-advice", None, user_tok)
    ok("不存在订单被拒", d.get("code") != 200 and "不存在" in (d.get("message") or ""), str(d)[:100])

    st, d = call("GET", f"/orders/{order_no}/storage-advice", None, shop_tok)
    ok("他人订单被拒（越权）", d.get("code") != 200 and "不存在" in (d.get("message") or ""), str(d)[:100])

    st, d = call("GET", f"/orders/{order_no}/storage-advice")
    ok("未登录被拒", st == 401 or (d.get("code") in (401, 500) and "登录" in (d.get("message") or "")),
       f"st={st} {d.get('message')}")

    # ---------- AI 问答 ----------
    d, raw = ask(user_tok, question="怎么退款")
    ok("REFUND 意图", d.get("intent") == "REFUND", str(d)[:100])
    ok("REFUND 回答含 7 天", "7天" in (d.get("answer") or "").replace(" ", ""))
    ok("REFUND 带建议追问", len(d.get("suggestions") or []) >= 2)

    d, raw = ask(user_tok, question="草莓能放几天", productId=3, entry="product_detail")
    ok("STORAGE 意图（带商品）", d.get("intent") == "STORAGE", str(d)[:100])
    ok("STORAGE 商品回答含保质期", "保质期" in (d.get("answer") or ""))
    ok("上下文回显 entry/productId", (d.get("context") or {}).get("entry") == "product_detail"
       and (d.get("context") or {}).get("productId") == 3)

    d, raw = ask(user_tok, question="订单里的东西先吃哪个", orderNo=order_no, entry="order_detail")
    ok("STORAGE 订单上下文回答", d.get("intent") == "STORAGE" and "建议先吃" in (d.get("answer") or ""),
       (d.get("answer") or "")[:60])
    ok("订单上下文回显", (d.get("context") or {}).get("orderNo") == order_no)

    d, raw = ask(user_tok, question="多久能送到")
    ok("DELIVERY 意图", d.get("intent") == "DELIVERY", str(d)[:80])

    d, raw = ask(user_tok, question="有什么优惠活动")
    ok("PROMO 意图", d.get("intent") == "PROMO", str(d)[:80])

    d, raw = ask(user_tok, question="这个多少钱", productId=3)
    ok("PRODUCT 意图（带上商品）", d.get("intent") == "PRODUCT" and "现价" in (d.get("answer") or ""),
       (d.get("answer") or "")[:60])

    d, raw = ask(user_tok, question="你好")
    ok("FALLBACK 意图", d.get("intent") == "FALLBACK" and len(d.get("suggestions") or []) >= 2)

    d, raw = ask(user_tok, question="怎么退款", sessionId="s-fixed-001", questionId="q-fixed-001")
    ok("sessionId/questionId 透传", d.get("sessionId") == "s-fixed-001" and d.get("questionId") == "q-fixed-001",
       f"{d.get('sessionId')}/{d.get('questionId')}")
    d, raw = ask(user_tok, question="你好")
    ok("缺省生成 sessionId/questionId", bool(d.get("sessionId")) and bool(d.get("questionId")))

    d, raw = ask(user_tok, question="   ")
    ok("空问题被拒", raw.get("code") != 200 and "输入你的问题" in (raw.get("message") or ""), str(raw)[:100])

    d, raw = ask(user_tok, question="长" * 201)
    ok("超长问题被拒", raw.get("code") != 200 and "200" in (raw.get("message") or ""), str(raw)[:100])

    d, raw = ask(user_tok, question="其他订单先吃哪个", orderNo="NO_SUCH_ORDER")
    ok("他人/不存在订单不泄露", "NO_SUCH_ORDER" not in (d.get("answer") or ""), (d.get("answer") or "")[:60])

    st, raw = call("POST", "/ai/ask", {"question": "你好"})
    ok("AI 未登录被拒", st == 401 or (raw.get("code") in (401, 500) and "登录" in (raw.get("message") or "")),
       f"st={st} {raw.get('message')}")


if __name__ == "__main__":
    run()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
