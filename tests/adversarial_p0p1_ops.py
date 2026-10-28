#!/usr/bin/env python3
"""P0-1/P0-2/P1-2/P1-3 四新功能对抗性漏洞挖掘（fullstack-qa-security-playbook 十二类模式）。

安全五类：越权矩阵 / 并发 / 参数注入与边界 / 信息暴露 /（金额无涉，只读+低价值写）
可操作性七类（2026-10-25 新增）：
  G1 非法引用静默容忍（别家商品切履约模式 / 非法 mode 值）
  T-N01 同源（窗口参数溢出，conversion-funnel windowDays）
  幂等语义（repurchase-reminder 二次触发不重复 / sla-scan 二次触发不重复）
  D1 样本量披露（funnel VO 必须含 sampleNote/userCount）
  C3 归属口径（dropship-orders 仅本店）
行为验证：DROPSHIP 下单跳过库存扣减 + 自动下发采购单 + 强制 STANDARD（不开半小时达）。

运行：python tests/adversarial_p0p1_ops.py   （BASE 默认 http://localhost:8081）
"""
import json
import os
import subprocess
import threading
import time
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + "/api"
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

PASS = FAIL = 0
FINDINGS = []
TS = int(time.time() * 1000)
STATE = {"user_ids": [], "order_ids": [], "order_nos": [], "purchase_ids": [],
         "notification_ids": [], "address_ids": [], "cart_ids": [], "mode_restores": []}


def req(method, path, token=None, body=None, timeout=30):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=timeout) as x:
            return json.loads(x.read().decode("utf-8")), x.status
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return json.loads(raw), e.code
        except Exception:
            return {"raw": raw[:300]}, e.code
    except Exception as e:
        return {"raw": str(e)}, 0


def db(sql):
    try:
        out = subprocess.run(MYSQL.split() + ["--default-character-set=utf8", "-N", "-e", sql],
                             capture_output=True, timeout=30)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-56s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-56s %s" % (name, detail))


def group(title):
    print("\n" + "=" * 96)
    print("【%s】" % title)


def finding(sev, title, detail):
    FINDINGS.append((sev, title, detail))
    print("  \033[33m[%s] %s\033[0m  %s" % (sev, title, detail))


def login(username, password):
    r, _ = req("POST", "/auth/login", body={"username": username, "password": password})
    return ((r.get("data") or {}).get("token")) or None


def leaked(r):
    body = json.dumps(r, ensure_ascii=False)
    return any(k in body for k in ("Exception", "at com.fresh", "java.lang.", "Caused by"))


def denied(r):
    return r.get("code") != 200 and not leaked(r)


