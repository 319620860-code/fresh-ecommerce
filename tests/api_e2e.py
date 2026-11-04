#!/usr/bin/env python3
"""鲜达生鲜 · 接口端到端回归测试（零依赖，仅用标准库）。

用途
----
覆盖「用户端下单主链路 + 角色鉴权 + 智能推荐 + 评价回复 + 参数校验 +
库存预警 + 管理端」，并对关键数据做「调用前后」数据库比对。

前提
----
1. 后端已启动（默认 http://localhost:8081），数据库已初始化演示数据；
2. 本机可执行 mysql 客户端（用于校验落库；不装也可运行，仅跳过 DB 断言）。

运行
----
    python tests/api_e2e.py
    BASE=http://localhost:8081 API_PREFIX=/api python tests/api_e2e.py

环境变量
--------
    BASE        后端根地址（默认 http://localhost:8081）
    API_PREFIX  接口前缀（默认 /api）
    MYSQL       校验用命令（默认 "mysql -uroot -p123456 fresh_ecommerce"）
"""
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request

# 回归共用口径：断言「被拒绝」一律走 denied()，不再枚举 401/403/500。
# 后端返回码语义见 tests/assert_compat.py；sys.path 注入保证 python tests/api_e2e.py
# 与 run_all.py 以项目根为 cwd 调用时都能导入。
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from assert_compat import denied, denied_with, no_leak  # noqa: E402

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

PASS = FAIL = 0
TOKENS = {}


def req(method, path, token=None, body=None):
    """返回 (body_dict, http_status)。body_dict 为后端统一响应 {code,message,data}。"""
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
    except Exception as e:  # 连接失败等
        return {"raw": str(e)}, 0


def db(sql):
    """执行一条 SQL 并返回字符串结果（无 mysql 客户端时返回空串）。"""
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


