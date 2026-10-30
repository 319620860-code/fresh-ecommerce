#!/usr/bin/env python3
"""损耗顾问简报 e2e（商家侧，双侧同源）：聚合口径、数量一致、金额不自相矛盾、角色隔离。

运行：
    BASE=http://127.0.0.1:3197 python tests/p4_loss_advisor_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p4_loss_advisor_e2e.py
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
    shop = login("shop")
    ok("商家登录", bool(shop))
    if not shop:
        return

    st, d = call("GET", "/merchant/loss-advisor/brief", None, shop)
    brief = d.get("data") or {}
    totals = brief.get("totals") or {}
    ok("简报可读", d.get("code") == 200, str(d)[:120])
    ok("汇总字段完整",
       all(k in totals for k in ("riskProducts", "stockAtRisk", "valueAtRisk", "expectedRecovery", "expectedLossWithPlan")),
       str(totals))
    ok("摘要文案非空", bool(brief.get("summary")) and "风险" in (brief.get("summary") or ""), brief.get("summary", "")[:50])

    st2, d2 = call("GET", "/merchant/pricing/suggestions", None, shop)
    sugs = d2.get("data") or []
    risk = [v for v in sugs if v.get("urgency") and v.get("urgency") != "NONE"]
    ok("风险商品数与定价建议口径一致", totals.get("riskProducts") == len(risk),
       f"{totals.get('riskProducts')} vs {len(risk)}")

    vat = float(totals.get("valueAtRisk") or 0)
    rec = float(totals.get("expectedRecovery") or 0)
    residual = float(totals.get("expectedLossWithPlan") or 0)
    ok("预计回收不超过在险货值", rec <= vat + 0.01, f"{rec} vs {vat}")
    ok("残留风险 = 货值 − 回收（±0.02）", abs((vat - rec) - residual) <= 0.02,
       f"{vat}-{rec}={vat-rec} vs {residual}")
    ok("金额非负", vat >= 0 and rec >= 0 and residual >= 0)

    actions = brief.get("actions") or []
    ok("优先动作不超过 5 条", len(actions) <= 5)
    if risk:
        ok("有风险时给出优先动作", len(actions) >= 1)
        a0 = actions[0]
        ok("动作字段完整",
           all(k in a0 for k in ("productId", "productName", "daysToExpiry", "stock", "suggestRate", "suggestPrice", "urgency")),
           str(a0)[:120])
        ok("优先动作与最紧急商品一致",
           a0.get("productName") == risk[0].get("productName"),
           f"{a0.get('productName')} vs {risk[0].get('productName')}")
        ok("建议折扣在 0.5~1.0", 0.5 <= float(a0.get("suggestRate") or 0) <= 1.0, str(a0.get("suggestRate")))
    ok("提示语可读", isinstance(brief.get("tips"), list), str(brief.get("tips"))[:80])

    user = login("user")
    st, d3 = call("GET", "/merchant/loss-advisor/brief", None, user)
    ok("消费者访问被拒", d3.get("code") != 200, str(d3)[:100])
    st, d4 = call("GET", "/merchant/loss-advisor/brief")
    ok("未登录被拒", st == 401 or (d4.get("code") in (401, 500) and "登录" in (d4.get("message") or "")),
       f"st={st} {d4.get('message')}")


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
