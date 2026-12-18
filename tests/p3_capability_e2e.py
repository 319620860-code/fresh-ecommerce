#!/usr/bin/env python3
"""鲜达生鲜 · P3 四项能力补全专项回归（零依赖，仅用标准库）。

覆盖（对应 docs/business-capability-audit.md 的 P3-1 / P3-2 / P3-3 / P3-4）：
    P3-1 部分退款：按行退 1 件 → 退款额 < 实付、订单状态不变、库存只回补该行、
                    支付单 PARTIALLY_REFUNDED、支持多次部分退款、超量/越权被拒
    P3-2 商家结算：确认收货按「(实付-已退款)×(1-佣金率)」入账、结算流水幂等、
                    退款按同比例冲回、提现冻结/打款/驳回解冻
    P3-3 电子发票：申请→开票（发票号）→退款自动红冲；企业抬头缺税号被拒；一单一票
    P3-4 账号注销：有进行中订单被拒、密码错误被拒、成功后匿名化 + 令牌即时失效 + 无法登录
    P3-5 店铺宣传页：链接协议校验、二维码/分槽宣传图上传与公开读取、清除后 404、角色越权拦截

运行
----
    python tests/p3_capability_e2e.py
    BASE=http://localhost:8081 API_PREFIX=/api python tests/p3_capability_e2e.py
"""
import atexit
import json
import os
import random
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.request
import zlib

import fixture_product as fx

# Windows 下 stdout 被重定向时默认 GBK，打印 ¥ 会抛 UnicodeEncodeError 中途崩溃
for _stream in (sys.stdout, sys.stderr):
    if hasattr(_stream, "reconfigure"):
        _stream.reconfigure(encoding="utf-8", errors="replace")

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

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
    try:
        out = subprocess.run(MYSQL.split() + ["-N", "--default-character-set=utf8", "-e", sql],
                             capture_output=True, timeout=25)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


def num(sql, default=0.0):
    v = db(sql)
    try:
        return float(v)
    except Exception:
        return default


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-46s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-46s %s" % (name, detail))


def group(title):
    print("\n" + "=" * 96)
    print("【%s】" % title)


def login(username, password, role=None):
    body = {"username": username, "password": password}
    if role:
        body["role"] = role
    r, _ = req("POST", "/auth/login", body=body)
    return ((r.get("data") or {}).get("token")) or None


def png_bytes(width=320, height=320):
    """生成纯色 PNG（宣传图上传需 ≥300×300，用内存图避免依赖外部素材）"""
    raw = b"".join(b"\x00" + b"\x2e\x8b\x57" * width for _ in range(height))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr)
            + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


def upload_file(path, token, content, filename="e2e.png", field="file"):
    boundary = "----FreshE2E%d" % random.randint(100000, 999999)
    head = ('--%s\r\nContent-Disposition: form-data; name="%s"; filename="%s"\r\n'
            'Content-Type: image/png\r\n\r\n' % (boundary, field, filename)).encode()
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


def fetch_raw(path):
    """按接口返回的 /api/... 路径直接取二进制（用于公开图片）"""
    url = (BASE + path) if path.startswith("/api") else (API + path)
    try:
        with urllib.request.urlopen(url, timeout=20) as x:
            return x.status, x.headers.get("Content-Type", ""), x.read()
    except urllib.error.HTTPError as e:
        return e.code, e.headers.get("Content-Type", ""), e.read()
    except Exception:
        return 0, "", b""


def create_order_with_retry(token, body, retries=3):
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
    """选品：非预售 + 库存足 + 单价过起送价；池子空了自建夹具顶上。

    stock>=30 是本套件多轮下单量级留出的冗余（下单只扣不还）。库存/冷链/预售/在售态都会
    随整轮链式跑漂移（别的套件下架改价、种子把商品置成预售），门槛压到 1 也救不了空池子，
    所以空了就自建一件 69.90 元、库存 500 的常温商品，收尾由 fx.dispose 回收（台账 ㉗/㉘）。
    """
    pid = (fx.pick(db, min_price=50, min_stock=30)
           or fx.pick(db, min_price=50, min_stock=30, allow_cold=True))
    if pid:
        return pid
    pid = fx.provision(db, price=69.90, stock=500, name="能力回归商品")
    if pid:
        FIXTURE_PRODUCT_IDS.append(pid)
        atexit.register(dispose_fixture_products)
    return pid


