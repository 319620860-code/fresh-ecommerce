# -*- coding: utf-8 -*-
"""Recon for merchant resource ids on both implementations."""
import json
import requests

BASE = {"JAVA": "http://localhost:8090/api", "NODE": "http://localhost:3162/api"}
M2 = {"JAVA": "rtam2j7975", "NODE": "rtam2n1082"}


def call(base, method, path, token=None, body=None):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    r = requests.request(method, base + path, headers=h,
                         data=json.dumps(body) if body is not None else None, timeout=15)
    try:
        return r.status_code, r.json()
    except Exception:
        return r.status_code, {"raw": r.text[:200]}


def login(base, u, p="123456"):
    s, j = call(base, "POST", "/auth/login", body={"username": u, "password": p})
    return (j.get("data") or {}).get("token") if isinstance(j.get("data"), dict) else None


for side, base in BASE.items():
    print("=" * 20, side)
    shop = login(base, "shop")
    m2 = login(base, M2[side], "rt123456")
    print("tokens shop=%s m2=%s" % (bool(shop), bool(m2)))
    for label, path in [
        ("suppliers", "/merchant/suppliers"),
        ("activities", "/merchant/activities"),
        ("purchases", "/merchant/purchases?size=50"),
        ("sla", "/merchant/sla-alerts"),
        ("notifications", "/merchant/notifications?limit=50"),
        ("reviews", "/merchant/reviews?size=50"),
    ]:
        s, j = call(base, "GET", path, shop)
        d = j.get("data")
        if isinstance(d, dict):
            rows = d.get("records") or d.get("list") or []
        else:
            rows = d or []
        print("[%s] code=%s n=%s" % (label, j.get("code"), len(rows) if isinstance(rows, list) else d))
        if isinstance(rows, list):
            for x in rows[:5]:
                if isinstance(x, dict):
                    keep = {k: x.get(k) for k in ("id", "name", "title", "type", "status", "purchaseNo",
                                                  "orderNo", "content", "read", "unread", "handled",
                                                  "productName", "merchantId") if k in x}
                    print("   ", json.dumps(keep, ensure_ascii=False))
    # m2 sees own empty lists (control)
    for label, path in [("m2-suppliers", "/merchant/suppliers"), ("m2-purchases", "/merchant/purchases?size=5")]:
        s, j = call(base, "GET", path, m2)
        d = j.get("data")
        rows = (d.get("records") if isinstance(d, dict) else d) or []
        print("[%s] code=%s n=%s" % (label, j.get("code"), len(rows) if isinstance(rows, list) else d))
    adm = login(base, "admin")
    for label, path in [("admin-invoices", "/admin/invoices"), ("admin-withdrawals", "/admin/withdrawals")]:
        s, j = call(base, "GET", path, adm)
        rows = j.get("data") or []
        print("[%s] code=%s n=%s" % (label, j.get("code"), len(rows) if isinstance(rows, list) else rows))
        if isinstance(rows, list):
            for x in rows[:4]:
                if isinstance(x, dict):
                    keep = {k: x.get(k) for k in ("id", "orderNo", "status", "amount", "merchantId", "applyNo") if k in x}
                    print("   ", json.dumps(keep, ensure_ascii=False))
