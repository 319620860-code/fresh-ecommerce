#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 并发一致性/性能压测（一次性夹具，仅连接 fresh_conc 克隆库）"""
import json
import os
import statistics
import subprocess
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field

import pymysql
import requests

BASE = os.environ.get("CONC_BASE", "http://127.0.0.1:8090")
DB = dict(host="127.0.0.1", port=3306, user="root", password="123456",
          database="fresh_conc", charset="utf8mb4", autocommit=True)
RESULT_DIR = os.path.dirname(os.path.abspath(__file__))


def db():
    return pymysql.connect(**DB)


def q(sql, args=None):
    with db() as conn:
        with conn.cursor() as cur:
            cur.execute(sql, args)
            return cur.fetchall()


def q1(sql, args=None):
    rows = q(sql, args)
    return rows[0][0] if rows else None


def execute(sql, args=None):
    with db() as conn:
        with conn.cursor() as cur:
            cur.execute(sql, args)


@dataclass
class Sample:
    elapsed: float
    ok: bool
    code: int
    msg: str
    http: int

    def as_dict(self):
        return {"elapsed_ms": round(self.elapsed * 1000, 1), "ok": self.ok,
                "code": self.code, "msg": self.msg, "http": self.http}


@dataclass
class Scenario:
    name: str
    n: int
    samples: list = field(default_factory=list)
    checks: dict = field(default_factory=dict)
    notes: list = field(default_factory=list)

    def summary(self):
        ok = [s for s in self.samples if s.ok]
        fail = [s for s in self.samples if not s.ok]
        slow = [s for s in self.samples if s.elapsed >= 30]
        el = sorted(s.elapsed for s in self.samples) or [0]
        p50 = statistics.median(el)
        p95 = el[min(len(el) - 1, int(len(el) * 0.95))]
        msgs = {}
        for s in fail:
            key = f"{s.code}:{s.msg[:60]}"
            msgs[key] = msgs.get(key, 0) + 1
        return {
            "scenario": self.name, "concurrency": self.n, "requests": len(self.samples),
            "success": len(ok), "failure": len(fail), "success_rate": round(len(ok) / max(1, len(self.samples)), 4),
            "p50_ms": round(p50 * 1000, 1), "p95_ms": round(p95 * 1000, 1),
            "max_ms": round(max(el) * 1000, 1), "ge30s": len(slow),
            "fail_reasons": msgs, "checks": _plain(self.checks), "notes": self.notes,
        }


def _plain(v):
    import decimal
    if isinstance(v, decimal.Decimal):
        return float(v)
    if isinstance(v, dict):
        return {k: _plain(x) for k, x in v.items()}
    if isinstance(v, (list, tuple)):
        return [_plain(x) for x in v]
    return v


_tokens = {}
_token_lock = threading.Lock()


def login(username):
    with _token_lock:
        if username in _tokens:
            return _tokens[username]
    r = requests.post(f"{BASE}/api/auth/login", json={"username": username, "password": "123456"}, timeout=30)
    body = r.json()
    if body.get("code") != 200:
        raise RuntimeError(f"login {username} failed: {body}")
    tok = body["data"]["token"]
    with _token_lock:
        _tokens[username] = tok
    return tok


def call(sess, method, path, token, json_body=None, params=None, timeout=120):
    t0 = time.perf_counter()
    try:
        headers = {"Authorization": f"Bearer {token}"} if token else {}
        if method == "GET":
            r = sess.get(f"{BASE}{path}", headers=headers, params=params, timeout=timeout)
        else:
            r = sess.post(f"{BASE}{path}", headers=headers, json=json_body, params=params, timeout=timeout)
        el = time.perf_counter() - t0
        try:
            body = r.json()
        except Exception:
            body = {}
        return Sample(el, body.get("code") == 200, int(body.get("code") or r.status_code),
                      str(body.get("message") or "")[:120], r.status_code)
    except requests.exceptions.Timeout:
        return Sample(time.perf_counter() - t0, False, -1, "CLIENT_TIMEOUT", 0)
    except Exception as e:  # noqa
        return Sample(time.perf_counter() - t0, False, -2, f"CLIENT_ERR:{type(e).__name__}", 0)


