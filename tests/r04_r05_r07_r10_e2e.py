#!/usr/bin/env python3
"""鲜达生鲜 · 业务规则第三批（R-04 / R-05 / R-07 / R-10）端到端验证。

验证项
------
R-04 已发货订单退款不回补库存（B 案口径：shipTime 非空 = 货已出仓）：
  - 已发货(SHIPPED)订单退款 → 订单取消、支付单已退款，但库存不回补；
  - 未发货(PAID)订单退款 → 库存照旧回补（原有行为不回归）。
R-05 定向折扣券按「适用商品小计」打折（而非全单金额）：
  - 构造 CATEGORY 定向券（scope=苹果分类），结算页试算：
    优惠额 == 范围内商品小计 × (1-rate)，明显小于按全单金额的打折额。
R-07 半小时达支付时复判营业时段：
  - 下单时刻在营业时段内 → delivery_mode=HALF_HOUR；
  - 把营业时段改到当前时刻之外再支付 → 自动拣货不触发（状态停留 PAID）、
    delivery_mode 降级 STANDARD、产生「配送方式调整」通知。
R-10 折扣券创建参数校验：
  - discountRate null/0/>1 一律拒绝；discountCap 负数拒绝；合法 0.85 通过。

运行
----
    python tests/r04_r05_r07_r10_e2e.py
（需后端已启动于 http://localhost:8081，且演示数据已初始化）

说明：下单接口有频控（order.throttle.seconds=10），本脚本共创建 3 笔订单，
顺序间隔 THROTTLE 秒创建。R-05 走 /promotions/calculate 试算，不创建订单。
结束后快照还原库存/积分/商家营业时段/测试券，演示数据零残留。
"""
import json
import os
import subprocess
import time
import urllib.error
import urllib.request
from decimal import Decimal, ROUND_HALF_UP

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

PASS = FAIL = 0
# 本机可能注入 HTTP_PROXY/HTTPS_PROXY 环境变量，会把 localhost 请求转给系统代理
# 导致「upstream connect failed」。测试一律直连，不走任何代理。
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
USER_ID = 3        # 演示消费者账号 user
APPLE = 1          # 范围内商品（category 7）
OUT_PID = 2        # 范围外商品（category 11，椰青 ¥89.90）
THROTTLE = 12      # 下单频控间隔(秒)；服务端默认 10，留 2s 缓冲
RATE = "0.90"      # R-05 定向折扣率（9 折）


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with OPENER.open(r, timeout=30) as x:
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
        print("  [PASS] %s" % name)
    else:
        FAIL += 1
        print("  [FAIL] %s  %s" % (name, detail))


def group(title):
    print("\n---- %s ----" % title)


def dec(v):
    try:
        return Decimal(str(v))
    except Exception:
        return Decimal("0")


def money(d):
    return d.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)


def stock_of(pid):
    return int(db("SELECT stock FROM product WHERE id=%s" % pid) or "0")


def points_row(uid):
    row = db("SELECT points, growth, member_level_id FROM user WHERE id=%d" % uid)
    parts = row.split("\t")
    return tuple(int(p) for p in parts) if len(parts) == 3 else (0, 0, 1)


def wait_throttle(state):
    now = time.time()
    wait = state["last"] + THROTTLE - now
    if wait > 0:
        time.sleep(wait)
    state["last"] = time.time()


def create_order(user_tok, addr_id, pid, qty=1, remark="R3B"):
    """加购物车 → 下单（不支付）。返回 (orderNo, orderId)。"""
    req("POST", "/cart", user_tok, {"productId": pid, "quantity": qty})
    cr, _ = req("GET", "/cart", user_tok)
    d = cr.get("data")
    items = d if isinstance(d, list) else ((d or {}).get("items") or [])
    cid = None
    for it in items:
        if not isinstance(it, dict):
            continue
        pidv = it.get("productId")
        if pidv is None:
            pidv = (it.get("product") or {}).get("id")
        if pidv == pid:
            cid = it.get("id")
            break
    if cid is None:
        # 只认 productId 命中自己那一行：拿 items[-1] 顶班会认领到共用账号 user 名下
        # 别的套件刚加的行，随后 DELETE 会把别人的夹具删掉（跨套件互相拆台）。
        return None, None
    orr, _ = req("POST", "/orders", user_tok,
                 {"addressId": int(addr_id), "cartItemIds": [cid], "remark": remark})
    order = (orr.get("data") or {})
    req("DELETE", "/cart/%s" % cid, user_tok)
    return order.get("orderNo"), order.get("id")


