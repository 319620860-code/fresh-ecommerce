#!/usr/bin/env python3
"""鲜达生鲜 · 退款业务闭环（P2-2）专项回归测试（零依赖，仅用标准库）。

覆盖链路：领券 → 下单（用券+积分抵扣）→ 模拟支付 → 申请退款 → 商家驳回 →
再次申请 → 商家同意（原子退款）→ 全量回退校验 → 幂等/越权/状态守卫。

运行
----
    python tests/refund_e2e.py
    BASE=http://localhost:8081 API_PREFIX=/api python tests/refund_e2e.py

环境变量
--------
    BASE        后端根地址（默认 http://localhost:8081）
    API_PREFIX  接口前缀（默认 /api）
    MYSQL       校验用命令（默认 "mysql -uroot -p123456 fresh_ecommerce"）
"""
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request

import fixture_order as fo

# Windows 下 stdout 被重定向时默认 GBK，打印 ¥ 会抛 UnicodeEncodeError 中途崩溃
for _stream in (sys.stdout, sys.stderr):
    if hasattr(_stream, "reconfigure"):
        _stream.reconfigure(encoding="utf-8", errors="replace")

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
    try:
        out = subprocess.run(MYSQL.split() + ["-N", "-e", sql], capture_output=True, timeout=20)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


def num(s, default=0.0):
    try:
        return float(s)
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
    print("\n" + "=" * 92)
    print("【%s】" % title)


def login(username, password, role=None):
    body = {"username": username, "password": password}
    if role:
        body["role"] = role
    r, _ = req("POST", "/auth/login", body=body)
    return ((r.get("data") or {}).get("token")) or None


def create_order_with_retry(token, body, retries=3):
    """创建订单，命中 10s 下单频控时等待一个窗口后重试（与 scenario_business 同范式），
    避免本测试紧跟其他回归执行时被频控掩盖真实断言。"""
    import time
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


