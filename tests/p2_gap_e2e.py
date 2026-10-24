#!/usr/bin/env python3
"""鲜达生鲜 · P2 四项业务缺口专项回归（零依赖，仅用标准库）。

覆盖（对应 docs/business-capability-audit.md 的 P2-1~P2-4）：
    P2-1 商家主动取消/缺货关单：待支付直接取消、已支付未发货取消即退款、已发货拒绝、越权拒绝
    P2-2 支付确认前复查商品：商品下架后支付被拒，且订单自动取消、库存回补（不悬挂）
    P2-3 站内信触达：支付成功 / 已发货 / 退款完成 三条通知均落库且幂等
    P2-4 会员资产约束：积分到期核销（余额扣减 + EXPIRE 流水）、等级按成长值降级 + 站内信

运行
----
    python tests/p2_gap_e2e.py
    BASE=http://localhost:8081 API_PREFIX=/api python tests/p2_gap_e2e.py

环境变量
--------
    BASE        后端根地址（默认 http://localhost:8081）
    API_PREFIX  接口前缀（默认 /api）
    MYSQL       校验用命令（默认 "mysql -uroot -p123456 fresh_ecommerce"）
"""
import atexit
import json
import os
import subprocess
import time
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

PASS = FAIL = 0


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=20) as x:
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
    """执行 SQL 并返回首行首列（Windows 下 mysql 输出 GBK，统一按 utf-8 宽松解码）。"""
    try:
        out = subprocess.run(MYSQL.split() + ["-N", "--default-character-set=utf8", "-e", sql],
                             capture_output=True, timeout=25)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-44s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-44s %s" % (name, detail))


def group(title):
    print("\n" + "=" * 92)
    print("【%s】" % title)


def login(username, password, role=None):
    body = {"username": username, "password": password}
    if role:
        body["role"] = role
    r, _ = req("POST", "/auth/login", body=body)
    return ((r.get("data") or {}).get("token")) or None


def create_order_with_retry(token, body, retries=3):
    """命中 10s 下单频控时等一个窗口后重试（与 scenario_business / refund_e2e 同范式）。"""
    r = {}
    for i in range(retries):
        r, _ = req("POST", "/orders", token, body)
        if r.get("code") == 200:
            return r
        if "下单过于频繁" in (r.get("message") or "") and i < retries - 1:
            time.sleep(11)
            continue
        return r
    return r


def pick_product_id():
    """按项目固化规则选品：非预售 + 库存足 + 单价过起送价。"""
    presale = db("SELECT GROUP_CONCAT(product_id) FROM presale_activity "
                 "WHERE end_time > NOW()") or "0"
    pid = db("SELECT id FROM product WHERE status=1 AND stock>=30 AND price>=50 "
             "AND cold_chain_required=0 AND id NOT IN (%s) "
             "ORDER BY sales DESC, id DESC LIMIT 1" % presale)
    if not pid:
        pid = db("SELECT id FROM product WHERE status=1 AND stock>=30 AND price>=50 "
                 "AND id NOT IN (%s) ORDER BY sales DESC, id DESC LIMIT 1" % presale)
    return int(pid) if pid.strip().isdigit() else None


def pay_order(tok, order):
    r, _ = req("POST", "/payments/create", tok, {"orderId": order["id"]})
    pay_no = (r.get("data") or {}).get("payNo")
    if not pay_no:
        return None, r
    r2, _ = req("POST", "/payments/%s/confirm" % pay_no, tok)
    return pay_no, r2


