#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 采购供应商选择与待入库单改供应商 端到端回归（stdlib only）。

覆盖：
  PS01 补货建议不再默认沿用过期供应商
  PS02 一键补货：过期/无权/非法供应商被拒绝
  PS03 一键补货：显式选择供应商生效；省略时回落到最近可用供应商
  PS04 待入库单改供应商/单价：PENDING 可改，非 PENDING 拒绝
  PS05 供应商归属校验（不能引用别家供应商）与过期拦截
  PS06 清空供应商后列表显示 null（前端展示「待选供应商」）

依赖环境变量：BASE_URL（默认 http://127.0.0.1:3131，仅验证隔离实例）。
注意：会创建采购单并可能入库，请勿指向演示端口 3000/3100 或持久化实例。
"""
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://127.0.0.1:3131"
PW = "123456"
results = []


def req(method, path, body=None, token=None, params=None):
    url = BASE + path
    if params:
        url += "?" + urllib.parse.urlencode(params)
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            return resp.status, json.loads(resp.read().decode())
    except urllib.error.HTTPError as e:
        try:
            b = json.loads(e.read().decode())
        except Exception:
            b = {"raw": "http %d" % e.code}
        return e.code, b


def check(name, cond, detail=""):
    results.append((name, cond, detail))
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", name, (" :: " + str(detail)) if detail else ""))


def login(username):
    st, d = req("POST", "/api/auth/login", {"username": username, "password": PW})
    tok = (d.get("data") or {}).get("token")
    if not tok:
        raise RuntimeError("login %s failed: %s %s" % (username, st, d))
    return tok


def suppliers(tok):
    st, d = req("GET", "/api/merchant/suppliers", token=tok)
    return d.get("data") or []


def main():
    tok = login("shop")
    tok2 = login("shop2")

    sups = suppliers(tok)
    expired = [s for s in sups if s.get("qualificationStatus") == "EXPIRED"]
    usable = [s for s in sups if s.get("qualificationStatus") != "EXPIRED"]
    check("PS00a 演示供应商含可用项", bool(usable), "usable=%s" % [s.get("name") for s in usable])
    check("PS00b 演示供应商含过期项", bool(expired), "expired=%s" % [s.get("name") for s in expired])
    if not usable or not expired:
        return summary()

    expired_id = expired[0]["id"]
    usable_id = usable[0]["id"]

    # ---------- PS01 补货建议默认供应商 ----------
    st, d = req("GET", "/api/stock-alerts/restock-suggestions", token=tok)
    sugg = d.get("data") or []
    check("PS01a 补货建议接口可用", d.get("code") == 200 and isinstance(sugg, list), "resp=%s" % d.get("message"))
    bad = [s for s in sugg if s.get("supplierId") == expired_id]
    check("PS01b 建议不默认挂过期供应商", not bad, "rows=%s" % [s.get("productName") for s in bad])
    if not sugg:
        print("!! 无补货建议，跳过依赖建议的用例")
        return summary()
    row = next((s for s in sugg if s.get("supplierId")), sugg[0])
    pid = row["productId"]

    # ---------- PS02 非法/过期供应商 ----------
    st, d = req("POST", "/api/stock-alerts/restock-purchase", token=tok,
                body={"productId": pid, "quantity": 5, "supplierId": expired_id})
    check("PS02a 过期供应商生成采购单被拒绝", d.get("code") != 200 and "过期" in (d.get("message") or ""),
          "code=%s msg=%s" % (d.get("code"), d.get("message")))

    st, d = req("POST", "/api/stock-alerts/restock-purchase", token=tok,
                body={"productId": pid, "quantity": 5, "supplierId": 999999})
    check("PS02b 不存在供应商被拒绝", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))

    st, d = req("POST", "/api/stock-alerts/restock-purchase", token=tok,
                body={"productId": pid, "quantity": 5, "supplierId": -1})
    check("PS02c 非法供应商参数被拒绝", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))

    # ---------- PS03 正常生成 ----------
    st, d = req("POST", "/api/stock-alerts/restock-purchase", token=tok,
                body={"productId": pid, "quantity": 5, "supplierId": usable_id})
    po = d.get("data") or {}
    check("PS03a 显式供应商生成成功", d.get("code") == 200 and po.get("supplierId") == usable_id,
          "resp=%s" % d)
    check("PS03b 采购单快照供应商名", po.get("supplier") == usable[0]["name"], "supplier=%s" % po.get("supplier"))
    po_id = po.get("id")

    st, d = req("POST", "/api/stock-alerts/restock-purchase", token=tok,
                body={"productId": pid, "quantity": 3})
    po2 = d.get("data") or {}
    check("PS03c 省略供应商时回落最近可用供应商（非过期）",
          d.get("code") == 200 and po2.get("supplierId") != expired_id,
          "supplierId=%s supplier=%s" % (po2.get("supplierId"), po2.get("supplier")))

    # ---------- PS04 待入库单修改 ----------
    st, d = req("PUT", "/api/merchant/purchases/%s" % po_id, token=tok,
                body={"supplierId": usable_id, "unitPrice": 9.9})
    upd = d.get("data") or {}
    check("PS04a PENDING 可改单价", d.get("code") == 200 and upd.get("unitPrice") == 9.9,
          "resp=%s" % d)

    st, d = req("PUT", "/api/merchant/purchases/%s" % po_id, token=tok,
                body={"supplierId": None})
    check("PS04b 清空供应商后返回 null", d.get("code") == 200 and (d.get("data") or {}).get("supplierId") is None,
          "resp=%s" % d)
    st, d = req("GET", "/api/merchant/purchases", token=tok, params={"status": "PENDING", "page": 1, "size": 100})
    rec = next((x for x in ((d.get("data") or {}).get("records") or []) if x.get("id") == po_id), None)
    check("PS04c 列表回显待选供应商（supplier 为空）", rec is not None and not rec.get("supplier"),
          "row=%s" % rec)

    st, d = req("PUT", "/api/merchant/purchases/%s" % po_id, token=tok,
                body={"unitPrice": 0})
    check("PS04d 非法单价被拒绝", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))

    # ---------- PS05 归属与过期校验 ----------
    st, d = req("PUT", "/api/merchant/purchases/%s" % po_id, token=tok,
                body={"supplierId": expired_id})
    check("PS05a 改成过期供应商被拒绝", d.get("code") != 200 and "过期" in (d.get("message") or ""),
          "code=%s msg=%s" % (d.get("code"), d.get("message")))

    # shop2 若未过审则先由管理员通过（仅为构造「别家供应商」场景）
    admin = login("admin")
    st, d = req("GET", "/api/admin/merchants", token=admin, params={"page": 1, "size": 50})
    m2 = next((m for m in ((d.get("data") or {}).get("records") or []) if m.get("username") == "shop2"), None)
    if m2 and m2.get("auditStatus") == "PENDING":
        req("PUT", "/api/admin/merchants/%s/audit" % m2["id"], token=admin, params={"action": "approve"})
    st, d = req("POST", "/api/merchant/suppliers", token=tok2,
                body={"name": "PS-E2E-别家供应商-%d" % os.getpid(), "contact": "x", "phone": "13800000000"})
    foreign = (d.get("data") or {}) if d.get("code") == 200 else {}
    check("PS05b 另一商家可建供应商（前置）", bool(foreign.get("id")), "resp=%s" % d)
    if foreign.get("id"):
        st, d = req("PUT", "/api/merchant/purchases/%s" % po_id, token=tok,
                    body={"supplierId": foreign["id"]})
        check("PS05c 不能引用别家供应商", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))

    # ---------- PS07 新建采购单（单张 / 批量）同样执行供应商准入 ----------
    st, d = req("POST", "/api/merchant/purchases", token=tok,
                body={"productId": pid, "quantity": 5, "supplierId": expired_id})
    check("PS07a 单张建单：过期供应商被拒绝",
          d.get("code") != 200 and "过期" in (d.get("message") or ""),
          "code=%s msg=%s" % (d.get("code"), d.get("message")))

    st, d = req("POST", "/api/merchant/purchases/batch", token=tok,
                body={"supplierId": expired_id,
                      "items": [{"productId": pid, "quantity": 2, "unitPrice": 3}]})
    check("PS07b 批量建单：过期供应商被拒绝",
          d.get("code") != 200 and "过期" in (d.get("message") or ""),
          "code=%s msg=%s" % (d.get("code"), d.get("message")))

    st, d = req("POST", "/api/merchant/purchases", token=tok,
                body={"productId": pid, "quantity": 2, "supplierId": usable_id, "unitPrice": 3.5})
    created = d.get("data") or {}
    check("PS07c 单张建单：可用供应商成功",
          d.get("code") == 200 and created.get("supplierId") == usable_id,
          "supplierId=%s" % created.get("supplierId"))

    if foreign.get("id"):
        st, d = req("POST", "/api/merchant/purchases", token=tok,
                    body={"productId": pid, "quantity": 2, "supplierId": foreign["id"]})
        check("PS07d 单张建单：别家供应商被拒绝", d.get("code") != 200,
              "code=%s msg=%s" % (d.get("code"), d.get("message")))

    # ---------- PS06 非 PENDING 不可改 ----------
    st, d = req("POST", "/api/merchant/purchases/%s/receive" % po_id, token=tok)
    check("PS06a 入库成功（前置）", d.get("code") == 200, "resp=%s" % d)
    st, d = req("PUT", "/api/merchant/purchases/%s" % po_id, token=tok,
                body={"supplierId": usable_id, "unitPrice": 12})
    check("PS06b 已入库单不可改供应商", d.get("code") != 200 and "待入库" in (d.get("message") or ""),
          "code=%s msg=%s" % (d.get("code"), d.get("message")))

    return summary()


def summary():
    failed = [n for n, c, _ in results if not c]
    print("\n==== merchant_purchase_supplier_verify: %d/%d passed ====" % (len(results) - len(failed), len(results)))
    if failed:
        print("FAILED: %s" % ", ".join(failed))
        sys.exit(1)


if __name__ == "__main__":
    main()
