#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""GET 接口逐字段核对：Java(8090) vs Mock(3000)，只读。"""
import json
import re
import sys
import time
from collections import defaultdict
from decimal import Decimal
from pathlib import Path
from urllib.parse import urlencode, quote

import requests

HERE = Path(__file__).parent
ROUTES = json.loads((HERE / "routes.json").read_text(encoding="utf-8"))
JAVA = "http://127.0.0.1:8090"
MOCK = "http://127.0.0.1:3000"
OUT = HERE / "out"
OUT.mkdir(exist_ok=True)

SIDES = {"java": JAVA, "mock": MOCK}
ROLE_USER = {"java": None, "mock": None}
TOKENS = {"java": {}, "mock": {}}

MONEY_RE = re.compile(r"(amount|price|fee|freight|pay|refund|balance|settled|commission|discount|subtotal|total|saving|threshold|cap|cost|money|income|withdraw|recharge|deduct|compensat)", re.I)
TIME_RE = re.compile(r"(time|date|created|updated|expire|deadline|start|end|window|claimed|used|ship|paytime|at)$", re.I)
ENUM_RE = re.compile(r"(status|type|mode|level|scope|channel|role|source|reason|state|flag|kind|stage)", re.I)
TIME_PATTERNS = [
    ("iso_t", re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}")),
    ("space", re.compile(r"^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}")),
    ("date", re.compile(r"^\d{4}-\d{2}-\d{2}$")),
    ("epoch_ms", re.compile(r"^\d{12,13}$")),
]


def login(side, username):
    r = requests.post(SIDES[side] + "/api/auth/login", json={"username": username, "password": "123456"}, timeout=10)
    obj = r.json()
    if obj.get("code") != 200:
        raise RuntimeError(f"{side} login {username}: {obj}")
    return obj["data"]["token"], obj["data"]["user"]


def init_tokens():
    for side in SIDES:
        for u in ("user", "shop", "admin", "rider01"):
            try:
                t, _ = login(side, u)
                TOKENS[side][u] = t
            except Exception as e:
                print("login fail", side, u, e)
        print(side, "tokens", list(TOKENS[side]))


def req(side, method, path, role="user", params=None, body=None):
    headers = {}
    tok = TOKENS[side].get(role)
    if tok:
        headers["Authorization"] = "Bearer " + tok
    url = SIDES[side] + path
    try:
        r = requests.request(method, url, headers=headers, params=params, json=body, timeout=15)
        txt = r.text
        try:
            obj = json.loads(txt, parse_float=Decimal, parse_int=int)
        except Exception:
            obj = {"_raw": txt[:2000]}
        return {"status": r.status_code, "obj": obj, "text": txt[:20000]}
    except Exception as e:
        return {"status": -1, "obj": {"_error": str(e)}, "text": ""}


def data_of(resp):
    o = resp.get("obj") or {}
    if isinstance(o, dict) and "code" in o:
        return o.get("data")
    return o


def get_list(side, path, role, params=None):
    r = req(side, "GET", path, role, params or {"page": 1, "size": 10})
    d = data_of(r)
    if isinstance(d, dict):
        for k in ("records", "list", "items", "rows", "content"):
            if isinstance(d.get(k), list):
                return d[k]
    if isinstance(d, list):
        return d
    return []


CACHE = {}


