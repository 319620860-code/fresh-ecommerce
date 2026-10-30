#!/usr/bin/env python3
"""商品参数对比 e2e（双侧同源）：2-4 件、差异标记、顺序保持、去重与非法参数拦截。

运行：
    BASE=http://127.0.0.1:3197 python tests/p1_compare_e2e.py
    BASE=http://127.0.0.1:8091 python tests/p1_compare_e2e.py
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


def call(path):
    req = urllib.request.Request(API + path)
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


def main():
    print(f"== target {BASE}")
    st, d = call("/products/compare?ids=1,3")
    data = d.get("data") or {}
    prods = data.get("products") or []
    rows = data.get("rows") or []
    ok("2 件商品可对比", d.get("code") == 200 and len(prods) == 2, str(d)[:120])
    ok("列信息完整（名称/价格/图片/在售）",
       all(k in prods[0] for k in ("id", "name", "mainImage", "price", "onSale")) if prods else False)
    ok("价格格式 ¥xx.xx", all(re.match(r"^¥\d+\.\d{2}$", p.get("price", "")) for p in prods),
       str([p.get("price") for p in prods]))
    labels = {r.get("label"): r for r in rows}
    ok("行集覆盖关键参数",
       {"价格", "产地", "保质期", "温层", "库存", "所属商家"} <= set(labels), str(sorted(labels)))
    ok("价格不同 → 差异行", labels.get("价格", {}).get("diff") is True)
    ok("同温层（1/3 均为生鲜）→ 非差异行", labels.get("温层", {}).get("diff") is False,
       str(labels.get("温层")))
    ok("差异行 values 与列数一致", all(len(r.get("values", [])) == 2 for r in rows))

    st, d = call("/products/compare?ids=6,1")
    prods2 = (d.get("data") or {}).get("products") or []
    ok("列顺序按 ids 顺序", [p.get("id") for p in prods2] == [6, 1], str([p.get("id") for p in prods2]))
    rows2 = (d.get("data") or {}).get("rows") or []
    lv = {r.get("label"): r for r in rows2}
    ok("冷冻 vs 生鲜 → 温层差异", lv.get("温层", {}).get("diff") is True, str(lv.get("温层")))

    st, d = call("/products/compare?ids=1,1")
    ok("重复 id 去重后不足 2 件 → 拒绝", d.get("code") != 200 and "2-4" in (d.get("message") or ""),
       str(d)[:100])
    st, d = call("/products/compare?ids=1,2,3,4,5")
    ok("超过 4 件 → 拒绝", d.get("code") != 200 and "2-4" in (d.get("message") or ""), str(d)[:100])
    st, d = call("/products/compare?ids=")
    ok("空参数 → 拒绝", d.get("code") != 200 and "2-4" in (d.get("message") or ""), str(d)[:100])
    st, d = call("/products/compare?ids=1,abc")
    ok("非数字 id → 拒绝", d.get("code") != 200 and "不合法" in (d.get("message") or ""), str(d)[:100])
    st, d = call("/products/compare?ids=1,99999")
    ok("不存在商品 → 拒绝", d.get("code") != 200 and "不存在" in (d.get("message") or ""), str(d)[:100])
    st, d = call("/products/compare?ids=1")
    ok("少于 2 件 → 拒绝", d.get("code") != 200 and "2-4" in (d.get("message") or ""), str(d)[:100])


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
