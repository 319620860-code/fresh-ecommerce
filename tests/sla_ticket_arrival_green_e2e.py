#!/usr/bin/env python3
"""鲜达生鲜 · 后端侧「赔付 / 超时自动同意 / 到货提醒 / 绿色账本口径」专项回归。

为什么要有这一份：本轮四项改动的自动化 check 全写在镜像端
（tests/sla_freight_compensate_check.cjs 等六份，均标注「镜像端」），Java 侧只改了实现
（SlaAlertServiceImpl 赔付与告警解耦、RefundAuditTimeoutTask 纳入售后工单、
StockLogServiceImpl 到货提醒扇出、GreenService 折扣口径），一条断言都没加。
镜像绿不代表 Java 绿，本文件把 Java 侧这四项钉成可复跑判据。

覆盖
----
  A SLA「超时必赔」：超时单首次扫描即自动退配送费并通知用户；重复扫描不二次退钱（幂等闸门
    按赔付通知 bizNo=SLA_COMPENSATE:{orderId} 判存）；告警早已存在但从未赔付的单本轮补赔
    （赔付与「本次是否新建告警」解耦，这是本轮改动的正身）。
  B 售后工单兜底：商家 24h 未处理先催办（bizNo=AFTER_SALE_REMIND:{ticketNo}）、
    48h 未处理由系统自动同意退款（复用商家人工审核内核，状态离开 PENDING 且落退款单号）。
  C 到货提醒：用户登记 → 商家采购入库的那一刻扇出站内信（bizNo 前缀 ARRIVAL_FIRED:）
    并注销订阅；库存确实加回去。
  D 绿色账本口径：折扣成交（discount_price 生效中）计入减碳账本，与镜像本轮对齐后的口径一致。

运行
----
    python tests/sla_ticket_arrival_green_e2e.py
    BASE=http://127.0.0.1:8091 MYSQL="mysql -uroot -p123456 fresh_ecommerce_rt14" \\
      python tests/sla_ticket_arrival_green_e2e.py
"""
import json
import os
import subprocess
import time
import urllib.error
import urllib.request

import fixture_product as fx

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://localhost:8081"
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