def concurrently(fn, n):
    barrier = threading.Barrier(n)
    out = [None] * n
    t0 = time.perf_counter()

    def wrapper(i):
        sess = requests.Session()
        try:
            barrier.wait(timeout=30)
            out[i] = fn(i, sess)
        finally:
            sess.close()

    with ThreadPoolExecutor(max_workers=n) as pool:
        futs = [pool.submit(wrapper, i) for i in range(n)]
        for f in futs:
            f.result()
    return out, time.perf_counter() - t0


# ---------------- scenarios ----------------

def sc_seckill_last_stock():
    users = [f"conc_u{n:03d}" for n in range(2, 32)]  # 30 人
    tokens = {u: login(u) for u in users}
    act = 900001

    def one(i, sess):
        u = users[i]
        return call(sess, "POST", f"/api/seckills/{act}/kill", tokens[u],
                    params={"deviceId": f"conc_dev_seck_{i}"})
    samples, wall = concurrently(one, len(users))
    sc = Scenario("seckill_last_stock", len(users), samples)
    sc.checks["activity_stock"] = q1("SELECT seckill_stock FROM seckill_activity WHERE id=%s", (act,))
    sc.checks["product_stock"] = q1("SELECT stock FROM product WHERE id=900001")
    sc.checks["seckill_order_rows"] = q1("SELECT COUNT(*) FROM seckill_order WHERE activity_id=%s", (act,))
    sc.checks["created_orders"] = q1(
        "SELECT COUNT(*) FROM `order` o JOIN order_item oi ON oi.order_id=o.id "
        "WHERE oi.product_id=900001 AND o.order_type='SECKILL'")
    sc.checks["pass_events"] = q1(
        "SELECT COUNT(*) FROM risk_event WHERE scene='SECKILL' AND rule_code='SECKILL_KILL' AND decision='PASS' "
        "AND evidence LIKE %s", (f"%activityId={act}%",))
    sc.checks["soldout_events"] = q1(
        "SELECT COUNT(*) FROM risk_event WHERE scene='SECKILL' AND rule_code='SECKILL_SOLD_OUT' "
        "AND evidence LIKE %s", (f"%activityId={act}%",))
    sc.checks["wall_s"] = round(wall, 2)
    return sc


def sc_coupon_concurrent():
    users = [f"conc_u{n:03d}" for n in range(31, 61)]  # 30 人
    tokens = {u: login(u) for u in users}
    tpl = 900003

    def one(i, sess):
        return call(sess, "POST", "/api/coupons/claim", tokens[users[i]],
                    json_body={"templateId": tpl, "deviceId": f"conc_dev_cpn_{i}"})
    samples, wall = concurrently(one, len(users))
    sc = Scenario("coupon_concurrent_total1", len(users), samples)
    sc.checks["claimed_count"] = q1("SELECT claimed_count FROM coupon_template WHERE id=%s", (tpl,))
    sc.checks["user_coupon_rows"] = q1("SELECT COUNT(*) FROM user_coupon WHERE template_id=%s", (tpl,))
    # 旁证：未被领取的模板计数必须保持 0；若被本次领取连带 +1，说明条件更新脱离了 id 约束
    sc.checks["other_T1_claimed"] = q1("SELECT claimed_count FROM coupon_template WHERE id=900001")
    sc.checks["other_T2_claimed"] = q1("SELECT claimed_count FROM coupon_template WHERE id=900002")
    sc.checks["wall_s"] = round(wall, 2)
    return sc


def sc_coupon_device_limit():
    users = [f"conc_u{n:03d}" for n in range(21, 51)]  # 30 人，同一设备已达 20 张日限
    tokens = {u: login(u) for u in users}
    tpl = 900002

    def one(i, sess):
        return call(sess, "POST", "/api/coupons/claim", tokens[users[i]],
                    json_body={"templateId": tpl, "deviceId": "conc_devlimit"})
    samples, wall = concurrently(one, len(users))
    sc = Scenario("coupon_device_limit_reject", len(users), samples)
    sc.checks["claimed_count"] = q1("SELECT claimed_count FROM coupon_template WHERE id=%s", (tpl,))
    sc.checks["claimant_coupon_rows"] = q1(
        "SELECT COUNT(*) FROM user_coupon WHERE template_id=%s AND user_id BETWEEN 900021 AND 900050", (tpl,))
    sc.checks["reject_events"] = q1(
        "SELECT COUNT(*) FROM risk_event WHERE scene='COUPON_CLAIM' AND subject_id='conc_devlimit' "
        "AND rule_code='COUPON_DEVICE_DAILY_LIMIT'")
    sc.checks["wall_s"] = round(wall, 2)
    return sc


