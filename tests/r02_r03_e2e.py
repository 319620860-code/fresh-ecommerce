#!/usr/bin/env python3
"""鲜达生鲜 · 业务规则第二批（R-02 / R-03）端到端验证。

验证项
------
R-02 预售订单不得享受「半小时达」即时拣货配送：
  - 预售下单后 deliveryMode 必须为 STANDARD（旧实现会错标 HALF_HOUR）；
  - 支付后状态须为 PAID（旧实现因 HALF_HOUR 触发 autoPickup 直接 SHIPPED）；
  - 未到预售发货时间，商家发货须被拦截（「到期统一发货」规则）。
R-03 积分发放原子化（无并发丢失更新）：
  - 每笔支付确认都会发放积分（grantOrderPoints），余额精确累加；
  - 顺序两笔 / 并发多笔支付确认后，余额 == 基线 + 各单实付取整之和
    （旧实现用快照 updateById，并发自增会丢失更新 / 超发）。

运行
----
    python tests/r02_r03_e2e.py
（需后端已启动于 http://localhost:8081，且演示数据已初始化）

说明：下单接口有「同一用户最小下单间隔」频控（order.throttle.seconds=10），
且单笔订单有起送价（¥29）。故下单需顺序、间隔 >10s 创建；积分恰在「支付确认」
时发放，因此并发验证改为对已创建订单并发「支付确认」，即可制造同一用户 points
行的并发自增，精确验证 DB 侧原子 SQL 无丢失更新。
"""
import json
import os
import subprocess
import threading
import time
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

PASS = FAIL = 0
USER_ID = 3  # 演示消费者账号 user
THROTTLE = 12  # 下单频控间隔(秒)；服务端默认 order.throttle.seconds=10，此处留 2s 缓冲
N_SEQ = 2      # 顺序发放验证订单数
N_CONC = 5     # 并发发放验证订单数（核心）
N_ORDERS = N_SEQ + N_CONC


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
        out = subprocess.run(MYSQL.split() + ["-N", "-e", sql],
                             capture_output=True, timeout=20)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-50s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-50s %s" % (name, detail))


def login(username, password):
    r, _ = req("POST", "/auth/login", body={"username": username, "password": password})
    return (r.get("data") or {}).get("token")


def points_of(uid):
    return int(db("SELECT points FROM user WHERE id=%s" % uid) or "0")


def expected_award(pay):
    """镜像 MemberServiceImpl.grantOrderPoints 的发放口径：先 floor(实付 × 等级积分倍率)，
    会员日（每周三）再翻倍（成长值不翻倍，故不影响本断言）。
    断言必须跟着规则走：硬编码 1× 会让每周三的 R-03 变成假 FAIL（2026-10-28 实测）。"""
    rate = float(db("SELECT points_rate FROM member_level WHERE id=1") or "1")
    earned = int(float(pay) * rate)
    return earned * (2 if time.localtime().tm_wday == 2 else 1)


def create_paid_order(user_tok, addr_id, pid, qty=1):
    """下单（购物车链路）→ 创建支付（不确认），返回 (orderNo, orderId, payAmount, productId, payNo)。"""
    req("POST", "/cart", user_tok, {"productId": int(pid), "quantity": qty})
    cr, _ = req("GET", "/cart", user_tok)
    items = cr.get("data") or []
    mine = [it for it in items if str(it.get("productId")) == str(pid)]
    ono = oid = pay = payno = None
    if mine:
        cid = mine[0]["id"]
        orr, _ = req("POST", "/orders", user_tok,
                     {"addressId": int(addr_id), "cartItemIds": [cid], "remark": "R03"})
        order = orr.get("data") or {}
        oid = order.get("id")
        ono = order.get("orderNo")
        pay = int(float(order.get("payAmount") or 0))
        if oid:
            pr, _ = req("POST", "/payments/create", user_tok, {"orderId": oid})
            payno = (pr.get("data") or {}).get("payNo")
        req("DELETE", "/cart/%s" % cid, user_tok)
    return (ono, oid, pay, pid, payno)


def confirm_pay(user_tok, payno):
    if payno:
        req("POST", "/payments/%s/confirm" % payno, user_tok)


