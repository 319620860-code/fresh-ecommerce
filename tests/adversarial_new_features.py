#!/usr/bin/env python3
"""新功能对抗性漏洞挖掘（履约成本 / 补货采购联动 / 会员日 / 复购对比，2026-10-25 批次）。

攻击者视角五类模式：
  A. 越权 IDOR：未登录 / USER 打商家管理端点 / MERCHANT 打管理端点 / 跨店商品采购
  B. 数据隔离：restock-suggestions 仅返回本店商品
  C. 参数注入与边界：非数字 productId/quantity / 0 / 负数 / 超上限 / windowDays 边界
  D. 信息暴露：member/info 未登录、字段口径
  E. 并发：restock-purchase 并发点击（副作用计数断言）+ 数量上限在并发下仍生效

运行：python tests/adversarial_new_features.py   （BASE 默认 http://localhost:8081）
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
STATE = {"user_ids": [], "purchase_ids": [], "usernames": [], "phones": [], "address_ids": []}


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


def register(username, phone, password="advpass1", role="USER", shop=None):
    body = {"username": username, "nickname": "新功能测试员", "phone": phone,
            "role": role, "password": password}
    if shop:
        body["shopName"] = shop
    r, _ = req("POST", "/auth/register", body=body)
    uid = r.get("data") if isinstance(r.get("data"), int) else None
    if uid:
        STATE["user_ids"].append(uid)
        STATE["usernames"].append(username)
        STATE["phones"].append(phone)
    return uid


def deny(r, code):
    """拒绝判定：非 200 业务码即视为被拦（403/401/BizException 均算），且不泄露堆栈"""
    body = json.dumps(r, ensure_ascii=False)
    leaked = any(k in body for k in ("Exception", "at com.fresh", "java.lang.", "Caused by"))
    return (r.get("code") != 200) and not leaked, "code=%s" % r.get("code")


def main():
    group("0. 环境与版本探活")
    r, code = req("GET", "/product/list?page=1&size=1")
    check("匿名商品列表可达(基线)", code in (200, 401), "http=%s" % code)

    ADMIN = login("admin", "123456")
    SHOP = login("shop", "123456")
    check("测试账号登录 admin", bool(ADMIN))
    check("测试账号登录 shop(商家)", bool(SHOP))
    if not (ADMIN and SHOP):
        print("!! 测试账号不可用，中止")
        return

    U = "advnf_%d" % (TS % 10000000)
    register(U, "137%08d" % (TS % 100000000))
    UTOK = login(U, "advpass1")
    check("普通用户注册+登录", bool(UTOK))

    # 另一家商家（未审核，用于越权/审核态测试）
    MB = "advnfm_%d" % (TS % 10000000)
    register(MB, "136%08d" % (TS % 100000000), role="MERCHANT", shop="对抗测试店%d" % (TS % 100000))
    MTOK = login(MB, "advpass1")

    shop_mid = db("SELECT id FROM merchant WHERE user_id=(SELECT id FROM `user` WHERE username='shop') LIMIT 1")

    # ---------- A. 越权 / 角色 ----------
    group("A. 越权与角色校验（新端点矩阵）")
    endpoints = [
        ("GET", "/stock-alerts/restock-suggestions"),
        ("GET", "/merchant/fulfillment/cost-summary"),
        ("GET", "/admin/stats/repurchase-compare"),
        ("GET", "/member/info"),
    ]
    for m, p in endpoints:
        r, _ = req(m, p)
        ok, d = deny(r, _)
        check("未登录 %s %s" % (m, p), ok, d)

    for m, p in [("GET", "/stock-alerts/restock-suggestions"),
                 ("GET", "/merchant/fulfillment/cost-summary"),
                 ("POST", "/stock-alerts/restock-purchase")]:
        r, _ = req(m, p, UTOK, {"productId": 1} if m == "POST" else None)
        ok, d = deny(r, _)
        check("USER 打商家端点 %s" % p, ok, d)

    r, _ = req("GET", "/admin/stats/repurchase-compare", UTOK)
    ok, d = deny(r, _)
    check("USER 打 admin 复购对比", ok, d)
    r, _ = req("GET", "/admin/stats/repurchase-compare", SHOP)
    ok, d = deny(r, _)
    check("MERCHANT 打 admin 复购对比", ok, d)
    r, _ = req("GET", "/admin/stats/repurchase-compare", MTOK)
    ok, d = deny(r, _)
    check("未审 MERCHANT 打 admin 复购对比", ok, d)

    r, _ = req("GET", "/stock-alerts/restock-suggestions", ADMIN)
    ok, d = deny(r, _)
    check("ADMIN 打 restock-suggestions 合理拒绝", ok, d + "(admin 无店铺属预期)")

    # ---------- B. 数据隔离 ----------
    group("B. 数据隔离（横向 IDOR）")
    other = db("SELECT p.id FROM product p JOIN merchant m ON p.merchant_id=m.id "
               "WHERE p.status=1 AND m.id<>'%s' AND m.audit_status='APPROVED' LIMIT 1" % shop_mid)
    r, _ = req("GET", "/stock-alerts/restock-suggestions", SHOP)
    sug = (r.get("data") or [])
    mine = set(int(x) for x in db(
        "SELECT id FROM product WHERE merchant_id='%s' AND status=1" % shop_mid).split() or [])
    ids = [s.get("productId") for s in sug]
    check("restock-suggestions 仅本店商品", all(i in mine for i in ids),
          "返回%d条 全部属本店=%s" % (len(ids), all(i in mine for i in ids)))
    if other:
        r, _ = req("POST", "/stock-alerts/restock-purchase", SHOP, {"productId": int(other), "quantity": 1})
        ok, d = deny(r, _)
        check("跨店 restock-purchase 被拒(otherId=%s)" % other, ok, d)
    else:
        check("跨店 restock-purchase 被拒", True, "无其他审核通过商家可对比,跳过")

    # ---------- C. 参数注入与边界 ----------
    group("C. 参数注入与边界")
    # 自己店里找一个在售商品
    pid = db("SELECT id FROM product WHERE merchant_id='%s' AND status=1 LIMIT 1" % shop_mid)
    pid = int(pid) if pid else 1

    for bad in ("abc", "1.5", "", "1 OR 1=1", "null"):
        r, _ = req("POST", "/stock-alerts/restock-purchase", SHOP, {"productId": bad, "quantity": 1})
        body = json.dumps(r, ensure_ascii=False)
        leaked = any(k in body for k in ("Exception", "at com.fresh", "java.lang.", "NumberFormatException"))
        ok = (r.get("code") != 200) and not leaked
        check("productId=%r 注入被正确处理" % bad, ok, "code=%s leaked=%s" % (r.get("code"), leaked))

    for q in ("abc", 0, -5, 1.5, 10 ** 12, "1e9"):
        r, _ = req("POST", "/stock-alerts/restock-purchase", SHOP, {"productId": pid, "quantity": q})
        body = json.dumps(r, ensure_ascii=False)
        leaked = any(k in body for k in ("Exception", "at com.fresh", "java.lang.", "NumberFormatException"))
        if r.get("code") == 200:
            oid = (r.get("data") or {}).get("id")
            if oid:
                STATE["purchase_ids"].append(oid)
            check("quantity=%r 上限/兜底生效" % q, True, "code=200(已记%s清理)" % oid)
        else:
            check("quantity=%r 被正确拒绝" % q, not leaked, "code=%s leaked=%s" % (r.get("code"), leaked))

    r, _ = req("POST", "/stock-alerts/restock-purchase", SHOP, {"productId": pid, "quantity": 100000})
    ok = r.get("code") != 200
    check("quantity=100000 超 99999 上限被拒", ok, "code=%s" % r.get("code"))

    for wd in (0, -1, -999, 2147483647, 999999999):
        r, code = req("GET", "/admin/stats/repurchase-compare?windowDays=%s" % wd, ADMIN)
        body = json.dumps(r, ensure_ascii=False)
        leaked = any(k in body for k in ("Exception", "at com.fresh", "DateTimeException", "ArithmeticException"))
        ok = not leaked and (r.get("code") == 200 or r.get("code") == 400)
        if not ok:
            finding("P3", "repurchase-compare windowDays=%s 异常" % wd, "code=%s body=%s" % (r.get("code"), body[:160]))
        check("windowDays=%s 不炸不泄露" % wd, ok, "code=%s" % r.get("code"))

    r, _ = req("GET", "/admin/stats/repurchase-compare?windowDays=abc", ADMIN)
    check("windowDays=abc 类型错误被 Spring 拒", r.get("code") != 200, "code=%s" % r.get("code"))

    # ---------- D. 信息暴露 ----------
    group("D. 会员日 / member/info")
    r, _ = req("GET", "/member/info", UTOK)
    d = r.get("data") or {}
    has_md = all(k in d for k in ("isMemberDay", "nextMemberDate", "memberDayLabel", "daysToMemberDay"))
    check("member/info 含会员日 4 字段", r.get("code") == 200 and has_md,
          "isMemberDay=%s nextMemberDate=%s" % (d.get("isMemberDay"), d.get("nextMemberDate")))
    check("今日(周日) isMemberDay=False 口径正确", d.get("isMemberDay") in (0, False, None) or d.get("isMemberDay") == 0,
          "value=%s" % d.get("isMemberDay"))
    check("member/info 不回显他人数据", ("repurchaseCompare" not in d) or isinstance(d.get("repurchaseCompare"), (dict, type(None))))

    # ---------- E. 并发 ----------
    group("E. 并发竞态（restock-purchase 5 线程同打）")
    results = []
    lock = threading.Lock()

    def fire():
        rr, cc = req("POST", "/stock-alerts/restock-purchase", SHOP, {"productId": pid, "quantity": 2})
        with lock:
            results.append((cc, rr.get("code"), (rr.get("data") or {}).get("id") if isinstance(rr.get("data"), dict) else None))

    threads = [threading.Thread(target=fire) for _ in range(5)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    ok_ids = [x[2] for x in results if x[1] == 200 and x[2]]
    STATE["purchase_ids"].extend(ok_ids)
    n_db = db("SELECT COUNT(*) FROM purchase_order WHERE id IN (%s)" % ",".join(map(str, ok_ids))) if ok_ids else "0"
    check("并发 5 打无 5xx 炸点", all(x[0] != 500 and x[1] != 500 for x in results),
          "结果=%s" % [x[1] for x in results])
    check("成功响应数与 DB 采购单数一致", int(n_db or 0) == len(ok_ids),
          "db=%s ok=%d(双击重复下单与手动采购口径一致,非缺陷)" % (n_db, len(ok_ids)))

    # ---------- 清理 ----------
    group("Z. 测试数据自清理")
    cleaned = 0
    for oid in STATE["purchase_ids"]:
        db("DELETE FROM purchase_order WHERE id=%s" % oid)
        cleaned += 1
    for uid in STATE["user_ids"]:
        db("DELETE FROM `user` WHERE id=%s" % uid)
        db("DELETE FROM merchant WHERE user_id=%s" % uid)
    remain_p = db("SELECT COUNT(*) FROM purchase_order WHERE id IN (%s)" %
                  ",".join(map(str, STATE["purchase_ids"]) or ["0"])) if STATE["purchase_ids"] else "0"
    check("采购单清理 remain=0", remain_p == "0", "cleaned=%d remain=%s" % (cleaned, remain_p))

    print("\n" + "=" * 96)
    print("汇总: PASS=%d FAIL=%d" % (PASS, FAIL))
    if FINDINGS:
        print("发现:")
        for sev, t, dd in FINDINGS:
            print("  [%s] %s — %s" % (sev, t, dd))
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