def discover(side, kind):
    key = (side, kind)
    if key in CACHE:
        return CACHE[key]
    val = None
    try:
        if kind == "orderNo":
            role = "user"
            lst = get_list(side, "/api/orders", role)
            if not lst:
                lst = get_list(side, "/api/merchant/orders", "shop")
            if lst:
                val = lst[0].get("orderNo")
        elif kind == "groupNo":
            lst = get_list(side, "/api/orders", "user")
            if lst:
                val = lst[0].get("groupNo") or lst[0].get("orderNo")
        elif kind == "payNo":
            no = discover(side, "orderNo")
            if no:
                d = data_of(req(side, "GET", "/api/orders/" + quote(str(no)), "user"))
                if isinstance(d, dict):
                    for k in ("payNo", "paymentNo", "payment", "pay"):
                        v = d.get(k)
                        if isinstance(v, dict):
                            v = v.get("payNo") or v.get("paymentNo")
                        if isinstance(v, str) and v:
                            val = v
                            break
        elif kind == "orderItemId":
            no = discover(side, "orderNo")
            if no:
                d = data_of(req(side, "GET", "/api/orders/" + quote(str(no)), "user"))
                if isinstance(d, dict):
                    items = d.get("items") or d.get("orderItems") or []
                    if items:
                        val = items[0].get("id")
        elif kind == "productId":
            lst = get_list(side, "/api/products", "user")
            if lst:
                val = lst[0].get("id")
        elif kind == "merchantOrderNo":
            lst = get_list(side, "/api/merchant/orders", "shop")
            if lst:
                val = lst[0].get("orderNo")
        elif kind == "merchantProductId":
            lst = get_list(side, "/api/merchant/products", "shop")
            if lst:
                val = lst[0].get("id")
        elif kind == "seckillId":
            d = data_of(req(side, "GET", "/api/seckills", "user"))
            lst = d if isinstance(d, list) else (d or {}).get("records") or (d or {}).get("list") or []
            if lst:
                val = lst[0].get("id")
        elif kind == "presaleId":
            d = data_of(req(side, "GET", "/api/presales", "user"))
            lst = d if isinstance(d, list) else (d or {}).get("records") or (d or {}).get("list") or []
            if lst:
                val = lst[0].get("id")
        elif kind == "blindBoxId":
            d = data_of(req(side, "GET", "/api/blind-boxes", "user"))
            lst = d if isinstance(d, list) else (d or {}).get("records") or (d or {}).get("list") or []
            if lst:
                val = lst[0].get("id")
        elif kind == "withdrawalId":
            lst = get_list(side, "/api/admin/withdrawals", "admin")
            if lst:
                val = lst[0].get("id")
        elif kind == "batchId":
            lst = get_list(side, "/api/admin/competitor/batches", "admin")
            if lst:
                val = lst[0].get("id") or lst[0].get("batchId")
        elif kind == "invoiceOrderNo":
            val = discover(side, "orderNo")
        elif kind == "reviewProductId":
            val = discover(side, "productId")
    except Exception as e:
        print("discover fail", side, kind, e)
        val = None
    CACHE[key] = val
    return val


def path_kind(path):
    p = path
    if "/api/orders/group/" in p:
        return "groupNo"
    if p.startswith("/api/orders/") or p == "/api/orders/:x":
        return "orderNo"
    if p.startswith("/api/payments/") and p != "/api/payments/channels":
        return "payNo"
    if "/api/reviews/order-item/" in p:
        return "orderItemId"
    if "/api/reviews/product/" in p:
        return "reviewProductId"
    if p.startswith("/api/products/"):
        return "productId"
    if p.startswith("/api/seckills/"):
        return "seckillId"
    if p.startswith("/api/presales/"):
        return "presaleId"
    if p.startswith("/api/blind-boxes/"):
        return "blindBoxId"
    if "/api/merchant/orders/" in p:
        return "merchantOrderNo"
    if "/api/merchant/products/" in p:
        return "merchantProductId"
    if "/api/merchant/purchases/" in p:
        return "orderNo"
    if "/api/merchant/specs/" in p:
        return "merchantProductId"
    if "/api/admin/withdrawals/" in p:
        return "withdrawalId"
    if "/api/admin/competitor/batches/" in p:
        return "batchId"
    if "/api/admin/merchants/" in p:
        return "merchantId=1"
    if "/api/admin/products/" in p:
        return "productId"
    if "/api/delivery/" in p or "/api/invoices/order/" in p:
        return "orderNo"
    if "/api/public/shops/" in p:
        return "1"
    if "/api/orders/group/" in p:
        return "groupNo"
    return None


ROLE_BY_PREFIX = [
    ("/api/admin", "admin"), ("/api/merchant", "shop"), ("/api/rider", "rider01"),
]


def role_for(path):
    for pre, role in ROLE_BY_PREFIX:
        if path.startswith(pre):
            return role
    return "user"


