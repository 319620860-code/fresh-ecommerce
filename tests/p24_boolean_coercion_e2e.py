#!/usr/bin/env python3
"""鲜达生鲜 · P24 布尔入参容错专项回归（零依赖，仅用标准库）。

背景
----
库表用 TINYINT 表达布尔语义（cart_item.checked、review.anonymous、address.in_cold_zone /
is_default、product.cold_chain_required 等），Java 侧声明为 Integer。
外部调用方按 REST 习惯传 true/false 时，默认 Jackson 整型解析器抛 InvalidFormatException，
表现为 400/500 —— 语义正确但类型不收，属于对接摩擦。

修复：JacksonCompatConfig 注册宽容 Integer 反序列化器
    true / "true"  -> 1
    false / "false" -> 0
    数字、数字字符串、空串 -> 原生语义
    非法字符串（"abc"）-> 400 + 可读提示（不静默兜底）

覆盖
----
    A 购物车勾选：true/false/"true"/"false"/1/0 落库正确
    B 购物车数量：true -> 1，正常数字不受影响
    C 收货地址：isDefault 的布尔与字符串写法；inColdZone 由配送区域表判定、不采信自报值
    D 评价匿名：anonymous=true 落库为 1
    E 非法入参：checked="abc" 返回 code=400 且消息可读（非「系统繁忙」500）
    F 路径参数类型错误：/api/orders/abc 返回 400

运行
----
    python tests/p24_boolean_coercion_e2e.py
    BASE=http://localhost:8081 API_PREFIX=/api python tests/p24_boolean_coercion_e2e.py

环境变量
--------
    BASE        后端根地址（默认 http://localhost:8081）
    API_PREFIX  接口前缀（默认 /api）
    MYSQL       校验用命令（默认 "mysql -uroot -p123456 fresh_ecommerce"）
"""
import atexit
import json
import os
import subprocess
import urllib.error
import urllib.parse
import urllib.request

import fixture_product as fx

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
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json; charset=utf-8")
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


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-46s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-46s %s" % (name, detail))


def section(title):
    print("\n\033[36m【%s】\033[0m" % title)


def login(username="user", password="123456"):
    j, _ = req("POST", "/auth/login", body={"username": username, "password": password})
    return (j.get("data") or {}).get("token")


def pick_product():
    """选一件在售商品（库存 ≥20：本套件会把数量改成 2，还要做勾选/取消）。

    不走 /products 首页：首页排序随销量与折扣变动，整轮链式跑时前面的套件会把同店
    低库存商品抽干（实测 rider 套件下单后商品 1 库存 2→1），那时 PUT quantity=2
    被库存校验拒绝，红的是夹具而不是布尔容错。目录池为空时自建夹具商品顶上。
    """
    pid = fx.pick(db, min_stock=20)
    if pid:
        return pid
    pid = fx.provision(db, price=45.00, stock=200, name="布尔容错回归商品")
    if pid:
        FIXTURE_PRODUCT_IDS.append(pid)
        atexit.register(dispose_fixture_products)
    return pid