def create_order_only(user_tok, addr_id, pid, qty=1, remark="R3B"):
    """加购物车 → 下单（不创建支付）。返回 (orderNo, orderId)。带频控重试。"""
    ono = oid = None
    for attempt in range(3):
        ono, oid = create_order(user_tok, addr_id, pid, qty, remark)
        if ono:
            break
        print("    [重试] 下单未成功（可能频控），%ds 后重试 (%d/2)" % (THROTTLE, attempt + 1))
        time.sleep(THROTTLE)
    if not ono:
        return None, None, None
    pr, _ = req("POST", "/payments/create", user_tok, {"orderId": oid})
    pay_no = ((pr.get("data") or {}).get("payNo")) or ((pr.get("data") or {}).get("paymentNo"))
    return ono, oid, pay_no


def confirm_pay(pay_no, tok):
    if pay_no:
        req("POST", "/payments/%s/confirm" % pay_no, tok)


def create_and_pay(user_tok, addr_id, pid, qty=1, remark="R3B"):
    """下单 → 创建支付 → 确认支付。返回 (orderNo, orderId, payNo)。
    下单受服务端「同一用户最小下单间隔」频控，且可能有并行会话同时在用该账号
    下单，故对频控类失败做有限重试（间隔一个频控窗口）。"""
    for attempt in range(3):
        ono, oid = create_order(user_tok, addr_id, pid, qty, remark)
        if ono:
            break
        print("    [重试] 下单未成功（可能频控），%ds 后重试 (%d/2)" % (THROTTLE, attempt + 1))
        time.sleep(THROTTLE)
    if not ono:
        return None, None, None
    pr, _ = req("POST", "/payments/create", user_tok, {"orderId": oid})
    pay_no = ((pr.get("data") or {}).get("payNo")) or ((pr.get("data") or {}).get("paymentNo"))
    if pay_no:
        req("POST", "/payments/%s/confirm" % pay_no, user_tok)
    return ono, oid, pay_no


def order_detail(user_tok, ono):
    r, _ = req("GET", "/orders/%s" % ono, user_tok)
    return r.get("data") or {}


def refund_and_approve(user_tok, shop_tok, ono, reason="R3B 退款"):
    req("POST", "/orders/%s/refund/apply" % ono, user_tok, {"reason": reason})
    r, _ = req("POST", "/merchant/orders/%s/refund/audit" % ono, shop_tok,
               {"approve": True, "remark": "R3B 同意退款"})
    return r.get("code") == 200


def admin_create_coupon(admin_tok, form):
    r, _ = req("POST", "/admin/coupons", admin_tok, form)
    return r


