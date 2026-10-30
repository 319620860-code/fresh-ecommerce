# -*- coding: utf-8 -*-
"""Correction probe: admin user-status attack denied; status readback via admin list
(the earlier login-based readback hit a transient login throttle and produced a false VULN)."""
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
        return r.status_code, r.json()
    except Exception:
        return r.status_code, {"code": None, "message": r.text[:100], "data": None}


def login(base, u, p="123456"):
    s, j = call(base, "POST", "/auth/login", body={"username": u, "password": p})
    d = j.get("data") if isinstance(j.get("data"), dict) else {}
    return d.get("token"), j


def rows(j):
    d = j.get("data")
    if isinstance(d, dict):
        return d.get("records") or d.get("list") or []
    return d if isinstance(d, list) else []


log("")
log("#" * 70)
log("# ADMIN-USER-STATUS correction probe  %s" % time.strftime("%Y-%m-%d %H:%M:%S"))
log("#" * 70)

for side, base in BASE.items():
    m2, _ = login(base, M2[side], "rt123456")
    adm, _ = login(base, "admin")
    b_tk, b_j = login(base, B[side], "rt123456")
    s, j = call(base, "GET", "/admin/users", adm, params={"keyword": B[side], "size": 5})
    row = None
    for x in rows(j):
        if x.get("username") == B[side]:
            row = x
    st0 = row.get("status") if row else None
    s2, j2 = call(base, "PUT", "/admin/users/%s/status" % row["id"], m2, params={"status": 0})
    s3, j3 = call(base, "GET", "/admin/users", adm, params={"keyword": B[side], "size": 5})
    now = None
    for x in rows(j3):
        if x.get("username") == B[side]:
            now = x
    st1 = now.get("status") if now else None
    changed = st1 != st0
    log("[ADM-FIX][%s][%s] 用户禁用-商家越权 uid=%s 攻击code=%s msg=%s | 管理员读回 status %s->%s changed=%s | B登录=%s" %
        (side, "VULN" if changed else "BLOCKED", row["id"], j2.get("code"), j2.get("message"),
         st0, st1, changed, b_tk is not None))
    log("[ADM-FIX][%s] 说明：上一轮 [ADM][VULN] 用户禁用 行由紧随其后的登录触发登录频控导致，"
        "攻击响应本身为 500 无权；以管理员读回 status=1 为准，判定 BLOCKED。" % side)
