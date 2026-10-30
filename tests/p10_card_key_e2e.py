#!/usr/bin/env python3
"""卡密（会员激活码）e2e（双侧同源，可重复执行）：批次生成、一码一用、并发争抢只有一人成功、
状态机拦截（已用/作废/过期/停用批次）、权益到账（会员到期与积分）、频控。

运行：
    BASE=http://localhost:8081 python tests/p10_card_key_e2e.py
    BASE=http://127.0.0.1:3197 python tests/p10_card_key_e2e.py
"""
import json
import os
import re
import sys
import threading
import time
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081").rstrip("/")
API = BASE + "/api"
PASS = FAIL = 0
FAILURES = []

CODE_RE = re.compile(r"^[A-Z]{3}-[0-9A-Z]{4}-[0-9A-Z]{4}-[0-9A-Z]{4}-[0-9A-Z]{4}$")


def call(method, path, body=None, token=None):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=25) as r:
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
        print(f"FAIL {name}  {detail[:220]}")


def login(username, password="123456"):
    st, r = call("POST", "/auth/login", {"username": username, "password": password})
    return (r.get("data") or {}).get("token")


def create_batch(admin, payload):
    return call("POST", "/admin/card-keys/batches", payload, admin)


def batch_of(admin, batch_no):
    st, r = call("GET", "/admin/card-keys/batches?size=50", None, admin)
    return next((b for b in ((r.get("data") or {}).get("records") or []) if b.get("batchNo") == batch_no), None)


def codes_of(admin, batch_id):
    st, r = call("GET", f"/admin/card-keys/codes?batchId={batch_id}&size=100", None, admin)
    return (r.get("data") or {}).get("records") or []


