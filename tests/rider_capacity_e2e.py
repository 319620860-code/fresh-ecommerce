#!/usr/bin/env python3
"""鲜达生鲜 · 骑手运力占用与释放专项回归（零依赖，仅用标准库）。

覆盖（对应论文 4.4 调度引擎的运力约束，接口 GET /api/merchant/riders/capacity）：
    A 运力视图字段与 rider / order 两张表口径一致（total、idle+busy、在途单数逐行对账）
    B 下单即占用、取消即释放（一骑手一单的硬约束闭环；本店骑手全被在途单占满时
      由套件自建一次性空闲骑手做派单目标，不依赖全局运力状态）
    C 状态位与在途订单不一致时按订单双向纠偏（假闲、假忙都回正并落库）
    D 越权拦截与按商家隔离（消费者拿不到、其他商家看不到别人的骑手）
    E 收货地址坐标读写（就近派单的前置条件；编辑不带坐标不能把已有坐标抹成 NULL）

运行
----
    python tests/rider_capacity_e2e.py
    BASE=http://localhost:8081 python tests/rider_capacity_e2e.py
"""
import atexit
import json
import os
import random
import subprocess
import time
import urllib.error
import urllib.request

import fixture_product as fx

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://localhost:8081"
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

# 与 RiderCapacity.OCCUPYING_STATUSES 保持一致：占用运力的订单状态
OCCUPYING = ("CREATED", "PAID", "SHIPPED", "DELIVERED")

PASS = FAIL = 0
# 本脚本创建的收货地址，结束时统一清理（就近派单需要坐标，不能用种子地址）
TMP_ADDRESS_IDS = []
# 本脚本自备的一次性空闲骑手（仅在库里一家都空闲不出来时创建），结束时连同订单引用回收
TMP_RIDER_ID = None
# 本脚本自备的一次性测试商品（仅在库里选不出合格商品时创建），结束时下架
TMP_PRODUCT_ID = None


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
    out = subprocess.run(MYSQL.split() + ["-N", "--default-character-set=utf8", "-e", sql],
                         capture_output=True, timeout=25)
    if out.returncode != 0:
        raise RuntimeError("mysql 执行失败：%s\n%s"
                           % (sql, out.stderr.decode("utf-8", "ignore")))
    return out.stdout.decode("utf-8", "ignore").strip()


def num(sql, default=0.0):
    try:
        return float(db(sql))
    except ValueError:
        return default


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-44s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-44s %s" % (name, detail))


def group(title):
    print("\n" + "=" * 96)
    print("【%s】" % title)


def login(username, password, role=None):
    body = {"username": username, "password": password}
    if role:
        body["role"] = role
    r, _ = req("POST", "/auth/login", body=body)
    return (r.get("data") or {}).get("token")


def capacity(tok):
    r, _ = req("GET", "/merchant/riders/capacity", tok)
    return (r.get("data") or {}) if r.get("code") == 200 else {}


def row_of(vo, rider_id):
    for r in vo.get("riders") or []:
        if r.get("id") == rider_id:
            return r
    return {}


def my_address(tok, address_id):
    r, _ = req("GET", "/addresses", tok)
    return next((a for a in (r.get("data") or []) if a.get("id") == address_id), {})


def add_address(tok, body):
    r, _ = req("POST", "/addresses", tok, body)
    if r.get("code") == 200 and r.get("data"):
        TMP_ADDRESS_IDS.append(r.get("data"))
    return r


def cleanup_addresses():
    tok = login("user", "123456")
    if not tok:
        return
    for aid in TMP_ADDRESS_IDS:
        req("DELETE", "/addresses/%s" % aid, tok)
    if TMP_ADDRESS_IDS:
        ids = ",".join(str(i) for i in TMP_ADDRESS_IDS)
        left = int(num("SELECT COUNT(*) FROM address WHERE id IN (%s)" % ids))
        check("测试收货地址已清理（%d 条）" % len(TMP_ADDRESS_IDS), left == 0, "残留 %d" % left)


def cleanup_rider():
    """回收自备夹具骑手：先解绑订单引用再删行，否则商家运力视图里会永远挂着一个测试骑手。"""
    if not TMP_RIDER_ID:
        return
    db("UPDATE `order` SET rider_id=NULL WHERE rider_id=%s" % TMP_RIDER_ID)
    db("DELETE FROM rider WHERE id=%s" % TMP_RIDER_ID)
    left = int(num("SELECT COUNT(*) FROM rider WHERE id=%s" % TMP_RIDER_ID))
    check("自备夹具骑手已回收（id=%s）" % TMP_RIDER_ID, left == 0, "残留 %d" % left)