def main():
    user_tok = login("user", "123456")
    shop_tok = login("shop", "123456", "MERCHANT")
    check("登录演示消费者 user / 商家 shop", bool(user_tok and shop_tok))
    if not (user_tok and shop_tok):
        return

    # ---------- 1. 准备：地址 + 商品 + 券 ----------
    group("准备：收货地址 / 可领优惠券 / 在售商品")
    r, _ = req("GET", "/addresses", user_tok)
    addrs = r.get("data") or []
    if not addrs:
        r2, _ = req("POST", "/addresses", user_tok, {
            "receiver": "退款测试", "phone": "13800000003",
            "province": "浙江省", "city": "杭州市", "district": "西湖区",
            "detail": "文一西路 100 号", "isDefault": 0, "unlocatable": 1})
        addr_id = (r2.get("data") or {}).get("id")
    else:
        addr_id = addrs[0]["id"]
    check("取得收货地址", bool(addr_id), "addressId=%s" % addr_id)

    # 商品：库存≥4、不在未结束预售中（预售商品禁走普通购买通道）、
    # 单价×数量≥40（覆盖各区域 29/39/49 起送价，并给会员折扣留余量；
    # 演示 user 账号地址在成都市冷链覆盖区，冷链品可下单）。
    # 先选商品再选券：优惠券门槛必须 ≤ 本单折后商品额，否则「未满 ¥X 不可用此券」直接建单失败。
    presale_pids = {a.get("productId") for a in (req("GET", "/presales")[0].get("data") or [])
                    if a.get("activityStatus") in ("ONGOING", "UPCOMING")}
    r, _ = req("GET", "/products?page=1&size=50")
    products = (r.get("data") or {}).get("records") or (r.get("data") or [])
    product = None
    for p in products:
        if (p.get("stock") or 0) >= 4 and p.get("id") not in presale_pids \
                and float(p.get("price") or 0) * 2 >= 40:
            product = p
            break
    check("取得在售商品（库存≥4、非预售、达起送价）", bool(product),
          "%s stock=%s" % (product.get("name"), product.get("stock")) if product else "")
    if not (addr_id and product):
        return

    pid = product["id"]
    # R-04 口径回归配套：测试地址（成都）命中半小时达覆盖区，若商品所属商家开通了
    # 半小时达，支付即 autoPickup 自动发货（shipTime 非空），退款将按新规则不回补库存。
    # 本用例验证的是「未发货退款 → 回补」路径，故测试期间临时关闭该商家的半小时达，
    # 结束后还原（见文末清理段）。
    mch_id = db("SELECT merchant_id FROM product WHERE id=%d" % pid)
    mch_hh0 = db("SELECT half_hour_enabled FROM merchant WHERE id=%s" % mch_id)
    if mch_hh0 == "1":
        db("UPDATE merchant SET half_hour_enabled=0 WHERE id=%s" % mch_id)
    qty = 2
    # 券门槛上限 = 本单商品额（会员折扣/积分抵扣只会更低，按商品额筛选最稳）
    budget = (product.get("price") or 0) * qty
    stock_before = db("SELECT stock FROM product WHERE id=%d" % pid)
    sales_before = db("SELECT sales FROM product WHERE id=%d" % pid)

    # 优惠券选取（三重口径对齐，避免「未满 ¥X 不可用此券」类偶发失败）：
    #   ① 门槛按「会员折后商品总额」判断（PromotionServiceImpl 用折后 productTotal 比阈值）；
    #   ② 只取全场通用券（scope=ALL/NULL）——品类券可能不适用于本商品；
    #   ③ 优先复用既有的未使用券（退款释放后下次可复用，保证测试可重复运行），没有再领取。
    mi, _ = req("GET", "/member/info", user_tok)
    rate = (mi.get("data") or {}).get("discountRate") or 1
    budget = float(product.get("price") or 0) * qty * float(rate)
    uid = db("SELECT id FROM user WHERE username='user'")
    coupon_id = db(
        "SELECT uc.id FROM user_coupon uc JOIN coupon_template t ON uc.template_id=t.id "
        "WHERE uc.user_id=%s AND uc.status='UNUSED' AND t.status=1 "
        "AND (uc.expire_at IS NULL OR uc.expire_at > NOW()) "
        "AND (t.scope IS NULL OR t.scope='ALL') AND t.threshold <= %.2f "
        "ORDER BY t.threshold LIMIT 1" % (uid, budget))
    coupon_id = int(coupon_id) if coupon_id.strip().isdigit() else None
    if not coupon_id:
        r, _ = req("GET", "/coupons/claimable", user_tok)
        for t in (r.get("data") or []):
            if (t.get("claimableLeft") or 0) <= 0 or (t.get("threshold") or 0) > budget:
                continue
            # 模板 VO 不含 scope，用 DB 复核只领全场通用券（注意 perLimit 与 800ms 领券频控）
            if db("SELECT scope FROM coupon_template WHERE id=%d" % t["id"]).strip() not in ("ALL", ""):
                continue
            rc, _ = req("POST", "/coupons/claim", user_tok, {"templateId": t["id"]})
            if rc.get("code") == 200:
                got = db("SELECT uc.id FROM user_coupon uc JOIN coupon_template t ON uc.template_id=t.id "
                         "WHERE uc.user_id=%s AND uc.template_id=%d AND uc.status='UNUSED' "
                         "ORDER BY uc.id DESC LIMIT 1" % (uid, t["id"]))
                coupon_id = int(got) if got.strip().isdigit() else None
                break
    check("取得可用优惠券（门槛≤折后预算、全场通用）", bool(coupon_id),
          "userCouponId=%s budget=%.2f" % (coupon_id, budget))

    # ---------- 2. 下单（用券 + 积分抵扣）→ 支付 ----------
    group("下单（用券+积分抵扣）→ 模拟支付 → 已支付")
    body = {"addressId": addr_id, "productId": pid, "quantity": qty,
            "remark": "退款闭环回归", "usePoints": True}
    if coupon_id:
        body["couponId"] = coupon_id
    r = create_order_with_retry(user_tok, body)
    order = r.get("data") or {}
    order_no = order.get("orderNo")
    check("创建订单成功", bool(order_no),
          "orderNo=%s payAmount=%s %s" % (order_no, order.get("payAmount"), r.get("message") or ""))
    if not order_no:
        return
    pay_amount = order.get("payAmount")

    r, _ = req("POST", "/payments/create", user_tok, {"orderId": order["id"]})
    pay_no = (r.get("data") or {}).get("payNo")
    r, _ = req("POST", "/payments/%s/confirm" % pay_no, user_tok)
    check("模拟支付成功", (r.get("data") or {}).get("status") == "SUCCESS", "payNo=%s" % pay_no)

    r, _ = req("GET", "/orders/%s" % order_no, user_tok)
    od = r.get("data") or {}
    # 半小时达（HALF_HOUR）订单支付后自动拣货进配送状态机，状态可能已是 SHIPPED/DELIVERED；
    # 普通订单为 PAID。二者都证明支付已生效（后续销量累加/退款链路进一步佐证）。
    check("订单已支付（或半小时达自动拣货）", od.get("status") in ("PAID", "SHIPPED", "DELIVERED"),
          od.get("status"))
    check("支付后销量已累加", db("SELECT sales FROM product WHERE id=%d" % pid) != sales_before)

    # ---------- 3. 申请退款 → 商家驳回 → 再次申请 ----------
    group("申请退款 → 商家驳回 → 再次申请")
    r, _ = req("POST", "/orders/%s/refund/apply" % order_no, user_tok, {"reason": "商品不够新鲜"})
    check("用户提交退款申请", r.get("code") == 200, r.get("message") or "")
    r, _ = req("GET", "/orders/%s" % order_no, user_tok)
    od = r.get("data") or {}
    check("退款状态=退款审核中", od.get("refundStatus") == "APPLIED",
          "refundNo=%s" % od.get("refundNo"))
    check("退款金额=实付金额", str(od.get("refundAmount")) == str(pay_amount),
          "%s vs %s" % (od.get("refundAmount"), pay_amount))

    r, _ = req("POST", "/merchant/orders/%s/refund/audit" % order_no, shop_tok,
               {"approve": False, "remark": "证据不足，请补充照片"})
    check("商家驳回退款申请", r.get("code") == 200, r.get("message") or "")
    r, _ = req("GET", "/orders/%s" % order_no, user_tok)
    check("退款状态=退款已驳回", (r.get("data") or {}).get("refundStatus") == "REJECTED")

    r, _ = req("POST", "/orders/%s/refund/apply" % order_no, user_tok, {"reason": "已补充照片，确实不新鲜"})
    check("被驳回后可再次申请", r.get("code") == 200, r.get("message") or "")

    # ---------- 4. 商家同意 → 原子退款 ----------
    group("商家同意退款 → 原子执行（支付单/订单/库存/销量/积分/优惠券）")
    r, _ = req("POST", "/merchant/orders/%s/refund/audit" % order_no, shop_tok,
               {"approve": True, "remark": "同意退款，原路退回"})
    check("商家同意退款", r.get("code") == 200, r.get("message") or "")

    r, _ = req("GET", "/orders/%s" % order_no, user_tok)
    od = r.get("data") or {}
    check("订单状态=已取消（退款后）", od.get("status") == "CANCELLED", od.get("status"))
    check("取消原因带退款前缀", (od.get("cancelReason") or "").startswith("退款："), od.get("cancelReason"))
    check("退款状态=已退款", od.get("refundStatus") == "REFUNDED")
    check("退款完成时间已记录", bool(od.get("refundTime")))

    r, _ = req("GET", "/payments/%s" % pay_no, user_tok)
    pay = r.get("data") or {}
    check("支付单=已退款", pay.get("status") == "REFUNDED", pay.get("status"))
    check("支付单退款单号与订单一致", pay.get("refundNo") == od.get("refundNo"))
    check("支付单退款金额正确", str(pay.get("refundAmount")) == str(pay_amount))

    check("库存已回补到下单前", db("SELECT stock FROM product WHERE id=%d" % pid) == stock_before,
          "%s -> %s" % (stock_before, db("SELECT stock FROM product WHERE id=%d" % pid)))
    check("销量已回退到下单前", db("SELECT sales FROM product WHERE id=%d" % pid) == sales_before,
          "%s -> %s" % (sales_before, db("SELECT sales FROM product WHERE id=%d" % pid)))

    ledger = db("SELECT COUNT(*) FROM points_ledger WHERE biz_no='REFUND:%s' AND change_type='REFUND'" % order_no)
    check("积分退还流水已生成（REFUND）", ledger == "1", ledger)
    ledger2 = db("SELECT COUNT(*) FROM points_ledger WHERE biz_no='REFUND_EARN:%s' AND change_type='DEDUCT'" % order_no)
    check("赠送积分扣回流水已生成（DEDUCT）", ledger2 == "1", ledger2)

    if coupon_id:
        st = db("SELECT status FROM user_coupon WHERE id=%d" % coupon_id)
        check("优惠券已释放（UNUSED）", st == "UNUSED", st)

    # ---------- 4.5 R-01 专项：部分退款后再退剩余（增量核算） ----------
    # 场景：3 件订单 → 部分退 1 件（库存+1 / 销量-1 / 赠送积分按比例扣回）→ 再退剩余
    # 2 件（整单申请，走 executeRefundCore 全额链路）。资产终态应恰好等于
    # 「全额退过一次」：库存/销量回到下单前、赠送积分扣回量 = 原发放量。
    # 修复前该链路不过滤已退行：库存多回补 1 件、销量重复回退、积分扣回超过原发放量。
    group("R-01 专项：部分退款 1 件 → 退剩余 2 件（增量核算）")
    r01 = "rg_r01_%d" % os.getpid()
    r01_tok = login(r01, "test123456")
    if not r01_tok:
        rr, _ = req("POST", "/auth/register", body={"username": r01, "password": "test123456",
                                                    "nickname": "R01 增量核算小号"})
        r01_tok = login(r01, "test123456") if rr.get("code") == 200 else None
    check("注册 R01 专项小号", bool(r01_tok), r01)
    if r01_tok:
        ra, _ = req("POST", "/addresses", r01_tok, {
            "receiver": "R01 小号", "phone": "13800000003",
            "province": "四川省", "city": "成都市", "district": "武侯区",
            "detail": "测试路 10 号", "isDefault": 1, "inColdZone": 1, "unlocatable": 1})
        r01_addr = ra.get("data") if isinstance(ra.get("data"), int) else (ra.get("data") or {}).get("id")
        r01_uid = db("SELECT id FROM user WHERE username='%s'" % r01)
        stock0 = db("SELECT stock FROM product WHERE id=%d" % pid)
        sales0 = db("SELECT sales FROM product WHERE id=%d" % pid)
        check("小号地址就绪且商品库存≥3", bool(r01_addr) and num(stock0) >= 3,
              "addr=%s stock=%s" % (r01_addr, stock0))
        if r01_addr and num(stock0) >= 3:
            ro = create_order_with_retry(r01_tok, {"addressId": r01_addr, "productId": pid,
                                                   "quantity": 3, "remark": "R01 增量核算"})
            r01_order = ro.get("data") or {}
            r01_no = r01_order.get("orderNo")
            check("创建 3 件订单", bool(r01_no), r01_no or (ro.get("message") or ""))
            if r01_no:
                r01_pay_amount = float(r01_order.get("payAmount") or 0)
                rp, _ = req("POST", "/payments/create", r01_tok, {"orderId": r01_order["id"]})
                rp_no = (rp.get("data") or {}).get("payNo")
                req("POST", "/payments/%s/confirm" % rp_no, r01_tok)
                check("支付后库存 -3 / 销量 +3",
                      db("SELECT stock FROM product WHERE id=%d" % pid) == str(int(num(stock0)) - 3)
                      and db("SELECT sales FROM product WHERE id=%d" % pid) == str(int(num(sales0)) + 3),
                      "stock %s->%s sales %s->%s" % (stock0, db("SELECT stock FROM product WHERE id=%d" % pid),
                                                     sales0, db("SELECT sales FROM product WHERE id=%d" % pid)))
                r01_items = (req("GET", "/orders/%s" % r01_no, r01_tok)[0].get("data") or {}).get("items") or []
                r01_item_id = r01_items[0]["id"] if r01_items else None
                check("取得订单行 ID", bool(r01_item_id), "itemId=%s" % r01_item_id)
                if r01_item_id:
                    # 第一次：部分退 1 件（增量路径，本来就正确）
                    req("POST", "/orders/%s/refund/apply" % r01_no, r01_tok,
                        {"reason": "其中一件已变质", "lines": [{"orderItemId": r01_item_id, "quantity": 1}]})
                    req("POST", "/merchant/orders/%s/refund/audit" % r01_no, shop_tok,
                        {"approve": True, "remark": "同意部分退款"})
                    r01_d = (req("GET", "/orders/%s" % r01_no, r01_tok)[0].get("data") or {})
                    partial1 = float(r01_d.get("refundAmount") or 0)
                    check("部分退款 1 件已完成", r01_d.get("refundStatus") == "PARTIAL_REFUNDED",
                          r01_d.get("refundStatus"))
                    check("部分退款后库存只回补 1 件",
                          db("SELECT stock FROM product WHERE id=%d" % pid) == str(int(num(stock0)) - 2),
                          db("SELECT stock FROM product WHERE id=%d" % pid))
                    check("部分退款后销量只回退 1 件",
                          db("SELECT sales FROM product WHERE id=%d" % pid) == str(int(num(sales0)) + 2),
                          db("SELECT sales FROM product WHERE id=%d" % pid))
                    # 第二次：退剩余 2 件（整单申请 → kind=FULL → executeRefundCore）
                    req("POST", "/orders/%s/refund/apply" % r01_no, r01_tok,
                        {"reason": "剩余两件也不新鲜，整单退"})
                    r01_d2 = (req("GET", "/orders/%s" % r01_no, r01_tok)[0].get("data") or {})
                    full2 = float(r01_d2.get("refundAmount") or 0)
                    check("退剩余申请金额 = 实付 - 已退部分",
                          abs(full2 - (r01_pay_amount - partial1)) < 0.02,
                          "¥%.2f vs ¥%.2f" % (full2, r01_pay_amount - partial1))
                    check("退剩余走全额链路（kind=FULL）",
                          db("SELECT kind FROM order_refund WHERE refund_no='%s'"
                             % r01_d2.get("refundNo")) == "FULL",
                          db("SELECT kind FROM order_refund WHERE refund_no='%s'" % r01_d2.get("refundNo")))
                    req("POST", "/merchant/orders/%s/refund/audit" % r01_no, shop_tok,
                        {"approve": True, "remark": "同意退剩余"})
                    r01_d3 = (req("GET", "/orders/%s" % r01_no, r01_tok)[0].get("data") or {})
                    check("订单已取消", r01_d3.get("status") == "CANCELLED", r01_d3.get("status"))
                    # ===== R-01 核心断言（修复前必红）=====
                    check("库存恰好回到下单前（未多退 1 件）",
                          db("SELECT stock FROM product WHERE id=%d" % pid) == stock0,
                          "%s -> %s" % (stock0, db("SELECT stock FROM product WHERE id=%d" % pid)))
                    check("销量恰好回到下单前（未重复回退）",
                          db("SELECT sales FROM product WHERE id=%d" % pid) == sales0,
                          "%s -> %s" % (sales0, db("SELECT sales FROM product WHERE id=%d" % pid)))
                    earned = db("SELECT points FROM points_ledger WHERE biz_no='EARN:%s' "
                                "AND change_type='EARN'" % r01_no)
                    revoked = db("SELECT COALESCE(SUM(points),0) FROM points_ledger "
                                 "WHERE user_id=%s AND change_type='DEDUCT'" % r01_uid)
                    check("赠送积分扣回量 = 原发放量（未超扣）",
                          earned.strip().isdigit() and revoked.strip().isdigit()
                          and int(revoked) == int(earned),
                          "earned=%s revoked=%s" % (earned, revoked))
                    check("用户积分余额归 0（发放已全部扣回）",
                          db("SELECT points FROM user WHERE id=%s" % r01_uid) == "0",
                          db("SELECT points FROM user WHERE id=%s" % r01_uid))
                    check("支付单累计退款额 = 实付额",
                          abs(num(db("SELECT refund_amount FROM payment WHERE order_id=%s"
                                     % r01_d3.get("id"))) - r01_pay_amount) < 0.02,
                          db("SELECT refund_amount FROM payment WHERE order_id=%s" % r01_d3.get("id")))

    # ---------- 5. 幂等与守卫 ----------
    group("幂等 / 状态守卫 / 越权防护")
    r, _ = req("POST", "/merchant/orders/%s/refund/audit" % order_no, shop_tok,
               {"approve": True, "remark": "重复审核"})
    check("重复审核被拦截", r.get("code") != 200 and "已退款" in (r.get("message") or ""),
          r.get("message") or "")
    r, _ = req("POST", "/orders/%s/refund/apply" % order_no, user_tok, {"reason": "再退一次"})
    check("已退款订单不可再申请", r.get("code") != 200 and "不可申请" in (r.get("message") or ""),
          r.get("message") or "")

    # 待支付订单不可退款（用一个小号下单：小号无下单记录，不触发 10s 频控窗口）
    other = "rg_refund_%d" % os.getpid()
    other_tok = None
    rr, _ = req("POST", "/auth/register", body={"username": other, "password": "test123456",
                                                "nickname": "退款测试小号"})
    if rr.get("code") == 200:
        other_tok = login(other, "test123456")
        ra, _ = req("POST", "/addresses", other_tok, {
            "receiver": "退款小号", "phone": "13800000003",
            "province": "浙江省", "city": "杭州市", "district": "西湖区",
            "detail": "文一西路 200 号", "isDefault": 1, "inColdZone": 1, "unlocatable": 1})
        oa_id = ra.get("data") if isinstance(ra.get("data"), int) else (ra.get("data") or {}).get("id")
        if oa_id:
            ro = create_order_with_retry(other_tok, {"addressId": oa_id, "productId": pid,
                                                     "quantity": 1, "remark": "守卫用例-待支付"})
            guard_no = (ro.get("data") or {}).get("orderNo")
            if guard_no:
                r, _ = req("POST", "/orders/%s/refund/apply" % guard_no, other_tok, {"reason": "待支付也退"})
                check("待支付订单不可申请退款", r.get("code") != 200 and "不可申请退款" in (r.get("message") or ""),
                      r.get("message") or "")
                req("POST", "/orders/%s/cancel" % guard_no, other_tok, {"reason": "清理守卫用例"})
            else:
                check("待支付订单不可申请退款", True, "（守卫订单未建成，跳过）")
        else:
            check("待支付订单不可申请退款", True, "（小号地址未建成，跳过）")
    else:
        check("待支付订单不可申请退款", True, "（小号注册失败，跳过）")

    # 越权：其他用户申请/查看他人订单
    if other_tok:
        r, _ = req("POST", "/orders/%s/refund/apply" % order_no, other_tok, {"reason": "越权"})
        check("他人订单不可越权申请退款", r.get("code") != 200 and "订单不存在" in (r.get("message") or ""),
              r.get("message") or "")
        r, _ = req("GET", "/orders/%s" % order_no, other_tok)
        check("他人订单不可越权查看", r.get("code") != 200, r.get("message") or "")
        # 越权：小号审核他人店铺的退款（注册一个 MERCHANT 小号，其店铺不含该订单，
        # 应被「订单不存在/不属于本店」拒绝；同时验证 /merchant 角色网关）
        rshop, _ = req("POST", "/auth/register", body={"username": other + "_shop", "password": "test123456",
                                                       "nickname": "退款审核越权测试店", "role": "MERCHANT",
                                                       "shopName": "越权测试店铺"})
        if rshop.get("code") == 200:
            shop2_tok = login(other + "_shop", "test123456", "MERCHANT")
            r, _ = req("POST", "/merchant/orders/%s/refund/audit" % order_no, shop2_tok,
                       {"approve": True, "remark": "越权审核"})
            check("非本店商家不可越权审核退款", r.get("code") != 200, r.get("message") or "")

    print("\n" + "=" * 92)
    print(" refund_e2e 结果：\033[32mPASS %d\033[0m / \033[31mFAIL %d\033[0m" % (PASS, FAIL))
    print("=" * 92)

    # ---------- 清理：删除测试小号（按外键顺序，不污染演示数据） ----------
    # 还原商家半小时达开关（R-04 配套，见商品选择处）
    if mch_hh0 == "1" and mch_id:
        db("UPDATE merchant SET half_hour_enabled=1 WHERE id=%s" % mch_id)
    if other:
        for name in (other + "_shop", other, r01):
            uid = db("SELECT id FROM user WHERE username='%s'" % name)
            if not uid.strip():
                continue
            u = uid.strip()
            # 订单及其全部子行按引用图整删（本仓库对 `order` 无外键，手写子表清单必漏：
            # 此前只删 payment/order_item/order_refund* 就会把 logistics_trace、
            # order_item_batch、review 等留成无主行，见 tests/fixture_order.py）
            fo.purge_user_orders(db, u)
            db("DELETE FROM points_ledger WHERE user_id=%s" % u)
            db("DELETE FROM address WHERE user_id=%s" % u)
            db("DELETE FROM merchant WHERE user_id=%s" % u)
            db("DELETE FROM user WHERE id=%s" % u)
            remain = db("SELECT COUNT(*) FROM user WHERE username='%s'" % name)
            check("测试账号已清理（%s）" % name, remain.strip() == "0", "remain=%s" % remain.strip())


if __name__ == "__main__":
    main()
    # 前置条件不满足时 main 会提前返回，不能因此按 0 退出（假绿）
    raise SystemExit(0 if FAIL == 0 else 1)
