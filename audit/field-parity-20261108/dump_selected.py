#!/usr/bin/env python3
# -*- coding: utf-8 -*-
import json
from decimal import Decimal
from pathlib import Path

OUT = Path(__file__).parent / "out" / "raw"


def load(name):
    j = json.loads((OUT / f"{name}.java.json").read_text(encoding="utf-8"), parse_float=Decimal, parse_int=int)
    m = json.loads((OUT / f"{name}.mock.json").read_text(encoding="utf-8"), parse_float=Decimal, parse_int=int)
    return j.get("data"), m.get("data")


def first(x):
    if isinstance(x, dict):
        for k in ("records", "list", "items", "rows"):
            if isinstance(x.get(k), list):
                return x[k]
        return [x]
    return x if isinstance(x, list) else [x]


def shape(obj, prefix="", depth=0):
    out = {}
    if depth > 4:
        return out
    if isinstance(obj, dict):
        for k, v in obj.items():
            p = prefix + "." + k if prefix else k
            if isinstance(v, dict):
                out[p] = "object"
                out.update(shape(v, p, depth + 1))
            elif isinstance(v, list):
                out[p] = "array"
                if v:
                    out.update(shape(v[0], p + "[]", depth + 1))
            else:
                out[p] = type(v).__name__
    return out


for name in [
    "api_orders", "api_orders_x", "api_cart", "api_aftersale_my",
    "api_member_info", "api_member_points_ledger", "api_coupons_my",
    "api_notifications", "api_merchant_orders", "api_merchant_orders_x",
    "api_merchant_funds", "api_merchant_funds_settlements", "api_merchant_funds_withdrawals",
    "api_admin_withdrawals", "api_admin_coupons", "api_admin_products",
    "api_merchant_products", "api_reviews_product_x", "api_merchant_reviews",
]:
    try:
        j, m = load(name)
    except Exception as e:
        print("SKIP", name, e)
        continue
    jl = len(j) if isinstance(j, list) else 1
    ml = len(m) if isinstance(m, list) else 1
    print(f"\n===== {name}  J={jl} M={ml} =====")
    ja = first(j)
    ma = first(m)
    jf = ja[0] if ja else {}
    mf = ma[0] if ma else {}
    js = shape(jf)
    ms = shape(mf)
    for k in sorted(set(js) | set(ms)):
        jv = jf
        mv = mf
        for part in k.replace("[]", "").split("."):
            jv = jv.get(part) if isinstance(jv, dict) else None
            mv = mv.get(part) if isinstance(mv, dict) else None
        if js.get(k) != ms.get(k) or str(jv)[:40] != str(mv)[:40]:
            print(f"  {k:<38} J={str(jv)[:60]:<60} M={str(mv)[:60]}")
