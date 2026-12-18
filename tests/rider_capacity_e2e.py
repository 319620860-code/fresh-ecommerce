#!/usr/bin/env python3
"""鲜达生鲜 · 骑手运力占用与派单专项回归（零依赖，仅用标准库）。

覆盖（对应论文 4.4 调度引擎的运力约束，接口 GET /api/merchant/riders/capacity）：
    A 运力视图字段与 rider / order 两张表口径一致（total、idle+busy、逐行在途单数、
      并单容量 totalCapacity/freeCapacity 对账）
    B 下单即占用、取消即释放（并单口径：状态位表达「是否还有并单余量」，
      夹具骑手 max_load=1 时占一单即满载）
    C 并单容量：max_load=3 的夹具骑手连续承载 3 单才置满载，未满载期间一直是 IDLE
    D 服务半径围栏：把本店骑手半径压到 0.5 km 后下单，订单不挂骑手且运力视图给出原因
    E 状态位与在途订单不一致时按订单双向纠偏（假闲=满载却标 IDLE、假忙=有余量却标 DISPATCHED）
    F 越权拦截与按商家隔离（消费者拿不到、其他商家看不到别人的骑手）
    G 收货地址坐标读写（就近派单的前置条件；编辑不带坐标不能把已有坐标抹成 NULL）

时效可行性（承诺窗口 + 并单罚时 → 风险最小兜底派单）由 RiderCapacityTest 与
tests/rider_capacity_unit.cjs 双侧单测覆盖：e2e 的 etaMinutes 来自真实距离计算，
无法在不依赖外部路网数据的前提下钉成确定值。

运行
----
    python tests/rider_capacity_e2e.py
    BASE=http://localhost:8081 python tests/rider_capacity_e2e.py
    # 隔离实例：BASE=http://127.0.0.1:8091 MYSQL="mysql -uroot -p123456 fresh_ecommerce_rt14"
"""
import atexit
import json
import math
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
# 本脚本自备的一次性夹具骑手（B 用 max_load=1、C 用 max_load=3），结束时连同订单引用回收
TMP_RIDER_IDS = []
# 本脚本自备的一次性测试商品（仅在库里选不出合格商品时创建），结束时下架
TMP_PRODUCT_ID = None
# 库里没有 shop2 时自建的一次性「别家商家」夹具 (user_id, merchant_id)
TMP_SHOP2 = []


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


