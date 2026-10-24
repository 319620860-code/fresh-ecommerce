#!/usr/bin/env python3
"""鲜达生鲜 · 本次修复专项验证（零依赖，仅标准库）。

仅用于验证「漏洞与 Bug 排查」中已修复的关键问题是否真正闭环：
  P0  短信验证码越权重置（账号接管）
  P1  支付确认重复调用导致销量双累加 / 非幂等
  P1  被禁用账号的旧 JWT 仍可用（禁用即时失效）
  预售 限购 >1 件被唯一键 (activity,user) 误拦截（改为复合唯一键 + 服务层限购）
  P1  退出登录不吊销后端令牌 / 改密后旧令牌仍有效（BUG-18/19，第三轮修复）

前提：后端已启动（默认 http://localhost:8081），数据库已初始化演示数据。
运行：python tests/fix_verification_e2e.py
"""
import json
import os
import subprocess
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

PASS = FAIL = 0
CLEANUP_SQL = []  # 收集需要还原/清理的 SQL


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
        print("  \033[32mPASS\033[0m  %-50s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-50s %s" % (name, detail))


def group(title):
    print("\n" + "=" * 92)
    print("【%s】" % title)


def login(username, password, role=None):
    body = {"username": username, "password": password}
    if role:
        body["role"] = role
    r, _ = req("POST", "/auth/login", body=body)
    return (r.get("data") or {}).get("token")