def sc_seckill_daily_limit():
    user = "conc_u001"  # 今日已参与 10 次（阈值 10）
    tok = login(user)
    act = 900002

    def one(i, sess):
        return call(sess, "POST", f"/api/seckills/{act}/kill", tok)
    samples, wall = concurrently(one, 10)
    sc = Scenario("seckill_daily_limit_reject", 10, samples)
    sc.checks["seckill_stock"] = q1("SELECT seckill_stock FROM seckill_activity WHERE id=%s", (act,))
    sc.checks["user_reject_events"] = q1(
        "SELECT COUNT(*) FROM risk_event WHERE scene='SECKILL' AND subject_id='900001' "
        "AND rule_code='SECKILL_USER_DAILY_LIMIT'")
    sc.checks["wall_s"] = round(wall, 2)
    return sc


def create_order(user, tok, product_id, qty=3):
    sess = requests.Session()
    addr = q1("SELECT id FROM address WHERE user_id=(SELECT id FROM `user` WHERE username=%s)", (user,))
    s = call(sess, "POST", "/api/orders", tok, json_body={"addressId": addr, "productId": product_id, "quantity": qty})
    sess.close()
    return s


def sc_payment_duplicate():
    user = "conc_u061"
    tok = login(user)
    s = create_order(user, tok, 900002)
    if not s.ok:
        raise RuntimeError(f"prepare order failed: {s.as_dict()}")
    # 从接口/DB 取 orderId
    order_id = q1("SELECT o.id FROM `order` o JOIN `user` u ON u.id=o.user_id "
                  "WHERE u.username=%s ORDER BY o.id DESC LIMIT 1", (user,))

    def one(i, sess):
        return call(sess, "POST", "/api/payments/create", tok,
                    json_body={"orderId": order_id, "channel": "WECHAT"})
    samples, wall = concurrently(one, 20)
    sc = Scenario("payment_duplicate_pending", 20, samples)
    sc.checks["pending_rows"] = q1(
        "SELECT COUNT(*) FROM payment WHERE order_id=%s AND status='PENDING'", (order_id,))
    sc.checks["payment_rows"] = q1("SELECT COUNT(*) FROM payment WHERE order_id=%s", (order_id,))
    sc.checks["duplicate_events"] = q1(
        "SELECT COUNT(*) FROM payment WHERE order_id=%s AND status='FAILED'", (order_id,))
    sc.checks["wall_s"] = round(wall, 2)
    return sc


def sc_order_cancel_race():
    users = [f"conc_u{n:03d}" for n in range(62, 72)]  # 10 人
    tokens = {u: login(u) for u in users}
    prep = []

    def create(i):
        u = users[i]
        s = create_order(u, tokens[u], 900002)
        if s.ok:
            order = q("SELECT o.id,o.order_no,o.status FROM `order` o JOIN `user` uu ON uu.id=o.user_id "
                      "WHERE uu.username=%s ORDER BY o.id DESC LIMIT 1", (u,))
            prep.append((u, order[0][1]))
        return s

    with ThreadPoolExecutor(max_workers=len(users)) as pool:
        created = list(pool.map(create, range(len(users))))

    orders = [p[1] for p in prep]

    def cancel(idx):
        user, order_no = prep[idx]
        tok = tokens[user]

        def one(i, sess):
            return call(sess, "POST", f"/api/orders/{order_no}/cancel", tok)
        samples, wall = concurrently(one, 5)
        return order_no, samples
    results = []
    with ThreadPoolExecutor(max_workers=len(orders)) as pool:
        for r in pool.map(cancel, range(len(orders))):
            results.append(r)

    sc = Scenario("order_cancel_race", len(orders) * 5, [s for _, ss in results for s in ss])
    sc.checks["created_ok"] = sum(1 for s in created if s.ok)
    sc.checks["orders"] = len(orders)
    sc.checks["cancelled_orders"] = q1(
        "SELECT COUNT(*) FROM `order` WHERE order_no IN (%s) AND status='CANCELLED'"
        % ",".join(["%s"] * len(orders)), tuple(orders)) if orders else 0
    sc.checks["reserve_logs"] = q1(
        "SELECT COUNT(*) FROM stock_log WHERE product_id=900002 AND biz_type='ORDER_RESERVE' AND biz_no IN (%s)"
        % ",".join(["%s"] * len(orders)), tuple(orders)) if orders else 0
    sc.checks["cancel_logs"] = q1(
        "SELECT COUNT(*) FROM stock_log WHERE product_id=900002 AND biz_type='ORDER_CANCEL' AND biz_no IN (%s)"
        % ",".join(["%s"] * len(orders)), tuple(orders)) if orders else 0
    sc.checks["stock_p2"] = q1("SELECT stock FROM product WHERE id=900002")
    sc.checks["net_qty"] = q1(
        "SELECT COALESCE(SUM(change_qty),0) FROM stock_log WHERE product_id=900002 AND biz_no IN (%s)"
        % ",".join(["%s"] * len(orders)), tuple(orders)) if orders else 0
    sc.checks["max_cancel_logs_per_order"] = q1(
        "SELECT COALESCE(MAX(c),0) FROM (SELECT COUNT(*) c FROM stock_log "
        "WHERE product_id=900002 AND biz_type='ORDER_CANCEL' AND biz_no IN (%s) GROUP BY biz_no) t"
        % ",".join(["%s"] * len(orders)), tuple(orders)) if orders else 0
    sc.notes.append("每单购买 3 件，并发 5 次取消；成功取消恰 1 次、回补流水恰 1 条、净变动 0")
    return sc


