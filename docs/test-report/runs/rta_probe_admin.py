# -*- coding: utf-8 -*-
"""Admin id-bearing endpoints: merchant->admin vertical deny + admin control."""
import json
import time

import requests

BASE = {"JAVA": "http://localhost:8090/api", "NODE": "http://localhost:3162/api"}
LOG_PATH = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-authz-idor.log"
M2 = {"JAVA": "rtam2j7975", "NODE": "rtam2n1082"}
B = {"JAVA": "rtajj7975b", "NODE": "rtann1082b"}


def log(line):
    print(line)
    with open(LOG_PATH, "a", encoding="utf-8") as f:
        f.write(line + "\n")


def call(base, method, path, token=None, body=None, params=None):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    r = requests.request(method, base + path, headers=h, params=params,
                         data=json.dumps(body) if body is not None else None, timeout=15)
    try:
        j = r.json()
    except Exception:
        j = {"code": None, "message": r.text[:100], "data": None}
    return r.status_code, j


def login(base, u, p="123456"):
    s, j = call(base, "POST", "/auth/login", body={"username": u, "password": p})
    d = j.get("data") if isinstance(j.get("data"), dict) else {}
    return d.get("token"), d.get("user") or {}


def rows(j):
    d = j.get("data")
    if isinstance(d, dict):
        return d.get("records") or d.get("list") or []
    return d if isinstance(d, list) else []


def find(rs, **kw):
    for x in rs:
        if all(x.get(k) == v for k, v in kw.items()):
            return x
    return None


log("")
log("#" * 70)
log("# ADMIN-VERTICAL probe  %s" % time.strftime("%Y-%m-%d %H:%M:%S"))
log("#" * 70)

for side, base in BASE.items():
    m2, _ = login(base, M2[side], "rt123456")
    adm, _ = login(base, "admin")
    b_tk, b_user = login(base, B[side], "rt123456")
    log("[ADM][%s] m2=%s admin=%s" % (side, bool(m2), bool(adm)))

    # merchant audit: attack own approved row -> reject
    s, j = call(base, "GET", "/admin/merchants", adm, params={"keyword": "rta跨店", "size": 50})
    mine = None
    for x in rows(j):
        if x.get("username") == M2[side]:
            mine = x
    if mine:
        mid = mine["id"]
        st0 = mine.get("auditStatus")
        s, j = call(base, "PUT", "/admin/merchants/%s/audit" % mid, m2, params={"action": "reject"})
        s2, j2 = call(base, "GET", "/admin/merchants", adm, params={"keyword": "rta跨店", "size": 50})
        now = find(rows(j2), id=mid)
        changed = bool(now and now.get("auditStatus") != st0)
        log("[ADM][%s][%s] 商家审核-商家越权 mid=%s http=%s code=%s msg=%s | 读回 %s->%s" %
            (side, "VULN" if changed else "BLOCKED", mid, s, j.get("code"), j.get("message"),
             st0, now.get("auditStatus") if now else None))

    # admin SLA handle: attack PENDING alert 1
    s, j = call(base, "GET", "/admin/sla-alerts", adm)
    alerts = rows(j)
    a = find(alerts, id=1) or (alerts[0] if alerts else None)
    if a:
        aid, st0 = a.get("id"), a.get("status")
        s, j = call(base, "PUT", "/admin/sla-alerts/%s/handle" % aid, m2)
        s2, j2 = call(base, "GET", "/admin/sla-alerts", adm)
        now = find(rows(j2), id=aid)
        changed = bool(now and now.get("status") != st0)
        log("[ADM][%s][%s] 平台SLA-商家越权 aid=%s http=%s code=%s msg=%s | 读回 %s->%s" %
            (side, "VULN" if changed else "BLOCKED", aid, s, j.get("code"), j.get("message"),
             st0, now.get("status") if now else None))

    # admin invoice cancel: attack B's fixture invoice, then admin control
    s, j = call(base, "GET", "/invoices/my", b_tk)
    invs = rows(j)
    inv = invs[0] if invs else None
    if inv:
        iid = inv.get("id")
        s, j = call(base, "GET", "/admin/invoices", adm)
        cur = find(rows(j), id=iid)
        st0 = cur.get("status") if cur else None
        s, j = call(base, "POST", "/admin/invoices/%s/cancel" % iid, m2, {"reason": "rtaHACKED"})
        s2, j2 = call(base, "GET", "/admin/invoices", adm)
        now = find(rows(j2), id=iid)
        changed = bool(now and now.get("status") != st0)
        log("[ADM][%s][%s] 发票红冲-商家越权 iid=%s http=%s code=%s msg=%s | 读回 %s->%s" %
            (side, "VULN" if changed else "BLOCKED", iid, s, j.get("code"), j.get("message"),
             st0, now.get("status") if now else None))
        s, j = call(base, "POST", "/admin/invoices/%s/cancel" % iid, adm, {"reason": "rta control"})
        s2, j2 = call(base, "GET", "/admin/invoices", adm)
        now = find(rows(j2), id=iid)
        log("[ADM][%s][CONTROL] 发票红冲-admin iid=%s code=%s | 读回 %s->%s" %
            (side, iid, j.get("code"), st0, now.get("status") if now else None))

    # admin user status: attack B -> disable (already covered in merchant probe, kept as control line)
    if b_user.get("id"):
        s, j = call(base, "PUT", "/admin/users/%s/status" % b_user["id"], m2, params={"status": 0})
        tk2, _ = login(base, B[side])
        log("[ADM][%s][%s] 用户禁用-商家越权 uid=%s code=%s msg=%s | B可登录=%s" %
            (side, "VULN" if tk2 is None else "BLOCKED", b_user["id"], j.get("code"),
             j.get("message"), tk2 is not None))