def main():
    token = login()
    if not token:
        print("登录失败，无法继续")
        return 1

    # ---------- A 购物车勾选 ----------
    section("A 购物车勾选：布尔字面量映射 1/0")
    pid = pick_product()
    check("取得库存充足的在售测试商品", bool(pid), "productId=%s" % pid)
    if not pid:
        return 1
    req("POST", "/cart", token, {"productId": pid, "quantity": 1})
    j, _ = req("GET", "/cart", token)
    items = j.get("data") or []
    # 购物车是跟着账号长期存在的，别的套件也可能留有别家的行；
    # 按 productId 认领自己那一行，不能拿 items[-1]（会改到并删掉别人的行）。
    own = [it for it in items if it.get("productId") == pid]
    check("购物车里有本套件加入的商品行", bool(own),
          "productId=%s 购物车共 %d 行" % (pid, len(items)))
    if not own:
        return 1
    cid = own[-1]["id"]
    for label, payload, expect in [
        ("checked=true", {"checked": True}, "1"),
        ("checked=false", {"checked": False}, "0"),
        ('checked="true"', {"checked": "true"}, "1"),
        ('checked="false"', {"checked": "false"}, "0"),
        ("checked=1", {"checked": 1}, "1"),
        ("checked=0", {"checked": 0}, "0"),
    ]:
        req("PUT", "/cart/%d" % cid, token, payload)
        got = db("SELECT checked FROM cart_item WHERE id=%d;" % cid)
        check(label, got == expect, "DB checked=%s" % got)

    # ---------- B 数量字段 ----------
    section("B 数量字段：布尔 true 视为 1，数字语义不变")
    req("PUT", "/cart/%d" % cid, token, {"quantity": True})
    check("quantity=true -> 1", db("SELECT quantity FROM cart_item WHERE id=%d;" % cid) == "1")
    req("PUT", "/cart/%d" % cid, token, {"quantity": 2})
    check("quantity=2 正常", db("SELECT quantity FROM cart_item WHERE id=%d;" % cid) == "2")

    # ---------- C 收货地址 ----------
    section("C 收货地址：isDefault 布尔容错 + inColdZone 不采信自报")
    base_addr = {"receiver": "容错测试", "phone": "13800001111", "province": "四川省",
                 "city": "成都市", "district": "武侯区", "detail": "天府大道 1 号 1 栋 101", "unlocatable": 1}
    # 冷链覆盖是区域表判定的结果（Java AddressServiceImpl:55 / 镜像 routes/user.js:113 同口径），
    # 调用方传的 inColdZone 会被忽略；期望值取只读判定接口，顺带把「客户端伪造冷链区」钉死。
    cov, _ = req("GET", "/addresses/cold-chain?city=%s&district=%s"
                 % (urllib.parse.quote(base_addr["city"]), urllib.parse.quote(base_addr["district"])), token)
    zone_cold = "1" if (cov.get("data") or {}).get("covered") else "0"
    for label, extra, expect_default in [
        ("inColdZone=true 布尔（冷链按区域表）", {"inColdZone": True, "isDefault": False}, "0"),
        ("inColdZone=false 布尔（不采信自报）", {"inColdZone": False, "isDefault": False}, "0"),
        ("isDefault=true 布尔", {"inColdZone": False, "isDefault": True}, "1"),
        ('isDefault="false" 字符串', {"inColdZone": "true", "isDefault": "false"}, "0"),
    ]:
        body = dict(base_addr)
        body.update(extra)
        j, _ = req("POST", "/addresses", token, body)
        got = db("SELECT in_cold_zone, is_default FROM address "
                 "WHERE receiver='容错测试' ORDER BY id DESC LIMIT 1;")
        parts = got.split("\t")
        cold_got, default_got = (parts + ["", ""])[:2]
        check(label, j.get("code") == 200 and cold_got == zone_cold and default_got == expect_default,
              "code=%s DB=%s 区域表判定冷链=%s" % (j.get("code"), got.replace("\t", "/"), zone_cold))
        db("DELETE FROM address WHERE receiver='容错测试';")

    # ---------- D 评价匿名 ----------
    section("D 评价匿名：anonymous=true")
    item = db("SELECT oi.id FROM `order` o JOIN order_item oi ON oi.order_id=o.id "
              "LEFT JOIN review r ON r.order_item_id=oi.id "
              "WHERE o.user_id=(SELECT id FROM user WHERE username='user') "
              "AND o.status='DELIVERED' AND r.id IS NULL ORDER BY oi.id DESC LIMIT 1;")
    if item:
        j, _ = req("POST", "/reviews", token, {"orderItemId": int(item), "rating": 5,
                                               "content": "P24 容错验证", "anonymous": True})
        got = db("SELECT anonymous FROM review WHERE order_item_id=%s;" % item)
        check("anonymous=true -> 1", j.get("code") == 200 and got == "1",
              "code=%s DB=%s" % (j.get("code"), got))
        db("DELETE FROM review WHERE order_item_id=%s AND content='P24 容错验证';" % item)
    else:
        print("  \033[33m[SKIP]\033[0m 无可评价订单明细（不影响结论，A/B/C 已覆盖同一反序列化器）")

    # ---------- E 非法入参 ----------
    section("E 非法入参：400 语义 + 可读提示")
    j, _ = req("PUT", "/cart/%d" % cid, token, {"checked": "abc"})
    msg = j.get("message") or ""
    check("checked=\"abc\" -> code 400", j.get("code") == 400, "code=%s" % j.get("code"))
    # 提示口径：全局异常处理器刻意只给通用文案，不外泄 Jackson 原文（内部类名、字段路径、
    # 取值片段都属实现细节，见 GlobalExceptionHandler.handleUnreadable 的注释——只写日志）。
    # 旧断言要求消息里出现 "Integer"，等于把内部类型名当成验收条件，与既定的脱敏决策相互矛盾。
    leak = [k for k in ("java.lang", "Integer", "deserialize", "MappingIterator", '"abc"')
            if k in msg]
    check("提示可读且不外泄内部类型名",
          ("格式错误" in msg and "字段" in msg) and not leak,
          "%s%s" % (msg[:60], "｜泄漏 " + ",".join(leak) if leak else ""))
    check("不再是「系统繁忙」", "系统繁忙" not in msg)

    # ---------- F 路径参数 ----------
    section("F 路径参数类型错误")
    j, _ = req("GET", "/products/abc", token)
    check("/products/abc -> code 400", j.get("code") == 400, "code=%s" % j.get("code"))

    # ---------- 收尾 ----------
    req("DELETE", "/cart/%d" % cid, token)
    print("\n\033[1mPASS %d / FAIL %d\033[0m" % (PASS, FAIL))
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
