#!/usr/bin/env python3
"""鲜达生鲜 · 并发压测（固化 BUG-03 / BUG-04 与秒杀预售名额修复）。

用途：
  - BUG-03 支付确认并发幂等：N 个并发线程对同一支付单调用 confirm，
    销量应只累加一次、订单状态稳定为 PAID（无双累加、无重复置态）。
  - BUG-04 订单状态机 CAS：N 个并发线程对同一 CREATED 订单调用取消，
    库存应只回补一次、订单只进入 CANCELLED 一次（无双回补）。
  - 预售名额并发（无超卖）：对「进行中」的预售活动并发预约，同一用户成单数
    不得超过 limit_per_user，验证 复合唯一键 + 服务层限购 在并发下不被击穿。

前提：后端已启动（默认 http://localhost:8081），数据库已初始化演示数据。
运行：python tests/concurrency_stress.py            # 默认线程数 20
      python tests/concurrency_stress.py 50         # 指定并发线程数
"""
import json
import os
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")
N = int(sys.argv[1]) if len(sys.argv) > 1 else 20

PASS = FAIL = 0
CLEANUP_SQL = []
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
            print("  \033[32mPASS\033[0m  %-44s %s" % (name, detail))
        else:
            FAIL += 1
            print("  \033[31mFAIL\033[0m  %-44s %s" % (name, detail))


def login(username, password):
    r, _ = req("POST", "/auth/login", body={"username": username, "password": password})
    return (r.get("data") or {}).get("token")


def banner(t):
    print("\n" + "=" * 92)
    print("【%s】" % t)


def ensure_addr(token):
    addrs = (req("GET", "/addresses", token)[0].get("data") or [])
    if addrs:
        return addrs[0]["id"]
    r, _ = req("POST", "/addresses", token, {
        "receiver": "压测", "phone": "13800000003", "province": "四川省",
        "city": "成都市", "district": "武侯区", "detail": "天府大道 1 号", "isDefault": 1,
        # 冷链覆盖声明：常温演示品整场处于预售窗时，唯一可下单的是冷链品，
        # 地址不带 inColdZone 会被区域校验拦掉，压测就变成「零单空跑」。
        "inColdZone": 1})
    return (r.get("data") or {}).get("id")


def build_order(token, addr_id, pid):
    """确保购物车里该商品恰好 1 件并下单，返回 (order_no, order_id, pid, qty, 最后一条错误)。

    数量必须钉死为 1：加购接口是「累加」语义（quantity + qty），购物车里若残留
    同商品（上一套件的测试尾巴），下单数量会变成 2、3，销量/库存断言就被污染成假阳性。
    下单有每用户 10 秒频控（OrderServiceImpl），频控命中属预期业务护栏，重试等窗口过去即可。
    """
    rg, _ = req("GET", "/cart", token)
    for it in rg.get("data") or []:
        if it.get("productId") == pid:
            req("DELETE", "/cart/%s" % it["id"], token)
    req("POST", "/cart", token, {"productId": pid, "quantity": 1})
    rg, _ = req("GET", "/cart", token)
    cid = next((it["id"] for it in rg.get("data") or [] if it.get("productId") == pid), None)
    qty = next((it["quantity"] for it in rg.get("data") or [] if it.get("productId") == pid), 0)
    order = {}
    err = ""
    for attempt in range(4):
        ro, _ = req("POST", "/orders", token, {"addressId": addr_id, "cartItemIds": [cid]})
        order = ro.get("data") or {}
        if order.get("orderNo"):
            break
        err = ro.get("message") or str(ro)[:120]
        # 同一个频控闸门两种文案：无待支付单报「过于频繁」，有则报「刚刚已提交成功…」（OrderServiceImpl.java:238/241）
        if "频繁" not in err and "刚刚已提交成功" not in err:
            break
        print("  \033[33mWAIT\033[0m  下单频控，等待 5s 后重试（%d/4）：%s" % (attempt + 1, err))
        time.sleep(5)
    return order.get("orderNo"), order.get("id"), pid, qty, err