PASS = FAIL = 0
SKIPPED = []       # 前置不足导致整组没跑：必须显式登记并在汇总里判失败（静默 return 就是假绿）
CREATED_ORDER_NOS = []  # 自建夹具单号，仅用于统计与追溯
CREATED_TICKETS = []   # 本套件的工单夹具，收尾删行避免污染
CREATED_ORDERS = []    # 本套件造的订单号（只登记，不删：删单会造出无主子行）
CREATED_PAYMENTS = [] # 为「额度耗尽」前置插入的已退流水，收尾删除
CREATED_FIXTURE_PRODUCTS = []  # C 组自备的断货商品，收尾交给 fixture_product.dispose
CREATED_REMINDERS = [] # 本套件挂的临期折扣记录，收尾删除避免影响别的套件定价
CREATED_SUPPLIERS = [] # 自建的一次性供应商夹具（种子库无供应商时兜底），收尾删除


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=25) as x:
            return json.loads(x.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return json.loads(raw)
        except Exception:
            return {"code": e.code, "message": raw[:120]}
    except Exception as e:
        return {"code": 0, "message": str(e)}


def db(sql):
    out = subprocess.run(MYSQL.split() + ["-N", "--default-character-set=utf8", "-e", sql],
                         capture_output=True, timeout=30)
    if out.returncode != 0:
        raise RuntimeError("mysql 执行失败：%s\n%s"
                           % (sql, out.stderr.decode("utf-8", "ignore")))
    return out.stdout.decode("utf-8", "ignore").strip()


def scalar(sql, default=""):
    v = db(sql)
    return v if v else default


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-46s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-46s %s" % (name, detail))


def group(title):
    print("\n" + "=" * 100)
    print("【%s】" % title)


def login(username, password, role=None):
    b = {"username": username, "password": password}
    if role:
        b["role"] = role
    return (req("POST", "/auth/login", body=b).get("data") or {}).get("token")


def comp_sum(order_id):
    """该订单已发生的赔付流水合计（Java 侧赔付落成一条 payNo 前缀 COMP 的 payment）。"""
    v = scalar("SELECT COALESCE(SUM(amount),0) FROM payment WHERE order_id=%s "
               "AND pay_no LIKE 'COMP%%' AND status='REFUNDED'" % order_id, "0")
    try:
        return float(v)
    except ValueError:
        return 0.0


def tmp_user():
    """一次性下单账号：下单频控是「同一用户 10 秒 1 单」，复用种子 user 会和上一轮/并行套件撞窗口，
    表现成 C/D 组偶发红。每轮自注册一个，窗口互不影响。"""
    stamp = int(time.time() * 100) % 100000000
    uname = "rtz%08d" % stamp
    r = req("POST", "/auth/register", body={"username": uname, "password": "test123456",
                                            "nickname": "回归一次性账号",
                                            "phone": "189%08d" % (stamp % 100000000)})
    uid_new = r.get("data")
    if not isinstance(uid_new, int):
        return None, None, str(r.get("message") or r)[:60]
    tok = login(uname, "test123456")
    addr = req("POST", "/addresses", tok, {
        "receiver": "回归一次性收件人", "phone": "188%08d" % (stamp % 100000000),
        "province": "四川省", "city": "成都市", "district": "武侯区",
        "detail": "一次性回归地址 %d" % stamp, "inColdZone": 0, "unlocatable": 1})
    if addr.get("code") != 200:
        return tok, {}, uid_new, str(addr.get("message"))
    return tok, {"id": addr.get("data")}, uid_new, ""


def provision_orders(tok, addr_id, merchant_id, n):
    """自建 n 笔本店已支付订单，返回 (order_id, order_no, item_id, product_id, name, user_id, pay) 元组列表。

    A/B 两组都要「一分钱都没退过/赔过」的干净单。从库里挑会被上一轮消耗掉：
    实测连跑两轮后候选见底、脚本静默 return，断言数从 46 掉到 30 —— 那是假绿。
    每轮自己造单，跑多少次判据都一样。
    """
    got = []
    raw = db("SELECT id FROM product WHERE merchant_id=%s AND status=1 AND stock>=5 "
             "AND cold_chain_required<>1 AND price BETWEEN 20 AND 60 "
             "AND id NOT IN (SELECT product_id FROM presale_activity) "
             "AND NOT %s ORDER BY id" % (merchant_id, fx.FIXTURE_WHERE)).split("\n")
    picks = [int(x) for x in raw if x.strip().isdigit()]
    if not picks:
        return got
    for i in range(n):
        oid = no = None
        alt = 0            # 换到候选池里的第 alt 件商品
        waits = 0          # 同一件商品已等过的频控窗口数
        # 拒因要分两类处理：频控是「等一会儿就好」，业务门控（低于区域起送价、库存、限购）
        # 是「这件永远不行」。旧写法对同一件商品死等 5 轮再整段 break，于是池子里混进
        # 一件 25 元残留夹具就能把 5 笔压成 2 笔（实测：应 5 实得 2，46 条断言塌成 4 条）。
        while no is None and alt < len(picks) and waits <= 5:
            prod_id = picks[(i + alt) % len(picks)]
            r = req("POST", "/orders", tok, {"addressId": addr_id, "productId": prod_id,
                                             "quantity": 1, "remark": "超时处置回归夹具单%d" % (i + 1)})
            if r.get("code") == 200:
                oid = (r.get("data") or {}).get("id")
                no = (r.get("data") or {}).get("orderNo")
                break
            msg = str(r.get("message") or "")
            if "频繁" in msg and waits < 5:
                waits += 1
                time.sleep(11)
                continue
            print("    [换商品] id=%s 被拒：%s" % (prod_id, msg[:60]))
            alt += 1
            waits = 0
        if not no:
            break
        pay = req("POST", "/payments/create", tok, {"orderId": oid})
        pn = (pay.get("data") or {}).get("payNo")
        if pn:
            req("POST", "/payments/%s/confirm" % pn, tok, {})
        row = db("SELECT o.id, o.order_no, oi.id, oi.product_id, oi.product_name, o.user_id, o.pay_amount "
                 "FROM `order` o JOIN order_item oi ON oi.order_id=o.id WHERE o.order_no='%s' LIMIT 1" % no)
        parts = row.split("\t")
        if len(parts) >= 7:
            got.append(tuple(parts[:7]))
        CREATED_ORDER_NOS.append(no)
        time.sleep(11)
    return got


def notify_count(biz_no):
    return int(scalar("SELECT COUNT(*) FROM notification WHERE biz_no='%s'" % biz_no, "0") or 0)


def main():
    user_tok = login("user", "123456")
    shop_tok = login("shop", "123456", "MERCHANT")
    admin_tok = login("admin", "123456")
    check("登录 user / shop / admin", bool(user_tok and shop_tok and admin_tok))
    if not (user_tok and shop_tok and admin_tok):
        return 1
    utok, uaddr, tmp_uid, uerr = tmp_user()
    check("一次性下单账号就绪（避开跨轮 10 秒频控）", bool(utok and uaddr.get("id")), uerr)
    if not (utok and uaddr.get("id")):
        return 1
    mid = int(scalar("SELECT id FROM merchant WHERE user_id="
                     "(SELECT id FROM user WHERE username='shop')", "0"))
    uid = int(scalar("SELECT id FROM user WHERE username='user'", "0"))
    check("本店 merchant_id 就绪", mid > 0, "merchant=%s user=%s" % (mid, uid))

    # ================================================================
    group("A SLA 超时必赔：首扫即赔 / 重复扫描幂等 / 已告警未赔的单补赔")
    # 每轮自建 5 笔已支付单：A 用前 2 笔，B 用后 3 笔（从库里挑干净单会被上一轮消耗，
    # 实测连跑两轮后候选见底、脚本静默 return，断言数从 46 掉到 30 —— 那是假绿）。
    mine = provision_orders(utok, uaddr["id"], mid, 5)
    check("自建 5 笔已支付夹具单就绪（A 用 2 笔、B 用 3 笔）", len(mine) == 5, "实际 %d 笔" % len(mine))
    if len(mine) < 5:
        SKIPPED.append("A/B 两组（夹具单不足）")
        return 1
    # A 走「新建告警 + 赔付」，B 预置告警行（模拟上一轮只告警未赔）。
    # SlaAlertServiceImpl#scan 只捞 SHIPPED 单，且演示库多数单免运费，所以状态与运费都由夹具钉。
    oa, ob = int(mine[0][0]), int(mine[1][0])
    for oid in (oa, ob):
        db("UPDATE `order` SET status='SHIPPED', ship_time=DATE_SUB(NOW(), INTERVAL 2 HOUR), "
           "freight_amount=6.00, expected_arrival_time=DATE_SUB(NOW(), INTERVAL 40 MINUTE) "
           "WHERE id=%s" % oid)
    fa = float(scalar("SELECT freight_amount FROM `order` WHERE id=%s" % oa))
    fb = float(scalar("SELECT freight_amount FROM `order` WHERE id=%s" % ob))
    # 赔付在 Java 侧落成一条 payment（payNo 前缀 COMP、status=REFUNDED），
    # 镜像侧才是 order.compensateAmount 字段——金额证据按各自的落点取。
    ca0 = comp_sum(oa)
    cb0 = comp_sum(ob)
    db("INSERT INTO sla_alert (order_id, order_no, merchant_id, expected_arrival_time, "
       "overdue_minutes, status, created_at) SELECT id, order_no, merchant_id, "
       "expected_arrival_time, 40, 'PENDING', NOW() FROM `order` WHERE id=%s" % ob)
    check("夹具就绪：A 无告警、B 预置「已告警未赔」", True,
          "A=%s 运费%.2f B=%s 运费%.2f" % (oa, fa, ob, fb))

    r1 = req("POST", "/admin/sla-alerts/scan", admin_tok)
    check("手动触发 SLA 扫描返回成功", r1.get("code") == 200, "本轮新建告警 %s 条" % r1.get("data"))
    check("A 生成告警行", int(scalar("SELECT COUNT(*) FROM sla_alert WHERE order_id=%s" % oa, "0")) == 1)
    check("A 赔付通知落库（bizNo=SLA_COMPENSATE:A）",
          notify_count("SLA_COMPENSATE:%d" % oa) == 1)
    ca1 = comp_sum(oa)
    check("A 赔付流水金额等于一个运费", abs((ca1 - ca0) - fa) < 0.01, "%.2f → %.2f" % (ca0, ca1))
    check("A 用户收到「配送费已自动退回」站内信",
          int(scalar("SELECT COUNT(*) FROM notification WHERE user_id="
                     "(SELECT user_id FROM `order` WHERE id=%s) AND type='SLA' "
                     "AND title LIKE '%%超时%%'" % oa, "0")) >= 1)
    check("B 预置告警的单本轮补赔（赔付已与「是否新建告警」解耦）",
          notify_count("SLA_COMPENSATE:%d" % ob) == 1
          and abs(comp_sum(ob) - cb0 - fb) < 0.01,
          "B 赔付流水 %.2f → %.2f" % (cb0, comp_sum(ob)))
    check("B 没有因此新建第二条告警",
          int(scalar("SELECT COUNT(*) FROM sla_alert WHERE order_id=%s" % ob, "0")) == 1)

    r2 = req("POST", "/admin/sla-alerts/scan", admin_tok)
    ca2 = comp_sum(oa)
    cb2 = comp_sum(ob)
    check("重复扫描不二次赔付 A（幂等闸门拦住）",
          notify_count("SLA_COMPENSATE:%d" % oa) == 1 and abs(ca2 - ca1) < 0.005,
          "赔付流水 %.2f → %.2f" % (ca1, ca2))
    check("重复扫描不二次赔付 B",
          notify_count("SLA_COMPENSATE:%d" % ob) == 1 and abs(cb2 - (cb0 + fb)) < 0.005,
          "赔付额停在 %.2f" % cb2)
    check("重复扫描不重复建告警", r2.get("code") == 200 and (r2.get("data") or 0) == 0,
          "本轮新建 %s 条" % r2.get("data"))

    # ================================================================
    group("B 售后工单兜底：24h 催办 / 48h 系统自动同意")
    # 工单夹具直接用自建单（第 3~5 笔）：每笔都没退过也没赔过，剩余可赔额度=实付，
    # 不必再从库里挑（挑法会随轮次消耗，实测两轮后见底）。
    rows = mine[2:5]
    check("三笔无工单的已支付夹具单就绪", len(rows) == 3, "找到 %d 笔" % len(rows))
    if len(rows) < 3:
        SKIPPED.append("B 组（夹具单不足）")
        return 1
    stamp = int(time.time())
    # 0：49h 正常单 → 应自动同意；1：25h → 只催办；2：49h 且剩余额度已耗尽 → 应关单并交代。
    # 注意「申请额超过实付」不会关单：两侧内核都是封顶退（min(申请额, 剩余可赔)），
    # 只有剩余额度为 0 才走关单分支。
    plan = [(49, 0.5), (25, 0.5), (49, 0.5)]
    tickets = []
    for i, (oid, ono, item_id, pid, pname, owner_uid, pay) in enumerate(rows[:3]):
        no = "THRTZ%06d%d" % (stamp % 1000000, i)
        hours, ratio = plan[i]
        amount = round(float(pay) * ratio, 2)
        db("INSERT INTO aftersale_ticket (ticket_no, order_id, order_no, order_item_id, product_id, "
           "product_name, user_id, merchant_id, type, reason, quantity, apply_amount, status, "
           "auto_approved, risk_flag, sla_deadline, created_at) VALUES ('%s', %s, '%s', %s, %s, "
           "'%s', %s, %s, 'REFUND', '回归夹具：商家超时未处理', 1, %.2f, 'PENDING', 0, 0, "
           "DATE_ADD(NOW(), INTERVAL 48 HOUR), DATE_SUB(NOW(), INTERVAL %s HOUR))"
           % (no, oid, ono, item_id, pid, pname.replace("'", ""), owner_uid, mid, amount, hours))
        CREATED_TICKETS.append(no)
        tickets.append((no, oid, owner_uid, amount))
    # 把第 3 笔的剩余额度打到 0：compensableRemaining = 实付 − Σ(payment.refund_amount)，
    # 所以插一条等额已退流水即可复现「该单已全额退完」，与镜像 D1 用例同一前置。
    o3 = tickets[2]
    pay3 = float(scalar("SELECT pay_amount FROM `order` WHERE id=%s" % o3[1]))
    comp_no = "COMPRTZ%d" % (stamp % 1000000)
    db("INSERT INTO payment (pay_no, order_id, user_id, channel, amount, status, mock, created_at, "
       "refund_no, refund_amount, refund_time) VALUES ('%s', %s, %s, 'MOCK', %.2f, 'REFUNDED', 1, "
       "NOW(), 'RRTZ%d', %.2f, NOW())" % (comp_no, o3[1], o3[2], pay3, stamp % 1000000, pay3))
    CREATED_PAYMENTS.append(comp_no)
    check("第三笔订单剩余额度已置零（前置）",
          float(scalar("SELECT COALESCE(SUM(refund_amount),0) FROM payment WHERE order_id=%s"
                       % o3[1])) >= pay3 - 0.005, "实付 %.2f 已退满" % pay3)
    late, early, over = tickets[0], tickets[1], tickets[2]
    check("三笔 PENDING 工单就绪（49h / 25h / 49h 额度耗尽）", len(tickets) == 3,
          " %s / %s / %s" % (late[0], early[0], over[0]))

    r3 = req("POST", "/admin/refund-audit/scan", admin_tok)
    data = r3.get("data") or {}
    check("退款审核扫描返回四类计数", r3.get("code") == 200
          and {"reminded", "autoApproved", "ticketReminded", "ticketAutoApproved"} <= set(data),
          json.dumps(data, ensure_ascii=False))
    check("48h 工单被系统自动同意（离开 PENDING 且落退款单号）",
          scalar("SELECT status FROM aftersale_ticket WHERE ticket_no='%s'" % late[0]) != "PENDING"
          and scalar("SELECT COUNT(*) FROM aftersale_ticket WHERE ticket_no='%s' "
                     "AND refund_no IS NOT NULL" % late[0]) == "1",
          "状态=%s 退款单号=%s" % (scalar("SELECT status FROM aftersale_ticket WHERE ticket_no='%s'" % late[0]),
                                  scalar("SELECT refund_no FROM aftersale_ticket WHERE ticket_no='%s'" % late[0])))
    check("自动同意打上 auto_approved 标记",
          scalar("SELECT auto_approved FROM aftersale_ticket WHERE ticket_no='%s'" % late[0]) == "1")
    check("自动同意写了处理备注",
          "超时" in (scalar("SELECT handle_remark FROM aftersale_ticket WHERE ticket_no='%s'" % late[0])),
          scalar("SELECT handle_remark FROM aftersale_ticket WHERE ticket_no='%s'" % late[0])[:40])
    check("25h 工单仍等商家处理（只催办不越级同意）",
          scalar("SELECT status FROM aftersale_ticket WHERE ticket_no='%s'" % early[0]) == "PENDING")
    check("催办站内信落库（bizNo=AFTER_SALE_REMIND:工单号）",
          notify_count("AFTER_SALE_REMIND:%s" % early[0]) == 1)
    check("自动同意给用户发了结果通知",
          int(scalar("SELECT COUNT(*) FROM notification WHERE user_id=%s AND biz_no LIKE '%%:%s' "
                     "OR (user_id=%s AND title LIKE '%%售后工单%%' AND content LIKE '%%%s%%')"
                     % (late[2], late[0], late[2], late[0]), "0")) >= 1,
          "工单 %s 归属用户 %s" % (late[0], late[2]))
    over_status = scalar("SELECT status FROM aftersale_ticket WHERE ticket_no='%s'" % over[0])
    over_remark = scalar("SELECT handle_remark FROM aftersale_ticket WHERE ticket_no='%s'" % over[0])
    check("剩余额度已耗尽的超时工单被自动关单（不静默挂 PENDING）",
          over_status == "REJECTED", "状态=%s" % over_status)
    check("关单写了原因（额度口径可追溯）",
          "系统自动关闭工单" in (over_remark or ""), (over_remark or "")[:46])
    check("关单同时向用户发结果通知（bizNo=AFTER_SALE_AUTO:工单号）",
          notify_count("AFTER_SALE_AUTO:%s" % over[0]) == 1)
    r4 = req("POST", "/admin/refund-audit/scan", admin_tok)
    check("重复扫描不重复同意同一工单",
          (r4.get("data") or {}).get("ticketAutoApproved", 9) == 0,
          json.dumps(r4.get("data") or {}, ensure_ascii=False))

    # ================================================================
    group("C 到货提醒：登记 → 采购入库那一刻扇出并注销订阅")
    # 断货状态用「下单扣到 0」造，不手改 product.stock：
    # 库存与批次是一对不变式（SUM(product_batch.available_qty)=product.stock，由 batch_stock_e2e B1e 逐轮校验），
    # 只改 stock 会让下一轮 B1e 报 drift，看起来像 FEFO 缺陷。
    # 断货前置由夹具自备一件 3 件库存的商品（复用 tests/fixture_product.py，与其他套件同一建法）：
    # 抢库里的低库存商品会被上一轮自己吃光，实测第二轮就找不到候选、整组静默不跑。
    fxpid = fx.provision(db, merchant_id=mid, price=50.00, stock=3, name="到货提醒回归商品")
    if not fxpid:
        check("自备 3 件库存的断货前置商品", False, "fixture_product.provision 返回空")
        SKIPPED.append("C 组（夹具商品建不出来）")
        return 1
    CREATED_FIXTURE_PRODUCTS.append(int(fxpid))
    pid, qty0 = int(fxpid), 3
    addr = uaddr
    zero = {}
    for _ in range(4):
        zero = req("POST", "/orders", utok, {"addressId": addr.get("id"), "productId": pid,
                                                 "quantity": qty0, "remark": "到货提醒造断货"})
        if zero.get("code") == 200:
            break
        time.sleep(11)
    zero_no = (zero.get("data") or {}).get("orderNo") or ""
    if zero_no:
        CREATED_ORDERS.append(zero_no)
    check("整买清零库存造出断货前置", bool(zero_no)
          and float(scalar("SELECT stock FROM product WHERE id=%s" % pid)) == 0,
          zero.get("message") or "下单 %d 件后 stock=%s" % (qty0, scalar(
              "SELECT stock FROM product WHERE id=%s" % pid)))
    sub = req("POST", "/products/%d/arrival-reminder" % pid, utok)
    check("消费者登记到货提醒", sub.get("code") == 200, sub.get("message") or "")
    check("订阅站内信落库（bizNo=ARRIVAL:用户:商品）",
          notify_count("ARRIVAL:%d:%d" % (tmp_uid, pid)) >= 1)
    sup = scalar("SELECT id FROM supplier WHERE merchant_id=%s ORDER BY id LIMIT 1" % mid)
    if not sup.isdigit():
        sup = scalar("SELECT id FROM supplier ORDER BY id LIMIT 1")
    if not sup.isdigit():
        # 种子库不预置供应商（supplier 表初始为空），而上游套件会回收自建供应商：
        # 本套件自建一次性夹具并在收尾删除，避免 int('') 崩溃。
        _sname = "到货提醒夹具供应商 %d" % (int(time.time() * 1000) % 100000000)
        db("INSERT INTO supplier (merchant_id, name, contact, phone, remark) "
           "VALUES (%s, '%s', '回归联系人', '13700000000', 'arrival e2e 夹具')" % (mid, _sname))
        sup = scalar("SELECT id FROM supplier WHERE name='%s'" % _sname)
        if sup.isdigit():
            CREATED_SUPPLIERS.append(int(sup))
    if not sup.isdigit():
        SKIPPED.append("采购入库/到货提醒组（无可用供应商夹具）")
        return
    pc = req("POST", "/merchant/purchases", shop_tok,
             {"productId": pid, "quantity": 5, "supplierId": int(sup), "unitPrice": 12.00,
              "remark": "到货提醒回归入库"})
    purchase = (pc.get("data") or {})
    check("商家建采购单（待入库）", pc.get("code") == 200 and purchase.get("id"),
          pc.get("message") or "purchaseId=%s" % purchase.get("id"))
    before = float(scalar("SELECT stock FROM product WHERE id=%s" % pid))
    rc = req("POST", "/merchant/purchases/%s/receive" % purchase.get("id"), shop_tok)
    check("采购单入库成功", rc.get("code") == 200, rc.get("message") or "")
    after = float(scalar("SELECT stock FROM product WHERE id=%s" % pid))
    check("库存确实加回去（+5）", after - before == 5, "%.0f → %.0f" % (before, after))
    fired = int(scalar("SELECT COUNT(*) FROM notification WHERE biz_no LIKE 'ARRIVAL_FIRED:%d:%d:%%' "
                       % (tmp_uid, pid), "0"))
    check("断货→有货那一刻给用户扇出到货提醒", fired >= 1, "ARRIVAL_FIRED 通知 %d 条" % fired)
    pname = scalar("SELECT name FROM product WHERE id=%s" % pid).replace("'", "")
    check("到货提醒指向该商品",
          int(scalar("SELECT COUNT(*) FROM notification WHERE biz_no LIKE 'ARRIVAL_FIRED:%d:%d:%%' "
                     "AND content LIKE '%%%s%%'" % (tmp_uid, pid, pname), "0")) >= 1, pname[:20])
    check("订阅已注销（同一订阅不反复轰炸）",
          notify_count("ARRIVAL:%d:%d" % (tmp_uid, pid)) == 0,
          "剩余 ARRIVAL 订阅 %d 条" % notify_count("ARRIVAL:%d:%d" % (tmp_uid, pid)))
    if zero_no:
        req("POST", "/orders/%s/cancel" % zero_no, utok, {"reason": "到货提醒回归收尾"})
        check("清零单已取消（库存回补，不留悬挂待支付单）",
              scalar("SELECT status FROM `order` WHERE order_no='%s'" % zero_no) == "CANCELLED")

    group("D 绿色账本口径：有生效折扣记录且成交价=折扣价才计入减碳")
    # Java 侧折扣不落 product 列（product 没有 discount_price），判据在 discount_reminder 表：
    # 状态 1 且时间窗生效 → 该商品的行按「成交价 == 折扣价(±0.02) 或 折扣价×会员折」计入。
    # 镜像本轮补的正是这条口径（以前只认 dynamicPrice），这里把 Java 侧的判据钉住做对照。
    prod = db("SELECT id, price FROM product WHERE merchant_id=%s AND status=1 AND stock>=10 "
              "AND cold_chain_required<>1 AND id NOT IN (SELECT product_id FROM presale_activity) "
              "ORDER BY id LIMIT 1" % mid).split("	")
    if len(prod) < 2 or not prod[0].isdigit():
        check("本店有可下单的在售常温商品", False, "没找到 stock>=10 的在售品")
        SKIPPED.append("D 组（无可用折扣商品）")
        return 1
    pid2 = int(prod[0])
    line_price = float(prod[1])
    reminder = int(time.time()) % 1000000
    db("INSERT INTO discount_reminder (product_id, original_price, discount_rate, discount_price, "
       "reason, start_time, end_time, status, created_at) VALUES (%d, %.2f, 0.70, %.2f, "
       "'回归夹具：临期折扣', DATE_SUB(NOW(), INTERVAL 1 HOUR), DATE_ADD(NOW(), INTERVAL 2 DAY), "
       "1, NOW())" % (pid2, round(line_price / 0.7, 2), line_price))
    CREATED_REMINDERS.append(pid2)
    addr = uaddr
    g0 = int(scalar("SELECT COUNT(*) FROM green_ledger", "0"))
    od = {}
    for _ in range(4):
        od = req("POST", "/orders", utok, {"addressId": addr.get("id"), "productId": pid2,
                                               "quantity": 2, "remark": "绿色账本口径回归"})
        if od.get("code") == 200:
            break
        time.sleep(11)
    order = od.get("data") or {}
    if order.get("orderNo"):
        CREATED_ORDERS.append(order["orderNo"])
    check("折扣商品下单成功", bool(order.get("orderNo")), od.get("message") or order.get("orderNo"))
    if order.get("orderNo"):
        pay = req("POST", "/payments/create", utok, {"orderId": order.get("id")})
        pn = (pay.get("data") or {}).get("payNo")
        cf = req("POST", "/payments/%s/confirm" % pn, utok, {}) if pn else {"code": 500}
        check("支付成功（账本在支付确认时记账）", cf.get("code") == 200, cf.get("message") or "")
        rows_g = int(scalar("SELECT COUNT(*) FROM green_ledger WHERE order_no='%s'"
                            % order["orderNo"], "0"))
        check("折扣成交进入绿色账本（与镜像对齐后的口径一致）", rows_g >= 1,
              "命中 %d 行，全表 %d → %s" % (rows_g, g0, scalar("SELECT COUNT(*) FROM green_ledger")))
        check("账本带得上件数与重量（不是空壳行）",
              int(scalar("SELECT COUNT(*) FROM green_ledger WHERE order_no='%s' "
                         "AND items_count>0 AND weight_kg>0" % order["orderNo"], "0")) >= 1)
        gv = req("GET", "/member/green", utok)
        check("绿色账本读接口能查到这笔", gv.get("code") == 200
              and order["orderNo"] in json.dumps(gv.get("data") or {}, ensure_ascii=False),
              "totals=%s" % json.dumps((gv.get("data") or {}).get("totals", {}), ensure_ascii=False)[:70])
        # 反证：没有生效折扣记录时不计入（把夹具撤掉再下一单，账本不该多行）
        db("DELETE FROM discount_reminder WHERE product_id=%d" % pid2)
        time.sleep(11)
        od2 = req("POST", "/orders", utok, {"addressId": addr.get("id"), "productId": pid2,
                                                "quantity": 2, "remark": "绿色账本反证"})
        o2 = od2.get("data") or {}
        if o2.get("orderNo"):
            CREATED_ORDERS.append(o2["orderNo"])
            pn2 = (req("POST", "/payments/create", utok, {"orderId": o2.get("id")}).get("data") or {}).get("payNo")
            if pn2:
                req("POST", "/payments/%s/confirm" % pn2, utok, {})
            check("撤掉折扣记录后同商品成交不计入（判据不是「有商品就算」）",
                  int(scalar("SELECT COUNT(*) FROM green_ledger WHERE order_no='%s'"
                             % o2["orderNo"], "0")) == 0, o2["orderNo"])
        else:
            check("反证单创建成功", False, od2.get("message") or "")
    return 0


if __name__ == "__main__":
    code = 1
    try:
        code = main()
    finally:
        for fpid in CREATED_FIXTURE_PRODUCTS:
            mode, clean = fx.dispose(db, fpid)
            check("夹具商品已回收（id=%s→%s）" % (fpid, mode), clean)
        for pn in CREATED_PAYMENTS:
            db("DELETE FROM payment WHERE pay_no='%s'" % pn)
        if CREATED_PAYMENTS:
            check("夹具已退流水已回收", int(scalar("SELECT COUNT(*) FROM payment WHERE pay_no IN (%s)"
                  % ",".join("'%s'" % x for x in CREATED_PAYMENTS), "0")) == 0)
        for sid in CREATED_SUPPLIERS:
            db("DELETE FROM supplier WHERE id=%d" % sid)
        if CREATED_SUPPLIERS:
            left_s = int(scalar("SELECT COUNT(*) FROM supplier WHERE id IN (%s)"
                                % ",".join(str(x) for x in CREATED_SUPPLIERS), "0"))
            check("夹具供应商已回收", left_s == 0, "残留 %d" % left_s)
        for pid in CREATED_REMINDERS:
            db("DELETE FROM discount_reminder WHERE product_id=%d" % pid)
        if CREATED_REMINDERS:
            left_r = int(scalar("SELECT COUNT(*) FROM discount_reminder WHERE product_id IN (%s)"
                                % ",".join(str(x) for x in CREATED_REMINDERS), "0"))
            check("夹具临期折扣记录已回收", left_r == 0, "残留 %d" % left_r)
        for no in CREATED_TICKETS:
            db("DELETE FROM aftersale_ticket WHERE ticket_no='%s'" % no)
        left = int(scalar("SELECT COUNT(*) FROM aftersale_ticket WHERE ticket_no IN (%s)"
                          % ",".join("'%s'" % x for x in CREATED_TICKETS), "0")) if CREATED_TICKETS else 0
        if CREATED_TICKETS:
            check("夹具工单已回收（%d 笔）" % len(CREATED_TICKETS), left == 0, "残留 %d" % left)
        if SKIPPED:
            print("\033[31m[未执行组]\033[0m %s" % "、".join(SKIPPED))
        ok = FAIL == 0 and not SKIPPED
        color = "\033[32m" if ok else "\033[31m"
        print("\n" + "=" * 100)
        print("%ssla_ticket_arrival_green_e2e 结果：PASS %d / FAIL %d / 未执行组 %d\033[0m"
              % (color, PASS, FAIL, len(SKIPPED)))
    raise SystemExit(code or (0 if (FAIL == 0 and not SKIPPED) else 1))