REQUIRED = {
    "/api/orders/eligibility": {"merchantId": 1, "addressId": 1},
    "/api/products/search-suggest": {"keyword": "苹果"},
    "/api/products/compare": {"ids": "1,2"},
    "/api/products/scan": {"code": "6901234567890"},
    "/api/delivery-zones/check": {"city": "成都市", "district": "武侯区"},
    "/api/geo/geocode": {"address": "成都市武侯区"},
    "/api/config/freight": {"city": "成都市", "merchantId": 1},
    "/api/admin/delivery-zones/check": {"city": "成都市", "district": "武侯区"},
}
LISTY = re.compile(r"(s|list|orders|products|reviews|coupons|notifications|addresses|tickets|records|logs|suppliers|purchases|withdrawals|batches|skus|stores|riders|risks|events|alerts|users|merchants|stats)$")


def default_params(path):
    p = dict(REQUIRED.get(path, {}))
    if ":x" not in path:
        if LISTY.search(path) or path in ("/api/admin/overview", "/api/merchant/overview"):
            p.setdefault("page", 1)
            p.setdefault("size", 10)
    if path == "/api/cart/recommend":
        p.setdefault("limit", 4)
    if path == "/api/products/hot" or path == "/api/products/recommend":
        p.setdefault("limit", 8)
    return p


def fill_path(side, path):
    if ":x" not in path:
        return path
    kind = path_kind(path)
    if not kind:
        return path.replace(":x", "1")
    if "=" in kind:
        k, v = kind.split("=", 1)
        val = v
    else:
        val = discover(side, kind)
    if val is None:
        return None
    pat = re.compile(r":x")
    # 只替换第一处，且若同一路径出现多参数端点这里不适用
    return pat.sub(quote(str(val), safe=""), path, count=1)


def envelope_keys(resp):
    o = resp.get("obj")
    if isinstance(o, dict) and "code" in o:
        return set(o.keys())
    return set()


def type_name(v):
    if v is None:
        return "null"
    if isinstance(v, bool):
        return "boolean"
    if isinstance(v, int):
        return "integer"
    if isinstance(v, Decimal):
        return "decimal"
    if isinstance(v, float):
        return "number"
    if isinstance(v, str):
        return "string"
    if isinstance(v, list):
        return "array"
    if isinstance(v, dict):
        return "object"
    return type(v).__name__


def date_kind(s):
    for name, pat in TIME_PATTERNS:
        if pat.match(s):
            return name
    return None


def walk(value, path, out):
    """采集字段路径/类型/样例；数组取前 8 个元素的并集。"""
    t = type_name(value)
    rec = out.setdefault(path, {"types": set(), "keys": set(), "samples": [], "null": 0, "count": 0})
    rec["types"].add(t)
    rec["count"] += 1
    if value is None:
        rec["null"] += 1
        return
    if isinstance(value, dict):
        rec["keys"].update(value.keys())
        for k, v in value.items():
            walk(v, path + "." + k, out)
    elif isinstance(value, list):
        for i, v in enumerate(value[:8]):
            walk(v, path + "[]", out)
    else:
        if len(rec["samples"]) < 6:
            rec["samples"].append(str(value)[:80])


def schema(data):
    out = {}
    walk(data, "$", out)
    return out


def cmp_schema(java, mock):
    findings = []
    all_paths = set(java) | set(mock)
    for p in sorted(all_paths):
        j = java.get(p)
        m = mock.get(p)
        if j is None:
            findings.append(("field_missing_in_java", p, None, fmt_rec(m)))
            continue
        if m is None:
            findings.append(("field_missing_in_mock", p, fmt_rec(j), None))
            continue
        jt = j["types"] - {"null"}
        mt = m["types"] - {"null"}
        jt = jt or {"null"}
        mt = mt or {"null"}
        # 数值类型统一视为 number（int/decimal 都可能是金额）
        def canon(ts):
            return {"number" if x in ("integer", "decimal") else x for x in ts}
        cj, cm = canon(jt), canon(mt)
        if cj != cm:
            findings.append(("type_mismatch", p, fmt_rec(j), fmt_rec(m)))
        if j["null"] != m["null"] or (j["null"] > 0) != (m["null"] > 0):
            if j["null"] and not m["null"] or m["null"] and not j["null"]:
                findings.append(("nullability_mismatch", p, fmt_rec(j), fmt_rec(m)))
        # 日期格式
        key = p.split(".")[-1]
        if any(x == "string" for x in jt) and any(x == "string" for x in mt):
            jd = next((date_kind(s) for s in j["samples"] if date_kind(s)), None)
            md = next((date_kind(s) for s in m["samples"] if date_kind(s)), None)
            if jd and md and jd != md:
                findings.append(("date_format", p, jd, md))
            elif jd and not md and m["samples"]:
                findings.append(("date_format", p, jd, "other:" + m["samples"][0][:40]))
        # 金额精度
        if MONEY_RE.search(key):
            js = [Decimal(s) for s in j["samples"] if re.fullmatch(r"-?\d+(\.\d+)?", s)]
            ms = [Decimal(s) for s in m["samples"] if re.fullmatch(r"-?\d+(\.\d+)?", s)]
            if js and ms:
                jscale = max(scale(x) for x in js)
                mscale = max(scale(x) for x in ms)
                if jscale != mscale:
                    findings.append(("money_scale", p, f"scale={jscale}:{j['samples'][0]}", f"scale={mscale}:{m['samples'][0]}"))
        # 枚举域
        if ENUM_RE.search(key) and jt == {"string"} and mt == {"string"}:
            jv = set(j["samples"])
            mv = set(m["samples"])
            if jv and mv and jv != mv:
                findings.append(("enum_domain", p, "|".join(sorted(jv)), "|".join(sorted(mv))))
    return findings


