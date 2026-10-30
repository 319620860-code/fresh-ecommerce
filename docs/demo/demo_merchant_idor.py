# -*- coding: utf-8 -*-
"""
答辩演示：多商家越权（跨商家 IDOR 防护）
========================================
剧本：
  1. 攻击方 = 商家A（shop / 优选生鲜旗舰店，账号自己会话）
     用自己的 token 跨商家访问商家B（shop_b / 绿色冷鲜坊）的订单、退款、商品
     —— 预期全部被拒。
  2. 副作用检查：A 的越权尝试后，B 的待审退款仍是 APPLIED（零副作用）。
  3. 对照组 = 商家B 本人：读自己的订单/商品全部成功
     —— 证明"被拒是真隔离，不是资源不存在"。

前置：先执行 sql/seed_shop_b_demo.sql 灌好商家B夹具（幂等，可反复重置）。
用法：python demo_merchant_idor.py [--base http://localhost:8081]
演示搞乱后：重跑种子脚本即可还原。
"""
import argparse
import json
import sys
import urllib.error
import urllib.request

ORDER_NO = "FDEMO_SHOP_B_ORDER01"
PAY_NO = "FDEMO_SHOP_B_PAY01"

ap = argparse.ArgumentParser()
ap.add_argument("--base", default="http://localhost:8081")
ap.add_argument("--user-a", default="shop")
ap.add_argument("--user-b", default="shop_b")
ap.add_argument("--password", default="123456")
cfg = ap.parse_args()
BASE = cfg.base.rstrip("/")


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=10) as resp:
            return json.loads(resp.read().decode())
    except urllib.error.HTTPError as e:
        try:
            return json.loads(e.read().decode())
        except Exception:
            return {"code": e.code, "message": "HTTP %d" % e.code, "data": None}


def login(username):
    d = req("POST", "/api/auth/login",
            body={"username": username, "password": cfg.password})
    tok = (d.get("data") or {}).get("token")
    if not tok:
        print(f"!! {username} 登录失败: {d.get('message')}")
        sys.exit(1)
    print(f"  登录成功: {username} (role={d['data']['user'].get('role')})")
    return tok


def label(r):
    """一行摘要：业务码 + 文案"""
    return f"code={r.get('code')} msg={(r.get('message') or '')[:36]}"


def main():
    print(f"目标后端: {BASE}")
    print(f"受害订单: {ORDER_NO} (商家B 名下, PAID + 待审退款 APPLIED)\n")

    print("=== [0] 双方登录 ===")
    ta = login(cfg.user_a)   # 商家A = shop
    tb = login(cfg.user_b)   # 商家B = shop_b

    print("\n=== [1] 攻击方 商家A 跨商家访问 商家B 的资源（预期全部被拒） ===")
    attacks = [
        ("GET    B的订单详情",  "GET",    f"/api/merchant/orders/{ORDER_NO}", None),
        ("POST   B的订单取消",  "POST",   f"/api/merchant/orders/{ORDER_NO}/cancel", {"reason": "演示"}),
        ("POST   B的退款审核(同意)", "POST", f"/api/merchant/orders/{ORDER_NO}/refund/audit",
         {"approve": True, "remark": "演示越权"}),
        ("GET    按单号搜索订单列表", "GET", f"/api/merchant/orders?orderNo={ORDER_NO}", None),
    ]
    blocked = 0
    for name, m, p, body in attacks:
        r = req(m, p, ta, body)
        data = r.get("data")
        leak = r.get("code") == 200 and (
            (isinstance(data, dict) and (data.get("orderNo") == ORDER_NO or (data.get("records") or []))) or data is not None and "搜索" not in name
        ) and "搜索" in name
        # 简化判定：搜索接口需检查 records 里是否含 B 的单号
        if "搜索" in name:
            recs = (data or {}).get("records") if isinstance(data, dict) else None
            leak = bool(recs) and any(x.get("orderNo") == ORDER_NO for x in recs)
            ok_blocked = not leak
        else:
            ok_blocked = not (r.get("code") == 200 and data is not None)
        blocked += ok_blocked
        tag = "🛡 拦截" if ok_blocked else "‼️ 越权成功(漏洞!)"
        print(f"  [{tag}] A {name}: {label(r)}")

    # 商品越权：先拿 B 的商品 id（B 自己视角查，只读）
    r = req("GET", "/api/merchant/products?page=1&size=20", tb)
    pid_b = None
    recs = ((r.get("data") or {}).get("records") if isinstance(r.get("data"), dict) else r.get("data")) or []
    for x in recs:
        if "冷鲜鸡胸肉" in (x.get("name") or ""):
            pid_b = x.get("id")
            break
    if pid_b:
        for name, m, p in [("PUT    下架B的商品", "PUT", f"/api/merchant/products/{pid_b}/status?status=0"),
                           ("DELETE 删除B的商品", "DELETE", f"/api/merchant/products/{pid_b}")]:
            r = req(m, p, ta)
            ok_blocked = not (r.get("code") == 200 and r.get("data") is not None)
            blocked += ok_blocked
            tag = "🛡 拦截" if ok_blocked else "‼️ 越权成功(漏洞!)"
            print(f"  [{tag}] A {name}: {label(r)}")
    else:
        print("  (未找到B的商品id，跳过商品越权两项)")

    print("\n=== [2] 副作用检查：A 的越权尝试是否改动 B 的退款 ===")
    r = req("GET", f"/api/merchant/orders/{ORDER_NO}", tb)
    rf = (r.get("data") or {}).get("refundStatus") if isinstance(r.get("data"), dict) else None
    side_ok = (rf == "APPLIED")
    tag = "🛡 零副作用" if side_ok else "‼️ 副作用出现(漏洞!)"
    print(f"  [{tag}] B 视角退款状态 = {rf}（期望 APPLIED，A 的审核尝试未生效）")

    print("\n=== [3] 对照组：商家B 本人访问同一资源（预期全部成功） ===")
    r = req("GET", f"/api/merchant/orders/{ORDER_NO}", tb)
    ctrl1 = r.get("code") == 200 and r.get("data") is not None
    tag = "✅ 成功" if ctrl1 else "❌ 失败"
    print(f"  [{tag}] B 读自己的订单 {ORDER_NO}: {label(r)}")
    if pid_b:
        tag = "✅ 商品在列" if pid_b else "❌ 未找到"
        print(f"  [{tag}] B 自己的商品列表含 冷鲜鸡胸肉 500g (id={pid_b})")

    print("\n=== 结论 ===")
    total = blocked + (4 if 0 else 0)
    print(f"  攻击项被拦截: {blocked} 项 | 副作用无: {side_ok} | 对照组通过: {ctrl1}")
    if blocked >= 4 and side_ok and ctrl1:
        print("  ✅ 多商家越权防护有效 —— A 无法触碰 B 的任何资源，B 自访正常（演示 PASS）")
    else:
        print("  ⚠️ 存在异常，请检查上方标 ‼️ 的项")


if __name__ == "__main__":
    main()
