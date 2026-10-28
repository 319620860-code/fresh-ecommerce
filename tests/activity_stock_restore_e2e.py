#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""秒杀/预售活动库存回补并发 e2e（独立脚本，不计入 run_all.py 的 478 项基线）。

验证 ParticipationCleaner 在两条取消路径上的行为：
  1. 用户并发取消：N 个线程同时取消同一笔活动订单，活动库存只回补一次；
  2. 超时自动取消：待支付订单超过 order.timeout.minutes 后由任务置为 CANCELLED，
     活动库存回补、参与记录删除，同一用户可再次参与同一场活动。

前提：后端已启动（默认 http://localhost:8081），数据库已初始化演示数据；
      为缩短超时等待，启动时可加 --order.timeout.minutes=30 --order.timeout.scan-interval-ms=1000。
运行：python tests/activity_stock_restore_e2e.py
      BASE=http://localhost:8091 python tests/activity_stock_restore_e2e.py
"""
import json
import os
import subprocess
import threading
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")
N = int(os.environ.get("CONCURRENCY", "16"))

PASS = FAIL = 0
_LOCK = threading.Lock()


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=30) as x:
            return json.loads(x.read().decode("utf-8")), x.status
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return json.loads(raw), e.code
        except Exception:
            return {"raw": raw[:200]}, e.code
    except Exception as e:
        return {"raw": str(e)}, 0


def db(sql):
    try:
        out = subprocess.run(MYSQL.split() + ["-N", "-e", sql], capture_output=True, timeout=30)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


def check(name, cond, detail=""):
    global PASS, FAIL
    with _LOCK:
        if cond:
            PASS += 1
            print("  \033[32mPASS\033[0m  %-46s %s" % (name, detail))
        else:
            FAIL += 1
            print("  \033[31mFAIL\033[0m  %-46s %s" % (name, detail))


def banner(t):
    print("\n" + "=" * 92)
    print("【%s】" % t)


def login(username="user", password="123456"):
    r, _ = req("POST", "/auth/login", body={"username": username, "password": password})
    return (r.get("data") or {}).get("token")


def address_id(token):
    addrs = (req("GET", "/addresses", token)[0].get("data") or [])
    if addrs:
        return addrs[0]["id"]
    r, _ = req("POST", "/addresses", token, {
        "receiver": "活动回补验证", "phone": "13800000009", "province": "四川省",
        "city": "成都市", "district": "武侯区", "detail": "天府大道 99 号", "isDefault": 1,
        # 声明冷链覆盖：演示目录的常温商品可能整场处于预售窗（禁普通下单），
        # 只剩冷链品可下单；地址不带 inColdZone 会被区域校验拦掉，前置条件直接不成立。
        "inColdZone": 1})
    return (r.get("data") or {}).get("id")


def call_activity_action(token, path, activity_id, addr_id):
    """调用抢购/预约；频控是预期业务护栏，命中后等待窗口再试。"""
    last = {}
    for attempt in range(4):
        r, _ = req("POST", "%s/%d/%s?addressId=%s" % (path[0], activity_id, path[1], addr_id), token)
        last = r
        msg = str(r.get("message") or "")
        if r.get("code") == 200 or ("频繁" not in msg and "刚刚已提交成功" not in msg):
            return r
        print("  \033[33mWAIT\033[0m  下单频控，等待 11s 后重试（%d/4）" % (attempt + 1))
        time.sleep(11)
    return last


def participation_count(table, order_id):
    return int(db("SELECT COUNT(*) FROM %s WHERE order_id=%s;" % (table, order_id)) or 0)


def order_status(order_no):
    return db("SELECT status FROM `order` WHERE order_no='%s';" % order_no)


def cleanup(token, order_no, order_id, table, activity_table, stock_col, activity_id, stock0):
    if order_no and order_status(order_no) == "CREATED":
        req("POST", "/orders/%s/cancel" % order_no, token, {"reason": "测试清理"})
    if order_id:
        for sql in [
            "DELETE FROM payment WHERE order_id=%s;" % order_id,
            "DELETE FROM %s WHERE order_id=%s;" % (table, order_id),
            "DELETE oi FROM order_item oi WHERE oi.order_id=%s;" % order_id,
            "DELETE FROM `order` WHERE id=%s;" % order_id,
        ]:
            db(sql)
    if activity_id:
        db("UPDATE %s SET %s=%d WHERE id=%d;" % (activity_table, stock_col, stock0, activity_id))


def pick_ongoing(list_path, activity_table, stock_col):
    stock_key = "presaleStock" if stock_col == "presale_stock" else "seckillStock"
    mine_key = "myReservedCount" if stock_col == "presale_stock" else "myKilledCount"
    items = (req("GET", list_path)[0].get("data") or [])
    for a in items:
        if (a.get("activityStatus") == "ONGOING" and int(a.get(stock_key) or 0) > 2
                and int(a.get(mine_key) or 0) < int(a.get("limitPerUser") or 1)):
            return {"id": a["id"], stock_col: int(a.get(stock_key) or 0)}
    # 演示数据可能已被前序用例消耗完当前场次：用 DB 取一场有库存的启用活动，临时改到进行中
    row = db("SELECT id FROM %s WHERE status=1 AND %s>2 ORDER BY id LIMIT 1;" % (activity_table, stock_col))
    if not row:
        return None
    aid = int(row.splitlines()[0])
    old = db("SELECT start_time, end_time FROM %s WHERE id=%d;" % (activity_table, aid)).split("\t")
    db("UPDATE %s SET start_time=DATE_SUB(NOW(), INTERVAL 1 HOUR), "
       "end_time=DATE_ADD(NOW(), INTERVAL 1 HOUR) WHERE id=%d;" % (activity_table, aid))
    return {"id": aid, stock_col: int(db("SELECT %s FROM %s WHERE id=%d;" % (stock_col, activity_table, aid)) or 0),
            "_restore": old}


def main():
    print("=" * 92)
    print("鲜达生鲜 · 秒杀/预售活动库存回补 e2e  BASE=%s  并发=%d" % (BASE, N))
    tok = login()
    check("消费者登录", bool(tok))
    if not tok:
        return 1
    addr = address_id(tok)
    check("取得收货地址", bool(addr), "addressId=%s" % addr)
    if not addr:
        return 1

    restore_acts = []

    # ---------- 1. 预售：并发取消只回补一次 ----------
    banner("预售 · 并发取消（只回补一次 + 名额可再次使用）")
    act = pick_ongoing("/presales", "presale_activity", "presale_stock")
    check("取得进行中的预售活动", bool(act), "activity=%s" % (act or {}).get("id"))
    if not act:
        return 1
    aid, stock0 = act["id"], int(act["presale_stock"])
    if act.get("_restore"):
        restore_acts.append(("presale_activity", aid, act["_restore"]))
    order = call_activity_action(tok, ("/presales", "reserve"), aid, addr)
    ono = (order.get("data") or {}).get("orderNo")
    oid = (order.get("data") or {}).get("id")
    check("预售预约成功", bool(ono), "orderNo=%s msg=%s" % (ono, order.get("message")))
    if ono:
        check("预约后活动库存 -1", int(db("SELECT presale_stock FROM presale_activity WHERE id=%d;" % aid) or 0) == stock0 - 1)
        check("预约后参与记录存在", participation_count("presale_order", oid) == 1)
        codes = []

        def cancel_once(_):
            r, _ = req("POST", "/orders/%s/cancel" % ono, tok, {"reason": "并发取消验证"})
            return r.get("code")

        with ThreadPoolExecutor(max_workers=N) as ex:
            codes = list(ex.map(cancel_once, range(N)))
        check("并发取消至少一次成功", sum(1 for c in codes if c == 200) >= 1,
              "ok=%d/%d" % (sum(1 for c in codes if c == 200), N))
        check("订单最终为 CANCELLED", order_status(ono) == "CANCELLED", "status=%s" % order_status(ono))
        check("活动库存精确回到参与前", int(db("SELECT presale_stock FROM presale_activity WHERE id=%d;" % aid) or 0) == stock0)
        check("参与记录已删除", participation_count("presale_order", oid) == 0)
        time.sleep(11)
        again = call_activity_action(tok, ("/presales", "reserve"), aid, addr)
        ono2 = (again.get("data") or {}).get("orderNo")
        oid2 = (again.get("data") or {}).get("id")
        check("取消后同一用户可再次预约（限购释放）", bool(ono2), "orderNo=%s msg=%s" % (ono2, again.get("message")))
        if ono2:
            req("POST", "/orders/%s/cancel" % ono2, tok, {"reason": "测试清理"})
            cleanup(tok, ono2, oid2, "presale_order", "presale_activity", "presale_stock", aid, stock0)
        cleanup(tok, ono, oid, "presale_order", "presale_activity", "presale_stock", aid, stock0)

    # ---------- 2. 秒杀：超时自动取消回补活动库存 ----------
    banner("秒杀 · 超时自动取消（回补一次 + 名额可再次使用）")
    act2 = pick_ongoing("/seckills", "seckill_activity", "seckill_stock")
    check("取得进行中的秒杀活动", bool(act2), "activity=%s" % (act2 or {}).get("id"))
    if not act2:
        return 1
    aid2, stock20 = act2["id"], int(act2["seckill_stock"])
    if act2.get("_restore"):
        restore_acts.append(("seckill_activity", aid2, act2["_restore"]))
    time.sleep(11)
    order2 = call_activity_action(tok, ("/seckills", "kill"), aid2, addr)
    ono3 = (order2.get("data") or {}).get("orderNo")
    oid3 = (order2.get("data") or {}).get("id")
    check("秒杀下单成功", bool(ono3), "orderNo=%s msg=%s" % (ono3, order2.get("message")))
    if ono3:
        check("秒杀后活动库存 -1", int(db("SELECT seckill_stock FROM seckill_activity WHERE id=%d;" % aid2) or 0) == stock20 - 1)
        check("秒杀参与记录存在", participation_count("seckill_order", oid3) == 1)
        db("UPDATE `order` SET created_at=DATE_SUB(NOW(), INTERVAL 31 MINUTE) WHERE id=%s;" % oid3)
        # 定时任务是 fixedDelay 60 秒，回填 created_at 后「等一拍」是偶现红（实测 20 秒轮询会漏）。
        # 改为管理端手动触发同一扫描逻辑，状态流转变成就调用同步返回，断言可确定复跑。
        admin_tok = login("admin", "123456")
        trig, _ = req("POST", "/admin/order-timeout/scan", admin_tok)
        check("手动触发超时扫描接口返回成功", trig.get("code") == 200,
              "code=%s msg=%s" % (trig.get("code"), trig.get("message")))
        check("超时任务将订单置为 CANCELLED", order_status(ono3) == "CANCELLED", "status=%s" % order_status(ono3))
        check("超时取消后活动库存精确回补", int(db("SELECT seckill_stock FROM seckill_activity WHERE id=%d;" % aid2) or 0) == stock20)
        check("超时取消后参与记录已删除", participation_count("seckill_order", oid3) == 0)
        time.sleep(11)
        again2 = call_activity_action(tok, ("/seckills", "kill"), aid2, addr)
        ono4 = (again2.get("data") or {}).get("orderNo")
        oid4 = (again2.get("data") or {}).get("id")
        check("超时释放后同一用户可再次抢购", bool(ono4), "orderNo=%s msg=%s" % (ono4, again2.get("message")))
        if ono4:
            req("POST", "/orders/%s/cancel" % ono4, tok, {"reason": "测试清理"})
            cleanup(tok, ono4, oid4, "seckill_order", "seckill_activity", "seckill_stock", aid2, stock20)
        cleanup(tok, ono3, oid3, "seckill_order", "seckill_activity", "seckill_stock", aid2, stock20)

    for table, aid, old in restore_acts:
        if len(old) == 2:
            db("UPDATE %s SET start_time='%s', end_time='%s' WHERE id=%d;" % (table, old[0], old[1], aid))

    print("\n" + "=" * 92)
    print("结果：PASS=%d  FAIL=%d" % (PASS, FAIL))
    print("=" * 92)
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
