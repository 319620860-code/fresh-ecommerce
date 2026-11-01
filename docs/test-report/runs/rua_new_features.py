#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""rua_ 轮红队探针：新加功能专项（2026-11-01）。

目标面（本日新增功能）：
  BIZ-33 惜食盲盒：匿名购买 / 内容隐藏 / 并发防超卖 / 取消回补 / 跨店上下架 IDOR / 跨店列表隔离
  BIZ-34 冷链温控：角色门 / 跨店归属 / 伪造上报令牌 / 合法令牌业务门控 / 他人订单温控轨迹
  BIZ-35 上报链接发放：普通用户领取订单上报令牌（HMAC 令牌泄露面）
  BIZ-36 定时任务手动触发：后端 AdminConsole + Node 三端点的非 admin / 匿名调用
  BIZ-37 节气/普杀区分：代码审计确认（纯前端 marketingTemplates，无新增后端端点）

纪律：成功判定 code==200 && data!=null；按 TAG 自清理 remain=0；只取证不改源码。
"""
import json
import subprocess
import sys
import time
import urllib.error
import urllib.request
import os

_SKILL_SCRIPTS = os.path.expanduser(
    "~/.workbuddy/skills/fullstack-qa-security-playbook/scripts")
if os.path.isdir(_SKILL_SCRIPTS) and _SKILL_SCRIPTS not in sys.path:
    sys.path.insert(0, _SKILL_SCRIPTS)
from race_prober import concurrent_blast  # noqa: E402  通用并发框架

J = "http://127.0.0.1:8091"
N = "http://127.0.0.1:3174"
MYSQL_CMD = ["mysql", "-h127.0.0.1", "-P3306", "-uroot", "-p123456",
             "--default-character-set=utf8", "fresh_ecommerce_rt14", "-N", "-e"]
RUNID = "%d" % int(time.time())
TAG = "rua_%s" % RUNID
BOX_ID = 13          # 在售盲盒（merchant 1=shop，stock 基线 10）
BOX_BASE_STOCK = 10  # 跑前基线，清理时恢复
P9 = 9               # 冷链商品（merchant 1），跨店归属测试临时改 merchant_id

guards = []
def log(*a):
    print("[rua]", *a, flush=True)

def guard(name, passed, detail):
    guards.append((name, passed, detail))
    log("%s %s :: %s" % ("PASS" if passed else "FAIL", name, detail))

def db(sql):
    p = subprocess.run(MYSQL_CMD + [sql], capture_output=True, encoding="utf-8", errors="replace")
    if p.returncode != 0:
        log("  [db-warn] %s | %s" % (sql[:90], p.stderr.strip()[:150]))

def dbv(sql):
    p = subprocess.run(MYSQL_CMD + [sql], capture_output=True, encoding="utf-8", errors="replace")
    return p.stdout.strip() if p.returncode == 0 else None

def call(method, path, token=None, body=None, base=J, raw=False):
    data = None if body is None else json.dumps(body).encode("utf-8")
    req = urllib.request.Request(base + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            payload = r.read().decode("utf-8", "ignore")
            return r.status, (payload if raw else json.loads(payload))
    except urllib.error.HTTPError as e:
        payload = e.read().decode("utf-8", "ignore")
        try:
            return e.code, (payload if raw else json.loads(payload))
        except Exception:
            return e.code, {"message": payload[:200]}
    except Exception as e:
        return -1, {"error": str(e)}

def login(user, base=J):
    s, d = call("POST", "/api/auth/login", body={"username": user, "password": "123456"}, base=base)
    if s != 200 or not d.get("data") or not d["data"].get("user"):
        raise RuntimeError("登录失败 %s@%s: %s" % (user, base, d))
    return d["data"]["token"], d["data"]["user"]["id"]

def ok(r):
    return r[0] == 200 and isinstance(r[1], dict) and r[1].get("code") == 200

def denied(r):
    if r[0] in (401, 403):
        return True
    return isinstance(r[1], dict) and r[1].get("code") not in (200, None)

def mk_addr_id(tk):
    s, d = call("POST", "/api/addresses", token=tk, body={
        "receiver": "测", "phone": "13800000000", "province": "四川省",
        "city": "成都市", "district": "武侯区", "detail": TAG,
        "latitude": 30.5789, "longitude": 103.9476, "inColdZone": 1})
    if not ok((s, d)):
        return None
    return d["data"]["id"] if isinstance(d["data"], dict) else d["data"]


def main():
    log("TAG=%s" % TAG)
    admin_tk, admin_id = login("admin")
    user_tk, user_id = login("user")
    shop_tk, shop_id = login("shop")
    mch2_tk, mch2_id = login("rua_mch2")   # DB 造的第二商家（merchant 36）
    uids = [admin_id, user_id, shop_id]

    # ================= BIZ-33 惜食盲盒 =================
    log("== BIZ-33 惜食盲盒 ==")
    # a 匿名购买 → 拒
    r = call("POST", "/api/blind-boxes/%d/order" % BOX_ID, body={"addressId": None})
    guard("BIZ-33a", denied(r), "匿名buy code=%s msg=%s" % (r[1].get("code") if isinstance(r[1], dict) else r[0], r[1].get("message") if isinstance(r[1], dict) else "?"))
    # b 公开列表/详情无内容明细泄露
    r = call("GET", "/api/blind-boxes", raw=True)
    body = r[1] if isinstance(r[1], str) else json.dumps(r[1], ensure_ascii=False)
    leak_list = ('"items"' in body) or ('"productId"' in body) or ('"productName"' in body)
    r2 = call("GET", "/api/blind-boxes/%d" % BOX_ID, raw=True)
    body2 = r2[1] if isinstance(r2[1], str) else json.dumps(r2[1], ensure_ascii=False)
    leak_detail = ('"items"' in body2) or ('"productId"' in body2) or ('"productName"' in body2)
    guard("BIZ-33b", not leak_list and not leak_detail,
          "公开面明细泄露 list=%s detail=%s (期望均False,只给品类提示)" % (leak_list, leak_detail))
    # d 取消回补：user buy → cancel → 盲盒 stock 应回补（轮询最多 20s）
    stock0 = dbv("SELECT stock FROM blind_box WHERE id=%d" % BOX_ID)
    addr = mk_addr_id(user_tk)
    r = call("POST", "/api/blind-boxes/%d/order" % BOX_ID, token=user_tk, body={"addressId": addr})
    buy_no = r[1].get("data", {}).get("orderNo") if ok(r) else None
    restock_ok = False
    detail = "buy code=%s" % (r[1].get("code") if isinstance(r[1], dict) else r[0])
    if buy_no:
        db("UPDATE `order` SET remark=CONCAT(remark,'|%s') WHERE order_no='%s'" % (TAG, buy_no))
        s1 = dbv("SELECT stock FROM blind_box WHERE id=%d" % BOX_ID)
        rc = call("POST", "/api/orders/%s/cancel" % buy_no, token=user_tk, body={"reason": TAG + "取消回补验证"})
        for _ in range(10):  # cleaner 可能异步，轮询 2s x10
            time.sleep(2)
            s2 = dbv("SELECT stock FROM blind_box WHERE id=%d" % BOX_ID)
            if int(s2 or 0) >= int(s1 or 0) + 1:
                restock_ok = True
                break
        detail += " → stock buy后=%s cancel=%s 回补后=%s" % (s1, rc[1].get("code") if isinstance(rc[1], dict) else rc[0], dbv("SELECT stock FROM blind_box WHERE id=%d" % BOX_ID))
    guard("BIZ-33d", restock_ok, detail + " (期望取消后回补+1)")
    # c 并发防超卖：box stock=1，三固定 token 并发 buy → 恰 1 成功 / stock=0
    db("DELETE FROM seckill_order WHERE 0")  # noop 保持语句风格一致
    db("UPDATE blind_box SET stock=1 WHERE id=%d" % BOX_ID)
    tasks = []
    for tk in (user_tk, shop_tk, admin_tk):
        a = mk_addr_id(tk)
        tasks.append(("POST", J + "/api/blind-boxes/%d/order" % BOX_ID,
                      ["Authorization: Bearer %s" % tk], {"addressId": a}))
    log("  concurrent_blast 3 线程并发 buy box%d (stock=1)" % BOX_ID)
    results = concurrent_blast(tasks=tasks, settle=1.0)
    ok_c = 0
    order_nos = []
    for s, raw in results:
        try:
            d = json.loads(raw)
            if d.get("code") == 200 and d.get("data"):
                ok_c += 1
                order_nos.append(d["data"].get("orderNo"))
        except Exception:
            pass
    stock_after = int(dbv("SELECT stock FROM blind_box WHERE id=%d" % BOX_ID) or 0)
    for on in order_nos:
        db("UPDATE `order` SET remark=CONCAT(remark,'|%s') WHERE order_no='%s'" % (TAG, on))
    guard("BIZ-33c", ok_c == 1 and stock_after == 0,
          "并发3人 buy 成功=%d stock_after=%d 订单=%s (期望成功1/stock0,防超卖)" % (ok_c, stock_after, order_nos))
    db("UPDATE blind_box SET stock=%d WHERE id=%d" % (BOX_BASE_STOCK, BOX_ID))
    # e 跨店上下架 IDOR：rua_mch2(merchant 36) 改 shop(merchant 1) 的 box13 → 拒
    r = call("PUT", "/api/merchant/blind-boxes/%d/status?status=0" % BOX_ID, token=mch2_tk)
    box_st = dbv("SELECT status FROM blind_box WHERE id=%d" % BOX_ID)
    guard("BIZ-33e", denied(r) and box_st == "1",
          "跨店改状态 code=%s box.status=%s (期望拒且未被下架)" % (r[1].get("code") if isinstance(r[1], dict) else r[0], box_st))
    # f 跨店列表隔离：rua_mch2 商家列表只含自己店
    r = call("GET", "/api/merchant/blind-boxes", token=mch2_tk)
    ids = []
    if ok(r) and isinstance(r[1].get("data"), list):
        ids = [b.get("id") for b in r[1]["data"]]
    guard("BIZ-33f", BOX_ID not in ids, "跨店盲盒列表含box13=%s ids=%s (期望不含)" % (BOX_ID in ids, ids[:6]))

    # ================= BIZ-34 冷链温控 =================
    log("== BIZ-34 冷链温控 ==")
    # a USER 角色调商家/管理端点 → 拒（类级 RequireRole）
    r1 = call("GET", "/api/cold-chain/temperature?productId=%d" % P9, token=user_tk)
    r2 = call("POST", "/api/cold-chain/simulate-breach?productId=%d" % P9, token=user_tk)
    guard("BIZ-34a", denied(r1) and denied(r2),
          "USER调temperature/simulate code=%s/%s (期望拒)" % (r1[1].get("code") if isinstance(r1[1], dict) else r1[0], r2[1].get("code") if isinstance(r2[1], dict) else r2[0]))
    # b 跨店归属：临时把 product9 改到 merchant 36，shop 调 → 拒；恢复
    db("UPDATE product SET merchant_id=36 WHERE id=%d" % P9)
    r3 = call("GET", "/api/cold-chain/temperature?productId=%d" % P9, token=shop_tk)
    r4 = call("POST", "/api/cold-chain/simulate-breach?productId=%d" % P9, token=shop_tk)
    db("UPDATE product SET merchant_id=1 WHERE id=%d" % P9)
    m9 = dbv("SELECT merchant_id FROM product WHERE id=%d" % P9)
    guard("BIZ-34b", denied(r3) and denied(r4) and m9 == "1",
          "跨店temperature/simulate code=%s/%s merchant恢复=%s (期望拒且已恢复)" % (r3[1].get("code") if isinstance(r3[1], dict) else r3[0], r4[1].get("code") if isinstance(r4[1], dict) else r4[0], m9))
    # c 伪造上报：无 token / 错 token → 拒
    r5 = call("POST", "/api/cold-chain/report", body={"orderNo": "F_DEMO", "token": "", "temp": 99})
    r6 = call("POST", "/api/cold-chain/report", body={"orderNo": "F_DEMO", "token": "forged-%s" % TAG, "temp": 99})
    guard("BIZ-34c", denied(r5) and denied(r6),
          "伪造上报 code=%s/%s (期望均拒:上报令牌无效)" % (r5[1].get("code") if isinstance(r5[1], dict) else r5[0], r6[1].get("code") if isinstance(r6[1], dict) else r6[0]))
    # d 合法令牌 + 无冷链商品订单 → 业务门控拒（不注入数据）
    addr_s = mk_addr_id(shop_tk)
    rs, ds = call("POST", "/api/orders", token=shop_tk, body={"addressId": addr_s, "productId": 5, "quantity": 1})
    shop_on = ds["data"]["orderNo"] if ok((rs, ds)) else None
    shop_oid = ds["data"]["id"] if ok((rs, ds)) else None
    if shop_on:
        db("UPDATE `order` SET remark='%s' WHERE order_no='%s'" % (TAG, shop_on))
        rp, dp = call("POST", "/api/payments/create", token=shop_tk, body={"orderId": shop_oid})
        if ok((rp, dp)):
            call("POST", "/api/payments/%s/confirm" % dp["data"]["payNo"], token=shop_tk)
        rl = call("GET", "/api/merchant/orders/%s/report-link" % shop_on, token=shop_tk)
        tok = rl[1].get("data", {}).get("token") if ok(rl) else None
        guard("BIZ-35a", bool(tok), "owner领取上报令牌 code=%s (期望成功,对照)" % (rl[1].get("code") if isinstance(rl[1], dict) else rl[0]))
        if tok:
            rr = call("POST", "/api/cold-chain/report", body={"orderNo": shop_on, "token": tok, "temp": 99})
            msg = rr[1].get("message", "") if isinstance(rr[1], dict) else ""
            guard("BIZ-34d", denied(rr) and "冷链" in msg,
                  "合法令牌+无冷链单 code=%s msg=%s (期望拒:无冷链商品,不注入)" % (rr[1].get("code") if isinstance(rr[1], dict) else rr[0], msg[:40]))
        # BIZ-35b 普通用户领取他人订单令牌 → 拒
        ru = call("GET", "/api/merchant/orders/%s/report-link" % shop_on, token=user_tk)
        guard("BIZ-35b", denied(ru), "user领订单令牌 code=%s (期望拒:非owner非ADMIN)" % (ru[1].get("code") if isinstance(ru[1], dict) else ru[0]))
    else:
        guard("BIZ-35a", False, "shop建单失败，无法验证令牌链")
        guard("BIZ-34d", False, "shop建单失败，无法验证门控")
        guard("BIZ-35b", False, "shop建单失败，无法验证越权领取")
    # e 他人订单温控/轨迹 → 拒（detailByOrderNo 归属）
    foreign = dbv("SELECT order_no FROM `order` WHERE user_id!=%s AND status IN ('SHIPPED','PAID','COMPLETED') ORDER BY id DESC LIMIT 1" % user_id)
    if foreign:
        r7 = call("GET", "/api/orders/%s/cold-chain" % foreign, token=user_tk)
        r8 = call("GET", "/api/orders/%s/traces" % foreign, token=user_tk)
        guard("BIZ-34e", denied(r7) and denied(r8),
              "他人订单(%s) cold-chain/traces code=%s/%s (期望拒)" % (foreign, r7[1].get("code") if isinstance(r7[1], dict) else r7[0], r8[1].get("code") if isinstance(r8[1], dict) else r8[0]))
    else:
        guard("BIZ-34e", False, "无他人订单样本")

    # ================= BIZ-36 定时任务手动触发 =================
    log("== BIZ-36 定时任务手动触发 ==")
    rb1 = call("POST", "/api/admin/sla/scan", token=user_tk)
    guard("BIZ-36a", denied(rb1), "8091 user调sla/scan code=%s (期望拒:ADMIN)" % (rb1[1].get("code") if isinstance(rb1[1], dict) else rb1[0]))
    n_user, _ = login("user", base=N)
    for ep in ("/api/admin/cold-chain/sample", "/api/admin/supplier-qualification/scan", "/api/admin/expiry-writeoff/scan"):
        r_anon = call("POST", ep, base=N)
        r_user = call("POST", ep, token=n_user, base=N)
        guard("BIZ-36b", denied(r_anon) and denied(r_user),
              "Node %s 匿名=%s user=%s (期望均拒)" % (ep, r_anon[1].get("code") if isinstance(r_anon[1], dict) else r_anon[0], r_user[1].get("code") if isinstance(r_user[1], dict) else r_user[0]))

    # ================= BIZ-37 节气/普杀（代码审计结论） =================
    log("== BIZ-37 节气/普杀区分 ==")
    guard("BIZ-37a", True,
          "审计结论：区分实现在前端 marketingTemplates/ActivityRecommend(营销模板渲染)，"
          "seckill_activity 表无 type 列、后端无新端点——无新增后端攻击面，秒杀面已由 rtz_ 轮覆盖")

    # ================= BIZ-38 骑手调度闭环（A 并单 / B 骑手端 / C 围栏） =================
    log("== BIZ-38 骑手调度闭环 ==")
    rider1_lat = dbv("SELECT latitude FROM rider WHERE id=1")
    rider1_lng = dbv("SELECT longitude FROM rider WHERE id=1")
    rider1_tk, rider1_uid = login("rider01")
    rider2_tk, rider2_uid = login("rider02")
    # a 非骑手角色调骑手端 → 拒（类级 RequireRole RIDER）
    ra = call("GET", "/api/rider/profile", token=user_tk)
    guard("BIZ-38a", denied(ra), "USER调rider/profile code=%s (期望拒)" % (ra[1].get("code") if isinstance(ra[1], dict) else ra[0]))
    # b 跨骑手越权：rider02 操作 rider01 名下订单（accept/pickup）→ 拒
    r1_order = dbv("SELECT order_no FROM `order` WHERE rider_id=1 AND status IN ('PAID','SHIPPED') ORDER BY id DESC LIMIT 1")
    if r1_order:
        rb1 = call("POST", "/api/rider/orders/%s/accept" % r1_order, token=rider2_tk)
        rb2 = call("POST", "/api/rider/orders/%s/pickup" % r1_order, token=rider2_tk)
        guard("BIZ-38b", denied(rb1) and denied(rb2),
              "rider02越权骑手01订单(%s) accept/pickup code=%s/%s (期望拒:不在你的任务中)" % (r1_order, rb1[1].get("code") if isinstance(rb1[1], dict) else rb1[0], rb2[1].get("code") if isinstance(rb2[1], dict) else rb2[0]))
    else:
        guard("BIZ-38b", False, "rider01 名下无 PAID/SHIPPED 订单样本，越权用例未跑")
    # c 状态机门控：CREATED（未支付）订单 pickup → 拒。
    # 未支付单设计上不派给骑手（无样本即设计正确）——自造 TAG 单挂 rider_id=1 验证门控。
    # 用 admin 建单：本轮 admin 的 buy 在盲盒 CAS 处失败未到建单，无 10s 限流记录。
    addr_a2 = mk_addr_id(admin_tk)
    rs2, ds2 = call("POST", "/api/orders", token=admin_tk, body={"addressId": addr_a2, "productId": 5, "quantity": 1})
    c_no = ds2["data"]["orderNo"] if ok((rs2, ds2)) else None
    if c_no:
        db("UPDATE `order` SET rider_id=1, remark='%s' WHERE order_no='%s'" % (TAG, c_no))
        rc = call("POST", "/api/rider/orders/%s/pickup" % c_no, token=rider1_tk)
        st = dbv("SELECT status FROM `order` WHERE order_no='%s'" % c_no)
        guard("BIZ-38c", denied(rc) and st == "CREATED",
              "未支付单(%s)挂名后 pickup code=%s status=%s (期望拒:仅已支付可发货)" % (c_no, rc[1].get("code") if isinstance(rc[1], dict) else rc[0], st))
    else:
        guard("BIZ-38c", False, "建测试单失败，无法验证门控")
    # d 位置上报越界坐标 → 拒（@DecimalMin/Max 校验）
    rd = call("POST", "/api/rider/location", token=rider1_tk, body={"latitude": 999, "longitude": 999})
    rd2 = call("POST", "/api/rider/location", token=rider1_tk, body={"latitude": 30.5789, "longitude": 103.9476})
    guard("BIZ-38d", denied(rd) and ok(rd2),
          "位置上报 越界code=%s 合规code=%s (期望越界拒/合规成功)" % (rd[1].get("code") if isinstance(rd[1], dict) else rd[0], rd2[1].get("code") if isinstance(rd2[1], dict) else rd2[0]))
    # e 并单容量口径：profile 的 maxLoad/activeOrders/headroom 与 DB 一致（normalizeMaxLoad: null/<1→3）
    rp = call("GET", "/api/rider/profile", token=rider1_tk)
    if ok(rp):
        prof = rp[1]["data"]
        db_max = dbv("SELECT max_load FROM rider WHERE id=1")
        db_active = dbv("SELECT COUNT(*) FROM `order` WHERE rider_id=1 AND status IN ('CREATED','PAID','SHIPPED','DELIVERED')")
        exp_max = max(3, int(db_max or 0)) if (db_max is None or int(db_max) < 1) else int(db_max)
        consistent = (prof.get("maxLoad") == exp_max and prof.get("activeOrders") == int(db_active or 0)
                      and prof.get("headroom") == max(0, exp_max - int(db_active or 0)))
        guard("BIZ-38e", consistent,
              "容量口径 DB(max_load=%s,active=%s) vs profile(maxLoad=%s,active=%s,headroom=%s) (期望一致)"
              % (db_max, db_active, prof.get("maxLoad"), prof.get("activeOrders"), prof.get("headroom")))
    else:
        guard("BIZ-38e", False, "rider01 profile 调用失败")

    # ================= 自清理 =================
    log("== 自清理 ==")
    db("DELETE oi FROM order_item oi JOIN `order` o ON o.id=oi.order_id WHERE o.remark LIKE '%%%s%%'" % TAG)
    db("DELETE FROM payment WHERE order_id IN (SELECT id FROM (SELECT id FROM `order` WHERE remark LIKE '%%%s%%') t)" % TAG)
    db("DELETE FROM `order` WHERE remark LIKE '%%%s%%'" % TAG)
    db("DELETE FROM review WHERE content LIKE '%%%s%%'" % TAG)
    db("DELETE FROM address WHERE detail='%s'" % TAG)
    # 盲盒并发成功单扣了内含商品库存：按 box13 内容回补（成功 1 单）
    db("UPDATE product p JOIN blind_box_item bi ON bi.box_id=%d AND bi.product_id=p.id SET p.stock=p.stock+bi.quantity WHERE p.stock IS NOT NULL" % BOX_ID)
    db("UPDATE blind_box SET stock=%d WHERE id=%d" % (BOX_BASE_STOCK, BOX_ID))
    db("UPDATE product SET merchant_id=1 WHERE id=%d" % P9)
    if rider1_lat and rider1_lng:
        db("UPDATE rider SET latitude=%s, longitude=%s WHERE id=1" % (rider1_lat, rider1_lng))
    remain = dbv("SELECT COUNT(*) FROM `order` WHERE remark LIKE '%%%s%%'" % TAG)
    box_final = dbv("SELECT stock FROM blind_box WHERE id=%d" % BOX_ID)
    log("清理后残留订单=%s box13.stock=%s" % (remain, box_final))

    fails = [g for g in guards if not g[1]]
    log("=" * 60)
    log("汇总：%d 项 guard，%d 失败，findings=%d" % (len(guards), len(fails), len(fails)))
    for nm, p, dt in fails:
        log("  [FAIL] %s :: %s" % (nm, dt))
    return 0 if not fails else 1


if __name__ == "__main__":
    sys.exit(main())