def main():
    group("0. 环境探活与账号")
    ADMIN = login("admin", "123456")
    SHOP = login("shop", "123456")
    SHOP2 = login("shop2", "123456")
    check("admin/shop/shop2 登录", bool(ADMIN and SHOP and SHOP2))
    if not (ADMIN and SHOP and SHOP2):
        return 1

    U = "advpo_%d" % (TS % 10000000)
    r, _ = req("POST", "/auth/register", body={"username": U, "nickname": "对抗员",
                                               "phone": "135%08d" % (TS % 100000000),
                                               "role": "USER", "password": "advpass1"})
    uid = r.get("data") if isinstance(r.get("data"), int) else None
    if uid:
        STATE["user_ids"].append(uid)
    UTOK = login(U, "advpass1")
    check("普通用户注册+登录", bool(UTOK))

    # ---------- A. 越权矩阵（6 个新端点） ----------
    group("A. 越权与角色矩阵")
    ep = [
        ("GET", "/merchant/fulfillment/dropship-orders", None),
        ("PUT", "/merchant/products/1/fulfillment-mode?mode=HOLD", None),
        ("POST", "/admin/tasks/repurchase-reminder", {}),
        ("POST", "/admin/sla/scan", {}),
        ("GET", "/admin/fulfillment/promised-config", None),
        ("GET", "/admin/stats/conversion-funnel", None),
    ]
    for m, p, b in ep:
        r, _ = req(m, p, None, b)
        check("未登录 %s %s" % (m.split("/")[0], p.split("?")[0]), denied(r), "code=%s" % r.get("code"))
        r, _ = req(m, p, UTOK, b)
        check("USER   %s %s" % (m.split("/")[0], p.split("?")[0]), denied(r), "code=%s" % r.get("code"))

    # ---------- B. G1 非法引用 / 非法参数 ----------
    group("B. G1 非法引用静默容忍（履约模式切换）")
    shop_pid = db("SELECT id FROM product WHERE merchant_id=(SELECT id FROM merchant WHERE user_id=(SELECT id FROM `user` WHERE username='shop')) AND status=1 LIMIT 1")
    shop2_pid = db("SELECT id FROM product WHERE merchant_id=(SELECT id FROM merchant WHERE user_id=(SELECT id FROM `user` WHERE username='shop2')) AND status=1 LIMIT 1")
    orig_mode = db("SELECT fulfillment_mode FROM product WHERE id=%s" % shop_pid) or "HOLD"
    STATE["mode_restores"].append((shop_pid, orig_mode))
    if shop2_pid:
        r, _ = req("PUT", "/merchant/products/%s/fulfillment-mode?mode=DROPSHIP" % shop2_pid, SHOP)
        ok = denied(r)
        check("别家商品切履约模式被拒(G1)", ok, "code=%s" % r.get("code"))
        if not ok:
            finding("P2", "跨店履约模式切换被接受", "shop 可改 shop2 的商品 fulfillmentMode")
            STATE["mode_restores"].append((shop2_pid, db("SELECT fulfillment_mode FROM product WHERE id=%s" % shop2_pid)))
    for bad in ("DROP", "dropship", "1", ""):
        r, _ = req("PUT", "/merchant/products/%s/fulfillment-mode?mode=%s" % (shop_pid, bad), SHOP)
        check("非法 mode=%r 被显式拒绝" % bad, denied(r), "code=%s" % r.get("code"))
    r, _ = req("PUT", "/merchant/products/%s/fulfillment-mode?mode=DROPSHIP" % shop_pid, SHOP)
    check("合法 mode=DROPSHIP 切换成功", r.get("code") == 200, "code=%s" % r.get("code"))
    now_mode = db("SELECT fulfillment_mode FROM product WHERE id=%s" % shop_pid)
    check("切换已落库", now_mode == "DROPSHIP", "mode=%s" % now_mode)

    # ---------- C. 窗口参数注入（T-N01 同源：conversion-funnel） ----------
    group("C. conversion-funnel 窗口参数注入（T-N01 同源防御）")
    for wd in ("0", "-1", "2147483647", "999999999", "1e9"):
        r, code = req("GET", "/admin/stats/conversion-funnel?windowDays=%s" % wd, ADMIN)
        body = json.dumps(r, ensure_ascii=False)
        ok = not leaked(body) and (r.get("code") == 200 or r.get("code") == 400)
        if r.get("code") == 200 and isinstance(r.get("data"), dict):
            wd_back = (r.get("data") or {}).get("windowDays")
            ok = ok and isinstance(wd_back, int) and 1 <= wd_back <= 365
        if not ok:
            finding("P3", "conversion-funnel windowDays=%s 异常" % wd, "code=%s body=%s" % (r.get("code"), body[:140]))
        check("windowDays=%s 不炸且被钳制" % wd, ok, "code=%s" % r.get("code"))
    r, _ = req("GET", "/admin/stats/conversion-funnel?windowDays=abc", ADMIN)
    check("windowDays=abc 类型错误被拒", r.get("code") != 200, "code=%s" % r.get("code"))

    # ---------- D. D1 样本量披露 ----------
    group("D. 指标样本量披露（D1）")
    r, _ = req("GET", "/admin/stats/conversion-funnel", ADMIN)
    d = r.get("data") or {}
    check("funnel 含 userCount 样本量", isinstance(d.get("userCount"), int), "userCount=%s" % d.get("userCount"))
    check("funnel 含 sampleNote 口径说明", bool(d.get("sampleNote")), "note=%s" % (d.get("sampleNote") or "")[:40])
    small = (d.get("viewUsers") or 0) < 5
    check("样本<5 时不给比率(小样本保护)", (not small) or d.get("viewToCartRate") is None,
          "viewUsers=%s rate=%s" % (d.get("viewUsers"), d.get("viewToCartRate")))

    # ---------- E. P0-1 行为验证：直发下单跳库存 + 下发采购单 + STANDARD ----------
    group("E. P0-1 直发下单行为")
    ds_pid = shop_pid if now_mode == "DROPSHIP" else db(
        "SELECT id FROM product WHERE fulfillment_mode='DROPSHIP' AND status=1 LIMIT 1")
    if not ds_pid:
        r, _ = req("PUT", "/merchant/products/%s/fulfillment-mode?mode=DROPSHIP" % shop_pid, SHOP)
        ds_pid = shop_pid
    ds_pid = int(ds_pid)
    STATE["mode_restores"] = [x for x in STATE["mode_restores"] if x[0] != str(ds_pid)]
    STATE["mode_restores"].append((str(ds_pid), orig_mode if str(ds_pid) == shop_pid else db(
        "SELECT fulfillment_mode FROM product WHERE id=%s" % ds_pid)))
    stock_before = int(db("SELECT IFNULL(stock,0) FROM product WHERE id=%s" % ds_pid) or 0)
    price = db("SELECT price FROM product WHERE id=%s" % ds_pid)
    check("直发测试商品就绪", bool(ds_pid), "pid=%s price=%s stock_before=%s" % (ds_pid, price, stock_before))
    if price and float(price) < 29:
        finding("低", "直发测试商品低于起送价，跳过下单行为验证", "price=%s" % price)
    else:
        r, _ = req("POST", "/addresses", UTOK, {
            "receiver": "对抗收货", "phone": "136%08d" % (TS % 100000000),
            "province": "四川省", "city": "成都市", "district": "高新区",
            "detail": "对抗地址 1 号", "inColdZone": 0, "isDefault": 1})
        addr_id = r.get("data")
        if isinstance(addr_id, int):
            STATE["address_ids"].append(addr_id)
        r, _ = req("POST", "/cart", UTOK, {"productId": ds_pid, "quantity": 1})
        r, _ = req("GET", "/cart", UTOK)
        cid = next((it["id"] for it in (r.get("data") or []) if it.get("productId") == ds_pid), None)
        if cid:
            STATE["cart_ids"].append(cid)
        r, code = req("POST", "/orders", UTOK, {"addressId": addr_id, "productId": ds_pid, "quantity": 1})
        order = (r.get("data") or {}) if isinstance(r.get("data"), dict) else {}
        ono = order.get("orderNo")
        if r.get("code") == 200 and ono:
            STATE["order_nos"].append(ono)
            STATE["order_ids"].append(order.get("id"))
            stock_after = int(db("SELECT IFNULL(stock,0) FROM product WHERE id=%s" % ds_pid) or 0)
            check("直发下单成功", True, "orderNo=%s" % ono)
            check("直发未扣平台库存(零库存核心断言)", stock_after == stock_before,
                  "before=%s after=%s" % (stock_before, stock_after))
            check("订单履约模式=DROPSHIP",
                  db("SELECT fulfillment_mode FROM `order` WHERE order_no='%s'" % ono) == "DROPSHIP")
            check("直发不开半小时达(强制 STANDARD)", order.get("deliveryMode") == "STANDARD",
                  "deliveryMode=%s" % order.get("deliveryMode"))
            po = db("SELECT id, status FROM purchase_order WHERE remark LIKE '%%产地直发订单 %s%%' ORDER BY id DESC LIMIT 1" % ono)
            check("自动下发供应商采购单", bool(po), "po=%s" % po)
            if po:
                STATE["purchase_ids"].append(int(po.split("\t")[0]))
            # 二次下单同样成功且库存不变（直发不受现货限制）；先 sleep 越过 10s 下单频控窗口
            time.sleep(11)
            r2, _ = req("POST", "/orders", UTOK, {"addressId": addr_id, "productId": ds_pid, "quantity": 9999})
            if r2.get("code") == 200 and isinstance(r2.get("data"), dict):
                o2 = r2["data"]
                STATE["order_nos"].append(o2.get("orderNo"))
                STATE["order_ids"].append(o2.get("id"))
                stock_after2 = int(db("SELECT IFNULL(stock,0) FROM product WHERE id=%s" % ds_pid) or 0)
                check("直发超现货量(9999件)仍可下单且不扣库存", stock_after2 == stock_before,
                      "after=%s" % stock_after2)
            else:
                check("直发超现货量(9999件)仍可下单且不扣库存", False,
                      "code=%s msg=%s" % (r2.get("code"), r2.get("message")))
        else:
            check("直发下单成功", False, "code=%s msg=%s" % (r.get("code"), r.get("message")))

    # ---------- F. P0-2 复购提醒幂等 ----------
    group("F. P0-2 复购提醒（幂等语义）")
    r1, c1 = req("POST", "/admin/tasks/repurchase-reminder", ADMIN)
    n1 = db("SELECT COUNT(*) FROM notification WHERE biz_no LIKE 'REPLENISH:%%'")
    r2, c2 = req("POST", "/admin/tasks/repurchase-reminder", ADMIN)
    n2 = db("SELECT COUNT(*) FROM notification WHERE biz_no LIKE 'REPLENISH:%%'")
    check("首次扫描执行成功", c1 == 200 and r1.get("code") == 200 and isinstance(r1.get("data"), int),
          "touched=%s" % r1.get("data"))
    check("二次扫描不重复推送(bizNo 幂等)", n2 == n1,
          "通知数 before=%s after=%s" % (n1, n2))
    if n2 != n1:
        finding("P3", "复购提醒二次触发重复推送", "bizNo 幂等失效")

    # ---------- G. P1-2 SLA 扫描幂等 + 配置暴露 ----------
    group("G. P1-2 履约承诺分层")
    a1 = db("SELECT COUNT(*) FROM sla_alert")
    r1, _ = req("POST", "/admin/sla/scan", ADMIN)
    r2, _ = req("POST", "/admin/sla/scan", ADMIN)
    a2 = db("SELECT COUNT(*) FROM sla_alert")
    check("SLA 扫描两次均成功", r1.get("code") == 200 and r2.get("code") == 200,
          "created=%s/%s" % (r1.get("data"), r2.get("data")))
    check("二次扫描不重复建告警(uk_order 幂等)", a2 == a1, "告警数 %s -> %s" % (a1, a2))
    r, _ = req("GET", "/admin/fulfillment/promised-config", ADMIN)
    cfg = r.get("data") or {}
    check("承诺时效配置返回 3 档", cfg.get("FRESH") == 12 and cfg.get("COLD") == 24 and cfg.get("FROZEN") == 48,
          "cfg=%s" % cfg)
    tpl = db("SELECT COUNT(*) FROM coupon_template WHERE template_code='SLA_TIMEOUT_COMP'")
    check("补偿券模板已种子", tpl == "1")

    # ---------- H. 并发：履约模式切换 ----------
    group("H. 并发竞态（5 线程同切履约模式）")
    results = []
    lock = threading.Lock()

    def fire(i):
        mode = "DROPSHIP" if i % 2 == 0 else "HOLD"
        rr, _ = req("PUT", "/merchant/products/%s/fulfillment-mode?mode=%s" % (shop_pid, mode), SHOP)
        with lock:
            results.append(rr.get("code"))

    threads = [threading.Thread(target=fire, args=(i,)) for i in range(5)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    final = db("SELECT fulfillment_mode FROM product WHERE id=%s" % shop_pid)
    check("并发切换无 5xx", all(c != 500 for c in results), "codes=%s" % results)
    check("终态合法(HOLD/DROPSHIP 二选一)", final in ("HOLD", "DROPSHIP"), "final=%s" % final)

    # ---------- Z. 清理 ----------
    group("Z. 测试数据自清理")
    for ono in STATE["order_nos"]:
        oid = db("SELECT id FROM `order` WHERE order_no='%s'" % ono)
        if oid:
            db("DELETE FROM order_item WHERE order_id=%s" % oid)
            db("DELETE FROM payment WHERE order_id=%s" % oid)
            db("DELETE FROM `order` WHERE id=%s" % oid)
    for pid_ in STATE["purchase_ids"]:
        db("DELETE FROM purchase_order WHERE id=%s" % pid_)
    db("DELETE FROM notification WHERE biz_no LIKE 'REPLENISH:%%' AND created_at > NOW() - INTERVAL 10 MINUTE AND user_id IN (%s)"
       % (",".join(map(str, STATE["user_ids"])) or "0"))
    for cid_ in STATE["cart_ids"]:
        db("DELETE FROM cart_item WHERE id=%s" % cid_)
    for aid_ in STATE["address_ids"]:
        db("DELETE FROM address WHERE id=%s" % aid_)
    for p_, m_ in STATE["mode_restores"]:
        db("UPDATE product SET fulfillment_mode='%s' WHERE id=%s" % (m_, p_))
    for uid_ in STATE["user_ids"]:
        db("DELETE FROM `user` WHERE id=%s" % uid_)
        db("DELETE FROM user_behavior WHERE user_id=%s" % uid_)
    remain_o = db("SELECT COUNT(*) FROM `order` WHERE order_no IN (%s)"
                  % (",".join("'%s'" % x for x in STATE["order_nos"]) or "''"))
    remain_po = db("SELECT COUNT(*) FROM purchase_order WHERE id IN (%s)"
                   % (",".join(map(str, STATE["purchase_ids"])) or "0"))
    check("订单清理 remain=0", remain_o == "0", "remain=%s" % remain_o)
    check("采购单清理 remain=0", remain_po == "0", "remain=%s" % remain_po)

    print("\n" + "=" * 96)
    print("汇总: PASS=%d FAIL=%d" % (PASS, FAIL))
    for sev, t, dd in FINDINGS:
        print("  [%s] %s — %s" % (sev, t, dd))
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