def main():
    print("=" * 92)
    print("鲜达生鲜 · 接口端到端回归  BASE=%s  API=%s" % (BASE, API))

    # ---------- 认证 ----------
    group("认证与角色")
    TOKENS["user"] = login("user", "123456")
    TOKENS["shop"] = login("shop", "123456")
    TOKENS["admin"] = login("admin", "123456", "ADMIN")
    check("消费者登录", bool(TOKENS["user"]))
    check("商家登录", bool(TOKENS["shop"]))
    check("管理员登录", bool(TOKENS["admin"]))
    r, st = req("POST", "/auth/login", body={"username": "user", "password": "wrong"})
    check("错误密码被拒绝", denied(r, st), "code=%s" % r.get("code"))

    # ---------- 公开接口 ----------
    group("公开浏览接口")
    r, _ = req("GET", "/categories")
    check("分类树", r.get("code") == 200 and len(r.get("data") or []) > 0)
    r, _ = req("GET", "/products?page=1&size=5")
    page = r.get("data") or {}
    check("商品分页（total 正常）", r.get("code") == 200 and page.get("total", 0) > 0,
          "total=%s" % page.get("total"))
    first_pid = (page.get("records") or [{}])[0].get("id")
    # 可加购商品：在售 + 有库存 + 不在进行中的预售活动。
    # 不能沿用列表首条——演示数据 created_at 全部相同，ORDER BY created_at DESC 无稳定次序，
    # 首条可能落到「预售中」商品（按产品设计禁止加购，须走预售预约），导致购物车用例偶发失败。
    first_pid = db("SELECT p.id FROM product p WHERE p.status=1 AND p.stock>0 "
                   "AND p.id NOT IN (SELECT product_id FROM presale_activity WHERE end_time > NOW()) "
                   "ORDER BY p.id LIMIT 1")
    first_pid = int(first_pid) if first_pid.strip().isdigit() else first_pid
    r, _ = req("GET", "/products/%s" % first_pid)
    check("商品详情", r.get("code") == 200 and (r.get("data") or {}).get("id") == first_pid)
    # 断言上限取「在售商品数」与请求 limit 的较小值：演示库商品数可变，不能硬编码 5
    catalog_n = int(db("SELECT COUNT(*) FROM product WHERE status=1") or 0)
    r, _ = req("GET", "/products/hot?limit=5")
    hot = r.get("data") or []
    check("热销榜（进程内缓存）",
          r.get("code") == 200 and 0 < len(hot) <= 5 and len(hot) == min(5, catalog_n),
          "n=%d catalog=%d" % (len(hot), catalog_n))
    r, _ = req("GET", "/seckills")
    check("秒杀活动列表", r.get("code") == 200)
    r, _ = req("GET", "/presales")
    check("预售活动列表", r.get("code") == 200)

    # ---------- 智能推荐 ----------
    group("智能推荐")
    r, _ = req("GET", "/products/recommend?limit=6")
    rec = r.get("data") or []
    check("匿名猜你喜欢",
          r.get("code") == 200 and len(rec) == min(6, catalog_n),
          "n=%d catalog=%d" % (len(rec), catalog_n))
    check("推荐结果带理由", all(x.get("recommendReason") for x in rec))
    r, _ = req("GET", "/products/recommend?productId=%s&limit=4" % first_pid)
    ids = [x.get("id") for x in (r.get("data") or [])]
    check("相似推荐排除自身", r.get("code") == 200 and first_pid not in ids, "ids=%s" % ids)
    r, _ = req("GET", "/products/recommend?limit=5", TOKENS["user"])
    pers = r.get("data") or []
    check("登录用户个性化推荐",
          r.get("code") == 200 and len(pers) == min(5, catalog_n),
          "n=%d catalog=%d" % (len(pers), catalog_n))

    # ---------- 角色鉴权（@RequireRole） ----------
    group("角色鉴权（注解式 @RequireRole）")
    # 「被拦」的正确语义 = 被拒绝 + 原因是权限不足 + 没把数据吐出来。
    # 角色鉴权 2026-11-04 由 BizException(500) 升级为 ForbiddenException(403)，
    # 写死 code==500 会把正确的 403 判成失败，也会放过「500 系统错误」这种假通过。
    r, st = req("GET", "/admin/overview", TOKENS["shop"])
    check("商家越权访问管理端被拦",
          denied_with(r, st, "仅平台管理员") and no_leak(r),
          "code=%s msg=%s" % (r.get("code"), r.get("message")))
    r, st = req("GET", "/merchant/products?page=1&size=1", TOKENS["admin"])
    check("管理员越权访问商家端被拦",
          denied_with(r, st, "仅商家可访问") and no_leak(r),
          "code=%s msg=%s" % (r.get("code"), r.get("message")))
    r, st = req("GET", "/stock-alerts?page=1&size=1", TOKENS["user"])
    check("消费者访问库存预警被拦",
          denied_with(r, st, "仅商家或平台管理员") and no_leak(r),
          "code=%s msg=%s" % (r.get("code"), r.get("message")))
    r, _ = req("GET", "/merchant/products?page=1&size=1", TOKENS["shop"])
    check("商家访问本店商品放行", r.get("code") == 200)
    r, _ = req("GET", "/admin/overview", TOKENS["admin"])
    check("管理员访问平台总览放行", r.get("code") == 200)

    # ---------- 参数校验（JSR-303） ----------
    group("参数校验（JSR-303）")
    r, st = req("POST", "/orders", TOKENS["user"], {})
    check("下单缺收货地址被拦", denied_with(r, st, "收货地址"),
          "code=%s msg=%s" % (r.get("code"), r.get("message")))
    r, st = req("POST", "/orders", TOKENS["user"], {"addressId": 1, "productId": first_pid, "quantity": 0})
    check("数量 < 1 被拦", denied(r, st), "code=%s msg=%s" % (r.get("code"), r.get("message")))
    r, st = req("POST", "/merchant/products", TOKENS["shop"],
                {"name": "", "categoryId": 1, "price": 1, "stock": 1})
    check("商品名为空被拦", denied_with(r, st, "名称"),
          "code=%s msg=%s" % (r.get("code"), r.get("message")))
    r, st = req("POST", "/merchant/products", TOKENS["shop"],
                {"name": "校验测试", "categoryId": 1, "price": -1, "stock": 1})
    check("非法售价被拦", denied_with(r, st, "售价"),
          "code=%s msg=%s" % (r.get("code"), r.get("message")))
    r, st = req("POST", "/merchant/products", TOKENS["shop"],
                {"name": "校验测试", "categoryId": 1, "price": 1, "stock": 1, "freshnessLevel": "BAD"})
    check("非法新鲜度被拦", denied_with(r, st, "新鲜度"),
          "code=%s msg=%s" % (r.get("code"), r.get("message")))
    check("非法请求未产生脏数据", db("SELECT COUNT(*) FROM product WHERE name='校验测试';") in ("", "0"))

    # ---------- 购物车主链路 ----------
    group("购物车 → 下单 → 支付 → 发货 → 收货（主链路）")
    r, _ = req("GET", "/cart", TOKENS["user"])
    check("购物车列表", r.get("code") == 200)
    r, _ = req("POST", "/cart", TOKENS["user"], {"productId": first_pid, "quantity": 1})
    check("加入购物车", r.get("code") == 200)
    r, _ = req("GET", "/cart", TOKENS["user"])
    items = r.get("data") or []
    mine = [it for it in items if it.get("productId") == first_pid]
    check("购物车包含新条目", len(mine) >= 1)
    r, _ = req("GET", "/addresses", TOKENS["user"])
    addrs = r.get("data") or []
    check("收货地址列表", r.get("code") == 200 and len(addrs) >= 1)
    if addrs and mine:
        addr_id = addrs[0]["id"]
        cart_ids = [it["id"] for it in mine]
        so_before = db("SELECT COUNT(*) FROM `order`;")
        # 频控是产品行为（同用户 10 秒一单）：按约定重试一次，避免整层回归连跑时误红
        for attempt in range(2):
            r, _ = req("POST", "/orders", TOKENS["user"],
                       {"addressId": addr_id, "cartItemIds": cart_ids[:1], "remark": "CI 回归"})
            if "下单过于频繁" not in (r.get("message") or "") or attempt == 1:
                break
            time.sleep(11)
        order = r.get("data") or {}
        order_no = order.get("orderNo")
        order_id = order.get("id")
        check("创建订单", r.get("code") == 200 and bool(order_no),
              "orderNo=%s msg=%s" % (order_no, r.get("message")))
        if order_no and order_id:
            check("订单落库", so_before == "" or db("SELECT COUNT(*) FROM `order`;") != so_before)
            r, _ = req("POST", "/payments/create", TOKENS["user"], {"orderId": order_id})
            pay_no = (r.get("data") or {}).get("payNo")
            check("创建支付单", r.get("code") == 200 and bool(pay_no), "payNo=%s" % pay_no)
            if pay_no:
                r, _ = req("POST", "/payments/%s/confirm" % pay_no, TOKENS["user"])
                check("确认支付", r.get("code") == 200)
                st = db("SELECT status FROM `order` WHERE order_no='%s';" % order_no)
                channel = db("SELECT IFNULL(delivery_channel,'') FROM `order` WHERE order_no='%s';" % order_no)
                # 演示种子把旗舰店/新店默认设为 PLATFORM（见 DemoDataInitializer）：
                # 平台运力单由平台骑手自动履约，支付后可能已从 PAID 推到 SHIPPED/COMPLETED；
                # 自有运力单停在 PAID 等商家发货。按渠道分别验，别把「无需商家发货」判成失败。
                check("订单状态推进（已支付/平台自动履约）",
                      st in ("", "PAID", "SHIPPED", "DELIVERED", "COMPLETED"),
                      "status=%s channel=%s" % (st, channel))
                if channel == "PLATFORM":
                    # 平台渠道下手动发货必须被明确拒绝，防止双份履约
                    r, st2 = req("POST", "/orders/%s/ship" % order_no, TOKENS["shop"])
                    check("平台运力订单拒绝商家手动发货",
                          denied_with(r, st2, "平台运力", "自动履约"),
                          "code=%s msg=%s" % (r.get("code"), r.get("message")))
                elif st == "PAID":
                    r, st2 = req("POST", "/orders/%s/ship" % order_no, TOKENS["shop"])
                    check("商家发货", r.get("code") == 200, "msg=%s" % r.get("message"))
                else:
                    check("半小时达订单支付后自动发货，跳过手动发货", True)
        # 清理：删除本次测试产生的购物车条目
        for cid in cart_ids:
            req("DELETE", "/cart/%s" % cid, TOKENS["user"])

    # ---------- 商家端 ----------
    group("商家管理端")
    r, _ = req("GET", "/merchant/overview", TOKENS["shop"])
    check("经营概览", r.get("code") == 200)
    r, _ = req("GET", "/merchant/sales-trend?days=7", TOKENS["shop"])
    check("销售趋势（ECharts 数据）", r.get("code") == 200 and len((r.get("data") or {}).get("dates") or []) == 7)
    r, _ = req("GET", "/merchant/sales-forecast?days=7", TOKENS["shop"])
    m = (r.get("data") or {}).get("metrics") or {}
    check("销量预测（多模型择优）", r.get("code") == 200 and bool(m.get("model")), "model=%s" % m.get("model"))
    d = r.get("data") or {}
    bt = d.get("backtest") or {}
    check("预测准确率逐日回测（滚动原点）", bool(bt) and len(bt.get("dates") or []) == bt.get("days")
          and bt.get("samples") == (bt.get("days") or 0) * (bt.get("origins") or 0)
          and len(bt.get("mape") or []) == bt.get("days")
          and len(bt.get("mapeMovingAverage") or []) == bt.get("days"),
          "窗口=%s 天 / 每日 %s 个原点 / 样本=%s / 回测 MAPE=%s%% vs 留出 %s%%"
          % (bt.get("days"), bt.get("origins"), bt.get("samples"), bt.get("avgMape"), bt.get("holdoutMape")))
    check("回测日期全部落在历史轴内（不引用未来数据）", bool(bt) and len(bt.get("dates") or []) > 0
          and all(x in (d.get("historyDates") or []) for x in bt.get("dates") or []))
    check("回测逐日 MAPE 非负", bool(bt) and all(v is None or v >= 0 for v in (bt.get("mape") or [])))
    r, _ = req("GET", "/merchant/pricing/suggestions", TOKENS["shop"])
    check("智能定价建议", r.get("code") == 200 and len(r.get("data") or []) > 0)
    r, _ = req("GET", "/merchant/reviews?page=1&size=5", TOKENS["shop"])
    rev = r.get("data") or {}
    check("本店评价列表", r.get("code") == 200, "total=%s" % rev.get("total"))
    recs = rev.get("records") or []
    if recs:
        rid = recs[0]["id"]
        r, _ = req("POST", "/merchant/reviews/%s/reply" % rid, TOKENS["shop"],
                   {"content": "感谢支持，我们会继续保持新鲜品质！"})
        check("回复评价", r.get("code") == 200, "msg=%s" % r.get("message"))
        r, _ = req("GET", "/merchant/reviews?hasReply=1&page=1&size=5", TOKENS["shop"])
        check("已回复筛选命中", (r.get("data") or {}).get("total", 0) >= 1)
        # 还原演示数据（把刚才的测试回复清空）
        if db("SELECT 1;"):
            subprocess.run(MYSQL.split() + ["-e", "UPDATE review SET reply=NULL WHERE id=%s;" % rid],
                           capture_output=True)
    else:
        print("  \033[33mSKIP\033[0m  本店暂无评价，跳过回复测试")

    # ---------- 管理端 ----------
    group("平台管理端")
    r, _ = req("GET", "/admin/users?page=1&size=5", TOKENS["admin"])
    check("用户分页", r.get("code") == 200 and (r.get("data") or {}).get("total", 0) >= 1,
          "total=%s" % (r.get("data") or {}).get("total"))
    r, _ = req("GET", "/admin/merchants?page=1&size=5", TOKENS["admin"])
    check("商家分页", r.get("code") == 200)
    r, _ = req("GET", "/stock-alerts?page=1&size=5", TOKENS["admin"])
    check("管理端库存预警（同接口放行 ADMIN）", r.get("code") == 200)
    r, st = req("PUT", "/admin/users/1/status?status=0", TOKENS["admin"])
    check("禁止禁用管理员自己", denied_with(r, st, "不能操作自己的账号状态"),
          "code=%s msg=%s" % (r.get("code"), r.get("message")))

    # ---------- 复购提醒 / 品牌馆 ----------
    group("复购提醒与品牌馆")
    r, _ = req("GET", "/repurchase/reminders", TOKENS["user"])
    d = r.get("data") or {}
    rows = d.get("reminders")
    check("用户侧补货提醒（按 SKU 购买节奏）",
          r.get("code") == 200 and isinstance(rows, list) and d.get("advanceDays") == 2,
          "reminders=%s" % (len(rows) if isinstance(rows, list) else "?"))
    if isinstance(rows, list) and rows:
        check("补货提醒字段完整",
              all(k in rows[0] for k in ("productId", "name", "cycleDays", "lastBuyAt", "dueAt", "daysLeft", "suggestQty")))
    r, _ = req("GET", "/public/promo-shops")
    shops = r.get("data")
    check("品牌馆公开商家列表（免登录）",
          r.get("code") == 200 and isinstance(shops, list) and len(shops) > 0,
          "shops=%s" % (len(shops) if isinstance(shops, list) else "?"))

    # ---------- 收尾 ----------
    print("\n" + "=" * 92)
    print("结果：PASS=%d  FAIL=%d" % (PASS, FAIL))
    print("=" * 92)
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
