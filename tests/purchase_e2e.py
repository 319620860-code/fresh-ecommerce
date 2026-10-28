#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 采购模块增强 端到端回归脚本（stdlib only）。
覆盖 P0 批次：
  T210 作废状态机（PENDING→CANCELLED，非 PENDING 拒绝）
  T211 采购退货（部分退货/超量拒绝/库存联动扣减）
  T212 单价校验（0 / 负数拒绝，正常值通过）
  T213 供应商档案关联（supplierId 快照名称）
  T214 入库 CAS 防重（重复入库拒绝）
依赖环境变量：BASE_URL（默认 http://127.0.0.1:8081）。
"""
import urllib.request, urllib.error, urllib.parse, json, sys, os

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://127.0.0.1:8081"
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

def get_token(username):
    st, d = req("POST", "/api/auth/login", {"username": username, "password": PW})
    if st != 200:
        raise RuntimeError("login %s failed: %s %s" % (username, st, d))
    data = d.get("data") or {}
    tok = data.get("token")
    if not tok:
        raise RuntimeError("no token in login resp: %s" % d)
    return tok

def check(name, cond, detail=""):
    results.append((name, cond, detail))
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", name, (" :: " + str(detail)) if detail else ""))

def pick_product(tok):
    st, d = req("GET", "/api/merchant/products", token=tok, params={"page": 1, "size": 5})
    recs = (d.get("data") or {}).get("records") or []
    if not recs:
        raise RuntimeError("shop has no products: %s" % d)
    return recs[0]

def get_stock(tok, product_id):
    st, d = req("GET", "/api/merchant/products", token=tok, params={"page": 1, "size": 100})
    for r in (d.get("data") or {}).get("records") or []:
        if r.get("id") == product_id:
            return r.get("stock")
    return None

def main():
    tok = get_token("shop")
    p = pick_product(tok)
    pid = p["id"]
    print("target product: id=%s name=%s stock=%s" % (pid, p.get("name"), p.get("stock")))

    # ---------- T212 单价校验 ----------
    st, d = req("POST", "/api/merchant/purchases", token=tok,
                body={"productId": pid, "quantity": 5, "unitPrice": 0})
    check("T212a 单价=0 返回业务错误", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))

    st, d = req("POST", "/api/merchant/purchases", token=tok,
                body={"productId": pid, "quantity": 5, "unitPrice": -3.5})
    check("T212b 单价为负被拒绝", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))

    # ---------- T213 供应商关联 ----------
    st, d = req("POST", "/api/merchant/suppliers", token=tok,
                body={"name": "E2E测试供应商-%d" % os.getpid(), "contact": "测试员", "phone": "13800000000"})
    sup = (d.get("data") or {}) if d.get("code") == 200 else None
    check("T213a 创建供应商成功", sup is not None and sup.get("id"), "resp=%s" % d)

    # ---------- 建单（带供应商 + 合法单价） ----------
    st, d = req("POST", "/api/merchant/purchases", token=tok,
                body={"productId": pid, "quantity": 10, "supplierId": sup.get("id") if sup else None,
                      "unitPrice": 12.5, "remark": "e2e"})
    po = (d.get("data") or {}) if d.get("code") == 200 else {}
    check("T213b 建单成功且快照供应商名", po.get("supplier") == (sup or {}).get("name"),
          "supplier=%s" % po.get("supplier"))
    po_id = po.get("id")
    check("T212c 合法单价建单通过", bool(po_id), "resp=%s" % d)

    # ---------- T210 作废状态机 ----------
    st, d = req("POST", "/api/merchant/purchases/%s/cancel" % po_id, token=tok)
    check("T210a 待入库单可作废", d.get("code") == 200 and (d.get("data") or {}).get("status") == "CANCELLED",
          "resp=%s" % d)
    st, d = req("POST", "/api/merchant/purchases/%s/cancel" % po_id, token=tok)
    check("T210b 作废后不可再作废", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))
    st, d = req("POST", "/api/merchant/purchases/%s/receive" % po_id, token=tok)
    check("T210c 作废单不可入库", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))

    # ---------- 入库 + 退货 ----------
    st, d = req("POST", "/api/merchant/purchases", token=tok,
                body={"productId": pid, "quantity": 10, "supplierId": sup.get("id") if sup else None,
                      "unitPrice": 12.5, "remark": "e2e-receive"})
    po2 = (d.get("data") or {}) if d.get("code") == 200 else {}
    po2_id = po2.get("id")
    stock_before = get_stock(tok, pid)

    st, d = req("POST", "/api/merchant/purchases/%s/receive" % po2_id, token=tok)
    check("T214a 入库成功", d.get("code") == 200 and (d.get("data") or {}).get("status") == "STOCKED",
          "resp=%s" % d)
    stock_after = get_stock(tok, pid)
    check("T214b 入库后库存 +10", stock_after == (stock_before or 0) + 10,
          "before=%s after=%s" % (stock_before, stock_after))

    st, d = req("POST", "/api/merchant/purchases/%s/receive" % po2_id, token=tok)
    check("T214c 重复入库被 CAS 拒绝", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))

    # T211 退货
    st, d = req("POST", "/api/merchant/purchases/%s/return" % po2_id, token=tok,
                body={"quantity": 4, "reason": "e2e部分退货"})
    check("T211a 部分退货成功", d.get("code") == 200 and (d.get("data") or {}).get("returnedQty") == 4,
          "resp=%s" % d)
    stock_ret = get_stock(tok, pid)
    check("T211b 退货后库存 -4", stock_ret == (stock_after or 0) - 4,
          "after_receive=%s after_return=%s" % (stock_after, stock_ret))

    st, d = req("POST", "/api/merchant/purchases/%s/return" % po2_id, token=tok,
                body={"quantity": 7, "reason": "e2e超量退货"})
    check("T211c 超量退货被拒绝", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))

    st, d = req("POST", "/api/merchant/purchases/%s/return" % po2_id, token=tok,
                body={"quantity": 6, "reason": "e2e退完"})
    check("T211d 退满剩余量成功", d.get("code") == 200 and (d.get("data") or {}).get("returnedQty") == 10,
          "resp=%s" % d)
    stock_ret2 = get_stock(tok, pid)
    check("T211e 退满后库存回到入库前", stock_ret2 == stock_before,
          "before=%s final=%s" % (stock_before, stock_ret2))

    st, d = req("POST", "/api/merchant/purchases/%s/return" % po2_id, token=tok,
                body={"quantity": 1})
    check("T211f 无可退数量时再退被拒绝", d.get("code") != 200, "code=%s msg=%s" % (d.get("code"), d.get("message")))

    # ---------- 汇总 ----------
    failed = [n for n, c, _ in results if not c]
    print("\n==== purchase_e2e: %d/%d passed ====" % (len(results) - len(failed), len(results)))
    if failed:
        print("FAILED: %s" % ", ".join(failed))
        sys.exit(1)

if __name__ == "__main__":
    main()