def main():
    print("=" * 92)
    print("鲜达生鲜 · 并发压测  BASE=%s  并发=%d" % (BASE, N))

    tok = login("user", "123456")
    check("消费者登录", bool(tok))
    if not tok:
        return 1
    addr_id = ensure_addr(tok)

    # 取一个在售且有库存的商品
    rp, _ = req("GET", "/products?page=1&size=1")
    pid = ((rp.get("data") or {}).get("records") or [{}])[0].get("id")

    # ---------- BUG-03：支付确认并发幂等 ----------
    banner("BUG-03 支付确认并发幂等（防销量双累加）")
    order_no, order_id, pid, qty, err = build_order(tok, addr_id, pid)
    check("创建订单", bool(order_no), "orderNo=%s%s" % (order_no, "" if order_no else " 原因=" + err))
    if order_no:
        rpay, _ = req("POST", "/payments/create", tok, {"orderId": order_id})
        pay_no = (rpay.get("data") or {}).get("payNo")
        # 指标在并发动作前读取，避免跨用例污染
        sales_before = int(db("SELECT sales FROM product WHERE id=%s;" % pid) or 0)
        codes = []

        def confirm_once(_):
            r, _ = req("POST", "/payments/%s/confirm" % pay_no, tok)
            return r.get("code")

        with ThreadPoolExecutor(max_workers=N) as ex:
            codes = list(ex.map(confirm_once, range(N)))
        ok = sum(1 for c in codes if c == 200)
        sales_after = int(db("SELECT sales FROM product WHERE id=%s;" % pid) or 0)
        st = db("SELECT status FROM `order` WHERE order_no='%s';" % order_no)
        # 核心不变量：无论并发多少请求，销量只累加一次、订单最终已支付（幂等无重复置态）。
        # 「全部返回 200」受本地瞬时连接波动影响，仅作信息性观察（ok 计数打印）。
        check("并发确认无重复累加（销量增量 == 下单数量 %d）" % qty, sales_after - sales_before == qty,
              "delta=%d qty=%d ok=%d/%d" % (sales_after - sales_before, qty, ok, N))
        check("订单最终已支付（幂等无重复置态）", st in ("PAID", "SHIPPED"), "status=%s" % st)
        # 清理：删除订单/支付单（销量 +1 为演示可接受的轻微污染，这里精确还原）
        CLEANUP_SQL.append("UPDATE product SET sales = %d WHERE id=%s;" % (sales_before, pid))
        CLEANUP_SQL.append("DELETE oi FROM order_item oi JOIN `order` o ON oi.order_id=o.id WHERE o.order_no='%s';" % order_no)
        CLEANUP_SQL.append("DELETE FROM payment WHERE order_id=%s;" % order_id)
        CLEANUP_SQL.append("DELETE FROM `order` WHERE order_no='%s';" % order_no)

    # ---------- BUG-04：订单取消并发 CAS ----------
    banner("BUG-04 订单取消并发 CAS（防库存双回补）")
    order_no2, order_id2, _, qty2, err2 = build_order(tok, addr_id, pid)
    check("创建待取消订单", bool(order_no2),
          "orderNo=%s%s" % (order_no2, "" if order_no2 else " 原因=" + err2))
    if order_no2:
        # 指标在取消前读取（此时库存已因下单扣减 qty）
        stock_before = int(db("SELECT stock FROM product WHERE id=%s;" % pid) or 0)

        def cancel_once(_):
            r, _ = req("POST", "/orders/%s/cancel" % order_no2, tok, {"reason": "压测"})
            return r.get("code")

        ccodes = []
        with ThreadPoolExecutor(max_workers=N) as ex:
            ccodes = list(ex.map(cancel_once, range(N)))
        cok = sum(1 for c in ccodes if c == 200)
        stock_after = int(db("SELECT stock FROM product WHERE id=%s;" % pid) or 0)
        st2 = db("SELECT status FROM `order` WHERE order_no='%s';" % order_no2)
        # 库存断言：stock_before 为「下单扣减后」的值；取消仅回补一次 => after == before + 1。
        # 若为 0 次回补 after==before；若被并发双回补 after==before+2（本题已修复，不应出现）。
        check("至少一次取消成功", cok >= 1, "ok=%d/%d" % (cok, N))
        check("库存仅回补一次（回补量 == 下单数量 %d）" % qty2,
              stock_after - stock_before == qty2, "delta=%d qty=%d" % (stock_after - stock_before, qty2))
        check("订单最终为 CANCELLED（无重复置态）", st2 == "CANCELLED", "status=%s" % st2)
        CLEANUP_SQL.append("DELETE oi FROM order_item oi JOIN `order` o ON oi.order_id=o.id WHERE o.order_no='%s';" % order_no2)
        CLEANUP_SQL.append("DELETE FROM `order` WHERE order_no='%s';" % order_no2)

    # ---------- 预售名额并发（无超卖 / 限购不被击穿） ----------
    banner("预售名额并发（进行中活动 1：limit_per_user 不被并发击穿）")
    # 活动 1（榴莲）演示为「进行中」，limit_per_user=2；同一用户最多预约 2 单
    r, _ = req("GET", "/presales/1", tok)
    limit = (r.get("data") or {}).get("limitPerUser") or 0
    stock = (r.get("data") or {}).get("presaleStock") or 0
    succeed = 0
    rsv_orders = []

    def reserve_once(_):
        rr, _ = req("POST", "/presales/1/reserve", tok)
        return rr.get("code"), (rr.get("data") or {}).get("orderNo")

    with ThreadPoolExecutor(max_workers=N) as ex:
        for code, ono in ex.map(reserve_once, range(N)):
            if code == 200 and ono:
                succeed += 1
                with _LOCK:
                    rsv_orders.append(ono)
    for ono in rsv_orders:
        CLEANUP_SQL.append("DELETE poi FROM presale_order poi JOIN `order` o ON poi.order_id=o.id WHERE o.order_no='%s';" % ono)
        CLEANUP_SQL.append("DELETE FROM `order` WHERE order_no='%s';" % ono)
    CLEANUP_SQL.append("UPDATE presale_activity SET presale_stock = presale_stock + %d WHERE id=1;" % len(rsv_orders))
    check("并发预约成单数 <= limit_per_user(%d)" % limit, succeed <= limit,
          "succeed=%d limit=%d stock=%d" % (succeed, limit, stock))
    check("限购生效：成单数 > 0 且不超过限额", 0 < succeed <= limit,
          "succeed=%d" % succeed)

    # ---------- 清理 ----------
    banner("测试数据清理")
    for sql in CLEANUP_SQL:
        try:
            subprocess.run(MYSQL.split() + ["-e", sql], capture_output=True, timeout=30)
        except Exception as e:
            print("  \033[33mWARN\033[0m  清理失败: %s -> %s" % (sql[:60], e))

    print("\n" + "=" * 92)
    print("结果：PASS=%d  FAIL=%d" % (PASS, FAIL))
    print("=" * 92)
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