def scale(x):
    s = str(x)
    return len(s.split(".")[1]) if "." in s else 0


def fmt_rec(rec):
    if not rec:
        return None
    ts = ",".join(sorted(rec["types"]))
    sm = ",".join(rec["samples"][:3])
    return f"{ts}; null={rec['null']}/{rec['count']}; {sm}"[:300]


def main():
    init_tokens()
    routes = [x for x in ROUTES["shared"] if x["method"] == "GET"]
    results = []
    for item in routes:
        path = item["path"]
        role = role_for(path)
        params = default_params(path)
        side_resp = {}
        for side in ("java", "mock"):
            p2 = fill_path(side, path)
            if p2 is None:
                side_resp[side] = {"status": -2, "obj": {"_error": "no id"}, "text": ""}
                continue
            r = req(side, "GET", p2, role, params)
            # 403/401 时换角色重试
            if r["status"] in (401, 403):
                for alt in ("user", "shop", "admin"):
                    if alt == role:
                        continue
                    rr = req(side, "GET", p2, alt, params)
                    if rr["status"] != 401 and rr["status"] != 403:
                        r = rr
                        break
            side_resp[side] = r
        (OUT / "raw").mkdir(exist_ok=True)
        fn = re.sub(r"[^A-Za-z0-9]+", "_", path).strip("_")
        (OUT / "raw" / f"{fn}.java.json").write_text(json.dumps(side_resp["java"]["obj"], ensure_ascii=False, indent=1, default=str), encoding="utf-8")
        (OUT / "raw" / f"{fn}.mock.json").write_text(json.dumps(side_resp["mock"]["obj"], ensure_ascii=False, indent=1, default=str), encoding="utf-8")
        j = data_of(side_resp["java"])
        m = data_of(side_resp["mock"])
        jc = side_resp["java"]["obj"].get("code") if isinstance(side_resp["java"]["obj"], dict) else None
        mc = side_resp["mock"]["obj"].get("code") if isinstance(side_resp["mock"]["obj"], dict) else None
        entry = {
            "method": "GET", "path": path, "role": role,
            "java": {"code": jc, "status": side_resp["java"]["status"], "dataType": type_name(j)},
            "mock": {"code": mc, "status": side_resp["mock"]["status"], "dataType": type_name(m)},
            "findings": [],
        }
        if jc == 200 and mc == 200:
            js, ms = schema(j), schema(m)
            for f in cmp_schema(js, ms):
                entry["findings"].append({"issue": f[0], "field": f[1], "java": str(f[2]), "mock": str(f[3])})
        else:
            entry["note"] = "non-200, 结构不可比"
        results.append(entry)
        print(f"{path}: java={jc}/{side_resp['java']['status']} mock={mc}/{side_resp['mock']['status']} findings={len(entry['findings'])}")
    (OUT / "get_results.json").write_text(json.dumps(results, ensure_ascii=False, indent=2, default=str), encoding="utf-8")
    print("done", len(results))


if __name__ == "__main__":
    main()
