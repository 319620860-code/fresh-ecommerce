#!/usr/bin/env python3
"""AI 问答 e2e：真实大模型（source=llm）与规则回退（source=rule）。

运行：
    BASE=http://127.0.0.1:3197 EXPECT_AI_SOURCE=llm python tests/p11_ai_llm_e2e.py
    BASE=http://127.0.0.1:8091 EXPECT_AI_SOURCE=llm python tests/p11_ai_llm_e2e.py
    BASE=http://127.0.0.1:3198 EXPECT_AI_SOURCE=rule python tests/p11_ai_llm_e2e.py
"""
import json
import os
import sys
import time
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081").rstrip("/")
API = BASE + "/api"
EXPECT_SOURCE = os.environ.get("EXPECT_AI_SOURCE", "llm").strip().lower()
PASS = FAIL = 0
FAILURES = []
REFUSAL_KEYS = ["只能协助生鲜", "咨询专门的", "抱歉，您问的是"]


def call(method, path, body=None, token=None):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=40) as r:
            return r.status, json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"code": e.code, "message": raw[:160]}


def ok(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"PASS {name}")
    else:
        FAIL += 1
        FAILURES.append(name)
        print(f"FAIL {name} — {detail}")


def ask(tok, question, **extra):
    body = {"question": question, "entry": "product_detail"}
    body.update(extra)
    start = time.time()
    st, d = call("POST", "/ai/ask", body, tok)
    return d, time.time() - start


def main():
    print(f"== target {BASE} expect_source={EXPECT_SOURCE}")
    st, d = call("POST", "/auth/login", {"username": "user", "password": "123456"})
    tok = (d.get("data") or {}).get("token")
    ok("用户登录", bool(tok))

    st, d = call("POST", "/ai/ask", {"question": "这个怎么保存？"})
    ok("AI 未登录被拒", st == 401 or d.get("code") in (401, 500), str(d)[:100])

    d, cost = ask(tok, "这个怎么保存？", productId=12)
    data = d.get("data") or {}
    answer = data.get("answer") or ""
    ok("AI 问答成功", d.get("code") == 200 and bool(answer), str(d)[:140])
    ok("意图识别 STORAGE", data.get("intent") == "STORAGE", str(data.get("intent")))
    ok("响应带 source 字段", data.get("source") in ("llm", "rule"), str(data.get("source")))
    ok(f"来源符合预期（{EXPECT_SOURCE}）", data.get("source") == EXPECT_SOURCE,
       f"source={data.get('source')}")
    ok("回答无拒绝话术", not any(k in answer for k in REFUSAL_KEYS), answer[:120])
    ok("回答未泄露内部提示词", "平台标准口径" not in answer and "系统提示" not in answer, answer[:120])
    if EXPECT_SOURCE == "llm":
        ok("大模型回答在合理耗时内返回", cost < 20, f"{cost:.1f}s")

    d, _ = ask(tok, "怎么申请退款？")
    refund = (d.get("data") or {}).get("answer") or ""
    ok("退款回答含 7 天口径", "7天" in refund.replace(" ", ""), refund[:120])
    ok("退款回答来源符合预期", (d.get("data") or {}).get("source") == EXPECT_SOURCE,
       str((d.get("data") or {}).get("source")))

    d, _ = ask(tok, "帮我推荐一只股票")
    off = (d.get("data") or {}).get("answer") or ""
    ok("无关问题也有可读回答", bool(off), str(d)[:120])
    ok("无关问题不泄露内部提示词", "平台标准口径" not in off, off[:120])


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