def sc_deep_pagination():
    merchant_id = q1("SELECT id FROM merchant WHERE user_id=2")
    total = q1("SELECT COUNT(*) FROM stock_log WHERE merchant_id=%s AND product_id=900001", (merchant_id,))
    if total < 300000:
        print("  seeding 300k stock_log rows ...", flush=True)
        with db() as conn:
            with conn.cursor() as cur:
                cur.execute("SET SESSION cte_max_recursion_depth = 200000")
                cur.execute("DELETE FROM stock_log WHERE merchant_id=%s AND product_id=900001", (merchant_id,))
                for _ in range(30):
                    cur.execute(
                        "INSERT INTO stock_log (merchant_id, product_id, change_qty, before_stock, after_stock, biz_type, biz_no, remark) "
                        "WITH RECURSIVE seq AS (SELECT 1 n UNION ALL SELECT n+1 FROM seq WHERE n<10000) "
                        "SELECT %s,900001,0,0,0,'MANUAL',CONCAT('CONC-BULK-',n),'deep page fixture' FROM seq",
                        (merchant_id,))
    tok = login("shop")
    sess = requests.Session()
    prof = {}
    for page, size in ((1, 10), (15000, 10), (30000, 10), (1, 100), (3000, 100)):
        s = call(sess, "GET", "/api/merchant/stock-logs", tok, params={"page": page, "size": size})
        prof[f"page{page}_size{size}"] = round(s.elapsed * 1000, 1)

    def one(i, sess2):
        return call(sess2, "GET", "/api/merchant/stock-logs", tok, params={"page": 30000, "size": 10})
    samples, wall = concurrently(one, 10)
    sess.close()
    sc = Scenario("deep_pagination", 10, samples)
    sc.checks["rows"] = q1("SELECT COUNT(*) FROM stock_log WHERE merchant_id=%s AND product_id=900001", (merchant_id,))
    sc.checks["latency_by_page"] = prof
    sc.checks["wall_s"] = round(wall, 2)
    return sc


SCENARIOS = {
    "seckill_last_stock": sc_seckill_last_stock,
    "coupon_concurrent": sc_coupon_concurrent,
    "coupon_device_limit": sc_coupon_device_limit,
    "seckill_daily_limit": sc_seckill_daily_limit,
    "payment_duplicate": sc_payment_duplicate,
    "order_cancel_race": sc_order_cancel_race,
    "deep_pagination": sc_deep_pagination,
}


def main():
    names = sys.argv[1:] or list(SCENARIOS)
    phase = os.environ.get("CONC_PHASE", "run")
    out = []
    for name in names:
        if name not in SCENARIOS:
            print(f"unknown scenario {name}")
            continue
        print(f"=== {name} ===", flush=True)
        t0 = time.time()
        sc = SCENARIOS[name]()
        row = sc.summary()
        row["wall_total_s"] = round(time.time() - t0, 2)
        out.append(row)
        print(json.dumps(row, ensure_ascii=False, indent=2), flush=True)
    path = os.path.join(RESULT_DIR, f"results-{phase}.json")
    with open(path, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, indent=2)
    print(f"\nsaved: {path}")


if __name__ == "__main__":
    main()