def main():
    print("=" * 92)
    print("鲜达生鲜 · 业务规则第二批验证（R-02 预售半小时达 / R-03 积分原子化）")

    user_tok = login("user", "123456")
    shop_tok = login("shop", "123456")
    check("消费者登录", bool(user_tok))
    check("商家登录", bool(shop_tok))

    # 记录 user 初始资产，收尾还原
    before = db("SELECT points, growth, member_level_id FROM user WHERE id=%d" % USER_ID)

    # 为 user 建一个成都地址（非冷链预售商品，in_cold_zone 无关），用于触发半小时达判定
    db("INSERT INTO address (user_id, receiver, phone, province, city, district, "
       "detail, is_default, in_cold_zone, latitude, longitude) VALUES "
       "(%d, '规则测试', '13800000000', '四川省', '成都', '高新区', '规则测试路1号', 1, 0, 30.639400, 104.063300)" % USER_ID)
    addr_id = db("SELECT id FROM address WHERE user_id=%d AND detail='规则测试路1号' ORDER BY id DESC LIMIT 1" % USER_ID).strip()

    # ---------- R-02 ----------
    act = db("SELECT pa.id, pa.product_id, DATE_FORMAT(pa.delivery_time,'%Y-%m-%d %H:%i') "
             "FROM presale_activity pa JOIN product p ON p.id=pa.product_id "
             "WHERE pa.status=1 AND p.cold_chain_required=0 AND p.merchant_id=1 "
             "AND pa.end_time > NOW() ORDER BY pa.id LIMIT 1")
    if not act.strip():
        print("  [跳过 R-02] 无可用非冷链预售活动")
    else:
        act_id, prod_id, delivery_time = act.split("\t")
        print("  预售活动 id=%s 商品=%s 预计发货=%s" % (act_id, prod_id, delivery_time))

        r, code = req("POST", "/presales/%s/reserve" % act_id, user_tok, {"addressId": int(addr_id)})
        order = r.get("data") or {}
        order_no, order_id = order.get("orderNo"), order.get("id")
        check("预售预约成功", code == 200 and bool(order_no), "code=%s" % code)
        check("订单类型为 PRESALE", order.get("orderType") == "PRESALE", order.get("orderType"))
        check("R-02 预售单 deliveryMode 非 HALF_HOUR（应为 STANDARD）",
              order.get("deliveryMode") != "HALF_HOUR", "mode=%s" % order.get("deliveryMode"))

        rp, _ = req("POST", "/payments/create", user_tok, {"orderId": order_id})
        pay_no = (rp.get("data") or {}).get("payNo")
        if pay_no:
            req("POST", "/payments/%s/confirm" % pay_no, user_tok)
        st = (req("GET", "/orders/%s" % order_no, user_tok)[0].get("data") or {}).get("status")
        check("R-02 预售支付后状态为 PAID（未自动拣货）", st == "PAID", "status=%s" % st)

        rs, rs_code = req("POST", "/orders/%s/ship" % order_no, shop_tok)
        # 拦截经由 BizException → 全局异常处理器返回 HTTP 200 + body.code=500，
        # 故以响应体 code 字段判定是否被拦截（HTTP rs_code 恒为 200）。
        check("R-02 未到发货时间发货被拦截", (rs.get("code") or 0) != 200,
              "body.code=%s" % rs.get("code"))
        st2 = (req("GET", "/orders/%s" % order_no, user_tok)[0].get("data") or {}).get("status")
        check("R-02 拦截后订单仍为 PAID（未被提前发货）", st2 == "PAID", "status=%s" % st2)

    # ---------- R-03：积分发放原子化 ----------
    # 选用「净应付≥起送价(¥29)」的单一商品反复下单。注意：部分商品存在折扣，标价≥29 仍可能
    # 因折扣后净价不足被拒（如梨 29.90→净价 28.41）。故按标价降序选取（苹果 39.90→净价 37.91 已验证可下单）。
    pay_pid = db("SELECT p.id FROM product p WHERE p.merchant_id=1 AND p.status=1 "
                 "AND p.cold_chain_required=0 AND p.price>=35 "
                 "AND p.id NOT IN (SELECT product_id FROM presale_activity WHERE end_time>NOW()) "
                 "ORDER BY p.price DESC LIMIT 1").strip()
    seq_orders = []
    conc_orders = []
    created = []
    if not pay_pid:
        print("  [跳过 R-03] 无满足起送价(>=29)的普通商品")
    else:
        pay_pid = int(pay_pid)
        # 记录被测商品初始库存，收尾按「精确值」还原，杜绝任何库存泄漏（下单扣库存与断言计数不一致时）。
        stock_before = int(db("SELECT stock FROM product WHERE id=%s" % pay_pid) or "0")
        # 顺序、按频控间隔创建 N_ORDERS 笔（积分在支付确认时发放，故下单与确认解耦）。
        # 以「当前时间」为起点：R-02 已为用户下过预售单，服务端 LAST_ORDER_AT 留有近期时间戳，
        # 需先空等一个完整频控窗口，避免首单被「下单过于频繁」拦截。
        state = {"last": time.time()}
        for _ in range(N_ORDERS):
            wait = THROTTLE - (time.time() - state["last"])
            if wait > 0:
                time.sleep(wait)
            created.append(create_paid_order(user_tok, addr_id, pay_pid, 1))
            state["last"] = time.time()
        created = [c for c in created if c[0]]
        if len(created) < N_SEQ + 1:
            print("  [跳过 R-03] 仅成功创建 %d 笔订单，不足以验证" % len(created))
        else:
            # 顺序发放验证：逐笔确认前 N_SEQ 笔，余额应精确累加
            db("UPDATE user SET points=0, growth=0, member_level_id=1 WHERE id=%d" % USER_ID)
            base = points_of(USER_ID)
            cum = 0
            for idx in range(N_SEQ):
                ono, oid, pay, pid, payno = created[idx]
                confirm_pay(user_tok, payno)
                cum += expected_award(pay)
                bal = points_of(USER_ID)
                check("R-03 顺序发放 #%d：余额==基线+Σ发放量（含会员日倍率）" % (idx + 1),
                      bal == base + cum, "base=%d cum=%d bal=%d" % (base, cum, bal))

            # 并发发放验证（核心）：重置后对其余 N_CONC 笔并发「支付确认」，
            # 多笔并发自增同一用户 points 行，余额须 == 基线 + Σ实付取整（无丢失更新）
            db("UPDATE user SET points=0, growth=0, member_level_id=1 WHERE id=%d" % USER_ID)
            base2 = points_of(USER_ID)
            conc_set = created[N_SEQ:]
            total = sum(expected_award(p) for (_, _, p, _, _) in conc_set)
            threads = [threading.Thread(target=confirm_pay, args=(user_tok, c[4])) for c in conc_set]
            for t in threads:
                t.start()
            for t in threads:
                t.join()
            bal_conc = points_of(USER_ID)
            check("R-03 并发%d笔支付确认：余额==基线+Σ实付取整（无丢失更新）" % len(conc_set),
                  bal_conc == base2 + total and total > 0,
                  "base=%d total=%d bal=%d" % (base2, total, bal_conc))
            seq_orders = [c[0] for c in created]
            conc_orders = seq_orders

    # ---------- 收尾：还原演示数据 ----------
    ord_nos = (seq_orders if 'seq_orders' in dir() else []) + (conc_orders if 'conc_orders' in dir() else [])
    for ono in ord_nos:
        db("DELETE FROM points_ledger WHERE biz_no LIKE 'EARN:%%%s%%' OR biz_no LIKE 'SPEND:%%%s%%'" % (ono, ono))
        db("DELETE FROM payment WHERE order_id IN (SELECT id FROM `order` WHERE order_no='%s')" % ono)
        db("DELETE FROM order_item WHERE order_id IN (SELECT id FROM `order` WHERE order_no='%s')" % ono)
        db("DELETE FROM `order` WHERE order_no='%s'" % ono)
    if 'order_id' in dir() and order_id:
        db("DELETE FROM presale_order WHERE order_id=%s" % order_id)
        db("UPDATE presale_activity SET presale_stock = presale_stock + 1 WHERE id=%s" % act_id)
        db("DELETE FROM payment WHERE order_id=%s" % order_id)
        db("DELETE FROM order_item WHERE order_id=%s" % order_id)
        db("DELETE FROM `order` WHERE id=%s" % order_id)
    db("DELETE FROM address WHERE user_id=%d AND detail='规则测试路1号'" % USER_ID)
    # 精确还原被测商品库存（按测试前快照值覆盖，避免扣库存与断言计数不一致导致泄漏）
    if 'stock_before' in dir() and 'pay_pid' in dir() and pay_pid:
        db("UPDATE product SET stock=%s WHERE id=%s" % (stock_before, pay_pid))
    if before.strip():
        pts, growth, lvl = before.split("\t")
        db("UPDATE user SET points=%s, growth=%s, member_level_id=%s WHERE id=%d"
           % (pts, growth, lvl, USER_ID))

    print("\n" + "=" * 92)
    print("结果：PASS %d / FAIL %d" % (PASS, FAIL))
    raise SystemExit(1 if FAIL else 0)


if __name__ == "__main__":
    main()