def haversine(lat1, lng1, lat2, lng2):
    r = 6371.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = p2 - p1
    dl = math.radians(lng2 - lng1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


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
        # 地址若仍挂着本套件创建的在途夹具单，删除接口会以「有未完成的订单」拒绝；
        # 先取消这些夹具单（并单/圈外组留下的是 CREATED），再删地址，避免残留。
        actives = db("SELECT order_no FROM `order` WHERE address_id=%s "
                     "AND status IN ('CREATED','PAID','SHIPPED')" % aid).split()
        for ono in actives:
            req("POST", "/orders/%s/cancel" % ono, tok, {"reason": "运力回归夹具收尾"})
        req("DELETE", "/addresses/%s" % aid, tok)
        if int(num("SELECT COUNT(*) FROM address WHERE id=%s" % aid)) > 0:
            # 兜底：仍被状态异常单占用时，把这些夹具单收尾后再删
            db("UPDATE `order` SET status='CANCELLED' WHERE address_id=%s "
               "AND status IN ('CREATED','PAID','SHIPPED')" % aid)
            req("DELETE", "/addresses/%s" % aid, tok)
    if TMP_ADDRESS_IDS:
        ids = ",".join(str(i) for i in TMP_ADDRESS_IDS)
        left = int(num("SELECT COUNT(*) FROM address WHERE id IN (%s)" % ids))
        check("测试收货地址已清理（%d 条）" % len(TMP_ADDRESS_IDS), left == 0, "残留 %d" % left)


def cleanup_riders():
    """回收夹具骑手：先解绑订单引用再删行，否则商家运力视图里会永远挂着测试骑手。"""
    for rid in TMP_RIDER_IDS:
        db("UPDATE `order` SET rider_id=NULL, rider_name=NULL WHERE rider_id=%s" % rid)
        db("DELETE FROM rider WHERE id=%s" % rid)
        left = int(num("SELECT COUNT(*) FROM rider WHERE id=%s" % rid))
        check("自备夹具骑手已回收（id=%s）" % rid, left == 0, "残留 %d" % left)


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


def second_merchant():
    """给出一个「别家商家」的 (token, merchant_id)：优先用库里的 shop2，没有就自建一次性夹具。

    越权与按商家隔离的断言不能依赖回归库恰好预置了某个账号——实测 rt14 就没有 shop2。
    注册接口支持 role=MERCHANT 并自动建待审核店铺档案，过审后即可作为隔离对照。
    """
    tok = login("shop2", "123456", "MERCHANT")
    mid = db("SELECT id FROM merchant WHERE user_id="
             "(SELECT id FROM user WHERE username='shop2')")
    if tok and mid.isdigit():
        return tok, int(mid), ""
    stamp = int(time.time()) % 1000000
    uname = "rtm_e2e_shop_%d" % stamp
    r, _ = req("POST", "/auth/register", body={
        "username": uname, "password": "123456", "nickname": "e2e二号商家",
        # phone 用 133 段，与夹具骑手的 135 段错开，避免同秒撞唯一索引
        "phone": "133%08d" % stamp, "role": "MERCHANT", "shopName": "E2E二号店 %d" % stamp})
    uid = r.get("data")
    if not isinstance(uid, int):
        return None, None, str(r.get("message") or r)[:60]
    db("UPDATE merchant SET audit_status='APPROVED' WHERE user_id=%d" % uid)
    mid = db("SELECT id FROM merchant WHERE user_id=%d" % uid)
    TMP_SHOP2.append((uid, int(mid) if mid.isdigit() else None))
    tok = login(uname, "123456", "MERCHANT")
    return (tok, int(mid), "") if tok and mid.isdigit() else (None, None, "自建二号商家登录失败")


def cleanup_second_merchant():
    for uid, mid in TMP_SHOP2:
        if mid:
            db("DELETE FROM merchant WHERE id=%d" % mid)
        db("DELETE FROM user WHERE id=%d" % uid)
        left = int(num("SELECT COUNT(*) FROM user WHERE id=%d" % uid))
        check("自备夹具商家账号已回收（user=%s）" % uid, left == 0, "残留 %d" % left)


def provision_rider(mid, tag, lat, lng, max_load, radius_km="3.00"):
    """自建一次性夹具骑手，返回其 ID。

    运力夹具必须由套件自备并钉死 max_load / service_radius_km：占用运力的订单状态含
    PAID/SHIPPED/DELIVERED（见 RiderCapacity.OCCUPYING_STATUSES），开发库连跑多轮回归后
    这三态会长期堆积，种子骑手的余量与半径都不可预期，断言就变成偶发红。
    """
    stamp = int(time.time()) % 1000000
    db("INSERT INTO rider (merchant_id, name, phone, latitude, longitude, status, "
       "max_load, service_radius_km) VALUES (%s, '运力回归%s %d', '135%08d', "
       "%.6f, %.6f, 'IDLE', %d, %s)"
       % (mid, tag, stamp, stamp, lat, lng, max_load, radius_km))
    got = db("SELECT id FROM rider WHERE merchant_id=%s AND name='运力回归%s %d'" % (mid, tag, stamp))
    if got.isdigit():
        TMP_RIDER_IDS.append(int(got))
        return got
    return ""


def create_order_with_retry(token, body, retries=4):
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


def rider_id_of(no):
    """骑手归属回库查：派单在下单事务内完成（OrderServiceImpl.claim），不依赖支付。"""
    v = db("SELECT rider_id FROM `order` WHERE order_no='%s'" % no)
    return int(v) if v.isdigit() else None


def main():
    user_tok = login("user", "123456")
    shop_tok = login("shop", "123456", "MERCHANT")
    check("登录 user / shop", bool(user_tok and shop_tok))
    if not (user_tok and shop_tok):
        return 1

    mid = db("SELECT id FROM merchant WHERE user_id=(SELECT id FROM user WHERE username='shop')")

    # 配送渠道夹具：种子把 shop 所在商家设为 PLATFORM（平台运力 → 订单发平台，不走自有骑手池），
    # 本套件验证的是商家自有骑手调度（claim / 并单容量 / 服务半径围栏）；临时改 SELF，退出时还原。
    if mid.isdigit():
        _orig_chan = (db("SELECT delivery_channel FROM merchant WHERE id=%s" % mid) or "").strip() or "SELF"
        if _orig_chan != "SELF":
            db("UPDATE merchant SET delivery_channel='SELF' WHERE id=%s" % mid)
            def _restore_chan(_mid=int(mid), _v=_orig_chan):
                db("UPDATE merchant SET delivery_channel='%s' WHERE id=%s" % (_v, _mid))
            atexit.register(_restore_chan)

    shop2_tok, mid2, why = second_merchant()
    check("取得两个商家 ID（别家商家优先用库里的 shop2，缺失则自建夹具）",
          mid.isdigit() and bool(shop2_tok) and mid2, "merchant=%s / %s %s" % (mid, mid2, why))
    if not (mid.isdigit() and shop2_tok and mid2):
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
    check("逐行字段完整（含 maxLoad/headroom/serviceRadiusKm/userId）",
          all(r.get("id") is not None and r.get("name") and r.get("phone")
              and r.get("status") in ("IDLE", "DISPATCHED", "OFFLINE")
              and all(k in r for k in ("activeOrders", "maxLoad", "headroom",
                                       "serviceRadiusKm", "userId"))
              for r in vo["riders"]))
    check("总容量等于逐行 maxLoad 合计",
          vo.get("totalCapacity") == sum(r.get("maxLoad") or 0 for r in vo["riders"]),
          "totalCapacity=%s" % vo.get("totalCapacity"))
    check("剩余容量 = 总容量 − 在途单",
          vo.get("freeCapacity") == vo.get("totalCapacity") - vo.get("inFlightOrders"),
          "free=%s" % vo.get("freeCapacity"))
    check("并单口径不变式：IDLE 行必有余量",
          all(r.get("activeOrders") < r.get("maxLoad") for r in vo["riders"]
              if r.get("status") == "IDLE"))
    check("并单口径不变式：DISPATCHED 行必已满载",
          all(r.get("activeOrders") >= r.get("maxLoad") for r in vo["riders"]
              if r.get("status") == "DISPATCHED"))
    check("headroom 等于上限减在途（不为负）",
          all(r.get("headroom") == max(0, r.get("maxLoad") - r.get("activeOrders"))
              for r in vo["riders"]))
    check("口径说明含并单容量与剩余容量", bool(vo.get("note"))
          and "并单容量" in vo["note"] and "总容量" in vo["note"], (vo.get("note") or "")[:26] + "…")
    busy_rows = [r for r in vo["riders"] if r.get("activeOrders", 0) > 0]
    check("latestOrderNo 归属该骑手",
          all(db("SELECT rider_id FROM `order` WHERE order_no='%s'" % r["latestOrderNo"])
              == str(r["id"]) for r in busy_rows),
          "抽检 %d 个带单骑手" % len(busy_rows))

    # ================================================================
    group("B 下单即占用 / 取消即释放（夹具骑手 max_load=1）")
    # 收货地址坐标取夹具骑手坐标：就近派单结果唯一可复现，便于断言
    single = provision_rider(mid, "单人", 30.650000, 104.060000, 1, "8.00")
    shared = provision_rider(mid, "并单", 30.700000, 104.100000, 3, "8.00")
    if not (single.isdigit() and shared.isdigit()):
        check("夹具骑手就绪（max_load=1 与 max_load=3 各一名）", False,
              "single=%s shared=%s" % (single, shared))
        return 1
    target = int(single)
    t_lat, t_lng = num("SELECT latitude FROM rider WHERE id=%s" % target), \
        num("SELECT longitude FROM rider WHERE id=%s" % target)
    stamp = int(time.time())
    r = add_address(user_tok, {
        "receiver": "运力回归收件人", "phone": "139%08d" % random.randint(0, 99999999),
        "province": "四川省", "city": "成都市", "district": "武侯区",
        "detail": "运力回归测试地址 %d" % stamp,
        "latitude": t_lat, "longitude": t_lng})
    geo_addr = r.get("data")
    check("新建带坐标收货地址", bool(geo_addr), r.get("message") or ("addressId=%s" % geo_addr))
    if not geo_addr:
        return 1
    got = my_address(user_tok, geo_addr)
    check("地址坐标已按写入值返回（Java 侧本轮修复点）",
          abs(float(got.get("latitude") or 0) - t_lat) < 1e-6
          and abs(float(got.get("longitude") or 0) - t_lng) < 1e-6,
          "lat=%s lng=%s" % (got.get("latitude"), got.get("longitude")))

    # 起送价按区域 29~39 元，常温非直发、单价 ≥39.5 的商品一单即可过门槛。
    # 目录里选不出来时自建夹具商品，而不是把库存门槛继续往下压：回归库的同店商品会被
    # 整轮套件逐单扣减、被别的套件下架、或本就该处在预售/冷链态（实测 iso 库三个候选
    # 分别是库存 1、预售中、冷链，常温非预售池已空）。商品夹具与自备骑手同理。
    # min_stock 要盖住本组要下的 4 单：回归库里演示商品会被前序套件逐单扣到只剩 1~4 件，
    # 只按「有货」选就会在第 2 单撞上「库存不足」，后面三条断言一起连带红（2026-11-02 隔离库实测）。
    pid = fx.pick(db, merchant_id=mid, min_price=39.5, min_stock=8)
    if not pid:
        pid = provision_product(mid)
    near = fx.candidates(db, merchant_id=mid, min_price=39.5)
    check("取得或自建本店常温非直发测试商品", bool(pid),
          "productId=%s 同价位候选=%s" % (pid or "", near))
    if not pid:
        return 1

    before_free = capacity(shop_tok).get("freeCapacity")
    r = create_order_with_retry(user_tok, {
        "addressId": geo_addr, "productId": int(pid), "quantity": 1, "remark": "运力占用回归"})
    order = r.get("data") or {}
    no = order.get("orderNo")
    check("创建订单", bool(no), no or (r.get("message") or ""))
    if not no:
        return 1

    after = capacity(shop_tok)
    check("订单挂上夹具骑手（max_load=1 距收货点最近）", rider_id_of(no) == target,
          "rider_id=%s（期望 %s）" % (db("SELECT rider_id FROM `order` WHERE order_no='%s'" % no), target))
    row = row_of(after, target)
    check("满载后状态位为 DISPATCHED", row.get("status") == "DISPATCHED", row.get("status"))
    check("该骑手在途单数 =1（已达上限）", row.get("activeOrders") == 1, str(row.get("activeOrders")))
    check("剩余容量随之减一", after.get("freeCapacity") == before_free - 1,
          "freeCapacity %s→%s" % (before_free, after.get("freeCapacity")))
    check("该骑手最近单号即本单", row.get("latestOrderNo") == no, row.get("latestOrderNo") or "")
    od, _ = req("GET", "/orders/%s" % no, user_tok)
    check("订单详情回显骑手姓名",
          (od.get("data") or {}).get("riderName") == db("SELECT name FROM rider WHERE id=%s" % target),
          (od.get("data") or {}).get("riderName") or "")

    # ================================================================
    group("C 并单容量：max_load=3 的骑手连续承载多单才置满载")
    s_lat, s_lng = num("SELECT latitude FROM rider WHERE id=%s" % shared), \
        num("SELECT longitude FROM rider WHERE id=%s" % shared)
    r = add_address(user_tok, {
        "receiver": "并单收件人", "phone": "138%08d" % random.randint(0, 99999999),
        "province": "四川省", "city": "成都市", "district": "锦江区",
        "detail": "并单回归地址 %d" % stamp, "latitude": s_lat, "longitude": s_lng})
    shared_addr = r.get("data")
    check("并单收货地址就绪", bool(shared_addr), r.get("message") or "")
    if not shared_addr:
        return 1
    nos = []
    for i in range(3):
        ri = create_order_with_retry(user_tok, {
            "addressId": shared_addr, "productId": int(pid), "quantity": 1,
            "remark": "并单回归%d" % (i + 1)})
        ni = (ri.get("data") or {}).get("orderNo")
        if not ni:
            check("第 %d 单创建" % (i + 1), False, ri.get("message") or "")
            break
        nos.append(ni)
        time.sleep(11)
        cap_i = capacity(shop_tok)
        row_i = row_of(cap_i, int(shared))
        want_status = "IDLE" if i < 2 else "DISPATCHED"
        check("第 %d 单仍落在同一骑手，在途 %d/%d，状态位 %s"
              % (i + 1, i + 1, 3, want_status),
              rider_id_of(ni) == int(shared) and row_i.get("activeOrders") == i + 1
              and row_i.get("status") == want_status,
              "rider_id=%s active=%s status=%s" % (rider_id_of(ni), row_i.get("activeOrders"),
                                                   row_i.get("status")))
    check("并单 3 单后该骑手余量为 0",
          row_of(capacity(shop_tok), int(shared)).get("headroom") == 0,
          str(row_of(capacity(shop_tok), int(shared)).get("headroom")))
    # 释放一单：满载应回落到可派（这就是「并单口径下状态位只代表有无余量」的反向证据）
    if nos:
        r, _ = req("POST", "/orders/%s/cancel" % nos[-1], user_tok, {"reason": "并单释放回归"})
        freed_row = row_of(capacity(shop_tok), int(shared))
        check("取消其中一单后该骑手回到 IDLE",
              r.get("code") == 200 and freed_row.get("status") == "IDLE"
              and freed_row.get("activeOrders") == 2,
              "status=%s active=%s" % (freed_row.get("status"), freed_row.get("activeOrders")))

    # ================================================================
    group("D 服务半径围栏：全部超圈则不挂骑手并给出原因")
    original_radius = [(int(x.split("\t")[0]), x.split("\t")[1])
                       for x in db("SELECT id, service_radius_km FROM rider WHERE merchant_id=%s"
                                   % mid).split("\n") if "\t" in x]
    def restore_radius():
        for rid, rad in original_radius:
            db("UPDATE rider SET service_radius_km=%s WHERE id=%d" % (rad, rid))

    atexit.register(restore_radius)
    db("UPDATE rider SET service_radius_km=0.50 WHERE merchant_id=%s" % mid)
    far_lat, far_lng = t_lat + 0.15, t_lng - 0.12  # 约 20 km 外：过门店围栏、超 0.5 km 骑手半径
    r = add_address(user_tok, {
        "receiver": "圈外收件人", "phone": "136%08d" % random.randint(0, 99999999),
        "province": "四川省", "city": "成都市", "district": "金牛区",
        "detail": "圈外回归地址 %d" % stamp, "latitude": far_lat, "longitude": far_lng})
    far_addr = r.get("data")
    check("圈外收货地址就绪", bool(far_addr), r.get("message") or "")
    coords = [tuple(map(float, x.split("\t"))) for x in db(
        "SELECT latitude, longitude FROM rider WHERE merchant_id=%s "
        "AND latitude IS NOT NULL" % mid).split("\n") if "\t" in x]
    min_far = min(haversine(far_lat, far_lng, la, lo) for la, lo in coords)
    check("注入前置：圈外地址距本店最近骑手确实超过 0.5 km 半径", min_far > 1.0,
          "最近骑手 %.1f km" % min_far)
    o_far = create_order_with_retry(user_tok, {
        "addressId": far_addr, "productId": int(pid), "quantity": 1, "remark": "半径圈外回归"})
    far_no = (o_far.get("data") or {}).get("orderNo")
    check("圈外订单照常创建（不挂骑手不能让下单失败）", bool(far_no), far_no or o_far.get("message") or "")
    if far_no:
        check("圈外订单不挂骑手", rider_id_of(far_no) is None,
              "rider_id=%s" % db("SELECT rider_id FROM `order` WHERE order_no='%s'" % far_no))
        reason = capacity(shop_tok).get("degradeReason") or ""
        check("运力视图给出未派单原因（服务半径）", "半径" in reason, reason[:56])
        check("降级原因里的最近距离不是 NaN", bool(reason) and "NaN" not in reason, reason[:40])
    restore_radius()
    # 后台未派单重试任务会周期性把历史未派单在途单塞进刚释放的并单空位（余量 1 很容易被抢），
    # 导致「半径恢复后」这一步偶发抢不到骑手。把 C 组剩余在途夹具单也收掉、留足余量再验。
    for ono in nos:
        st_cur = db("SELECT status FROM `order` WHERE order_no='%s'" % ono)
        if st_cur in ("CREATED", "PAID", "SHIPPED"):
            req("POST", "/orders/%s/cancel" % ono, user_tok, {"reason": "半径恢复前释放并单余量"})
    back = create_order_with_retry(user_tok, {
        "addressId": shared_addr, "productId": int(pid), "quantity": 1, "remark": "半径恢复回归"})
    back_no = (back.get("data") or {}).get("orderNo")
    if back_no:
        cap_back = capacity(shop_tok)
        check("半径恢复后同一圈内地址重新挂到骑手", rider_id_of(back_no) is not None,
              "rider_id=%s degrade=%s sharedRow=%s addr=%s" % (
                  rider_id_of(back_no), (cap_back.get("degradeReason") or "")[:60],
                  row_of(cap_back, int(shared)), shared_addr))

    # ================================================================
    group("E 状态位与在途订单不一致时按订单双向纠偏")
    db("UPDATE rider SET status='IDLE' WHERE id=%s" % target)  # target 已满载却标可派
    healed = capacity(shop_tok)
    check("假闲（满载却标 IDLE）纠回 DISPATCHED",
          row_of(healed, target).get("status") == "DISPATCHED",
          row_of(healed, target).get("status"))
    check("假闲纠偏已落库（不是只改内存视图）",
          db("SELECT status FROM rider WHERE id=%s" % target) == "DISPATCHED")
    check("纠偏不丢在途单数", row_of(healed, target).get("activeOrders") == 1)

    free_before_cancel = capacity(shop_tok).get("freeCapacity")
    r, _ = req("POST", "/orders/%s/cancel" % no, user_tok, {"reason": "运力释放回归"})
    check("取消订单", r.get("code") == 200, r.get("message") or "")
    freed = capacity(shop_tok)
    check("取消后该骑手回到 IDLE", row_of(freed, target).get("status") == "IDLE",
          row_of(freed, target).get("status"))
    check("取消后该骑手在途单数归零", row_of(freed, target).get("activeOrders") == 0)
    check("取消后剩余容量回补一单", freed.get("freeCapacity") == free_before_cancel + 1,
          "freeCapacity %s→%s" % (free_before_cancel, freed.get("freeCapacity")))
    check("取消后库里状态同步为 IDLE",
          db("SELECT status FROM rider WHERE id=%s" % target) == "IDLE")

    # 假忙注入只能挑「确实仍有余量」的骑手：满载骑手标 DISPATCHED 是正确状态，
    # 拿它注入会得到「纠偏不生效」的假 FAIL
    free_rows = [x for x in freed.get("riders") or []
                 if x.get("status") == "IDLE" and (x.get("headroom") or 0) > 0]
    if free_rows:
        fake_id = free_rows[0]["id"]
        db("UPDATE rider SET status='DISPATCHED' WHERE id=%s" % fake_id)
        fake = capacity(shop_tok)
        check("假忙（有余量却标 DISPATCHED）纠回 IDLE",
              row_of(fake, fake_id).get("status") == "IDLE",
              row_of(fake, fake_id).get("status"))
        check("假忙纠偏同样落库",
              db("SELECT status FROM rider WHERE id=%s" % fake_id) == "IDLE")
        check("假忙纠偏后可派数回到实际值",
              fake.get("idle") == len(free_rows),
              "idle=%s（实际可派 %d 人）" % (fake.get("idle"), len(free_rows)))
    else:
        check("存在仍有余量的骑手可供假忙纠偏验证", False, "本店骑手全部满载")

    # ================================================================
    group("F 越权拦截与按商家隔离")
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
    check("别家视图不含本店未派单原因（降级原因按商家分键）",
          (vo2.get("degradeReason") or "") == "" or "半径" not in (vo2.get("degradeReason") or ""),
          str(vo2.get("degradeReason"))[:40])

    # ================================================================
    group("G 收货地址坐标读写（就近派单前置条件）")
    r = add_address(user_tok, {
        "receiver": "坐标回归收件人", "phone": "137%08d" % random.randint(0, 99999999),
        "province": "四川省", "city": "成都市", "district": "锦江区",
        "detail": "坐标回归地址 %d" % stamp,
        # 强化地址定位校验后，合成地址无坐标须显式声明人工豁免（坐标仍保持 NULL，不参与派单）
        "unlocatable": 1})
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
          abs(float(kept.get("latitude") or 0) - t_lat) < 1e-6
          and abs(float(kept.get("longitude") or 0) - t_lng) < 1e-6,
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
        # 清理放在汇总之前：清理本身也是一条断言，不能被已统计的汇总漏计
        cleanup_addresses()
        cleanup_riders()
        cleanup_product()
        cleanup_second_merchant()
        color = "\033[32m" if FAIL == 0 else "\033[31m"
        print("\n" + "=" * 96)
        print("%srider_capacity_e2e 结果：PASS %d / FAIL %d\033[0m" % (color, PASS, FAIL))
    raise SystemExit(code or (0 if FAIL == 0 else 1))