def cleanup_product():
    """回收自备夹具商品：订单还在就下架，订单已不在就删行。"""
    if not TMP_PRODUCT_ID:
        return
    mode, ok = fx.dispose(db, TMP_PRODUCT_ID)
    check("自备夹具商品已回收（id=%s→%s）" % (TMP_PRODUCT_ID, mode), ok)


def provision_product(mid):
    """自建一件常温、非直发、单价过起送价的在售商品，返回其 ID。"""
    global TMP_PRODUCT_ID
    pid = fx.provision(db, merchant_id=mid, price=45.00, stock=200, name="运力回归商品")
    if pid:
        TMP_PRODUCT_ID = pid
        return str(pid)
    return ""


def idle_rider_or_provision(mid):
    """给出一个可派单的空闲骑手 ID；库里一家都空闲不出来时自建一次性夹具。

    占用运力的订单状态含 PAID/SHIPPED/DELIVERED（见 RiderCapacity.OCCUPYING_STATUSES），
    开发库连跑多轮回归后这三态会长期堆积，种子的两三家骑手很容易全被置成 DISPATCHED。
    此时「就近派单」根本没有对象可断言，测试就变成偶发红——所以运力夹具由套件自备，
    不依赖全局运力状态。
    """
    global TMP_RIDER_ID
    target = db("SELECT id FROM rider WHERE merchant_id=%s AND status='IDLE' "
                "AND latitude IS NOT NULL ORDER BY id LIMIT 1" % mid)
    if target.isdigit():
        return target
    stamp = int(time.time()) % 1000000
    db("INSERT INTO rider (merchant_id, name, phone, latitude, longitude, status) "
       "VALUES (%s, '运力回归骑手 %d', '135%08d', 30.650000, 104.060000, 'IDLE')"
       % (mid, stamp, stamp))
    got = db("SELECT id FROM rider WHERE merchant_id=%s AND name='运力回归骑手 %d'" % (mid, stamp))
    if got.isdigit():
        TMP_RIDER_ID = int(got)
        return got
    return ""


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