def main():
    # ---------- 登录 ----------
    group("登录三角色")
    def login(u, p):
        r, _ = req("POST", "/auth/login", None, {"username": u, "password": p})
        return (r.get("data") or {}).get("token")
    user_tok = login("user", "123456")
    shop_tok = login("shop", "123456")
    admin_tok = login("admin", "123456")
    check("user/shop/admin 三角色登录", bool(user_tok and shop_tok and admin_tok))

    # ---------- 快照基线（用于零残留还原） ----------
    addr_id = db("SELECT id FROM address WHERE user_id=%d AND detail='规则测试路1号' "
                 "ORDER BY id DESC LIMIT 1" % USER_ID).strip()
    if not addr_id:
        db("INSERT INTO address (user_id, receiver, phone, province, city, district, "
           "detail, is_default) VALUES (%d, '规则测试', '13800000003', '四川省', '成都市', "
           "'高新区', '规则测试路1号', 0)" % USER_ID)
        addr_id = db("SELECT id FROM address WHERE user_id=%d AND detail='规则测试路1号' "
                     "ORDER BY id DESC LIMIT 1" % USER_ID).strip()
    pts0 = points_row(USER_ID)
    stock0 = {p: stock_of(p) for p in (APPLE, OUT_PID)}
    mch0 = db("SELECT DATE_FORMAT(business_start,'%H:%i'), "
              "DATE_FORMAT(business_end,'%H:%i') FROM merchant WHERE id=1").split("\t")
    mch0 = tuple(mch0) if len(mch0) == 2 else ("08:00", "22:00")
    print("  基线：points=%s stock=%s 商家时段=%s" % (pts0, stock0, mch0))

    state = {"last": time.time()}  # 服务端可能有历史频控残留，首单也先等满窗口

    # ================= R-10 =================
    group("R-10 折扣券创建参数校验（discountRate ∈ (0,1)、cap ≥ 0）")
    # 注意：AdminCouponForm 的 @DecimalMin 对 amount 一律生效（折扣券也须填面额≥0.5），
    # 折扣券实际不使用面额，表单层仅作占位。
    base_form = {"name": "R10T-非法率", "type": "DISCOUNT", "threshold": 0,
                 "amount": 0.5, "discountRate": None, "discountCap": None,
                 "memberLevelId": 0, "scope": "ALL", "perLimit": 1, "totalCount": 10}
    f = dict(base_form); f["discountRate"] = None
    r = admin_create_coupon(admin_tok, f)
    check("R-10 discountRate=null 被拒绝", (r.get("code") or 0) != 200,
          "body=%s" % json.dumps(r, ensure_ascii=False)[:120])
    f = dict(base_form); f["discountRate"] = 0
    r = admin_create_coupon(admin_tok, f)
    check("R-10 discountRate=0 被拒绝", (r.get("code") or 0) != 200,
          "body=%s" % json.dumps(r, ensure_ascii=False)[:120])
    f = dict(base_form); f["discountRate"] = 1.2
    r = admin_create_coupon(admin_tok, f)
    check("R-10 discountRate=1.2 被拒绝", (r.get("code") or 0) != 200,
          "body=%s" % json.dumps(r, ensure_ascii=False)[:120])
    f = dict(base_form); f["discountRate"] = 0.85; f["discountCap"] = -5
    f["name"] = "R10T-负cap"
    r = admin_create_coupon(admin_tok, f)
    check("R-10 discountCap<0 被拒绝", (r.get("code") or 0) != 200,
          "body=%s" % json.dumps(r, ensure_ascii=False)[:120])
    f = dict(base_form); f["discountRate"] = 0.85; f["name"] = "R10T-合法券"
    r = admin_create_coupon(admin_tok, f)
    check("R-10 discountRate=0.85 创建成功", (r.get("code") or 0) == 200,
          "body=%s" % json.dumps(r, ensure_ascii=False)[:120])

    # ================= R-05 =================
    group("R-05 定向折扣券按适用商品小计打折（CATEGORY 范围）")
    cat_id = db("SELECT category_id FROM product WHERE id=%d" % APPLE).strip()
    tpl_form = {"name": "R05T-苹果9折", "type": "DISCOUNT", "threshold": 0,
                "amount": 0.5, "discountRate": float(RATE), "discountCap": None,
                "memberLevelId": 0, "scope": "CATEGORY", "scopeIds": cat_id,
                "perLimit": 1, "totalCount": 10}
    r = admin_create_coupon(admin_tok, tpl_form)
    check("R-05 创建 CATEGORY 定向券", (r.get("code") or 0) == 200,
          "body=%s" % json.dumps(r, ensure_ascii=False)[:120])
    tpl_id = db("SELECT id FROM coupon_template WHERE name='R05T-苹果9折' "
                "ORDER BY id DESC LIMIT 1").strip()
    uc_id = None
    if tpl_id:
        # 先看是否已有该模板的未用券（领取接口有频控，重跑时直接复用）
        myr, _ = req("GET", "/coupons/my?status=UNUSED", user_tok)
        for c in (myr.get("data") or []):
            if str(c.get("templateId")) == tpl_id:
                uc_id = c.get("id")
                break
        if uc_id is None:
            req("POST", "/coupons/claim", user_tok, {"templateId": int(tpl_id)})
            myr, _ = req("GET", "/coupons/my?status=UNUSED", user_tok)
            for c in (myr.get("data") or []):
                if str(c.get("templateId")) == tpl_id:
                    uc_id = c.get("id")
                    break
    check("R-05 用户领取定向券", uc_id is not None)

    if uc_id:
        lines_ab = [{"productId": APPLE, "quantity": 1},
                    {"productId": OUT_PID, "quantity": 1}]
        # 有券试算：范围内=苹果，范围外=椰青
        r1, _ = req("POST", "/promotions/calculate", user_tok,
                    {"lines": lines_ab, "couponIds": [uc_id], "usePoints": False})
        d1 = dec(((r1.get("data") or {}).get("couponDiscount")) or 0)
        # 无券试算：全单小计 / 仅范围内小计
        r2, _ = req("POST", "/promotions/calculate", user_tok,
                    {"lines": lines_ab, "usePoints": False})
        total_ab = dec(((r2.get("data") or {}).get("productTotal")) or 0)
        r3, _ = req("POST", "/promotions/calculate", user_tok,
                    {"lines": [{"productId": APPLE, "quantity": 1}], "usePoints": False})
        total_a = dec(((r3.get("data") or {}).get("productTotal")) or 0)
        exp_scope = money(total_a * (1 - Decimal(RATE)))       # 修复后应有优惠
        exp_full = money(total_ab * (1 - Decimal(RATE)))       # 旧实现（按全单打折）
        check("R-05 优惠额 == 范围内小计×(1-rate)",
              money(d1) == exp_scope and d1 > 0,
              "d1=%s expect_scope=%s (total_a=%s)" % (d1, exp_scope, total_a))
        check("R-05 未按全单金额打折（旧实现会得 %s）" % exp_full,
              money(d1) != exp_full and d1 < exp_full,
              "d1=%s expect_full=%s (total_ab=%s)" % (d1, exp_full, total_ab))

    # ================= R-04 =================
    group("R-04 已发货退款不回补库存 / 未发货退款回补")
    # 苹果+成都地址命中半小时达（支付即 autoPickup 发货），会干扰「发货/未发货」两个
    # 场景的构造。故先临时关闭商家半小时达，让订单走标准配送（shipTime 由显式发货置位）。
    db("UPDATE merchant SET half_hour_enabled=0 WHERE id=1")
    # 订单 A：显式发货后退款 → 库存不回补
    wait_throttle(state)
    ono_a, oid_a, pay_a = create_and_pay(user_tok, addr_id, APPLE, 1, "R3B-A")
    check("R-04 订单A创建并支付", bool(ono_a and pay_a), "ono=%s" % ono_a)
    r, _ = req("POST", "/orders/%s/ship" % ono_a, shop_tok)
    check("R-04 订单A发货（shipTime 非空）",
          (r.get("code") or 0) == 200 and
          (order_detail(user_tok, ono_a).get("shipTime") or "") != "",
          "body=%s" % json.dumps(r, ensure_ascii=False)[:120])
    s_a = stock_of(APPLE)
    ok = refund_and_approve(user_tok, shop_tok, ono_a)
    d_a = order_detail(user_tok, ono_a)
    check("R-04 订单A退款执行成功（订单取消）",
          ok and d_a.get("status") == "CANCELLED" and d_a.get("refundStatus") == "REFUNDED",
          "ok=%s status=%s refund=%s" % (ok, d_a.get("status"), d_a.get("refundStatus")))
    check("R-04 已发货退款：库存不回补（%d → %d）" % (s_a, stock_of(APPLE)),
          stock_of(APPLE) == s_a, "before=%d after=%d" % (s_a, stock_of(APPLE)))

    # 订单 B：未发货退款 → 库存照旧回补
    wait_throttle(state)
    ono_b, oid_b, pay_b = create_and_pay(user_tok, addr_id, APPLE, 1, "R3B-B")
    check("R-04 订单B创建并支付", bool(ono_b and pay_b), "ono=%s" % ono_b)
    s_b = stock_of(APPLE)
    ok = refund_and_approve(user_tok, shop_tok, ono_b)
    d_b = order_detail(user_tok, ono_b)
    check("R-04 未发货退款：库存回补 +1（%d → %d）" % (s_b, stock_of(APPLE)),
          ok and stock_of(APPLE) == s_b + 1, "before=%d after=%d" % (s_b, stock_of(APPLE)))

    # ================= R-07 =================
    group("R-07 半小时达支付时复判营业时段（超时段降级 STANDARD）")
    wait_throttle(state)
    # 重新开启半小时达 + 放宽营业时段，保证下单时刻在时段内
    db("UPDATE merchant SET half_hour_enabled=1, business_start='00:00:00', "
       "business_end='23:59:00' WHERE id=1")
    ono_c, oid_c, pay_c = create_order_only(user_tok, addr_id, APPLE, 1, "R3B-C")
    d_c = order_detail(user_tok, ono_c) if ono_c else {}
    check("R-07 营业时段内下单 deliveryMode=HALF_HOUR（且未支付）",
          bool(ono_c) and d_c.get("deliveryMode") == "HALF_HOUR"
          and d_c.get("status") == "CREATED",
          "ono=%s mode=%s status=%s" % (ono_c, d_c.get("deliveryMode"), d_c.get("status")))
    # 把营业时段改到当前时刻之外，再支付
    db("UPDATE merchant SET business_start='09:00:00', business_end='10:00:00' WHERE id=1")
    confirm_pay(pay_c, user_tok)
    d_c2 = order_detail(user_tok, ono_c)
    check("R-07 超时段支付：自动拣货未触发（状态停留 PAID）",
          d_c2.get("status") == "PAID", "status=%s" % d_c2.get("status"))
    check("R-07 超时段支付：deliveryMode 降级 STANDARD",
          d_c2.get("deliveryMode") == "STANDARD",
          "mode=%s" % d_c2.get("deliveryMode"))
    n = db("SELECT COUNT(*) FROM notification WHERE biz_no='DELIVERY_DOWNGRADE:%s'" % ono_c)
    check("R-07 产生「配送方式调整」通知", int(n or 0) >= 1, "count=%s" % n)
    # 收尾：该单未发货 → 走退款回补库存，同时清除测试订单
    if ono_c:
        refund_and_approve(user_tok, shop_tok, ono_c, "R3B-C 测试收尾退款")

    # ================= 清理（零残留） =================
    group("清理与还原")
    # 还原商家营业时段与半小时达开关
    db("UPDATE merchant SET half_hour_enabled=1, business_start='%s:00', "
       "business_end='%s:00' WHERE id=1" % (mch0[0], mch0[1]))
    mch_now = db("SELECT DATE_FORMAT(business_start,'%H:%i'), "
                 "DATE_FORMAT(business_end,'%H:%i') FROM merchant WHERE id=1").split("\t")
    check("商家营业时段已还原", tuple(mch_now) == mch0, "%s → %s" % (mch0, mch_now))
    # 还原库存（快照精确还原：A 单已发货退款消耗 1 件苹果属真实业务结果，演示库补回）
    for p, s in stock0.items():
        cur = stock_of(p)
        if cur != s:
            db("UPDATE product SET stock=%d WHERE id=%d" % (s, p))
    check("商品库存已还原", stock_of(APPLE) == stock0[APPLE] and stock_of(OUT_PID) == stock0[OUT_PID],
          "%s vs %s" % ({p: stock_of(p) for p in stock0}, stock0))
    # 还原积分
    db("UPDATE user SET points=%d, growth=%d, member_level_id=%d WHERE id=%d"
       % (pts0[0], pts0[1], pts0[2], USER_ID))
    check("用户积分/成长值/等级已还原", points_row(USER_ID) == pts0)
    # 删除测试券模板 + 用户券 + 通知
    db("DELETE FROM user_coupon WHERE template_id IN "
       "(SELECT id FROM coupon_template WHERE name LIKE 'R05T-%%' OR name LIKE 'R10T-%%')")
    db("DELETE FROM coupon_template WHERE name LIKE 'R05T-%%' OR name LIKE 'R10T-%%'")
    db("DELETE FROM notification WHERE biz_no LIKE 'DELIVERY_DOWNGRADE:%%'")
    db("DELETE FROM address WHERE user_id=%d AND detail='规则测试路1号'" % USER_ID)
    left = db("SELECT COUNT(*) FROM coupon_template WHERE name LIKE 'R05T-%%' OR name LIKE 'R10T-%%'")
    check("测试券模板已清理", int(left or 0) == 0, "left=%s" % left)

    # ---------- 汇总 ----------
    print("\n======== 结果：PASS=%d FAIL=%d ========" % (PASS, FAIL))
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