def main():
    stamp = str(int(time.time()))[-7:]
    admin = login("admin")
    user_a = login("user")
    user_b = login("user01")
    ok("三端登录（admin / user / user01）", bool(admin) and bool(user_a) and bool(user_b))
    if not (admin and user_a and user_b):
        print("前置登录失败，终止")
        return 1

    # ---------- 1. 鉴权与参数校验 ----------
    st, r = call("POST", "/card-keys/redeem", {"code": "VIP-AAAA-BBBB-CCCC-DDDD"})
    ok("未登录兑换被拦截", r.get("code") != 200, json.dumps(r, ensure_ascii=False))

    st, r = create_batch(admin, {"batchNo": "ab", "name": "x", "benefitType": "MEMBER"})
    ok("批次号不合法被拒绝", r.get("code") != 200, json.dumps(r, ensure_ascii=False))

    # ---------- 2. 会员批次：生成 + 兑换 + 到期 ----------
    vip_no = f"T-VIP-{stamp}"
    st, r = create_batch(admin, {
        "batchNo": vip_no, "name": "e2e 金卡月卡", "benefitType": "MEMBER",
        "memberLevelId": 3, "durationDays": 30, "codePrefix": "VIP",
        "quantity": 2, "validDays": 90, "remark": "e2e"})
    data = r.get("data") or {}
    ok("会员批次生成 2 个码", r.get("code") == 200 and data.get("total") == 2, json.dumps(r, ensure_ascii=False))
    ok("批次号重复被拒绝", create_batch(admin, {"batchNo": vip_no, "name": "dup", "benefitType": "POINTS", "points": 10})[1].get("code") != 200)

    batch_id = data.get("id")
    rows = codes_of(admin, batch_id)
    ok("单码列表返回 2 条", len(rows) == 2, json.dumps(rows, ensure_ascii=False))
    ok("码格式为 PREFIX-4-4-4-4", all(CODE_RE.match(x.get("code") or "") for x in rows), str([x.get("code") for x in rows]))
    ok("码体不含易混字母 I L O U",
       all(not (set(x["code"].split("-", 1)[1] or "").intersection("ILOU")) for x in rows) if len(rows) == 2 else False,
       str([x.get("code") for x in rows]))
    code1, code2 = rows[0]["code"], rows[1]["code"]

    time.sleep(1.2)
    st, r = call("POST", "/card-keys/redeem", {"code": code1.replace("-", "").lower()}, user_a)
    d = r.get("data") or {}
    ok("裸码小写兑换成功并回到期时间", r.get("code") == 200 and d.get("memberExpireAt"), json.dumps(r, ensure_ascii=False))

    st, r = call("GET", "/member/card", None, user_a)
    card = r.get("data") or {}
    ok("电子会员卡标记为付费会员", card.get("paidMember") is True, json.dumps(card, ensure_ascii=False))
    ok("会员卡到期日与兑换结果一致",
       str(card.get("validUntil")) == str(d.get("memberExpireAt"))[:10],
       f"validUntil={card.get('validUntil')} expire={d.get('memberExpireAt')}")

    st, r = call("GET", "/member/info", None, user_a)
    ok("会员等级显示为金卡", (r.get("data") or {}).get("levelName") == "金卡会员", str((r.get("data") or {}).get("levelName")))

    st, r = call("GET", "/card-keys/records", None, user_a)
    recs = r.get("data") or []
    ok("我的兑换记录含本次", any(x.get("code") == code1 for x in recs), json.dumps(recs, ensure_ascii=False)[:200])

    # ---------- 3. 状态机拦截 ----------
    time.sleep(1.2)
    st, r = call("POST", "/card-keys/redeem", {"code": code1}, user_b)
    ok("同一码二次兑换被拒", "已被使用" in str(r.get("message")), json.dumps(r, ensure_ascii=False))

    time.sleep(1.2)
    st, r = call("POST", "/card-keys/redeem", {"code": "VIP-AAAA-BBBB-CCCC-DDDD"}, user_b)
    ok("伪造码提示卡密不存在", "不存在" in str(r.get("message")), json.dumps(r, ensure_ascii=False))

    # ---------- 4. 并发争抢：同一码两个用户同时兑换，只有一人成功 ----------
    race_no = f"T-RACE-{stamp}"
    st, r = create_batch(admin, {
        "batchNo": race_no, "name": "e2e 并发争抢", "benefitType": "POINTS",
        "points": 100, "codePrefix": "PTS", "quantity": 1, "validDays": 90})
    race_batch = r.get("data") or {}
    race_rows = codes_of(admin, race_batch.get("id"))
    race_code = race_rows[0]["code"] if race_rows else None
    ok("并发批次取到 1 个码", bool(race_code), json.dumps(race_rows, ensure_ascii=False)[:200])

    results = {}
    barrier = threading.Barrier(2)

    def race(who, token):
        barrier.wait()
        st, rr = call("POST", "/card-keys/redeem", {"code": race_code}, token)
        results[who] = (rr.get("code"), str(rr.get("message") or ""))

    time.sleep(1.2)
    threads = [threading.Thread(target=race, args=(n, t)) for n, t in (("A", user_a), ("B", user_b))]
    for t in threads:
        t.start()
    for t in threads:
        t.join(timeout=30)
    wins = [v for v in results.values() if v[0] == 200]
    ok("并发核销恰好一人成功", len(wins) == 1 and len(results) == 2, json.dumps(results, ensure_ascii=False))
    loser = [v for k, v in results.items() if v[0] != 200]
    ok("失败方收到已被使用语义", bool(loser) and "已被使用" in loser[0][1], json.dumps(results, ensure_ascii=False))

    b = batch_of(admin, race_no) or {}
    ok("批次统计 used=1", b.get("used") == 1, json.dumps(b, ensure_ascii=False)[:240])
    ok("积分权益到账", b.get("benefitText", "").startswith("到账"), str(b.get("benefitText")))

    # ---------- 5. 作废与停用 ----------
    st, r = call("POST", f"/admin/card-keys/codes/{rows[1]['id']}/revoke", {}, admin)
    ok("作废未兑换码成功", r.get("code") == 200, json.dumps(r, ensure_ascii=False))
    time.sleep(1.2)
    st, r = call("POST", "/card-keys/redeem", {"code": code2}, user_b)
    ok("已作废码不可兑换", "作废" in str(r.get("message")), json.dumps(r, ensure_ascii=False))

    st, r = call("POST", f"/admin/card-keys/codes/{rows[0]['id']}/revoke", {}, admin)
    ok("已兑换码不允许作废", r.get("code") != 200 and "已兑换" in str(r.get("message")), json.dumps(r, ensure_ascii=False))

    off_no = f"T-OFF-{stamp}"
    st, r = create_batch(admin, {
        "batchNo": off_no, "name": "e2e 停用批次", "benefitType": "POINTS",
        "points": 50, "codePrefix": "PTS", "quantity": 3, "validDays": 90})
    off_batch = r.get("data") or {}
    off_codes = codes_of(admin, off_batch.get("id"))
    st, r = call("POST", f"/admin/card-keys/batches/{off_batch.get('id')}/revoke", {}, admin)
    ok("停用批次作废批内 3 个码", r.get("code") == 200 and (r.get("data") or {}).get("revoked") == 3,
       json.dumps(r, ensure_ascii=False))
    if off_codes:
        time.sleep(1.2)
        st, r = call("POST", "/card-keys/redeem", {"code": off_codes[0]["code"]}, user_b)
        ok("停用批次下的码不可兑换", r.get("code") != 200, json.dumps(r, ensure_ascii=False))

    # ---------- 6. 频控（放最后：会占满该用户窗口） ----------
    blocked = None
    for i in range(12):
        st, r = call("POST", "/card-keys/redeem", {"code": f"VIP-AAAA-BBBB-CCCC-DDD{i}"}, user_b)
        msg = str(r.get("message") or "")
        if "频繁" in msg or "尝试过多" in msg:
            blocked = msg
            break
        time.sleep(0.05)
    ok("兑换频控对穷举生效", blocked is not None, str(blocked))

    print(f"PASS {PASS} / FAIL {FAIL}")
    for f in FAILURES:
        print("  FAILED:", f)
    return 1 if FAIL else 0


if __name__ == "__main__":
    sys.exit(main())