def main():
    user_tok = login("user", "123456")
    shop_tok = login("shop", "123456", "MERCHANT")
    shop2_tok = login("shop2", "123456", "MERCHANT")
    admin_tok = login("admin", "123456", "ADMIN")
    check("登录 user / shop / shop2 / admin",
          all([user_tok, shop_tok, shop2_tok, admin_tok]))
    if not all([user_tok, shop_tok, shop2_tok, admin_tok]):
        return

    uid = db("SELECT id FROM user WHERE username='user'")
    r, _ = req("GET", "/addresses", user_tok)
    addrs = r.get("data") or []
    addr_id = addrs[0]["id"] if addrs else None
    if not addr_id:
        # 测试地址须显式声明冷链覆盖（成都属冷链区），否则冷链品下单会被拦
        r2, _ = req("POST", "/addresses", user_tok, {
            "receiver": "P2 测试", "phone": "13800000009",
            "province": "四川省", "city": "成都市", "district": "武侯区",
            "detail": "测试路 9 号", "isDefault": 1, "inColdZone": 1})
        addr_id = (r2.get("data") or {}).get("id")
    pid = pick_product_id()
    check("准备：收货地址 + 测试商品", bool(addr_id and pid),
          "addrId=%s productId=%s" % (addr_id, pid))
    if not (addr_id and pid):
        return

    # 半小时达开关：营业时段（08:00-22:00）内、地址落在支持半小时达的配送区时，
    # 支付成功即自动拣货（PAID→SHIPPED），会破坏「已支付未发货」「部分退款后仍可发货」
    # 等用例的前提。测试期临时关闭测试商品所属商家的半小时达，脚本结束（含异常退出）
    # 由 atexit 自动恢复，避免污染演示环境。
    target_mid = db("SELECT merchant_id FROM product WHERE id=%s" % pid)
    half_before = db("SELECT half_hour_enabled FROM merchant WHERE id=%s" % target_mid) or "0"
    if str(target_mid).strip().isdigit() and half_before == "1":
        db("UPDATE merchant SET half_hour_enabled=0 WHERE id=%s" % target_mid)
        atexit.register(lambda: db("UPDATE merchant SET half_hour_enabled=1 WHERE id=%s" % target_mid))
        print("  \033[33m[INFO]\033[0m 测试期临时关闭商家 %s 的半小时达（支付即拣货会改变订单状态），"
              "脚本结束自动恢复" % target_mid)

    order_ids = []   # 清理用（保留订单数据便于人工复核，仅记录）

    # ==================================================================
    group("P2-1 商家主动取消（缺货关单）：已支付未发货 → 取消即退款")
    # 库存基线必须取在下单之前：下单即预占，取消后应回到这个值
    stock_before = db("SELECT stock FROM product WHERE id=%d" % pid)
    r = create_order_with_retry(user_tok, {
        "addressId": addr_id, "productId": pid, "quantity": 1, "remark": "P2-1 商家关单"})
    o1 = r.get("data") or {}
    no1 = o1.get("orderNo")
    check("创建订单 1", bool(no1), no1 or (r.get("message") or ""))
    if not no1:
        return
    pay_no1, pr = pay_order(user_tok, o1)
    check("订单 1 支付成功", (pr.get("data") or {}).get("status") == "SUCCESS",
          "payNo=%s" % pay_no1)

    r, _ = req("POST", "/merchant/orders/%s/cancel" % no1, shop_tok,
               {"reason": "缺货，无法履约"})
    check("商家取消已支付订单", r.get("code") == 200, r.get("message") or "")

    r, _ = req("GET", "/orders/%s" % no1, user_tok)
    od = r.get("data") or {}
    check("订单 1 状态=已取消", od.get("status") == "CANCELLED", od.get("status"))
    check("订单 1 退款状态=已退款", od.get("refundStatus") == "REFUNDED", od.get("refundStatus"))
    check("取消原因标注商家关单", "商家取消" in (od.get("cancelReason") or ""),
          od.get("cancelReason"))
    check("审核备注标注商家主动关单",
          "商家主动关单" in (od.get("refundAuditRemark") or ""), od.get("refundAuditRemark"))
    check("支付单已退款",
          db("SELECT status FROM payment WHERE pay_no='%s'" % pay_no1) == "REFUNDED")
    check("库存已回补", db("SELECT stock FROM product WHERE id=%d" % pid) == stock_before,
          "%s -> %s" % (stock_before, db("SELECT stock FROM product WHERE id=%d" % pid)))

    group("P2-1 商家主动取消：已发货订单必须拒绝 / 跨店越权必须拒绝")
    r = create_order_with_retry(user_tok, {
        "addressId": addr_id, "productId": pid, "quantity": 1, "remark": "P2-1 已发货守卫"})
    o2 = r.get("data") or {}
    no2 = o2.get("orderNo")
    pay_no2, pr = pay_order(user_tok, o2) if no2 else (None, {})
    check("创建并支付订单 2", bool(no2) and (pr.get("data") or {}).get("status") == "SUCCESS",
          no2 or "")

    if no2:
        r, _ = req("POST", "/merchant/orders/%s/cancel" % no2, shop2_tok, {"reason": "越权测试"})
        check("他店商家取消被拒（数据隔离）", r.get("code") != 200, r.get("message") or "")

        r, _ = req("POST", "/orders/%s/ship" % no2, shop_tok)
        shipped = r.get("code") == 200
        check("商家发货订单 2", shipped, r.get("message") or "")
        if shipped:
            r, _ = req("POST", "/merchant/orders/%s/cancel" % no2, shop_tok, {"reason": "已发货想撤回"})
            check("已发货订单禁止商家直接取消", r.get("code") != 200,
                  (r.get("message") or "")[:60])

    # ==================================================================
    group("P2-2 支付确认前复查商品：下架后支付被拒并自动取消、库存回补")
    stock_before2 = db("SELECT stock FROM product WHERE id=%d" % pid)
    r = create_order_with_retry(user_tok, {
        "addressId": addr_id, "productId": pid, "quantity": 1, "remark": "P2-2 支付前校验"})
    o3 = r.get("data") or {}
    no3 = o3.get("orderNo")
    check("创建订单 3（未支付）", bool(no3), no3 or (r.get("message") or ""))
    if no3:
        sold_at = db("SELECT stock FROM product WHERE id=%d" % pid)
        db("UPDATE product SET status=0 WHERE id=%d" % pid)
        try:
            pay_no3, pr3 = pay_order(user_tok, o3)
            msg = pr3.get("message") or ""
            check("商品已下架时支付被拒", pr3.get("code") != 200, msg[:70])
            check("拒绝原因点明商品失效", ("下架" in msg or "失效" in msg), msg[:70])
            r, _ = req("GET", "/orders/%s" % no3, user_tok)
            od3 = r.get("data") or {}
            check("订单 3 已自动取消（不悬挂）", od3.get("status") == "CANCELLED", od3.get("status"))
            check("支付单置为失败",
                  db("SELECT status FROM payment WHERE pay_no='%s'" % pay_no3) == "FAILED",
                  db("SELECT status FROM payment WHERE pay_no='%s'" % pay_no3))
            check("库存已回补", db("SELECT stock FROM product WHERE id=%d" % pid) == stock_before2,
                  "%s -> %s" % (stock_before2, db("SELECT stock FROM product WHERE id=%d" % pid)))
            # 支付确认幂等：再次确认仍应被拒（订单已取消）
            r, _ = req("POST", "/payments/%s/confirm" % pay_no3, user_tok)
            check("已取消订单再次确认支付仍被拒", r.get("code") != 200, (r.get("message") or "")[:50])
        finally:
            db("UPDATE product SET status=1 WHERE id=%d" % pid)
            check("测试商品状态已恢复", db("SELECT status FROM product WHERE id=%d" % pid) == "1",
                  "sales unchanged=%s" % (sold_at or "-"))

    # ==================================================================
    group("P2-3 站内信触达：支付成功 / 已发货 / 退款完成")
    check("支付成功通知已生成（PAID:订单号）",
          db("SELECT COUNT(*) FROM notification WHERE biz_no='PAID:%s'" % no1) == "1")
    if no2:
        check("已发货通知已生成（SHIPPED:订单号）",
              db("SELECT COUNT(*) FROM notification WHERE biz_no='SHIPPED:%s'" % no2) == "1")
    check("退款完成通知已生成（REFUND_DONE:订单号）",
          db("SELECT COUNT(*) FROM notification WHERE biz_no='REFUND_DONE:%s'" % no1) == "1")
    check("通知文案含退款金额与原因",
          db("SELECT COUNT(*) FROM notification WHERE biz_no='REFUND_DONE:%s' "
             "AND content LIKE '%%退款%%' AND content LIKE '%%缺货%%'" % no1) == "1")
    # 幂等：重复退款不会重复通知（CAS 已挡住，这里验证唯一键兜底）
    dup = db("SELECT COUNT(*) FROM (SELECT biz_no FROM notification WHERE biz_no IS NOT NULL "
             "GROUP BY biz_no HAVING COUNT(*)>1) t")
    check("同 bizNo 通知唯一（无重复行）", dup == "0", "重复组数=%s" % (dup or "?"))

    # ==================================================================
    group("P2-4 积分到期核销：扣减余额 + EXPIRE 流水 + 站内信")
    points_before = int(db("SELECT points FROM user WHERE id=%s" % uid) or 0)
    stamp = str(int(time.time()))
    # 造一条「昨天就到期」的 EARN 流水（10 分），模拟历史积分自然到期
    db("INSERT INTO points_ledger (user_id, change_type, points, balance, biz_no, remark, "
       "expire_at, expired, created_at) VALUES (%s, 'EARN', 10, %d, 'P2TEST_EXPIRE_%s', "
       "'P2 测试：已到期积分', DATE_SUB(NOW(), INTERVAL 1 DAY), 0, DATE_SUB(NOW(), INTERVAL 366 DAY))"
       % (uid, points_before, stamp))
    ledger_id = db("SELECT id FROM points_ledger WHERE biz_no='P2TEST_EXPIRE_%s'" % stamp)
    check("构造已到期积分流水", bool(ledger_id), "ledgerId=%s pointsBefore=%d" % (ledger_id, points_before))

    r, _ = req("POST", "/admin/points/expire-scan", admin_tok)
    check("管理端触发到期扫描", r.get("code") == 200, "本轮核销 %s 分" % (r.get("data")))

    expired_row = db("SELECT CONCAT(change_type, '|', points, '|', expired) FROM points_ledger "
                     "WHERE biz_no='EXPIRE:%s'" % ledger_id)
    check("生成 EXPIRE 流水（10 分）", expired_row.startswith("EXPIRE|10|1"), expired_row or "<无>")
    check("原流水标记已核销", db("SELECT expired FROM points_ledger WHERE id=%s" % ledger_id) == "1")
    points_after = int(db("SELECT points FROM user WHERE id=%s" % uid) or 0)
    check("用户积分余额已扣减 10", points_after == points_before - 10,
          "%d -> %d" % (points_before, points_after))
    check("积分到期站内信已生成",
          db("SELECT COUNT(*) FROM notification WHERE biz_no='POINTS_EXPIRE:%s'" % ledger_id) == "1")

    # 幂等：重复扫描不应二次扣减
    req("POST", "/admin/points/expire-scan", admin_tok)
    check("重复扫描不重复扣减",
          int(db("SELECT points FROM user WHERE id=%s" % uid) or 0) == points_after,
          "余额仍为 %d" % points_after)
    # 还原余额，保证测试可反复执行且不污染演示数据
    db("UPDATE user SET points=%d WHERE id=%s" % (points_before, uid))

    group("P2-4 会员等级重算：成长值下降 → 自动降级 + 站内信")
    old_growth = db("SELECT growth FROM user WHERE id=%s" % uid)
    old_level = db("SELECT member_level_id FROM user WHERE id=%s" % uid)
    db("UPDATE user SET growth=0, member_level_id=3 WHERE id=%s" % uid)
    try:
        r, _ = req("POST", "/admin/member-level/review", admin_tok)
        check("管理端触发等级重算", r.get("code") == 200, "变更 %s 人" % (r.get("data")))
        check("等级已回落到普通会员（growth=0 → level 1）",
              db("SELECT member_level_id FROM user WHERE id=%s" % uid) == "1",
              "level=%s" % db("SELECT member_level_id FROM user WHERE id=%s" % uid))
        check("降级站内信已生成",
              db("SELECT COUNT(*) FROM notification WHERE user_id=%s AND title='会员等级调整' "
                 "AND biz_no LIKE 'LEVEL_DOWN:%%'" % uid) >= "1")
        # 幂等：等级已是目标档位，再次重算不应产生新通知
        before_cnt = db("SELECT COUNT(*) FROM notification WHERE biz_no LIKE 'LEVEL_DOWN:%%' "
                        "AND user_id=%s" % uid)
        req("POST", "/admin/member-level/review", admin_tok)
        check("等级一致时不重复通知",
              db("SELECT COUNT(*) FROM notification WHERE biz_no LIKE 'LEVEL_DOWN:%%' "
                 "AND user_id=%s" % uid) == before_cnt)
    finally:
        db("UPDATE user SET growth=%s, member_level_id=%s WHERE id=%s"
           % (old_growth or 0, old_level or 1, uid))
        check("测试账号成长值/等级已还原",
              db("SELECT CONCAT(growth, '|', member_level_id) FROM user WHERE id=%s" % uid)
              == "%s|%s" % (old_growth or 0, old_level or 1))

    print("\n" + "=" * 92)
    print("\033[36m p2_gap_e2e 结果：PASS %d / FAIL %d \033[0m" % (PASS, FAIL))
    print("=" * 92)


if __name__ == "__main__":
    main()
