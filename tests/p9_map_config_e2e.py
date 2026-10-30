#!/usr/bin/env python3
"""高德地图接入配置 e2e（双侧同源）：
- /api/config/amap 公开可读；按实例实际配置自适应校验：
  未配置 Key → enabled=false 且不下发 key；已配置 Key → enabled=true 且回显 key/securityCode
- 满额免运费配置不受影响
- EXPECT_AMAP_ENABLED=1 时强制要求有 Key（防止误连未配置实例仍判绿）
运行：BASE=http://127.0.0.1:3197 python tests/p9_map_config_e2e.py
"""
import json
import os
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

    st, d = call("/config/amap")
    data = d.get("data") or {}
    ok("地图配置匿名可读", st == 200 and d.get("code") == 200, str(d)[:100])
    ok("配置含 enabled/key/securityCode 三字段",
       set(["enabled", "key", "securityCode"]) <= set(data.keys()), str(data))
    if data.get("enabled") is True:
        ok("已配置 Key 时回显 Key 与安全密钥",
           bool(data.get("key")) and bool(data.get("securityCode")), str(data))
    else:
        ok("未配置 Key 时 enabled=false", data.get("enabled") is False, str(data))
        ok("未配置时不下发 Key（无泄露）", data.get("key") in (None, ""), str(data))

    st, d = call("/config/freight")
    ok("免运费配置不受影响", d.get("code") == 200 and "freeFreightThreshold" in (d.get("data") or {}), str(d)[:100])

    if os.environ.get("EXPECT_AMAP_ENABLED") == "1":
        ok("有 Key 时 enabled=true", data.get("enabled") is True, str(data))
        ok("有 Key 时回显 key", bool(data.get("key")), str(data))


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