def main():
    user_tok = login("user", "123456")
    shop_tok = login("shop", "123456", "MERCHANT")
    shop2_tok = login("shop2", "123456", "MERCHANT")
    check("登录 user / shop / shop2", bool(user_tok and shop_tok and shop2_tok))
    if not (user_tok and shop_tok and shop2_tok):
        return 1

    mid = db("SELECT id FROM merchant WHERE user_id=(SELECT id FROM user WHERE username='shop')")
    mid2 = db("SELECT id FROM merchant WHERE user_id=(SELECT id FROM user WHERE username='shop2')")
    # 套件自备夹具：种子库未预置 shop2 店铺时补一条已过审店铺（骑手池为空），结束后回收
    if not mid2.isdigit():
        shop2_uid = db("SELECT id FROM user WHERE username='shop2'")
        db("INSERT INTO merchant(user_id, shop_name, audit_status) "
           "VALUES(%s, 'E2E二号店', 'APPROVED')" % shop2_uid)
        mid2 = db("SELECT id FROM merchant WHERE user_id=%s" % shop2_uid)
        atexit.register(lambda: db("DELETE FROM merchant WHERE id=%s" % mid2))
    check("取得两个商家 ID", mid.isdigit() and mid2.isdigit(), "merchant=%s / %s" % (mid, mid2))
    if not (mid.isdigit() and mid2.isdigit()):
        return 1

    vo = capacity(shop_tok)
    if not vo:
        print("  \033[31m[ABORT]\033[0m GET /api/merchant/riders/capacity 无数据："
              "运行中的后端不含该接口（构建陈旧），需重新打包并重启 8081 后再跑")
        return 1

    # ================================================================
    group("A 运力视图字段与 rider / order 表口径一致")
    pool_ids = [int(x) for x in db(
        "SELECT id FROM rider WHERE merchant_id=%s ORDER BY id" % mid).split() if x.isdigit()]
    check("total 等于本店 rider 表行数", vo.get("total") == len(pool_ids),
          "接口 %s / 库 %s" % (vo.get("total"), len(pool_ids)))
    check("明细行数等于 total", len(vo.get("riders") or []) == vo.get("total"))
    check("idle + busy = total", vo.get("idle", -1) + vo.get("busy", -1) == vo.get("total"),
          "idle=%s busy=%s" % (vo.get("idle"), vo.get("busy")))
    db_idle = int(num("SELECT COUNT(*) FROM rider WHERE merchant_id=%s AND status='IDLE'" % mid))
    check("idle 等于库里 IDLE 行数", vo.get("idle") == db_idle,
          "接口 %s / 库 %s" % (vo.get("idle"), db_idle))
    db_inflight = int(num("SELECT COUNT(*) FROM `order` WHERE merchant_id=%s "
                          "AND rider_id IS NOT NULL AND status IN ('%s')"
                          % (mid, "','".join(OCCUPYING))))
    check("inFlightOrders 等于库里在途单数", vo.get("inFlightOrders") == db_inflight,
          "接口 %s / 库 %s" % (vo.get("inFlightOrders"), db_inflight))
    check("逐行 activeOrders 合计 = inFlightOrders",
          sum(r.get("activeOrders") or 0 for r in vo["riders"]) == vo.get("inFlightOrders"))
    check("逐行字段完整（id/name/status/activeOrders）",
          all(r.get("id") is not None and r.get("name") and r.get("phone")
              and r.get("status") in ("IDLE", "DISPATCHED") and r.get("activeOrders") is not None
              for r in vo["riders"]))
    check("IDLE 行的 activeOrders 恒为 0",
          all(r.get("activeOrders") == 0 for r in vo["riders"] if r.get("status") == "IDLE"))
    check("有在途单的行状态恒为 DISPATCHED",
          all(r.get("status") == "DISPATCHED" for r in vo["riders"] if r.get("activeOrders", 0) > 0))
    check("口径说明非空", bool(vo.get("note")), (vo.get("note") or "")[:26] + "…")
    busy_rows = [r for r in vo["riders"] if r.get("activeOrders", 0) > 0]
    check("latestOrderNo 归属该骑手",
          all(db("SELECT rider_id FROM `order` WHERE order_no='%s'" % r["latestOrderNo"])
              == str(r["id"]) for r in busy_rows),
          "抽检 %d 个占用中骑手" % len(busy_rows))

    # ================================================================
    group("B 下单即占用 / 取消即释放（一骑手一单）")
    # 收货地址坐标取派单目标骑手的坐标：就近派单结果唯一可复现，便于断言
    target = idle_rider_or_provision(mid)
    if not target.isdigit():
        check("可派单骑手就绪（复用空闲或自建夹具）", False, "自建夹具骑手失败")
        return 1
    if TMP_RIDER_ID:
        print("  \033[33m[NOTE]\033[0m 本店骑手全部在途，已自建一次性空闲骑手 %s 作为派单目标" % target)
    t_lat = db("SELECT latitude FROM rider WHERE id=%s" % target)
    t_lng = db("SELECT longitude FROM rider WHERE id=%s" % target)
    stamp = int(time.time())
    r = add_address(user_tok, {
        "receiver": "运力回归收件人", "phone": "139%08d" % random.randint(0, 99999999),
        "province": "四川省", "city": "成都市", "district": "武侯区",
        "detail": "运力回归测试地址 %d" % stamp,
        "latitude": float(t_lat), "longitude": float(t_lng)})
    geo_addr = r.get("data")
    check("新建带坐标收货地址", bool(geo_addr), r.get("message") or ("addressId=%s" % geo_addr))
    if not geo_addr:
        return 1
    got = my_address(user_tok, geo_addr)
    check("地址坐标已按写入值返回（Java 侧本轮修复点）",
          abs(float(got.get("latitude") or 0) - float(t_lat)) < 1e-6
          and abs(float(got.get("longitude") or 0) - float(t_lng)) < 1e-6,
          "lat=%s lng=%s" % (got.get("latitude"), got.get("longitude")))

    # 起送价按区域 29~39 元，常温非直发、单价 ≥39.5 的商品一单即可过门槛。
    # 目录里选不出来时自建夹具商品，而不是把库存门槛继续往下压：回归库的同店商品会被
    # 整轮套件逐单扣减、被别的套件下架、或本就该处在预售/冷链态（实测 iso 库三个候选
    # 分别是库存 1、预售中、冷链，常温非预售池已空）。商品夹具与自备骑手同理。
    pid = fx.pick(db, merchant_id=mid, min_price=39.5)
    if not pid:
        pid = provision_product(mid)
    near = fx.candidates(db, merchant_id=mid, min_price=39.5)
    check("取得或自建本店常温非直发测试商品", bool(pid),
          "productId=%s 同价位候选=%s" % (pid or "", near))
    if not pid:
        return 1

    before_idle = capacity(shop_tok).get("idle")
    r = create_order_with_retry(user_tok, {
        "addressId": geo_addr, "productId": int(pid), "quantity": 1, "remark": "运力占用回归"})
    order = r.get("data") or {}
    no = order.get("orderNo")
    check("创建订单", bool(no), no or (r.get("message") or ""))
    if not no:
        return 1

    after = capacity(shop_tok)
    claim_id = db("SELECT rider_id FROM `order` WHERE order_no='%s'" % no)
    check("订单挂上就近空闲骑手", claim_id == target,
          "rider_id=%s（期望 %s）" % (claim_id, target))
    row = row_of(after, int(target))
    check("该骑手状态位翻为 DISPATCHED", row.get("status") == "DISPATCHED", row.get("status"))
    check("该骑手在途单数 =1", row.get("activeOrders") == 1, str(row.get("activeOrders")))
    check("空闲数随之减一", after.get("idle") == before_idle - 1,
          "idle %s→%s" % (before_idle, after.get("idle")))
    check("该骑手最近单号即本单", row.get("latestOrderNo") == no, row.get("latestOrderNo") or "")
    od, _ = req("GET", "/orders/%s" % no, user_tok)
    check("订单详情回显骑手姓名",
          (od.get("data") or {}).get("riderName") == db("SELECT name FROM rider WHERE id=%s" % target),
          (od.get("data") or {}).get("riderName") or "")

    # ================================================================
    group("C 状态位与在途订单不一致时按订单纠偏")
    db("UPDATE rider SET status='IDLE' WHERE id=%s" % target)
    healed = capacity(shop_tok)
    check("假闲（有在途单却标 IDLE）纠回 DISPATCHED",
          row_of(healed, int(target)).get("status") == "DISPATCHED",
          row_of(healed, int(target)).get("status"))
    check("假闲纠偏已落库（不是只改内存视图）",
          db("SELECT status FROM rider WHERE id=%s" % target) == "DISPATCHED")
    check("纠偏不丢在途单数", row_of(healed, int(target)).get("activeOrders") == 1)

    r, _ = req("POST", "/orders/%s/cancel" % no, user_tok, {"reason": "运力释放回归"})
    check("取消订单", r.get("code") == 200, r.get("message") or "")
    freed = capacity(shop_tok)
    check("取消后该骑手回到 IDLE", row_of(freed, int(target)).get("status") == "IDLE",
          row_of(freed, int(target)).get("status"))
    check("取消后该骑手在途单数归零", row_of(freed, int(target)).get("activeOrders") == 0)
    check("取消后空闲数回到下单前", freed.get("idle") == before_idle,
          "idle %s（下单前 %s）" % (freed.get("idle"), before_idle))
    check("取消后库里状态同步为 IDLE",
          db("SELECT status FROM rider WHERE id=%s" % target) == "IDLE")

    # 假忙注入只能挑「确实没有在途单」的骑手：有在途单的骑手标 DISPATCHED 是正确状态，
    # 拿它注入会得到「纠偏不生效」的假 FAIL
    idle_rows = [r for r in freed.get("riders") or []
                 if r.get("status") == "IDLE" and (r.get("activeOrders") or 0) == 0]
    if idle_rows:
        fake_id = idle_rows[0]["id"]
        db("UPDATE rider SET status='DISPATCHED' WHERE id=%s" % fake_id)
        fake = capacity(shop_tok)
        check("假忙（标 DISPATCHED 却无在途单）纠回 IDLE",
              row_of(fake, fake_id).get("status") == "IDLE",
              row_of(fake, fake_id).get("status"))
        check("假忙纠偏同样落库",
              db("SELECT status FROM rider WHERE id=%s" % fake_id) == "IDLE")
        check("假忙纠偏后空闲数回到实际值",
              fake.get("idle") == len(idle_rows),
              "idle=%s（实际空闲 %d 人）" % (fake.get("idle"), len(idle_rows)))
    else:
        check("存在无在途单的骑手可供假忙纠偏验证", False, "本店骑手全部在途")

    # ================================================================
    group("D 越权拦截与按商家隔离")
    r, _ = req("GET", "/merchant/riders/capacity", user_tok)
    check("消费者无权查看商家运力", r.get("code") != 200, r.get("message") or "")
    r2, _ = req("GET", "/merchant/riders/capacity", shop2_tok)
    vo2 = r2.get("data") or {}
    pool2 = [int(x) for x in db(
        "SELECT id FROM rider WHERE merchant_id=%s ORDER BY id" % mid2).split() if x.isdigit()]
    check("其他商家可访问自己的运力视图", r2.get("code") == 200, r2.get("message") or "")
    seen2 = sorted(rr.get("id") for rr in vo2.get("riders") or [])
    check("其他商家只看到自己的骑手池", seen2 == sorted(pool2),
          "接口 %s / 库 %s" % (seen2, sorted(pool2)))
    names2 = {rr.get("name") for rr in vo2.get("riders") or []}
    other_names = set(db("SELECT name FROM rider WHERE merchant_id=%s" % mid).split("\n"))
    check("视图里不含别家骑手的姓名/电话",
          not names2.intersection(other_names)
          and not {rr.get("phone") for rr in vo2.get("riders") or []}
          .intersection(set(db("SELECT phone FROM rider WHERE merchant_id=%s" % mid).split("\n"))),
          "本店骑手 %d 人未出现在别家视图" % len(pool_ids))

    # ================================================================
    group("E 收货地址坐标读写（就近派单前置条件）")
    r = add_address(user_tok, {
        "receiver": "坐标回归收件人", "phone": "137%08d" % random.randint(0, 99999999),
        "province": "四川省", "city": "成都市", "district": "锦江区",
        "detail": "坐标回归地址 %d" % stamp})
    plain_addr = r.get("data")
    check("不带坐标的地址可创建", bool(plain_addr), r.get("message") or ("addressId=%s" % plain_addr))
    if plain_addr:
        plain = my_address(user_tok, plain_addr)
        check("留空坐标的地址不参与派单（保持 NULL）",
              plain.get("latitude") is None and plain.get("longitude") is None,
              "lat=%s lng=%s" % (plain.get("latitude"), plain.get("longitude")))

    edit_body = {"receiver": "运力回归收件人", "phone": "139%08d" % random.randint(0, 99999999),
                 "province": "四川省", "city": "成都市", "district": "青羊区",
                 "detail": "编辑后不改坐标 %d" % stamp}
    r, _ = req("PUT", "/addresses/%s" % geo_addr, user_tok, edit_body)
    check("编辑地址（请求体不含坐标）返回成功", r.get("code") == 200, r.get("message") or "")
    kept = my_address(user_tok, geo_addr)
    check("已有坐标未被抹成 NULL（传了才改）",
          abs(float(kept.get("latitude") or 0) - float(t_lat)) < 1e-6
          and abs(float(kept.get("longitude") or 0) - float(t_lng)) < 1e-6,
          "lat=%s lng=%s" % (kept.get("latitude"), kept.get("longitude")))

    req("PUT", "/addresses/%s" % geo_addr, user_tok,
        dict(edit_body, latitude=30.7000, longitude=104.1000))
    moved = my_address(user_tok, geo_addr)
    check("显式传坐标时按新值更新",
          abs(float(moved.get("latitude") or 0) - 30.7) < 1e-6
          and abs(float(moved.get("longitude") or 0) - 104.1) < 1e-6,
          "lat=%s lng=%s" % (moved.get("latitude"), moved.get("longitude")))

    bad = {"receiver": "越界收件人", "phone": "136%08d" % random.randint(0, 99999999),
           "detail": "越界坐标", "latitude": 91, "longitude": 104.0}
    r, _ = req("POST", "/addresses", user_tok, bad)
    check("纬度越界被参数校验拦住", r.get("code") != 200 and "纬度" in (r.get("message") or ""),
          r.get("message") or "")
    bad["latitude"] = 30.6
    bad["longitude"] = -181
    r, _ = req("POST", "/addresses", user_tok, bad)
    check("经度越界被参数校验拦住", r.get("code") != 200 and "经度" in (r.get("message") or ""),
          r.get("message") or "")

    return 0


if __name__ == "__main__":
    code = 1
    try:
        code = main()
    finally:
        # 清理放在汇总之前：清理本身也是一条断言，不能被已打印的统计漏计
        cleanup_addresses()
        cleanup_rider()
        cleanup_product()
        color = "\033[32m" if FAIL == 0 else "\033[31m"
        print("\n" + "=" * 96)
        print("%srider_capacity_e2e 结果：PASS %d / FAIL %d\033[0m" % (color, PASS, FAIL))
    raise SystemExit(code or (0 if FAIL == 0 else 1))
