#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 红队自检步骤 0：实例—数据库映射与测试主体准备。

目的：动写接口之前必须先确知「被测实例到底连哪个库」，
否则对抗脚本的下单/退款/删号会打在主库（fresh_ecommerce）上，污染演示数据。

    python tests/redteam_recon_20261028.py            # 默认打 BASE=http://localhost:8088
    BASE=http://localhost:8081 python tests/redteam_recon_20261028.py

输出的 TOKENS 段可 source 进后续对抗脚本。
"""
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8088")
API = BASE + os.environ.get("API_PREFIX", "/api")
DBS = os.environ.get("DBS", "fresh_ecommerce fresh_ecommerce_iso fresh_ecommerce_iso2").split()

PASS = FAIL = 0


def req(method, path, token=None, body=None, headers=None, raw=False):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    for k, v in (headers or {}).items():
        r.add_header(k, v)
    try:
        with urllib.request.urlopen(r, timeout=20) as x:
            payload = x.read().decode("utf-8", "ignore")
            return (payload if raw else _try_json(payload)), x.status
    except urllib.error.HTTPError as e:
        payload = e.read().decode("utf-8", "ignore")
        return (payload if raw else _try_json(payload)), e.code
    except Exception as e:
        return {"raw": str(e)}, 0


def _try_json(s):
    try:
        return json.loads(s)
    except Exception:
        return {"raw": s[:400]}


def db(dbname, sql):
    try:
        out = subprocess.run(["mysql", "-uroot", "-p123456", "-N", "-e", sql, dbname],
                             capture_output=True, text=True, timeout=20)
        return (out.stdout or "").strip()
    except Exception as e:
        return "ERR:%s" % e


def check(name, ok, detail=""):
    global PASS, FAIL
    if ok:
        PASS += 1
        print("  [PASS] %s %s" % (name, detail))
    else:
        FAIL += 1
        print("  [FAIL] %s %s" % (name, detail))
    return ok


def login(username, password="123456"):
    r, _ = req("POST", "/auth/login", body={"username": username, "password": password})
    d = r.get("data") or {}
    return d.get("token") if isinstance(d, dict) else None


print("=== 步骤 0 · 实例 %s 侦察 ===" % BASE)

# 1) 健康检查
b, st = req("GET", "/products?page=1&size=1")
check("商品列表可达", st == 200 and b.get("code") == 200, "http=%s" % st)

# 2) 三个角色种子账号登录
tokens = {}
for role, uname in (("ADMIN", "admin"), ("MERCHANT", "shop"), ("USER", "user")):
    t = login(uname)
    tokens[role] = t
    check("%s 账号(%s)登录取令牌" % (role, uname), bool(t))

# 3) 实例→数据库映射：注册唯一名，反查落在哪个库
probe = "rt_probe_%d" % int(time.time() * 1000 % 100000000)
b, st = req("POST", "/auth/register", body={"username": probe, "password": "rt123456",
                                       "nickname": "红队探针", "phone": "139%08d" % (int(time.time()) % 100000000),
                                       "role": "USER"})
uid = b.get("data") if isinstance(b.get("data"), int) else None
check("注册探针账号成功（可用作测试主体）", st == 200 and isinstance(uid, int), "uid=%s" % uid)

hit = [d for d in DBS if db(d, "SELECT id FROM user WHERE username='%s'" % probe).strip() == str(uid)]
print("  探针 %s (uid=%s) 命中库：%s" % (probe, uid, hit or "无（可能库名不在候选）"))
check("实例数据库归属唯一可判", len(hit) == 1, "hit=%s" % hit)
bound = hit[0] if hit else "UNKNOWN"

# 4) 探针注册是否被静默提权（role 白名单校验）
row = db(bound, "SELECT role FROM user WHERE id=%s" % uid) if bound != "UNKNOWN" else ""
check("注册角色被服务端收敛为 USER（不能自称 ADMIN/MERCHANT）", row == "USER", "db_role=%r" % row)
b2, st2 = req("POST", "/auth/register", body={"username": probe + "_admin", "password": "rt123456",
                                         "nickname": "自称管理员", "phone": "13900001111", "role": "ADMIN"})
row2 = db(bound, "SELECT role FROM user WHERE username='%s_admin'" % probe) if bound != "UNKNOWN" else ""
check("自称 ADMIN 注册落库仍为 USER", row2 in ("USER", ""), "db_role=%r" % row2)

# 5) 清理探针
if bound != "UNKNOWN" and isinstance(uid, int):
    db(bound, "DELETE FROM user WHERE id=%s" % uid)
    left = db(bound, "SELECT COUNT(*) FROM user WHERE id=%s" % uid)
    check("探针账号已清理", left == "0", "left=%s" % left)

print("\n=== 结论 ===")
print("BOUND_DB=%s" % bound)
print("BASE=%s" % BASE)
for role, t in tokens.items():
    print("TOKEN_%s=%s" % (role, (t or "")[:40] + ("..." if t else "")))
print("PASS %d / FAIL %d" % (PASS, FAIL))
sys.exit(1 if FAIL else 0)
