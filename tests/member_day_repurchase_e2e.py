#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 会员日提醒与复购指标 端到端回归（stdlib only）。

覆盖：
  MD01 个人会员卡透出近 90 天复购次数，口径 = 已支付订单数 - 1
  MD02 平台会员均值样本 < 5 人时不下发展示（showPlatformAvg=false）
  MD03 会员日字段与每周三规则一致（nextMemberDate 为周三）
  MD04 首页/购物车入口所需的 isMemberDay/daysToMemberDay 字段可用
  MD05 会员日提醒窗口：周三当天、周二前一天各一条，其余日期不提醒（幂等键稳定）
  MD06 平台复购率（%）与样本数成对返回，重复购买人数不超过样本数

依赖环境变量：BASE_URL（默认 http://127.0.0.1:3131，仅验证隔离实例）。
"""
import json
import os
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
from datetime import date, datetime, timedelta

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://127.0.0.1:3131"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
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
    results.append((name, bool(cond), detail))
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", name, (" :: " + str(detail)) if detail else ""))


def login(username):
    st, d = req("POST", "/api/auth/login", {"username": username, "password": PW})
    data = d.get("data") or {}
    if not data.get("token"):
        raise RuntimeError("login %s failed: %s %s" % (username, st, d))
    return data["token"]


def summary():
    passed = sum(1 for _, c, _ in results if c)
    print("\nPASS=%d FAIL=%d" % (passed, len(results) - passed))
    sys.exit(0 if passed == len(results) else 1)


def main():
    user = login("user")
    admin = login("admin")

    st, d = req("GET", "/api/member/info", token=user)
    info = d.get("data") or {}
    mine = info.get("myRepurchase") or {}
    check("MD01a 会员卡透出个人复购对象", bool(mine), mine)

    since = (datetime.now() - timedelta(days=90)).strftime("%Y-%m-%d %H:%M:%S")
    st, d = req("GET", "/api/orders", token=user, params={"size": 100})
    orders = (d.get("data") or {}).get("records") or []
    paid = [o for o in orders if o.get("payTime") and o["payTime"] >= since]
    expected = max(0, len(paid) - 1)
    check("MD01b 复购次数 = 窗口内已支付订单数 - 1",
          int(mine.get("count") or 0) == expected,
          "count=%s expected=%s paid=%d" % (mine.get("count"), expected, len(paid)))
    check("MD01c 复购口径标注 90 天窗口", int(mine.get("windowDays") or 0) == 90, mine.get("windowDays"))

    sample = int(mine.get("sampleSize") or 0)
    check("MD02a 平台均值开关与样本阈值一致",
          bool(mine.get("showPlatformAvg")) == (sample >= int(mine.get("minSampleSize") or 5)),
          "sample=%s show=%s" % (sample, mine.get("showPlatformAvg")))

    nd = info.get("nextMemberDate") or ""
    try:
        wd = date.fromisoformat(nd).weekday()
    except Exception:
        wd = -1
    check("MD03a 下一个会员日为周三", wd == 2, "%s weekday=%s" % (nd, wd))
    check("MD03b 会员日权益为标准积分双倍口径",
          info.get("memberDayBenefit") == "会员日下单积分双倍", info.get("memberDayBenefit"))
    check("MD04a 首页/购物车入口字段可用",
          isinstance(info.get("isMemberDay"), bool) and isinstance(info.get("daysToMemberDay"), int),
          "%s / %s" % (info.get("isMemberDay"), info.get("daysToMemberDay")))

    proc = subprocess.run(
        ["node", os.path.join(ROOT, "tests", "member_day_reminder_check.cjs")],
        capture_output=True, text=True, encoding="utf-8",
        env={**os.environ, "PERSIST": "0"}, timeout=60
    )
    ok = proc.returncode == 0
    check("MD05 会员日提醒窗口（周三/周二/其余）与幂等键", ok, (proc.stdout or proc.stderr).strip().splitlines()[-1:] if not ok else "")

    st, d = req("GET", "/api/admin/stats/repurchase-compare", token=admin, params={"windowDays": 90})
    cmp = d.get("data") or {}
    check("MD06a 平台复购率与样本数成对返回",
          cmp.get("memberRepurchaseRate") is not None and cmp.get("normalRepurchaseRate") is not None
          and cmp.get("memberUsers") is not None and cmp.get("normalUsers") is not None, cmp)
    check("MD06b 复购人数不超过样本人数",
          int(cmp.get("memberRepeatBuyers") or 0) <= int(cmp.get("memberUsers") or 0)
          and int(cmp.get("normalRepeatBuyers") or 0) <= int(cmp.get("normalUsers") or 0),
          "%s/%s, %s/%s" % (cmp.get("memberRepeatBuyers"), cmp.get("memberUsers"),
                            cmp.get("normalRepeatBuyers"), cmp.get("normalUsers")))
    check("MD06c 复购率区间为 0~100",
          0 <= float(cmp.get("memberRepurchaseRate") or 0) <= 100
          and 0 <= float(cmp.get("normalRepurchaseRate") or 0) <= 100,
          "%s / %s" % (cmp.get("memberRepurchaseRate"), cmp.get("normalRepurchaseRate")))

    summary()


if __name__ == "__main__":
    main()
