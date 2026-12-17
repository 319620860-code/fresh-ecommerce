#!/usr/bin/env python3
"""鲜达生鲜 · P1 业务生命周期补全专项回归测试（零依赖，仅用标准库）。

以 P2-2 退款闭环为基准线补齐的四项 P1：
  P1-1 退款审核超时处置：催办站内信（幂等唯一）+ 超时系统自动同意（复用原子退款）
  P1-2 已完成订单售后窗口：窗口内可申请、超窗口被拒、窗口内可再次申请
  P1-3 已支付未发货自主取消：取消即原路退款（支付单/库存/销量/券/积分全回退）+ 已发货守卫
  P1-4 自动确认收货：超期自动完成（不覆盖真实送达时间）+ 窗口内不动 + 幂等

说明
----
- 测试账号为 rg_p1_<pid> 小号，结束自动清理，不污染演示数据；
- 收货地址使用「有区域但未开通半小时达」的城市（成都市，delivery_zone 均
  half_hour_supported=0），保证订单为标准配送（STANDARD），避免半小时达
  订单支付后自动拣货导致状态机跳跃；未匹配区域的城市自第十一轮红队起被拒单
  （任意城市免运费绕过），不能再作为夹具；
- 发货/模拟配送统一用 ADMIN 账号（归属校验放行管理员）；
- 涉及时间的场景通过 DB 改写时间戳构造（25h/49h/8天/6天/3天），再调管理端
  手动触发接口执行扫描，无需真实等待。

运行
----
    python tests/p1_lifecycle_e2e.py
    BASE=http://localhost:8081 API_PREFIX=/api python tests/p1_lifecycle_e2e.py
"""
import atexit
import json
import os
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request

import fixture_product as fx
import fixture_order as fo

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

PASS = FAIL = 0
# 目录池为空时自建并顶上的夹具商品，收尾统一回收（atexit，提前 return 也不会漏）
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
        out = subprocess.run(MYSQL.split() + ["-N", "-e", sql], capture_output=True, timeout=20)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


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


def create_order_with_retry(token, body, retries=4):
    """创建订单，命中 10s 下单频控时等待一个窗口后重试（与 scenario_business 同范式）。"""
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


def pay_order(token, order):
    """创建支付单并模拟支付确认，返回 (payNo, 是否成功)"""
    r, _ = req("POST", "/payments/create", token, {"orderId": order["id"]})
    pay_no = (r.get("data") or {}).get("payNo")
    if not pay_no:
        return None, False
    r2, _ = req("POST", "/payments/%s/confirm" % pay_no, token)
    return pay_no, (r2.get("data") or {}).get("status") == "SUCCESS"


def deliver_via_simulate(admin_tok, order_no, max_calls=6):
    """ADMIN 模拟配送推进：标准配送 3 步到 DELIVERED，返回最终状态。"""
    for _ in range(max_calls):
        cur = order_detail(order_no).get("status")
        if cur in ("DELIVERED", "COMPLETED"):
            return cur
        req("POST", "/orders/%s/simulate-delivery" % order_no, admin_tok)
        time.sleep(0.2)
    return order_detail(order_no).get("status")


TOK = None  # 当前测试用户 token（main 中赋值），供 order_detail 默认使用


def order_detail(order_no, token=None):
    r, _ = req("GET", "/orders/%s" % order_no, token or TOK)
    return r.get("data") or {}


def order_status_db(order_no):
    """DB 直读订单状态（绕开 HTTP，避免 token 遗漏导致的误报）"""
    return db("SELECT status FROM `order` WHERE order_no='%s'" % order_no)


def refund_status_db(order_no):
    return db("SELECT refund_status FROM `order` WHERE order_no='%s'" % order_no)