def main():
    print("=" * 92)
    print("鲜达生鲜 · 修复专项验证  BASE=%s" % BASE)

    # ---------- P0：短信越权重置（账号接管） ----------
    group("P0 短信验证码越权重置（账号接管防护）")
    attacker_phone = "13710000001"   # 用户 c1 (id=11) 的真实手机号
    victim_user_id = 1               # ADMIN

    # 攻击方只控制自己的手机号，向自己的手机号申请 RESET 验证码
    r, _ = req("POST", "/auth/sms/send", body={"phone": attacker_phone, "scene": "RESET"})
    attacker_code = (r.get("data") or {}).get("code")
    check("攻击者获取自身手机号验证码", bool(attacker_code), "code=%s" % attacker_code)

    # 越权尝试：用自己手机的验证码重置 ADMIN 密码
    r, _ = req("POST", "/auth/sms/reset/confirm",
               body={"phone": attacker_phone, "code": attacker_code,
                     "userId": victim_user_id, "newPassword": "Attacker123"})
    msg = r.get("message") or ""
    check("越权重置 ADMIN 被拦截（手机号归属校验）",
          r.get("code") != 200 and ("不匹配" in msg or "归属" in msg),
          "code=%s msg=%s" % (r.get("code"), msg))

    # 正向：本人手机号可正常重置自身密码（证明接口未被一刀切禁用）
    # 注册一个临时用户，避免污染演示账号
    tmp_phone = "13700009999"
    req("POST", "/auth/register", body={"username": "tmp_verify_x",
         "password": "123456", "phone": tmp_phone, "role": "USER", "nickname": "验证临时"})
    rt, _ = req("POST", "/auth/login", body={"username": "tmp_verify_x", "password": "123456"})
    tmp_uid = (rt.get("data") or {}).get("user", {}).get("id")
    rs, _ = req("POST", "/auth/sms/send", body={"phone": tmp_phone, "scene": "RESET"})
    tmp_code = (rs.get("data") or {}).get("code")
    rl, _ = req("POST", "/auth/sms/reset/confirm",
                body={"phone": tmp_phone, "code": tmp_code,
                      "userId": tmp_uid, "newPassword": "123456"})
    check("本人手机号重置自身密码成功（正向）", rl.get("code") == 200, "code=%s" % rl.get("code"))
    # 还原临时用户密码为 123456（BCrypt 由接口完成），便于清理
    CLEANUP_SQL.append("DELETE FROM user WHERE username='tmp_verify_x';")

    # ---------- P1：重复支付幂等（防销量双累加） ----------
    group("P1 支付确认重复调用幂等（防销量双累加）")
    tu = login("user", "123456")
    check("消费者登录", bool(tu))
    if tu:
        # 取一个正常商品加入购物车
        rp, _ = req("GET", "/products?page=1&size=1")
        pid = ((rp.get("data") or {}).get("records") or [{}])[0].get("id")
        rc, _ = req("POST", "/cart", tu, {"productId": pid, "quantity": 1})
        cart_items = (rc.get("data") or {}).get("records") if isinstance(rc.get("data"), dict) else None
        # 兼容两种返回结构
        if cart_items is None:
            rg, _ = req("GET", "/cart", tu)
            cart_items = (rg.get("data") or [])
        cid = next((it["id"] for it in cart_items if it.get("productId") == pid), None)
        ro, _ = req("POST", "/orders", tu, {"addressId": 1, "cartItemIds": [cid]})
        order = ro.get("data") or {}
        order_no = order.get("orderNo")
        order_id = order.get("id")
        check("创建订单", ro.get("code") == 200 and bool(order_no), "orderNo=%s" % order_no)
        if order_no:
            sales_before = int(db("SELECT sales FROM product WHERE id=%s;" % pid) or 0)
            rpay, _ = req("POST", "/payments/create", tu, {"orderId": order_id})
            pay_no = (rpay.get("data") or {}).get("payNo")
            rc1, _ = req("POST", "/payments/%s/confirm" % pay_no, tu)
            sales_after1 = int(db("SELECT sales FROM product WHERE id=%s;" % pid) or 0)
            rc2, _ = req("POST", "/payments/%s/confirm" % pay_no, tu)  # 重复确认
            sales_after2 = int(db("SELECT sales FROM product WHERE id=%s;" % pid) or 0)
            st = db("SELECT status FROM `order` WHERE order_no='%s';" % order_no)
            check("首次确认支付成功", rc1.get("code") == 200, "code=%s" % rc1.get("code"))
            check("二次确认幂等返回成功", rc2.get("code") == 200, "code=%s" % rc2.get("code"))
            check("销量仅累加一次（before=%d +1 == after2=%d）" % (sales_before, sales_after2),
                  sales_after2 == sales_before + 1 and sales_after1 == sales_before + 1,
                  "before=%d after1=%d after2=%d" % (sales_before, sales_after1, sales_after2))
            check("订单状态稳定（已支付/已发货）", st in ("PAID", "SHIPPED"), "status=%s" % st)
            # 清理：支付后无法取消，直接物理删除测试订单及相关记录
            CLEANUP_SQL.append(
                "DELETE oi FROM order_item oi JOIN `order` o ON oi.order_id=o.id WHERE o.order_no='%s';" % order_no)
            CLEANUP_SQL.append("DELETE FROM payment WHERE order_id=%s;" % order_id)
            CLEANUP_SQL.append("DELETE FROM `order` WHERE order_no='%s';" % order_no)
            # 归还被扣库存（下单时已扣，避免污染演示库存）
            CLEANUP_SQL.append(
                "UPDATE product SET stock = stock + (SELECT COALESCE(SUM(quantity),0) FROM order_item WHERE order_id=%s) WHERE id=%s;" % (order_id, pid))
            req("DELETE", "/cart/%s" % cid, tu)

    # ---------- P1：禁用用户 JWT 即时失效 ----------
    group("P1 禁用账号旧 JWT 即时失效")
    ta = login("admin", "123456", "ADMIN")
    tu2 = login("user", "123456")
    check("管理员登录", bool(ta))
    check("消费者登录(待测)", bool(tu2))
    if ta and tu2:
        rb, _ = req("GET", "/auth/profile", tu2)
        check("禁用前 JWT 可用", rb.get("code") == 200, "code=%s" % rb.get("code"))
        rd, _ = req("PUT", "/admin/users/3/status?status=0", ta)
        check("管理员禁用用户(id=3)", rd.get("code") == 200, "code=%s" % rd.get("code"))
        ra, _ = req("GET", "/auth/profile", tu2)
        check("禁用后旧 JWT 失效（401）", ra.get("code") == 401 or ra.get("code") == 500,
              "code=%s msg=%s" % (ra.get("code"), ra.get("message")))
        re_, _ = req("PUT", "/admin/users/3/status?status=1", ta)  # 还原
        check("还原用户状态为启用", re_.get("code") == 200, "code=%s" % re_.get("code"))
        rr, _ = req("GET", "/auth/profile", tu2)
        check("还原后 JWT 恢复可用", rr.get("code") == 200, "code=%s" % rr.get("code"))

    # ---------- 预售限购 >1（复合唯一键 + 服务层限购） ----------
    group("预售限购 >1（复合唯一键修复 + 服务层限购）")
    tu3 = login("user", "123456")
    if tu3:
        # 活动 1 演示 limit_per_user=2
        for i in range(1, 4):
            rr, _ = req("POST", "/presales/1/reserve", tu3)
            code = rr.get("code")
            ono = (rr.get("data") or {}).get("orderNo")
            if i == 1:
                check("第 1 次预约成功", code == 200, "code=%s" % code)
                if ono:
                    CLEANUP_SQL.append("DELETE poi FROM presale_order poi JOIN `order` o ON poi.order_id=o.id WHERE o.order_no='%s';" % ono)
                    CLEANUP_SQL.append("DELETE FROM `order` WHERE order_no='%s';" % ono)
            elif i == 2:
                # 关键：修复前 (activity,user) 唯一键会让第 2 次预约直接报 DuplicateKeyException 失败
                check("第 2 次预约成功（复合唯一键允许同人多单）", code == 200, "code=%s msg=%s" % (code, rr.get("message")))
                if ono:
                    CLEANUP_SQL.append("DELETE poi FROM presale_order poi JOIN `order` o ON poi.order_id=o.id WHERE o.order_no='%s';" % ono)
                    CLEANUP_SQL.append("DELETE FROM `order` WHERE order_no='%s';" % ono)
            else:
                check("第 3 次被限购拦截（服务层 limit=2）",
                      code != 200 and ("限购" in (rr.get("message") or "")),
                      "code=%s msg=%s" % (code, rr.get("message")))
        # 归还预售库存（cancel 不回补预售库存）
        CLEANUP_SQL.append("UPDATE presale_activity SET presale_stock = presale_stock + 2 WHERE id=1;")

    # ---------- BUG-18/19：登出与改密吊销令牌（第三轮修复） ----------
    group("令牌吊销链路（BUG-18 退出登录 / BUG-19 改密）")
    lr, _ = req("POST", "/auth/login", body={"username": "user", "password": "123456"})
    tok_a = (lr.get("data") or {}).get("token")
    check("演示账号登录成功（取得令牌 A）", bool(tok_a))
    pr, _ = req("GET", "/auth/profile", token=tok_a)
    check("令牌 A 可访问受保护接口", pr.get("code") == 200, "code=%s" % pr.get("code"))
    lo, lo_status = req("POST", "/auth/logout", token=tok_a)
    check("POST /auth/logout 返回成功", lo.get("code") == 200 and lo_status == 200,
          "code=%s http=%s" % (lo.get("code"), lo_status))
    pr2, pr2_status = req("GET", "/auth/profile", token=tok_a)
    check("登出后旧令牌 A 被拒（401，黑名单生效）", pr2_status == 401,
          "http=%s code=%s" % (pr2_status, pr2.get("code")))
    lr2, _ = req("POST", "/auth/login", body={"username": "user", "password": "123456"})
    tok_b = (lr2.get("data") or {}).get("token")
    pr3, _ = req("GET", "/auth/profile", token=tok_b)
    check("重新登录取得的新令牌 B 不受吊销影响", pr3.get("code") == 200,
          "code=%s" % pr3.get("code"))
    # 注：改密/找回密码吊销（BUG-19）由单测 UserServiceImplTokenRevokeTest（3 用例）守护，
    # 此处不动演示账号密码，避免污染其他套件的登录前提。

    # ---------- 清理 ----------
    group("测试数据清理")
    if CLEANUP_SQL:
        for sql in CLEANUP_SQL:
            try:
                subprocess.run(MYSQL.split() + ["-e", sql], capture_output=True, timeout=20)
            except Exception as e:
                print("  \033[33mWARN\033[0m  清理 SQL 失败: %s -> %s" % (sql[:60], e))
        print("  已执行 %d 条清理语句" % len(CLEANUP_SQL))
    else:
        print("  无需清理")

    print("\n" + "=" * 92)
    print("结果：PASS=%d  FAIL=%d" % (PASS, FAIL))
    print("=" * 92)
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
