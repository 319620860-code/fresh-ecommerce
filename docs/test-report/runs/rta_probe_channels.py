# -*- coding: utf-8 -*-
"""Token transport channels: Authorization vs ?token= vs Cookie."""
import json
import time

import requests

BASE = {"JAVA": "http://localhost:8090/api", "NODE": "http://localhost:3162/api"}
LOG_PATH = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-authz-idor.log"
A = {"JAVA": "rtajj7975a", "NODE": "rtann1082a"}


def log(line):
    print(line)
    with open(LOG_PATH, "a", encoding="utf-8") as f:
        f.write(line + "\n")


def get(base, path, token=None, params=None, headers=None):
    h = {}
    if token:
        h["Authorization"] = "Bearer " + token
    if headers:
        h.update(headers)
    r = requests.get(base + path, headers=h, params=params, timeout=15)
    try:
        j = r.json()
    except Exception:
        j = {"code": None, "message": r.text[:100]}
    return r.status_code, j


log("")
log("#" * 70)
log("# TOKEN-CHANNEL probe  %s" % time.strftime("%Y-%m-%d %H:%M:%S"))
log("#" * 70)
for side, base in BASE.items():
    q = requests.post(base + "/auth/login", json={"username": A[side], "password": "rt123456"}, timeout=10).json()
    tk = (q.get("data") or {}).get("token") if isinstance(q.get("data"), dict) else None
    log("[CH][%s] login A token=%s code=%s" % (side, bool(tk), q.get("code")))
    if not tk:
        continue
    s, j = get(base, "/orders", token=tk)
    log("[CH][%s] Authorization 头 http=%s code=%s" % (side, s, j.get("code")))
    s, j = get(base, "/orders", params={"token": tk})
    log("[CH][%s] ?token= 查询参数 http=%s code=%s msg=%s" % (side, s, j.get("code"), j.get("message")))
    s, j = get(base, "/orders", headers={"Cookie": "token=" + tk})
    log("[CH][%s] Cookie: token= http=%s code=%s msg=%s" % (side, s, j.get("code"), j.get("message")))
    s, j = get(base, "/orders", headers={"X-Auth-Token": tk})
    log("[CH][%s] X-Auth-Token 头 http=%s code=%s msg=%s" % (side, s, j.get("code"), j.get("message")))