def main():
    global TOK
    admin_tok = login("admin", "123456", "ADMIN")
    shop_tok = login("shop", "123456", "MERCHANT")
    uname = "rg_p1_%d" % os.getpid()
    rr, _ = req("POST", "/auth/register", body={"username": uname, "password": "test123456",
                                                "nickname": "P1生命周期测试小号"})
    user_tok = login(uname, "test123456") if rr.get("code") == 200 else None
    check("登录 admin / shop + 注册测试小号", bool(admin_tok and shop_tok and user_tok))
    if not (admin_tok and shop_tok and user_tok):
        return
    TOK = user_tok

    # ---------- 准备：地址（已匹配区域、未开通半小时达 → 标准配送）+ shop 店铺商品 ----------
    group("准备：收货地址 / 测试商品")
    ra, _ = req("POST", "/addresses", user_tok, {
        "receiver": "P1测试", "phone": "13800000009",
        "province": "四川省", "city": "成都市", "district": "武侯区",
        "detail": "测试地址 1 号", "inColdZone": 1, "isDefault": 1, "unlocatable": 1})
    addr_id = ra.get("data") if isinstance(ra.get("data"), int) else (ra.get("data") or {}).get("id")
    check("创建收货地址（区域内、半小时达未开通→标准配送）", bool(addr_id), "addressId=%s" % addr_id)

    # 选品条件里的库存、冷链、预售都是「随轮次变化的量」：整轮链式回归单向扣减演示库存，
    # 别的套件会下架/改价，种子又把商品置成预售/冷链态（实测链式跑到这里时同店候选只剩
    # 「库存 1 / 预售中 / 冷链」）。池子为空时自建夹具商品顶上，而不是把门槛继续往下压。
    pid = fx.pick(db, merchant_id=1, min_stock=8)
    if not pid:
        pid = fx.provision(db, merchant_id=1, price=45.00, stock=200, name="生命周期回归商品")
        if pid:
            FIXTURE_PRODUCT_IDS.append(pid)
            atexit.register(dispose_fixture_products)
    near = fx.candidates(db, merchant_id=1)
    check("取得或自建 shop 店铺测试商品", bool(pid), "productId=%s 同店候选=%s" % (pid or "", near))
    if not (addr_id and pid):
        return

    # 配送渠道夹具：种子把 shop（merchant_id=1）设为 PLATFORM 平台运力（自动履约，商家不可发货），
    # 本套件验证的是 SELF 链路的「商家/管理员发货 → SHIPPED」；临时改为 SELF，结束时还原。
    _orig_chan = (db("SELECT delivery_channel FROM merchant WHERE id=1;") or 'SELF').strip() or 'SELF'
    if _orig_chan != 'SELF':
        db("UPDATE merchant SET delivery_channel='SELF' WHERE id=1;")
        import atexit
        atexit.register(lambda: db("UPDATE merchant SET delivery_channel='%s' WHERE id=1;" % _orig_chan))

    created = []  # 记录本测试创建的订单号，供清理

    def new_order(remark):
        r = create_order_with_retry(user_tok, {"addressId": addr_id, "productId": pid,
                                               "quantity": 2, "remark": remark})
        o = r.get("data") or {}
        if o.get("orderNo"):
            created.append(o["orderNo"])
        return o

    # ==================================================================
    # P1-3 已支付未发货 → 用户自主取消（取消即原路退款）
    # ==================================================================
    group("P1-3 已支付未发货订单自主取消（取消即原路退款）")
    # 基准值必须在下单前采集（下单即预占库存、支付即累加销量，退款回退到下单前水平）
    stock0 = db("SELECT stock FROM product WHERE id=%d" % pid)
    sales0 = db("SELECT sales FROM product WHERE id=%d" % pid)
    o1 = new_order("P1-3自主取消")
    check("创建订单 o1", bool(o1.get("orderNo")), o1.get("orderNo") or "")
    if o1:
        no1 = o1["orderNo"]
        pay_no1, paid = pay_order(user_tok, o1)
        check("o1 模拟支付成功", paid, "payNo=%s" % pay_no1)
        check("o1 支付后为 PAID（标准配送不自动拣货）", order_detail(no1).get("status") == "PAID",
              order_detail(no1).get("status"))

        r, _ = req("POST", "/orders/%s/cancel?reason=%s" % (no1, urllib.parse.quote("拍错了，取消")),
                   user_tok)
        check("已支付未发货可自主取消", r.get("code") == 200, r.get("message") or "")
        d = order_detail(no1)
        check("o1 状态=已取消", d.get("status") == "CANCELLED" and order_status_db(no1) == "CANCELLED",
              "http=%s db=%s" % (d.get("status"), order_status_db(no1)))
        check("o1 退款状态=已退款", d.get("refundStatus") == "REFUNDED"
              and refund_status_db(no1) == "REFUNDED",
              "http=%s db=%s" % (d.get("refundStatus"), refund_status_db(no1)))
        check("o1 退款单号已生成", bool(d.get("refundNo")) and
              bool(db("SELECT refund_no FROM `order` WHERE order_no='%s'" % no1)),
              d.get("refundNo") or "")
        check("o1 取消原因=用户原因（非退款前缀）", d.get("cancelReason") == "拍错了，取消",
              d.get("cancelReason"))
        rp, _ = req("GET", "/payments/%s" % pay_no1, user_tok)
        check("o1 支付单=已退款", (rp.get("data") or {}).get("status") == "REFUNDED",
              (rp.get("data") or {}).get("status"))
        check("o1 库存已回补到下单前", db("SELECT stock FROM product WHERE id=%d" % pid) == stock0,
              "%s -> %s" % (stock0, db("SELECT stock FROM product WHERE id=%d" % pid)))
        check("o1 销量已回退到下单前", db("SELECT sales FROM product WHERE id=%d" % pid) == sales0,
              "%s -> %s" % (sales0, db("SELECT sales FROM product WHERE id=%d" % pid)))

        r, _ = req("POST", "/orders/%s/cancel" % no1, user_tok, {"reason": "再取消一次"})
        check("重复取消被守卫拦截", r.get("code") != 200, r.get("message") or "")

    # ==================================================================
    # P1-3 守卫：已发货订单不可自主取消（引导走退款申请）
    # ==================================================================
    group("P1-3 守卫：已发货订单不可自主取消")
    o2 = new_order("P1-3发货守卫")
    check("创建订单 o2", bool(o2.get("orderNo")), o2.get("orderNo") or "")
    if o2:
        no2 = o2["orderNo"]
        pay_order(user_tok, o2)
        r, _ = req("POST", "/orders/%s/ship" % no2, admin_tok)
        check("ADMIN 发货 o2 成功", r.get("code") == 200, r.get("message") or "")
        check("o2 状态=已发货", order_detail(no2).get("status") == "SHIPPED")
        r, _ = req("POST", "/orders/%s/cancel" % no2, user_tok, {"reason": "发了也取消"})
        check("已发货订单不可自主取消", r.get("code") != 200 and "申请退款" in (r.get("message") or ""),
              r.get("message") or "")
        # 清理 o2：走退款申请 → 商家同意（顺带覆盖 SHIPPED 退款链路）
        req("POST", "/orders/%s/refund/apply" % no2, user_tok, {"reason": "测试清理"})
        r, _ = req("POST", "/merchant/orders/%s/refund/audit" % no2, shop_tok,
                   {"approve": True, "remark": "测试清理"})
        check("o2 经退款链路清理", r.get("code") == 200 and
              order_detail(no2).get("refundStatus") == "REFUNDED", r.get("message") or "")

    # ==================================================================
    # P1-2 已完成订单售后窗口
    # ==================================================================
    group("P1-2 已完成订单售后窗口（默认 7 天）")
    o3 = new_order("P1-2售后窗口")
    check("创建订单 o3", bool(o3.get("orderNo")), o3.get("orderNo") or "")
    if o3:
        no3 = o3["orderNo"]
        pay_order(user_tok, o3)
        req("POST", "/orders/%s/ship" % no3, admin_tok)
        st = deliver_via_simulate(admin_tok, no3)
        check("o3 已送达", st == "DELIVERED", st)
        r, _ = req("POST", "/orders/%s/receive" % no3, user_tok)
        check("o3 确认收货 → 已完成", r.get("code") == 200 and order_detail(no3).get("status") == "COMPLETED",
              order_detail(no3).get("status"))

        r, _ = req("POST", "/orders/%s/refund/apply" % no3, user_tok, {"reason": "收货后发现坏了"})
        check("窗口内：已完成订单可申请退款", r.get("code") == 200, r.get("message") or "")
        r, _ = req("POST", "/merchant/orders/%s/refund/audit" % no3, shop_tok,
                   {"approve": False, "remark": "先驳回以便复测边界"})
        check("商家驳回（复测边界前置）", r.get("code") == 200, r.get("message") or "")

        db("UPDATE `order` SET receive_time = DATE_SUB(NOW(), INTERVAL 8 DAY) WHERE order_no='%s'" % no3)
        r, _ = req("POST", "/orders/%s/refund/apply" % no3, user_tok, {"reason": "第八天还能退吗"})
        check("超窗口：已完成订单不可申请退款", r.get("code") != 200 and "超出" in (r.get("message") or ""),
              r.get("message") or "")

        db("UPDATE `order` SET receive_time = DATE_SUB(NOW(), INTERVAL 6 DAY) WHERE order_no='%s'" % no3)
        r, _ = req("POST", "/orders/%s/refund/apply" % no3, user_tok, {"reason": "第六天可以退"})
        check("窗口内（第6天）：可再次申请", r.get("code") == 200, r.get("message") or "")

        pay_no3 = db("SELECT pay_no FROM payment WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s')" % no3)
        r, _ = req("POST", "/merchant/orders/%s/refund/audit" % no3, shop_tok,
                   {"approve": True, "remark": "同意退款"})
        check("商家同意 → COMPLETED 订单完成退款", r.get("code") == 200 and
              order_detail(no3).get("refundStatus") == "REFUNDED", r.get("message") or "")
        check("o3 退款后订单=已取消", order_detail(no3).get("status") == "CANCELLED",
              order_detail(no3).get("status"))
        rp, _ = req("GET", "/payments/%s" % pay_no3, user_tok)
        check("o3 支付单=已退款", (rp.get("data") or {}).get("status") == "REFUNDED",
              (rp.get("data") or {}).get("status"))

    # ==================================================================
    # P1-4 自动确认收货
    # ==================================================================
    group("P1-4 已送达订单自动确认收货（默认 7 天）")
    o4 = new_order("P1-4自动确认")
    o5 = new_order("P1-4窗口内守卫")
    check("创建订单 o4 / o5", bool(o4.get("orderNo") and o5.get("orderNo")),
          "%s / %s" % (o4.get("orderNo"), o5.get("orderNo")))
    if o4 and o5:
        no4, no5 = o4["orderNo"], o5["orderNo"]
        for o in (o4, o5):
            pay_order(user_tok, o)
            req("POST", "/orders/%s/ship" % o["orderNo"], admin_tok)
            deliver_via_simulate(admin_tok, o["orderNo"])
        check("o4 / o5 均已送达", order_detail(no4).get("status") == "DELIVERED"
              and order_detail(no5).get("status") == "DELIVERED",
              "%s / %s" % (order_detail(no4).get("status"), order_detail(no5).get("status")))

        # o4：送达时间改到 8 天前（超期）；o5：3 天前（窗口内）
        db("UPDATE `order` SET receive_time = DATE_SUB(NOW(), INTERVAL 8 DAY) WHERE order_no='%s'" % no4)
        db("UPDATE `order` SET receive_time = DATE_SUB(NOW(), INTERVAL 3 DAY) WHERE order_no='%s'" % no5)
        t4_before = db("SELECT receive_time FROM `order` WHERE order_no='%s'" % no4)

        r, _ = req("POST", "/admin/auto-receive/scan", admin_tok)
        check("管理端触发自动确认扫描", r.get("code") == 200, r.get("message") or "")
        d4 = order_detail(no4)
        check("o4 超期 → 自动确认完成", d4.get("status") == "COMPLETED"
              and order_status_db(no4) == "COMPLETED",
              "http=%s db=%s" % (d4.get("status"), order_status_db(no4)))
        t4_after = db("SELECT receive_time FROM `order` WHERE order_no='%s'" % no4)
        check("o4 真实送达时间未被覆盖", t4_before == t4_after and t4_after != "",
              "%s -> %s" % (t4_before, t4_after))
        check("o5 窗口内 → 保持已送达", order_detail(no5).get("status") == "DELIVERED",
              order_detail(no5).get("status"))

        r, _ = req("POST", "/admin/auto-receive/scan", admin_tok)
        check("重复触发幂等（o4 仍为已完成）", order_detail(no4).get("status") == "COMPLETED")
        r, _ = req("POST", "/orders/%s/receive" % no5, user_tok)
        check("o5 手动确认收货仍可用", r.get("code") == 200 and order_detail(no5).get("status") == "COMPLETED",
              r.get("message") or "")

    # ==================================================================
    # P1-1 退款审核超时处置
    # ==================================================================
    group("P1-1 退款审核超时处置（催办 + 系统自动同意）")
    o6 = new_order("P1-1审核超时")
    check("创建订单 o6", bool(o6.get("orderNo")), o6.get("orderNo") or "")
    if o6:
        no6 = o6["orderNo"]
        pay_order(user_tok, o6)
        r, _ = req("POST", "/orders/%s/refund/apply" % no6, user_tok, {"reason": "超时审核测试"})
        check("o6 提交退款申请", r.get("code") == 200 and order_detail(no6).get("refundStatus") == "APPLIED",
              r.get("message") or "")

        # 25 小时：催办（不发自动同意）
        db("UPDATE `order` SET refund_apply_time = DATE_SUB(NOW(), INTERVAL 25 HOUR) WHERE order_no='%s'" % no6)
        r, _ = req("POST", "/admin/refund-audit/scan", admin_tok)
        data = r.get("data") or {}
        check("管理端触发审核超时扫描", r.get("code") == 200, r.get("message") or "")
        check("已生成催办（reminded≥1）", (data.get("reminded") or 0) >= 1, "reminded=%s" % data.get("reminded"))
        check("未达自动同意（autoApproved=0）", (data.get("autoApproved") or 0) == 0,
              "autoApproved=%s" % data.get("autoApproved"))
        note = db("SELECT COUNT(*) FROM notification WHERE biz_no='REFUND_REMIND:%s'" % no6)
        check("商家催办站内信已生成", note == "1", "count=%s" % note)
        check("催办后 o6 仍在审核中", order_detail(no6).get("refundStatus") == "APPLIED")

        # 49 小时：系统自动同意（原子退款）
        db("UPDATE `order` SET refund_apply_time = DATE_SUB(NOW(), INTERVAL 49 HOUR) WHERE order_no='%s'" % no6)
        r, _ = req("POST", "/admin/refund-audit/scan", admin_tok)
        data = r.get("data") or {}
        check("系统自动同意（autoApproved≥1）", (data.get("autoApproved") or 0) >= 1,
              "autoApproved=%s" % data.get("autoApproved"))
        d6 = order_detail(no6)
        check("o6 退款状态=已退款", d6.get("refundStatus") == "REFUNDED"
              and refund_status_db(no6) == "REFUNDED",
              "http=%s db=%s" % (d6.get("refundStatus"), refund_status_db(no6)))
        check("o6 订单=已取消", d6.get("status") == "CANCELLED"
              and order_status_db(no6) == "CANCELLED",
              "http=%s db=%s" % (d6.get("status"), order_status_db(no6)))
        check("o6 审核备注=系统自动同意", "自动同意" in (d6.get("refundAuditRemark") or ""),
              d6.get("refundAuditRemark"))
        pay_no6 = db("SELECT pay_no FROM payment WHERE order_id=(SELECT id FROM `order` WHERE order_no='%s')" % no6)
        rp, _ = req("GET", "/payments/%s" % pay_no6, user_tok)
        check("o6 支付单=已退款", (rp.get("data") or {}).get("status") == "REFUNDED",
              (rp.get("data") or {}).get("status"))
        note2 = db("SELECT COUNT(*) FROM notification WHERE biz_no='REFUND_REMIND:%s'" % no6)
        check("催办信不重复生成", note2 == "1", "count=%s" % note2)

        r, _ = req("POST", "/admin/refund-audit/scan", admin_tok)
        data = r.get("data") or {}
        check("重复触发幂等（autoApproved=0）", (data.get("autoApproved") or 0) == 0,
              "autoApproved=%s" % data.get("autoApproved"))

    # ==================================================================
    print("\n" + "=" * 92)
    print(" p1_lifecycle_e2e 结果：\033[32mPASS %d\033[0m / \033[31mFAIL %d\033[0m" % (PASS, FAIL))
    print("=" * 92)

    # ---------- 清理：删除测试小号及其订单数据（按外键顺序） ----------
    group("清理测试数据")
    for no in created:
        db("DELETE FROM notification WHERE biz_no='REFUND_REMIND:%s'" % no)
    uid = db("SELECT id FROM user WHERE username='%s'" % uname)
    if uid.strip():
        u = uid.strip()
        # 订单子行按引用图整删（本仓库对 `order` 无外键，只删 payment/order_item 会把
        # logistics_trace / order_item_batch / order_refund 等留成无主行，见 tests/fixture_order.py）
        fo.purge_user_orders(db, u)
        db("DELETE FROM address WHERE user_id=%s" % u)
        db("DELETE FROM user WHERE id=%s" % u)
        remain = db("SELECT COUNT(*) FROM user WHERE username='%s'" % uname)
        check("测试账号已清理（%s）" % uname, remain.strip() == "0", "remain=%s" % remain.strip())


if __name__ == "__main__":
    main()
    # 前置条件不满足时 main 会提前返回，不能因此按 0 退出（假绿）
    raise SystemExit(0 if FAIL == 0 else 1)