def pay_order(tok, order):
    r, _ = req("POST", "/payments/create", tok, {"orderId": order["id"]})
    pay_no = (r.get("data") or {}).get("payNo")
    if not pay_no:
        return None
    r2, _ = req("POST", "/payments/%s/confirm" % pay_no, tok)
    return r2


def order_of(tok, no):
    r, _ = req("GET", "/orders/%s" % no, tok)
    return r.get("data") or {}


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

    merchant_id = db("SELECT id FROM merchant WHERE user_id="
                     "(SELECT id FROM user WHERE username='shop')")
    check("取得商家 ID", merchant_id.isdigit(), "merchantId=%s" % merchant_id)
    if not merchant_id.isdigit():
        return
    mid = int(merchant_id)

    r, _ = req("GET", "/addresses", user_tok)
    addrs = r.get("data") or []
    addr_id = addrs[0]["id"] if addrs else None
    check("取得收货地址", bool(addr_id), "addressId=%s" % addr_id)
    pid = pick_product_id()
    check("取得测试商品（非预售/库存≥30/单价≥50）", bool(pid), "productId=%s" % pid)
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

    # ================================================================
    group("P3-1 部分退款：3 件订单只退 1 件，订单继续履约")
    r = create_order_with_retry(user_tok, {
        "addressId": addr_id, "productId": pid, "quantity": 3, "remark": "P3 部分退款"})
    o1 = r.get("data") or {}
    no1 = o1.get("orderNo")
    check("创建订单（3 件）", bool(no1), no1 or (r.get("message") or ""))
    if not no1:
        return
    pay_order(user_tok, o1)
    d = order_of(user_tok, no1)
    check("支付成功", d.get("status") == "PAID", d.get("status"))
    items = d.get("items") or []
    if not items:
        check("订单明细可读", False)
        return
    item_id = items[0]["id"]
    pay_amount = float(d.get("payAmount") or 0)
    stock_paid = int(num("SELECT stock FROM product WHERE id=%d" % pid))
    check("整单实付 > 0", pay_amount > 0, "payAmount=%.2f" % pay_amount)

    r, _ = req("POST", "/orders/%s/refund/apply" % no1, user_tok, {
        "reason": "其中一件已变质", "lines": [{"orderItemId": item_id, "quantity": 1}]})
    check("提交部分退款申请", r.get("code") == 200, r.get("message") or "")
    d = order_of(user_tok, no1)
    partial1 = float(d.get("refundAmount") or 0)
    check("退款额小于整单实付", 0 < partial1 < pay_amount,
          "¥%.2f < ¥%.2f" % (partial1, pay_amount))
    check("退款状态=审核中", d.get("refundStatus") == "APPLIED", d.get("refundStatus"))
    check("退款单已落库（kind=PARTIAL）",
          db("SELECT kind FROM order_refund WHERE refund_no='%s'" % d.get("refundNo")) == "PARTIAL")
    check("退款明细记录了 1 件",
          db("SELECT quantity FROM order_refund_item WHERE refund_id="
             "(SELECT id FROM order_refund WHERE refund_no='%s')" % d.get("refundNo")) == "1")

    r, _ = req("POST", "/merchant/orders/%s/refund/audit" % no1, shop2_tok,
               {"approve": True, "remark": "越权尝试"})
    check("其他商家不能审核该退款（越权拒绝）", r.get("code") != 200, r.get("message") or "")

    r, _ = req("POST", "/merchant/orders/%s/refund/audit" % no1, shop_tok,
               {"approve": True, "remark": "同意部分退款"})
    check("本店商家审核同意", r.get("code") == 200, r.get("message") or "")

    d = order_of(user_tok, no1)
    check("订单状态不变（仍 PAID，继续履约）", d.get("status") == "PAID", d.get("status"))
    check("退款状态=PARTIAL_REFUNDED", d.get("refundStatus") == "PARTIAL_REFUNDED",
          d.get("refundStatus"))
    check("累计部分退款额入账",
          abs(float(d.get("partialRefundAmount") or 0) - partial1) < 0.02,
          "partialRefundAmount=%s" % d.get("partialRefundAmount"))
    check("支付单=PARTIALLY_REFUNDED",
          db("SELECT status FROM payment WHERE order_id=%s" % d.get("id")) == "PARTIALLY_REFUNDED")
    stock_after = int(num("SELECT stock FROM product WHERE id=%d" % pid))
    check("库存只回补退掉的 1 件", stock_after == stock_paid + 1,
          "%d -> %d" % (stock_paid, stock_after))

    r, _ = req("POST", "/merchant/orders/%s/refund/audit" % no1, shop_tok, {"approve": True})
    check("重复审核被拒绝（幂等）", r.get("code") != 200, r.get("message") or "")

    r, _ = req("POST", "/orders/%s/refund/apply" % no1, user_tok, {
        "reason": "超量尝试", "lines": [{"orderItemId": item_id, "quantity": 5}]})
    check("超可退件数被拒绝", r.get("code") != 200, r.get("message") or "")

    # ================================================================
    group("P3-1 部分退款不影响履约：发货 → 送达 → 确认收货 → 结算")
    r, _ = req("POST", "/orders/%s/ship" % no1, shop_tok)
    shipped = r.get("code") == 200
    check("部分退款后仍可正常发货", shipped, r.get("message") or "")
    delivered = False
    st = ""
    if shipped:
        # 模拟配送是「推进一步」语义：半小时达 2 步、普通配送 3 步，推到已送达为止
        for _ in range(8):
            req("POST", "/orders/%s/simulate-delivery" % no1, shop_tok)
            st = order_of(user_tok, no1).get("status") or ""
            if st == "DELIVERED":
                delivered = True
                break
    check("模拟配送到已送达", delivered, st)

    bal_before = num("SELECT balance FROM merchant WHERE id=%d" % mid)
    r, _ = req("POST", "/orders/%s/receive" % no1, user_tok)
    check("确认收货", r.get("code") == 200, r.get("message") or "")
    d = order_of(user_tok, no1)
    check("订单已完成", d.get("status") == "COMPLETED", d.get("status"))

    net = round(pay_amount - partial1, 2)
    expect_settle = round(net - round(net * 0.05, 2), 2)
    bal_after = num("SELECT balance FROM merchant WHERE id=%d" % mid)
    check("结算入账金额正确（净额扣 5% 佣金）",
          abs((bal_after - bal_before) - expect_settle) < 0.05,
          "净增 %.2f，期望 %.2f" % (bal_after - bal_before, expect_settle))
    check("生成 SETTLE 结算流水",
          db("SELECT COUNT(*) FROM merchant_settlement WHERE order_no='%s' AND type='SETTLE'"
             % no1) == "1")

    r, _ = req("POST", "/orders/%s/receive" % no1, user_tok)
    bal_dup = num("SELECT balance FROM merchant WHERE id=%d" % mid)
    check("重复确认收货不重复入账", abs(bal_dup - bal_after) < 0.001,
          "%.2f -> %.2f" % (bal_after, bal_dup))

    # ================================================================
    group("P3-2 退款冲回：已结算订单再部分退款 1 件 → 结算款按比例扣回")
    d = order_of(user_tok, no1)
    r, _ = req("POST", "/orders/%s/refund/apply" % no1, user_tok, {
        "reason": "第二件也不新鲜", "lines": [{"orderItemId": item_id, "quantity": 1}]})
    check("第二次部分退款申请（订单已完成仍在售后窗口）", r.get("code") == 200,
          r.get("message") or "")
    d = order_of(user_tok, no1)
    partial2 = float(d.get("refundAmount") or 0)
    check("第二次退款额 > 0", partial2 > 0, "¥%.2f" % partial2)
    r, _ = req("POST", "/merchant/orders/%s/refund/audit" % no1, shop_tok, {"approve": True})
    check("审核同意第二次部分退款", r.get("code") == 200, r.get("message") or "")

    d = order_of(user_tok, no1)
    total_partial = float(d.get("partialRefundAmount") or 0)
    check("累计部分退款额 = 两次之和",
          abs(total_partial - (partial1 + partial2)) < 0.03,
          "%.2f vs %.2f" % (total_partial, partial1 + partial2))
    check("订单仍为已完成（部分退款不改状态）", d.get("status") == "COMPLETED", d.get("status"))
    back = round(partial2 * 0.95, 2)
    bal_after2 = num("SELECT balance FROM merchant WHERE id=%d" % mid)
    check("结算款按同比例冲回", abs((bal_after - bal_after2) - back) < 0.05,
          "减少 %.2f，期望 %.2f" % (bal_after - bal_after2, back))
    check("生成 REFUND_BACK 冲回流水",
          int(num("SELECT COUNT(*) FROM merchant_settlement WHERE order_no='%s' "
                  "AND type='REFUND_BACK'" % no1)) >= 1)

    # ================================================================
    group("P3-2 提现：申请冻结 → 超额拒绝 → 打款 / 驳回解冻")
    bal = num("SELECT balance FROM merchant WHERE id=%d" % mid)
    frozen0 = num("SELECT frozen_balance FROM merchant WHERE id=%d" % mid)
    amount = 10.00 if bal >= 10 else round(bal, 2)
    r, _ = req("POST", "/merchant/funds/withdraw", shop_tok,
               {"amount": amount, "remark": "P3 提现测试"})
    wd = r.get("data") or {}
    check("申请提现", r.get("code") == 200, r.get("message") or "")
    check("余额转入冻结",
          abs(num("SELECT balance FROM merchant WHERE id=%d" % mid) - (bal - amount)) < 0.001
          and abs(num("SELECT frozen_balance FROM merchant WHERE id=%d" % mid)
                  - (frozen0 + amount)) < 0.001,
          "提现 %.2f" % amount)

    r, _ = req("POST", "/merchant/funds/withdraw", shop_tok,
               {"amount": bal + 100000, "remark": "超额"})
    check("超额提现被拒绝", r.get("code") != 200, r.get("message") or "")

    r, _ = req("GET", "/admin/withdrawals?status=APPLIED", admin_tok)
    check("管理端可见待审核提现", any(w["id"] == wd.get("id") for w in (r.get("data") or [])))
    # 线下打款模式必须带打款流水号（>=6 位），无流水号会被新校验拒绝
    r, _ = req("POST", "/admin/withdrawals/%s/audit" % wd.get("id"), admin_tok,
               {"approve": True, "remark": "已打款", "bankSerialNo": "PAY202612170001"})
    check("管理端审核通过（打款）", r.get("code") == 200, r.get("message") or "")
    check("打款后冻结额扣减",
          abs(num("SELECT frozen_balance FROM merchant WHERE id=%d" % mid) - frozen0) < 0.001)
    check("提现状态=PAID",
          db("SELECT status FROM merchant_withdrawal WHERE id=%s" % wd.get("id")) == "PAID")

    bal2 = num("SELECT balance FROM merchant WHERE id=%d" % mid)
    r, _ = req("POST", "/merchant/funds/withdraw", shop_tok,
               {"amount": 5.00, "remark": "待驳回"})
    wd2 = r.get("data") or {}
    check("再申请一笔提现（用于驳回）", r.get("code") == 200, r.get("message") or "")
    if wd2.get("id"):
        r, _ = req("POST", "/admin/withdrawals/%s/audit" % wd2.get("id"), admin_tok,
                   {"approve": False, "remark": "账户信息有误"})
        check("管理端驳回", r.get("code") == 200, r.get("message") or "")
        check("驳回后金额解冻退回余额",
              abs(num("SELECT balance FROM merchant WHERE id=%d" % mid) - bal2) < 0.001,
              "balance=%.2f" % num("SELECT balance FROM merchant WHERE id=%d" % mid))

    # ================================================================
    group("P3-3 电子发票：申请 → 开票 → 退款自动红冲")
    d = order_of(user_tok, no1)
    invoice_should = round(pay_amount - total_partial, 2)
    r, _ = req("POST", "/invoices", user_tok, {"orderNo": no1, "type": "COMPANY",
                                               "title": "成都鲜达科技有限公司", "taxNo": ""})
    check("企业抬头缺税号被拒绝", r.get("code") != 200, r.get("message") or "")

    r, _ = req("POST", "/invoices", user_tok, {"orderNo": no1, "type": "COMPANY",
                                               "title": "成都鲜达科技有限公司",
                                               "taxNo": "91510100MA6XXXXXXX"})
    inv = r.get("data") or {}
    check("提交开票申请", r.get("code") == 200, r.get("message") or "")
    check("开票金额 = 实付 - 已退款",
          abs(float(inv.get("amount") or 0) - invoice_should) < 0.03,
          "票面 %.2f，期望 %.2f" % (float(inv.get("amount") or 0), invoice_should))
    check("初始状态=待开票", inv.get("status") == "APPLIED")

    r, _ = req("POST", "/invoices", user_tok, {"orderNo": no1, "type": "PERSONAL",
                                               "title": "张三"})
    check("一单一票：重复申请被拒绝", r.get("code") != 200, r.get("message") or "")

    r, _ = req("POST", "/admin/invoices/%s/issue" % inv.get("id"), admin_tok)
    issued = r.get("data") or {}
    check("管理端开具发票", r.get("code") == 200, r.get("message") or "")
    check("生成发票号码", bool(issued.get("invoiceNo")), issued.get("invoiceNo") or "")
    check("状态=已开票", issued.get("status") == "ISSUED")

    r, _ = req("GET", "/invoices/my", user_tok)
    check("用户可查看自己的发票",
          any(i.get("id") == inv.get("id") for i in (r.get("data") or [])))

    # 全额退剩余 1 件 → 订单取消 → 发票红冲
    r, _ = req("POST", "/orders/%s/refund/apply" % no1, user_tok,
               {"reason": "最后一件也坏了，整单退"})
    check("申请全额退款（剩余 1 件）", r.get("code") == 200, r.get("message") or "")
    r, _ = req("POST", "/merchant/orders/%s/refund/audit" % no1, shop_tok,
               {"approve": True, "remark": "同意整单退款"})
    check("审核同意全额退款", r.get("code") == 200, r.get("message") or "")
    d = order_of(user_tok, no1)
    check("订单已取消", d.get("status") == "CANCELLED", d.get("status"))
    check("发票自动红冲",
          db("SELECT status FROM invoice WHERE id=%s" % inv.get("id")) == "CANCELLED")

    # ================================================================
    group("P3-4 账号注销：守卫 → 匿名化 → 令牌失效 → 无法登录")
    suffix = "%d%03d" % (int(time.time()) % 100000, random.randint(0, 999))
    uname = "rgp3_" + suffix
    phone = "139" + suffix.zfill(8)[-8:]
    r, _ = req("POST", "/auth/register", body={
        "username": uname, "password": "test123456", "nickname": "注销测试",
        "phone": phone, "role": "USER"})
    check("注册测试账号", r.get("code") == 200, r.get("message") or "")
    new_uid = db("SELECT id FROM user WHERE username='%s'" % uname)
    new_tok = login(uname, "test123456")
    check("新账号可登录", bool(new_tok) and new_uid.isdigit(), "uid=%s" % new_uid)

    r, _ = req("POST", "/addresses", new_tok, {
        "receiver": "注销测试", "phone": phone, "province": "四川省", "city": "成都市",
        "district": "武侯区", "detail": "测试路 9 号", "isDefault": 1, "inColdZone": 1, "unlocatable": 1})
    new_addr = r.get("data")
    if isinstance(new_addr, dict):
        new_addr = new_addr.get("id")
    check("新账号建立收货地址", bool(new_addr), "addressId=%s" % new_addr)
    r = create_order_with_retry(new_tok, {
        "addressId": new_addr, "productId": pid, "quantity": 1, "remark": "注销守卫测试"})
    new_no = (r.get("data") or {}).get("orderNo")
    check("新账号创建进行中订单", bool(new_no), new_no or (r.get("message") or ""))

    r, _ = req("POST", "/auth/deactivate", new_tok, {"password": "test123456"})
    check("有进行中订单时拒绝注销", r.get("code") != 200, r.get("message") or "")
    if new_no:
        req("POST", "/orders/%s/cancel" % new_no, new_tok, {"reason": "注销前取消"})

    r, _ = req("POST", "/auth/deactivate", new_tok, {"password": "wrong-pass"})
    check("密码错误时拒绝注销", r.get("code") != 200, r.get("message") or "")

    r, _ = req("POST", "/auth/deactivate", new_tok, {"password": "test123456"})
    check("密码正确时注销成功", r.get("code") == 200, r.get("message") or "")
    check("状态置为已注销（status=2）",
          db("SELECT status FROM user WHERE id=%s" % new_uid) == "2")
    check("手机号已释放（置空）",
          db("SELECT IFNULL(phone,'NULL') FROM user WHERE id=%s" % new_uid) == "NULL")
    check("用户名匿名化（del_ 前缀）",
          db("SELECT username FROM user WHERE id=%s" % new_uid).startswith("del_"),
          db("SELECT username FROM user WHERE id=%s" % new_uid))
    check("注销时间已留痕",
          db("SELECT IFNULL(deactivated_at,'') FROM user WHERE id=%s" % new_uid) != "")

    _, status = req("GET", "/auth/profile", new_tok)
    check("旧令牌立即失效（401）", status == 401, "HTTP %s" % status)
    r, _ = req("POST", "/auth/login", body={"username": uname, "password": "test123456"})
    check("注销后无法登录", r.get("code") != 200, r.get("message") or "")

    # ================================================================
    group("P3-5 店铺宣传页：链接校验 → 二维码/宣传图上传 → 公开读取")
    shop2_id = db("SELECT id FROM merchant WHERE user_id="
                  "(SELECT id FROM user WHERE username='shop2')")
    # 套件自备夹具：shop2 未关联商家时补一条已过审店铺，结束后回收
    if not shop2_id.isdigit():
        shop2_uid = db("SELECT id FROM user WHERE username='shop2'")
        db("INSERT INTO merchant(user_id, shop_name, audit_status) "
           "VALUES(%s, 'E2E二号店', 'APPROVED')" % shop2_uid)
        shop2_id = db("SELECT id FROM merchant WHERE user_id=%s" % shop2_uid)
        atexit.register(lambda: (
            db("DELETE FROM merchant_promo WHERE merchant_id=%s" % shop2_id),
            db("DELETE FROM merchant WHERE id=%s" % shop2_id)))
    check("shop2 商家夹具就绪", shop2_id.isdigit(), "merchantId=%s" % shop2_id)
    db("DELETE FROM merchant_promo WHERE merchant_id=%s" % (shop2_id or 0))
    r, _ = req("GET", "/merchant/promo-settings", shop2_tok)
    s = r.get("data") or {}
    check("读取宣传页配置",
          r.get("code") == 200 and str(s.get("merchantId")) == shop2_id and s.get("hasPromo") is True,
          "shopId=%s" % s.get("merchantId"))
    check("默认未定制（无链接/二维码）",
          s.get("personalized") is False and s.get("link") is None and s.get("qr") is None)
    r, _ = req("PUT", "/merchant/promo-settings", shop2_tok, {"link": "javascript:alert(1)"})
    check("非 http/https/weixin 链接被拒", r.get("code") != 200, r.get("message") or "")
    r, _ = req("PUT", "/merchant/promo-settings", shop2_tok,
               {"link": "https://example.com/e2e-shop"})
    check("合法进店链接保存成功", r.get("code") == 200, r.get("message") or "")
    r, _ = req("GET", "/merchant/promo-settings", shop2_tok)
    s = r.get("data") or {}
    check("链接持久化并标记已定制",
          s.get("link") == "https://example.com/e2e-shop" and s.get("personalized") is True)
    png = png_bytes()
    r, _ = upload_file("/merchant/promo-settings/qr", shop2_tok, png)
    s = r.get("data") or {}
    check("上传页尾二维码", r.get("code") == 200 and bool(s.get("qr")),
          s.get("qr") or r.get("message") or "")
    st, ct, body = fetch_raw(s.get("qr") or "")
    check("公开二维码可访问且类型正确",
          st == 200 and ct.startswith("image/png") and body == png,
          "HTTP %s %s %dB" % (st, ct, len(body)))
    r, _ = upload_file("/merchant/promo-settings/img?slot=hero", shop2_tok, png)
    s = r.get("data") or {}
    hero = (s.get("imgs") or {}).get("hero") or ""
    check("上传首屏宣传图", r.get("code") == 200 and bool(hero),
          hero or r.get("message") or "")
    st, ct, body = fetch_raw(hero)
    check("公开宣传图可访问且类型正确",
          st == 200 and ct.startswith("image/png") and body == png,
          "HTTP %s %s %dB" % (st, ct, len(body)))
    r, _ = upload_file("/merchant/promo-settings/img?slot=evil", shop2_tok, png)
    check("未知图片位被拒", r.get("code") != 200, r.get("message") or "")
    r, _ = req("DELETE", "/merchant/promo-settings/img?slot=hero", shop2_tok)
    check("清除宣传图",
          r.get("code") == 200 and not ((r.get("data") or {}).get("imgs") or {}).get("hero"))
    st, _, _ = fetch_raw("/public/promo-img?shop=" + str(shop2_id) + "&slot=hero")
    check("清除后宣传图返回 404", st == 404, "HTTP %s" % st)
    r, _ = req("DELETE", "/merchant/promo-settings/qr", shop2_tok)
    check("清除二维码并落库为空",
          r.get("code") == 200 and (r.get("data") or {}).get("qr") is None
          and db("SELECT IFNULL(qr_file,'NULL') FROM merchant_promo WHERE merchant_id=%s"
                 % shop2_id) == "NULL")
    st, _, _ = fetch_raw("/public/promo-qr?shop=" + str(shop2_id))
    check("清除后二维码返回 404", st == 404, "HTTP %s" % st)
    r, _ = req("GET", "/merchant/promo-settings", user_tok)
    check("普通用户不可访问商家宣传页配置", r.get("code") != 200, r.get("message") or "")
    db("DELETE FROM merchant_promo WHERE merchant_id=%s" % (shop2_id or 0))

    print("\n" + "=" * 96)
    color = "\033[32m" if FAIL == 0 else "\033[31m"
    print("%sp3_capability_e2e 结果：PASS %d / FAIL %d\033[0m" % (color, PASS, FAIL))
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    _code = main()
    # 前置条件不满足时 main 返回 None，不能因此按 0 退出（假绿）
    raise SystemExit(_code if _code is not None else (0 if FAIL == 0 else 1))
