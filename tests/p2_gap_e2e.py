#!/usr/bin/env python3
"""鲜达生鲜 · P2 四项业务缺口专项回归（零依赖，仅用标准库）。

覆盖（对应 docs/business-capability-audit.md 的 P2-1~P2-4）：
    P2-1 商家主动取消/缺货关单：待支付直接取消、已支付未发货取消即退款、已发货拒绝、越权拒绝
    P2-2 支付确认前复查商品：商品下架后支付被拒，且订单自动取消、库存回补（不悬挂）
    P2-3 站内信触达：支付成功 / 已发货 / 退款完成 三条通知均落库且幂等
    P2-4 会员资产约束：积分到期核销（余额扣减 + EXPIRE 流水）、等级按成长值降级 + 站内信
    P2-5 覆盖补测：售后凭证/工单、拣货称重、采购统计、复购提醒、推荐漏斗，
         以及 10-28 新增的购物车搭配购（GET /cart/recommend）与商家售后处理
         （POST /merchant/aftersale/{ticketNo}/handle，含列表/详情工单可见性、CAS 防重复退款）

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
import random
import re
import struct
import subprocess
import time
import urllib.error
import urllib.request
import zlib

import fixture_product as fx

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")
ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

PASS = FAIL = 0
# 目录池为空时自建顶上的夹具商品，收尾统一回收
FIXTURE_PRODUCT_IDS = []


def dispose_fixture_products():
    for fpid in FIXTURE_PRODUCT_IDS:
        mode, ok = fx.dispose(db, fpid)
        check("自备夹具商品已回收（id=%s→%s）" % (fpid, mode), ok)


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
        hit = r.get("message") or ""
        # 同一个频控闸门有两种文案：无待支付单时报「下单过于频繁」，
        # 有待支付单时报「你刚刚已提交成功…」（OrderServiceImpl.java:238/241），两者都要重试。
        if ("下单过于频繁" in hit or "刚刚已提交成功" in hit) and i < retries - 1:
            time.sleep(11)
            continue
        return r
    return r


def pick_product_id():
    """按项目固化规则选品：非预售 + 库存足 + 单价过起送价；池子空了自建夹具顶上。

    stock>=30 不是随手写的：本套件一轮要下十几单且库存不归还，门槛须留消耗量级的冗余。
    但库存/冷链/预售/在售态都是随轮次变化的量（别的套件会下架改价、种子把商品置成预售），
    压门槛救不了空池子——这时自建一件 69.90 元、库存 500 的常温商品，收尾由 fx.dispose
    回收（见台账 ㉗/㉘）。
    """
    pid = (fx.pick(db, min_price=50, min_stock=30)
           or fx.pick(db, min_price=50, min_stock=30, allow_cold=True))
    if pid:
        return pid
    pid = fx.provision(db, price=69.90, stock=500, name="缺口回归商品")
    if pid:
        FIXTURE_PRODUCT_IDS.append(pid)
        atexit.register(dispose_fixture_products)
    return pid


def pay_order(tok, order):
    r, _ = req("POST", "/payments/create", tok, {"orderId": order["id"]})
    pay_no = (r.get("data") or {}).get("payNo")
    if not pay_no:
        return None, r
    r2, _ = req("POST", "/payments/%s/confirm" % pay_no, tok)
    return pay_no, r2


def png_bytes(width=64, height=64):
    """内存生成纯色 PNG（售后凭证只要求可解码，不强制尺寸）"""
    raw = b"".join(b"\x00" + b"\x2e\x8b\x57" * width for _ in range(height))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr)
            + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


def upload_file(path, token, content, filename="evidence.png"):
    boundary = "----FreshP2%d" % random.randint(100000, 999999)
    head = ('--%s\r\nContent-Disposition: form-data; name="file"; filename="%s"\r\n'
            'Content-Type: image/png\r\n\r\n' % (boundary, filename)).encode()
    tail = ("\r\n--%s--\r\n" % boundary).encode()
    r = urllib.request.Request(API + path, data=head + content + tail, method="POST")
    r.add_header("Content-Type", "multipart/form-data; boundary=" + boundary)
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


def main():
    user_tok = login("user", "123456")
    shop_tok = login("shop", "123456", "MERCHANT")
    shop2_tok = login("shop2", "123456", "MERCHANT")
    admin_tok = login("admin", "123456", "ADMIN")
    check("登录 user / shop / shop2 / admin",
          all([user_tok, shop_tok, shop2_tok, admin_tok]))
    if not all([user_tok, shop_tok, shop2_tok, admin_tok]):
        return

    # 配送渠道夹具：种子把 shop/shop2 设为 PLATFORM（平台运力自动履约，商家不可发货），
    # 本套件验证「商家发货 → 送达 → 确认收货」的 SELF 链路；临时改 SELF，退出时还原。
    _orig_channels = {}
    for _un in ("shop", "shop2"):
        _cur = (db("SELECT m.delivery_channel FROM merchant m JOIN user u ON m.user_id=u.id "
                   "WHERE u.username='%s'" % _un) or "").strip()
        if _cur and _cur != "SELF":
            _orig_channels[_un] = _cur
            db("UPDATE merchant m JOIN user u ON m.user_id=u.id SET m.delivery_channel='SELF' "
               "WHERE u.username='%s'" % _un)
    if _orig_channels:
        def _restore_channels(_orig=_orig_channels):
            for _k, _v in _orig.items():
                db("UPDATE merchant m JOIN user u ON m.user_id=u.id "
                   "SET m.delivery_channel='%s' WHERE u.username='%s'" % (_v, _k))
        atexit.register(_restore_channels)

    uid = db("SELECT id FROM user WHERE username='user'")
    r, _ = req("GET", "/addresses", user_tok)
    addrs = r.get("data") or []
    addr_id = addrs[0]["id"] if addrs else None
    if not addr_id:
        # 测试地址须显式声明冷链覆盖（成都属冷链区），否则冷链品下单会被拦
        r2, _ = req("POST", "/addresses", user_tok, {
            "receiver": "P2 测试", "phone": "13800000009",
            "province": "四川省", "city": "成都市", "district": "武侯区",
            "detail": "测试路 9 号", "isDefault": 1, "inColdZone": 1, "unlocatable": 1})
        addr_id = (r2.get("data") or {}).get("id")
    pid = pick_product_id()
    check("准备：收货地址 + 测试商品", bool(addr_id and pid),
          "addrId=%s productId=%s" % (addr_id, pid))
    if not (addr_id and pid):
        return

    # 冷链品兜底：上一轮 p3 会主动注入超温记录，而发货/下单按「最近三条任一超温」拦截。
    # 先补三轮正常采样，让本套件与历史数据、执行顺序无关。
    if db("SELECT cold_chain_required FROM product WHERE id=%s" % pid) == "1":
        for _ in range(3):
            req("POST", "/admin/cold-chain/sample", admin_tok, {})
        warn_left = db("SELECT COUNT(*) FROM (SELECT status FROM temperature_record "
                       "WHERE product_id=%s ORDER BY id DESC LIMIT 3) t WHERE status='WARN'" % pid)
        print("  \033[33m[INFO]\033[0m 选品为冷链品，已补 3 轮正常采样（最近三条 WARN 数=%s）" % warn_left)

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
    # 清理历史中断运行残留的待过期测试流水，否则本轮扫描会连它们一起核销，扣减差额断言抖动
    db("DELETE FROM points_ledger WHERE user_id=%s AND biz_no LIKE 'P2TEST_EXPIRE_%%' "
       "AND expired=0" % uid)
    # 造一条「昨天就到期」的 EARN 流水（10 分），模拟历史积分自然到期
    db("INSERT INTO points_ledger (user_id, change_type, points, balance, biz_no, remark, "
       "expire_at, expired, created_at) VALUES (%s, 'EARN', 10, %d, 'P2TEST_EXPIRE_%s', "
       "'P2 测试：已到期积分', DATE_SUB(NOW(), INTERVAL 1 DAY), 0, DATE_SUB(NOW(), INTERVAL 366 DAY))"
       % (uid, points_before, stamp))
    ledger_id = db("SELECT id FROM points_ledger WHERE biz_no='P2TEST_EXPIRE_%s'" % stamp)
    check("构造已到期积分流水", bool(ledger_id), "ledgerId=%s pointsBefore=%d" % (ledger_id, points_before))

    # 扫描是全局的：期望扣减额取该用户当前全部「已到期未核销」流水合计，
    # 既覆盖本条测试流水，也不会被真实环境里的其他到期流水带偏
    pending_pts = int(db("SELECT COALESCE(SUM(points),0) FROM points_ledger WHERE user_id=%s "
                         "AND change_type='EARN' AND expired=0 AND expire_at IS NOT NULL "
                         "AND expire_at <= NOW()" % uid) or 0)
    r, _ = req("POST", "/admin/points/expire-scan", admin_tok)
    check("管理端触发到期扫描", r.get("code") == 200, "本轮核销 %s 分" % (r.get("data")))

    expired_row = db("SELECT CONCAT(change_type, '|', points, '|', expired) FROM points_ledger "
                     "WHERE biz_no='EXPIRE:%s'" % ledger_id)
    check("生成 EXPIRE 流水（10 分）", expired_row.startswith("EXPIRE|10|1"), expired_row or "<无>")
    check("原流水标记已核销", db("SELECT expired FROM points_ledger WHERE id=%s" % ledger_id) == "1")
    points_after = int(db("SELECT points FROM user WHERE id=%s" % uid) or 0)
    check("用户积分余额已扣减 %d（到期流水合计）" % pending_pts,
          points_after == points_before - pending_pts,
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

    # ==================================================================
    group("P2-5 覆盖补测：售后凭证 / 我的工单 / 拣货称重 / 采购统计 / 复购提醒 / 推荐漏斗")

    # 我的售后工单（此前只测了提交工单，未测列表）
    r, _ = req("GET", "/aftersale/my", user_tok)
    check("我的售后工单列表可读", r.get("code") == 200 and isinstance(r.get("data"), list),
          "工单 %s 条" % len(r.get("data") or []))

    # 售后凭证上传：真图放行、伪装成 PNG 的文本必须被内容校验拦住
    r, _ = upload_file("/aftersale/evidence", user_tok, png_bytes())
    evidence_url = r.get("data") if isinstance(r.get("data"), str) else None
    check("售后凭证上传（真图）", r.get("code") == 200 and (evidence_url or "").startswith("/evidence/"),
          evidence_url or (r.get("message") or ""))
    r, _ = upload_file("/aftersale/evidence", user_tok, b"not-an-image", filename="fake.png")
    check("伪装 PNG 的文本被拒", r.get("code") != 200, r.get("message") or "")
    if evidence_url:
        fp = os.path.join(ROOT_DIR, "backend", "uploads", evidence_url.lstrip("/"))
        try:
            os.remove(fp)
        except OSError:
            pass

    # 拣货称重：本店可录、0 克拒绝、他店越权拒绝，结束后还原原值
    mid = db("SELECT id FROM merchant WHERE user_id=(SELECT id FROM user WHERE username='shop')")
    item_id = ""
    if mid.strip().isdigit():
        item_id = db("SELECT oi.id FROM order_item oi JOIN product p ON p.id=oi.product_id "
                     "WHERE p.merchant_id=%s ORDER BY oi.id DESC LIMIT 1" % mid)
    check("准备：取得本店订单明细", item_id.strip().isdigit(), "orderItemId=%s" % item_id)
    if item_id.strip().isdigit():
        old_w = db("SELECT IFNULL(actual_weight,'NULL') FROM order_item WHERE id=%s" % item_id)
        r, _ = req("POST", "/merchant/order-items/%s/weight" % item_id, shop_tok, {"actualWeight": 540})
        check("拣货实重录入成功", r.get("code") == 200, r.get("message") or "")
        check("实重已落库", db("SELECT actual_weight FROM order_item WHERE id=%s" % item_id) == "540")
        r, _ = req("POST", "/merchant/order-items/%s/weight" % item_id, shop_tok, {"actualWeight": 0})
        check("实重 0 克被拒", r.get("code") != 200, r.get("message") or "")
        r, _ = req("POST", "/merchant/order-items/%s/weight" % item_id, shop2_tok, {"actualWeight": 500})
        check("他店改本店订单实重被拒", r.get("code") != 200, r.get("message") or "")
        if old_w == "NULL":
            db("UPDATE order_item SET actual_weight=NULL WHERE id=%s" % item_id)
        else:
            db("UPDATE order_item SET actual_weight=%s WHERE id=%s" % (old_w, item_id))
        check("称重字段已还原",
              db("SELECT IFNULL(actual_weight,'NULL') FROM order_item WHERE id=%s" % item_id) == old_w)

    # 采购统计
    r, _ = req("GET", "/merchant/purchases/stats", shop_tok)
    d = r.get("data") or {}
    check("采购统计可读（金额/状态/排行/趋势）",
          r.get("code") == 200 and isinstance(d, dict) and "totalAmount" in d and "trend" in d,
          "pending=%s stocked=%s" % (d.get("pendingCount"), d.get("stockedCount")))

    # 复购提醒推送：可调用且重复调用幂等（bizNo 去重）
    r, _ = req("POST", "/repurchase/reminders/notify", user_tok)
    d = r.get("data") or {}
    check("复购提醒推送可调用", r.get("code") == 200 and "created" in d,
          "created=%s total=%s" % (d.get("created"), d.get("total")))
    r, _ = req("POST", "/repurchase/reminders/notify", user_tok)
    check("重复推送幂等（不再新增）", (r.get("data") or {}).get("created") == 0,
          "second created=%s" % (r.get("data") or {}).get("created"))

    # 推荐归因漏斗：管理员可读、匿名拒绝
    r, _ = req("GET", "/admin/stats/recommend-funnel?days=30", admin_tok)
    d = r.get("data") or {}
    check("推荐归因漏斗可读（曝光/点击/成交/推荐位）",
          r.get("code") == 200 and d.get("days") == 30 and "exposures" in d and "sources" in d,
          "曝光=%s 点击=%s 成交=%s" % (d.get("exposures"), d.get("clicks"), d.get("convertedOrders")))
    r, _ = req("GET", "/admin/stats/recommend-funnel?days=30")
    check("匿名读推荐漏斗被拒", r.get("code") != 200, r.get("message") or "")

    # ==================================================================
    group("P2-5 补测：购物车搭配购 / 商家售后工单处理（10-28 新增 Java 接口）")

    # 搭配购：加购后推荐「常一起买」，且不回推购物车内商品、limit 生效
    req("POST", "/cart", user_tok, {"productId": pid, "quantity": 1})
    r, _ = req("GET", "/cart", user_tok)
    cart_item_id = ""
    for it in (r.get("data") or []):
        if str(it.get("productId")) == str(pid):
            cart_item_id = it.get("id")
            break
    check("准备：购物车加购测试商品", bool(cart_item_id), "cartItemId=%s" % cart_item_id)
    r, _ = req("GET", "/cart/recommend?limit=4", user_tok)
    d = r.get("data") or {}
    rec_items = d.get("items") or []
    check("搭配购推荐可读", r.get("code") == 200 and isinstance(rec_items, list),
          "推荐 %d 条 · %s" % (len(rec_items), d.get("summary")))
    check("搭配购条目含 reason/strategy",
          all(it.get("reason") and it.get("strategy") for it in rec_items),
          rec_items[0].get("strategy") if rec_items else "")
    check("搭配购不回推购物车内商品",
          all(str(it.get("id")) != str(pid) for it in rec_items))
    r, _ = req("GET", "/cart/recommend?limit=1", user_tok)
    check("搭配购 limit 生效", len((r.get("data") or {}).get("items") or []) <= 1)
    if cart_item_id:
        req("DELETE", "/cart/%s" % cart_item_id, user_tok)

    # 商家售后处理：造一单已发货订单 → 用户申请（无凭证转人工）→ 商家同意 → 退款 + 站内信
    r = create_order_with_retry(user_tok, {
        "addressId": addr_id, "productId": pid, "quantity": 1, "remark": "P2-5 售后处理"})
    o4 = r.get("data") or {}
    no4 = o4.get("orderNo")
    check("创建订单 4（售后处理）", bool(no4), no4 or (r.get("message") or ""))
    if no4:
        pay_no4, pr4 = pay_order(user_tok, o4)
        check("订单 4 支付成功", (pr4.get("data") or {}).get("status") == "SUCCESS",
              "payNo=%s" % pay_no4)
        r, _ = req("POST", "/orders/%s/ship" % no4, shop_tok)
        check("订单 4 发货", r.get("code") == 200, r.get("message") or "")
        r, _ = req("POST", "/aftersale/apply", user_tok, {
            "orderNo": no4, "type": "OTHER", "quantity": 1,
            "reason": "P2-5 自动化回归：商品存在轻微瑕疵，请商家核实处理"})
        ticket_no = (r.get("data") or {}).get("ticketNo")
        check("售后申请提交", r.get("code") == 200 and bool(ticket_no), ticket_no or (r.get("message") or ""))
        if ticket_no:
            check("无凭证自动转人工（PENDING）",
                  db("SELECT status FROM aftersale_ticket WHERE ticket_no='%s'" % ticket_no) == "PENDING",
                  db("SELECT status FROM aftersale_ticket WHERE ticket_no='%s'" % ticket_no))

            r, _ = req("GET", "/merchant/orders?orderNo=%s" % no4, shop_tok)
            recs = (r.get("data") or {}).get("records") or []
            check("商家订单列表带 aftersalePending=true",
                  bool(recs) and recs[0].get("aftersalePending") is True,
                  "records=%d" % len(recs))
            r, _ = req("GET", "/merchant/orders/%s" % no4, shop_tok)
            d = r.get("data") or {}
            check("商家订单详情可见售后工单",
                  d.get("aftersalePending") is True
                  and any(t.get("ticketNo") == ticket_no for t in (d.get("aftersaleTickets") or [])))

            r, _ = req("POST", "/merchant/aftersale/%s/handle" % ticket_no, shop2_tok,
                       {"action": "APPROVE"})
            check("他店商家处理被拒（数据隔离）", r.get("code") != 200, r.get("message") or "")
            r, _ = req("POST", "/merchant/aftersale/%s/handle" % ticket_no, user_tok,
                       {"action": "APPROVE"})
            check("消费者处理售后被拒（角色）", r.get("code") != 200, r.get("message") or "")
            r, _ = req("POST", "/merchant/aftersale/%s/handle" % ticket_no, shop_tok,
                       {"action": "HACK", "remark": "P2-5 非法动作探针"})
            check("非法处理动作被拒", r.get("code") != 200, r.get("message") or "")

            r, _ = req("POST", "/merchant/aftersale/%s/handle" % ticket_no, shop_tok,
                       {"action": "APPROVE", "remark": "P2-5 测试同意退款"})
            check("商家同意退款", r.get("code") == 200, r.get("message") or "")
            row = db("SELECT CONCAT(status, '|', IFNULL(refund_no,''), '|', IFNULL(handle_remark,'')) "
                     "FROM aftersale_ticket WHERE ticket_no='%s'" % ticket_no)
            check("工单状态=REFUNDED 且有退款单号", row.startswith("REFUNDED|R"), row)
            check("商家处理备注落库", "P2-5 测试同意退款" in row)
            check("同意退款站内信已生成",
                  db("SELECT COUNT(*) FROM notification WHERE biz_no='AFTER_SALE_MERCHANT:%s'" % ticket_no) == "1")
            r, _ = req("POST", "/merchant/aftersale/%s/handle" % ticket_no, shop_tok,
                       {"action": "APPROVE"})
            check("重复处理被拒（CAS 防重复退款）", r.get("code") != 200, r.get("message") or "")
            r, _ = req("GET", "/merchant/orders/%s" % no4, shop_tok)
            check("处理后 aftersalePending=false",
                  (r.get("data") or {}).get("aftersalePending") is False)
            r, _ = req("GET", "/aftersale/my", user_tok)
            mine = [t for t in (r.get("data") or []) if t.get("ticketNo") == ticket_no]
            check("用户侧工单可见已退款状态",
                  bool(mine) and mine[0].get("status") == "REFUNDED")

    group("P2-6 分页 size 上限防护（maxLimit=100，DB 分支与内存分支双覆盖）")

    r, _ = req("GET", "/products?size=9999")
    d = r.get("data") or {}
    check("商品列表 size 超限被截断（DB 分页分支）",
          r.get("code") == 200 and (d.get("size") or 0) <= 100 and len(d.get("records") or []) <= 100,
          "size=%s records=%d" % (d.get("size"), len(d.get("records") or [])))
    r, _ = req("GET", "/products?keyword=%E7%95%AA%E8%8C%84&size=9999")
    d = r.get("data") or {}
    check("关键词相关性排序分支同样受上限约束（内存分支）",
          r.get("code") == 200 and (d.get("size") or 0) <= 100 and len(d.get("records") or []) <= 100,
          "size=%s records=%d" % (d.get("size"), len(d.get("records") or [])))
    r, _ = req("GET", "/merchant/products?size=9999", shop_tok)
    d = r.get("data") or {}
    check("商家商品列表 size 超限被截断",
          r.get("code") == 200 and (d.get("size") or 0) <= 100 and len(d.get("records") or []) <= 100,
          "size=%s records=%d" % (d.get("size"), len(d.get("records") or [])))
    r, _ = req("GET", "/merchant/products?size=-1", shop_tok)
    d = r.get("data") or {}
    check("负数 size 不再绕过分页（count 正常执行）",
          r.get("code") == 200 and (d.get("total") or 0) >= len(d.get("records") or []) > 0
          and len(d.get("records") or []) <= 100,
          "size=%s total=%s records=%d" % (d.get("size"), d.get("total"), len(d.get("records") or [])))
    r, _ = req("GET", "/products/hot?limit=9999")
    hot = r.get("data") or []
    check("热销榜 limit 超限截断到 50", r.get("code") == 200 and len(hot) <= 50,
          "length=%d" % len(hot))

    group("P2-7 路由语义：未知接口 404 / 不支持的方法 405（不再兜底 500）")

    r, st = req("GET", "/reviews")
    check("不支持的方法返回 405", r.get("code") == 405 and st == 405,
          "code=%s http=%s %s" % (r.get("code"), st, r.get("message") or ""))
    r, st = req("GET", "/no-such-endpoint", user_tok)
    check("未知接口返回 404", r.get("code") == 404 and st == 404,
          "code=%s http=%s %s" % (r.get("code"), st, r.get("message") or ""))

    group("P2-8 安全响应头（防嗅探 / 防嵌套 / 跨站不泄露完整路径）")

    try:
        with urllib.request.urlopen(API + "/products?size=1", timeout=20) as x:
            hs = {k.lower(): v for k, v in x.getheaders()}
    except Exception as e:
        hs = {}
        print("  请求失败：%s" % e)
    check("X-Content-Type-Options: nosniff", hs.get("x-content-type-options") == "nosniff",
          hs.get("x-content-type-options", ""))
    check("X-Frame-Options: SAMEORIGIN", hs.get("x-frame-options") == "SAMEORIGIN",
          hs.get("x-frame-options", ""))
    check("Referrer-Policy: strict-origin-when-cross-origin",
          "strict-origin-when-cross-origin" in (hs.get("referrer-policy") or ""),
          hs.get("referrer-policy", ""))
    check("接口响应 Cache-Control: no-store（与镜像对齐，防鉴权数据被缓存）",
          "no-store" in (hs.get("cache-control") or ""), hs.get("cache-control", ""))

    group("P2-9 静态资源缓存与 MIME（发版即时生效 / 哈希资源年缓存 / 图片类型正确）")

    def raw_get(path, token=None):
        try:
            rq = urllib.request.Request(BASE + path)
            if token:
                rq.add_header("Authorization", "Bearer " + token)
            with urllib.request.urlopen(rq, timeout=20) as x:
                return x.getcode(), {k.lower(): v for k, v in x.getheaders()}, x.read()
        except urllib.error.HTTPError as e:
            return e.code, {k.lower(): v for k, v in e.headers.items()}, b""
        except Exception as e:
            print("  请求失败 %s：%s" % (path, e))
            return 0, {}, b""

    st, hs, body = raw_get("/")
    check("index.html 不缓存（no-cache，发版即时生效）",
          st == 200 and "no-cache" in (hs.get("cache-control") or ""), hs.get("cache-control", ""))

    m = re.search(rb"/assets/index-[A-Za-z0-9_-]+\.js", body)
    asset = m.group(0).decode() if m else ""
    st, hs, _ = raw_get(asset) if asset else (0, {}, b"")
    cc = hs.get("cache-control") or ""
    check("内容哈希资源一年 immutable（重复访问免回源）",
          st == 200 and "immutable" in cc and "max-age=31536000" in cc, "%s %s" % (asset, cc))

    st, hs, _ = raw_get("/products/apple-300.avif")
    check("avif 图片 Content-Type: image/avif",
          st == 200 and (hs.get("content-type") or "").startswith("image/avif"),
          hs.get("content-type", ""))

    st, hs, _ = raw_get("/products/apple-300.webp")
    check("webp 图片 Content-Type: image/webp",
          st == 200 and (hs.get("content-type") or "").startswith("image/webp"),
          hs.get("content-type", ""))

    group("P2-10 质检报告上传与图片整改提醒（补齐未覆盖接口）")

    b64png = ("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQ"
              "DwAEhQGAhKmMIQAAAABJRU5ErkJggg==")
    import base64
    png = base64.b64decode(b64png)
    boundary = "----p2gap" + str(random.randint(100000, 999999))
    body = b""
    body += ("--%s\r\n" % boundary).encode()
    body += ('Content-Disposition: form-data; name="file"; filename="report.png"\r\n').encode()
    body += b"Content-Type: image/png\r\n\r\n" + png + b"\r\n"
    body += ("--%s--\r\n" % boundary).encode()
    up = urllib.request.Request(API + "/upload/report", data=body, method="POST")
    up.add_header("Content-Type", "multipart/form-data; boundary=" + boundary)
    up.add_header("Authorization", "Bearer " + shop_tok)
    try:
        with urllib.request.urlopen(up, timeout=20) as x:
            ur = json.loads(x.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        ur = json.loads(e.read().decode("utf-8", "ignore") or "{}")
    path = (ur.get("data") or "") if ur.get("code") == 200 else ""
    check("商家上传质检报告（PNG）成功", bool(re.match(r"^/products/p_[0-9a-f]{16}\.png$", path)), path)
    st, hs, _ = raw_get(path) if path else (0, {}, b"")
    check("上传后的报告可访问且类型正确",
          st == 200 and (hs.get("content-type") or "").startswith("image/png"),
          "%s %s" % (st, hs.get("content-type", "")))
    if path:
        try:
            os.remove(os.path.join(ROOT_DIR, "backend", "uploads", "products", os.path.basename(path)))
        except OSError:
            pass
    # 售后凭证走 /evidence/** 独立映射；此前 /** 静态链抢占时所有上传文件 404，
    # 这里做「上传→回读」闭环，防止映射被移除或前缀变更后只测到上传成功
    ev_boundary = "----p2gagev" + str(random.randint(100000, 999999))
    ev_body = ("--%s\r\n" % ev_boundary).encode()
    ev_body += ('Content-Disposition: form-data; name="file"; filename="ev.png"\r\n').encode()
    ev_body += b"Content-Type: image/png\r\n\r\n" + png + b"\r\n"
    ev_body += ("--%s--\r\n" % ev_boundary).encode()
    ev_up = urllib.request.Request(API + "/aftersale/evidence", data=ev_body, method="POST")
    ev_up.add_header("Content-Type", "multipart/form-data; boundary=" + ev_boundary)
    ev_up.add_header("Authorization", "Bearer " + user_tok)
    try:
        with urllib.request.urlopen(ev_up, timeout=20) as x:
            evr = json.loads(x.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        evr = json.loads(e.read().decode("utf-8", "ignore") or "{}")
    ev_path = (evr.get("data") or "") if evr.get("code") == 200 else ""
    check("消费者上传售后凭证（PNG）成功", bool(re.match(r"^/evidence/e_[0-9a-f]{16}\.png$", ev_path)), ev_path)
    # 凭证受 EvidenceAccessInterceptor 保护：匿名不可读；本人凭证带令牌可回读且是 PNG
    st0, _, _ = raw_get(ev_path) if ev_path else (0, {}, b"")
    check("售后凭证匿名不可直读（鉴权拦截）", st0 in (401, 403), "HTTP %s" % st0)
    st, hs, _ = raw_get(ev_path, user_tok) if ev_path else (0, {}, b"")
    check("售后凭证可回读且类型正确",
          st == 200 and (hs.get("content-type") or "").startswith("image/png"),
          "%s %s" % (st, hs.get("content-type", "")))
    if ev_path:
        try:
            os.remove(os.path.join(ROOT_DIR, "backend", "uploads", "evidence", os.path.basename(ev_path)))
        except OSError:
            pass
    nr, _ = req("POST", "/admin/images/audit/notify", admin_tok, {"productIds": []})
    nd = nr.get("data") or {}
    check("管理员图片整改提醒（幂等下发）",
          nr.get("code") == 200 and isinstance(nd.get("notified"), int) and isinstance(nd.get("skipped"), int),
          "notified=%s skipped=%s" % (nd.get("notified"), nd.get("skipped")))

    group("P2-11 待支付超时扫描手动触发（10-28 新增 Java 接口，替代等 60 秒定时窗口）")

    stock_before = db("SELECT stock FROM product WHERE id=%d" % pid)
    o = create_order_with_retry(user_tok, {"addressId": addr_id, "productId": pid, "quantity": 1})
    od = o.get("data") or {}
    check("准备：下一笔待支付订单", o.get("code") == 200 and od.get("orderNo"),
          "orderNo=%s msg=%s" % (od.get("orderNo"), o.get("message")))
    if od.get("orderNo"):
        db("UPDATE `order` SET created_at=DATE_SUB(NOW(), INTERVAL 31 MINUTE) WHERE id=%s" % od["id"])
        denied, _ = req("POST", "/admin/order-timeout/scan", user_tok, {})
        check("超时扫描仅平台管理员可触发", denied.get("code") != 200, "code=%s" % denied.get("code"))
        r, _ = req("POST", "/admin/order-timeout/scan", admin_tok, {})
        check("手动触发超时扫描返回本轮处理数",
              r.get("code") == 200 and int(r.get("data") or 0) >= 1, "count=%s" % r.get("data"))
        st = db("SELECT status FROM `order` WHERE id=%s" % od["id"]).strip()
        check("超时订单被置为 CANCELLED", st == "CANCELLED", "status=%s" % st)
        check("取消原因写明支付超时", "超时" in db("SELECT cancel_reason FROM `order` WHERE id=%s" % od["id"]),
              db("SELECT cancel_reason FROM `order` WHERE id=%s" % od["id"])[:40])
        check("超时取消回补库存",
              db("SELECT stock FROM product WHERE id=%d" % pid) == stock_before,
              "before=%s after=%s" % (stock_before, db("SELECT stock FROM product WHERE id=%d" % pid)))
        r2, _ = req("POST", "/admin/order-timeout/scan", admin_tok, {})
        check("重复扫描幂等（已取消订单不再变更）",
              r2.get("code") == 200 and db("SELECT status FROM `order` WHERE id=%s" % od["id"]).strip() == "CANCELLED",
              "count=%s" % r2.get("data"))

    print("\n" + "=" * 92)
    print("\033[36m p2_gap_e2e 结果：PASS %d / FAIL %d \033[0m" % (PASS, FAIL))
    print("=" * 92)


if __name__ == "__main__":
    main()
    # 前置条件不满足时 main 会提前返回，不能因此按 0 退出（假绿）
    raise SystemExit(0 if FAIL == 0 else 1)
