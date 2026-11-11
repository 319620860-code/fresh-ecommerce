#!/usr/bin/env python3
"""组合链路红队探针（隔离实例）：
S1 折扣单「部分退款 → 全额退款」的绿积分回收与退款合计
S2 盲盒「购买→支付→部分退款→全额退款」的份数回补与重复回补
S3 邀请 + 新人券叠加套利（每假号可获价值）
S4 扫码/对比枚举成本（连续请求的配额与限流）
只取证打印 EVIDENCE，修复后重跑对比。

运行：BASE=http://127.0.0.1:8091 python tests/redteam_combo_probe.py
"""
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081").rstrip("/")
API = BASE + "/api"
EVIDENCE = []


def call(method, path, body=None, token=None):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"code": e.code, "message": raw[:120]}


def login(username, password="123456"):
    st, d = call("POST", "/auth/login", {"username": username, "password": password})
    return (d.get("data") or {}).get("token")


def ev(tag, text):
    print(f"[EVIDENCE] {tag}: {text}")
    EVIDENCE.append(f"{tag}: {text}")


def clean_pending(token):
    st, d = call("GET", "/orders?status=CREATED&size=50", None, token)
    for o in (d.get("data") or {}).get("records") or (d.get("data") or {}).get("list") or []:
        call("POST", f"/orders/{o['orderNo']}/cancel?reason=" + urllib.parse.quote("probe"), None, token)


def pick_product(token, min_stock=10):
    st, d = call("GET", "/merchant/products?page=1&size=100", None, token)
    pd = d.get("data") or {}
    products = pd.get("records") or pd.get("list") or []
    st, d = call("GET", "/presales")
    presale = {p.get("productId") for p in (d.get("data") or [])}
    for p in products:
        if p.get("id") not in presale and (p.get("stock") or 0) >= min_stock and float(p.get("price") or 0) >= 5:
            return p
    return None


def get_default_addr(token):
    st, d = call("GET", "/addresses", None, token)
    arr = d.get("data") or []
    return next((a for a in arr if a.get("isDefault") == 1), arr[0] if arr else None)


def pay_order(token, order):
    st, p = call("POST", "/payments/create", {"orderId": order["id"]}, token)
    pay = p.get("data") or {}
    if pay.get("payNo"):
        call("POST", f"/payments/{pay['payNo']}/confirm", {}, token)
    return pay.get("payNo")


def main():
    print(f"== target {BASE}")
    user = login("user")
    shop = login("shop")
    if not user or not shop:
        print("login failed")
        return

    # ---------- S1 折扣单：部分退款 → 全额退款 ----------
    clean_pending(user)
    target = pick_product(shop, 10)
    if target:
        pid = target["id"]
        call("POST", f"/merchant/pricing/revert?productId={pid}", None, shop)
        call("POST", f"/merchant/pricing/apply?productId={pid}&rate=0.8", None, shop)
        addr = get_default_addr(user)
        st, od = call("POST", "/orders", {"addressId": addr["id"], "productId": pid, "quantity": 3}, user)
        order = od.get("data") or {}
        if od.get("code") == 200:
            st, gpre = call("GET", "/member/green", None, user)
            green_before_pay = int(((gpre.get("data") or {}).get("totals") or {}).get("points") or 0)
            pay_order(user, order)
            st, od2 = call("GET", f"/orders/{order['orderNo']}", None, user)
            o2 = od2.get("data") or {}
            items = o2.get("items") or []
            pay_amount = float(o2.get("payAmount") or 0)
            st, g0 = call("GET", "/member/green", None, user)
            base_green = int(((g0.get("data") or {}).get("totals") or {}).get("points") or 0)
            # 部分退 1 件
            line = items[0] if items else None
            if line:
                st, p1 = call("POST", f"/orders/{order['orderNo']}/refund/apply",
                              {"reason": "probe S1 部分", "lines": [{"orderItemId": line["id"], "quantity": 1}]}, user)
                st, a1 = call("POST", f"/merchant/orders/{order['orderNo']}/refund/audit",
                              {"approve": True, "remark": "probe S1"}, shop)
                # 再全额退剩余
                st, p2 = call("POST", f"/orders/{order['orderNo']}/refund/apply", {"reason": "probe S1 剩余全额"}, user)
                st, a2 = call("POST", f"/merchant/orders/{order['orderNo']}/refund/audit",
                              {"approve": True, "remark": "probe S1 full"}, shop)
                st, od3 = call("GET", f"/orders/{order['orderNo']}", None, user)
                o3 = od3.get("data") or {}
                total_refund = float(o3.get("refundAmount") or 0) + float(o3.get("partialRefundAmount") or 0)
                st, g1 = call("GET", "/member/green", None, user)
                after_green = int(((g1.get("data") or {}).get("totals") or {}).get("points") or 0)
                ev("S1", f"部分+全额退款：订单状态 {o3.get('status')}/{o3.get('refundStatus')}，"
                         f"退款合计 {total_refund:.2f} vs 实付 {pay_amount:.2f}；"
                         f"绿积分（支付前基线）{green_before_pay} -> （全额退后）{after_green}")
                if total_refund > pay_amount + 0.02:
                    ev("S1", "确认缺陷：退款合计超过实付（组合链路超退）")
                elif after_green == green_before_pay:
                    ev("S1", "防护确认：退款合计不超实付，绿积分已随全额退款回收")
        call("POST", f"/merchant/pricing/revert?productId={pid}", None, shop)

    # ---------- S2 盲盒：购买→支付→部分退→全额退 ----------
    time.sleep(11)  # 跳过「10 秒 1 单」下单频控
    clean_pending(user)
    st, mp = call("GET", "/merchant/products?page=1&size=100", None, shop)
    mpd = mp.get("data") or {}
    mps = mpd.get("records") or mpd.get("list") or []
    st, ps2 = call("GET", "/presales")
    presale2 = {x.get("productId") for x in (ps2.get("data") or [])}
    elig = [p for p in mps if p.get("id") not in presale2 and (p.get("stock") or 0) >= 6]
    if len(elig) >= 3:
        picked = elig[:3]
        unit = sum(float(p.get("price") or 5) for p in picked)
        items = [{"productId": p["id"], "quantity": 1} for p in picked]
        st, cb = call("POST", "/merchant/blind-boxes", {
            "title": f"PROBE 组合盒 {int(time.time())}", "price": round(unit * 0.6, 2),
            "stock": 1, "items": items
        }, shop)
        box = cb.get("data") or {}
        if cb.get("code") != 200:
            ev("S2", f"盲盒创建被拒：{cb.get('message')}")
        if box.get("id"):
            addr = get_default_addr(user)
            st, ob = call("POST", f"/blind-boxes/{box['id']}/order", {"addressId": addr["id"]}, user)
            ono = (ob.get("data") or {}).get("orderNo")
            if ono:
                st, od = call("GET", f"/orders/{ono}", None, user)
                order = od.get("data") or {}
                pay_order(user, order)
                st, s1 = call("GET", f"/blind-boxes/{box['id']}")
                stock_after_buy = (s1.get("data") or {}).get("stock")
                lines = order.get("items") or []
                if lines:
                    st, rp = call("POST", f"/orders/{ono}/refund/apply",
                                  {"reason": "probe S2 部分", "lines": [{"orderItemId": lines[0]["id"], "quantity": 1}]}, user)
                    call("POST", f"/merchant/orders/{ono}/refund/audit", {"approve": True, "remark": "probe S2"}, shop)
                st, s2 = call("GET", f"/blind-boxes/{box['id']}")
                stock_mid = (s2.get("data") or {}).get("stock", "已下架")
                st, rp2 = call("POST", f"/orders/{ono}/refund/apply", {"reason": "probe S2 剩余全额"}, user)
                call("POST", f"/merchant/orders/{ono}/refund/audit", {"approve": True, "remark": "probe S2 full"}, shop)
                st, s3 = call("GET", f"/blind-boxes/{box['id']}")
                stock_final = (s3.get("data") or {}).get("stock", "已下架")
                st, st_cancel = call("POST", f"/orders/{ono}/cancel?reason=probe", None, user)
                ev("S2", f"盲盒组合退款：购买后份数 {stock_after_buy}，部分退后 {stock_mid}，"
                         f"全额退后 {stock_final}（应恰好回到 1，不得 2）；再次取消返回 {st_cancel.get('code')}/{st_cancel.get('message')}")
                if isinstance(stock_final, (int, float)) and stock_final > 1:
                    ev("S2", "确认缺陷：全额退款后盲盒份数被重复回补")
                elif stock_final == 1:
                    ev("S2", "防护确认：部分退款不回补、全额退款恰好回补 1 份")
            call("PUT", f"/merchant/blind-boxes/{box['id']}/status?status=0", None, shop)

    # ---------- S3 邀请 + 新人券叠加套利 ----------
    inviter_name = f"ci{int(time.time())%1000000}"
    call("POST", "/auth/register", {"username": inviter_name, "password": "test123456"})
    it = login(inviter_name, "test123456")
    st, inv = call("GET", "/invite/my", None, it)
    code = (inv.get("data") or {}).get("code")
    fake = f"cf{int(time.time()*10)%10000000}"
    call("POST", "/auth/register", {"username": fake, "password": "test123456", "inviteCode": code})
    ft = login(fake, "test123456")
    st, mi = call("GET", "/member/info", None, ft)
    pts_at_register = int((mi.get("data") or {}).get("points") or 0)
    st, cl = call("GET", "/coupons/claimable", None, ft)
    claimable = [c.get("templateCode") or c.get("name") for c in (cl.get("data") or [])]
    new_coupon = next((c for c in (cl.get("data") or []) if "新人" in str(c.get("name"))), None)
    claimed = False
    if new_coupon:
        st, cc = call("POST", "/coupons/claim", {"templateId": new_coupon.get("id")}, ft)
        claimed = cc.get("code") == 200
    ev("S3", f"假号注册阶段：积分 {pts_at_register}（首单后到账策略下应为 0）；新人券可领 {claimed}")
    st, ad = call("POST", "/addresses", {"receiver": "probe", "phone": "13800002222", "province": "四川省",
                                         "city": "成都市", "district": "武侯区", "detail": "probe 路 1 号", "isDefault": 1}, ft)
    st, adl = call("GET", "/addresses", None, ft)
    mine = adl.get("data") or []
    addr_id = (mine[0] or {}).get("id") if mine else None
    st, pl = call("GET", "/products?size=60")
    pd = pl.get("data") or {}
    st2, ps = call("GET", "/presales")
    presale_ids = {x.get("productId") for x in (ps.get("data") or [])}
    pick = next((p for p in (pd.get("records") or pd.get("list") or [])
                 if p.get("id") not in presale_ids and (p.get("stock") or 0) >= 1 and float(p.get("price") or 0) > 0), None)
    pts_after_pay = pts_at_register
    if addr_id and pick:
        st, od = call("POST", "/orders", {"addressId": addr_id, "productId": pick["id"], "quantity": 1}, ft)
        order = od.get("data") or {}
        if order:
            pay_order(ft, order)
            st, mi2 = call("GET", "/member/info", None, ft)
            pts_after_pay = int((mi2.get("data") or {}).get("points") or 0)
    st, iv2 = call("GET", "/invite/my", None, it)
    ev("S3", f"假号首单后：受邀人积分 {pts_at_register} -> {pts_after_pay}；邀请人数据 {iv2.get('data')}")
    if pts_at_register == 0 and pts_after_pay >= 50:
        ev("S3", "防护确认：邀请奖励改为首单支付后发放（注册刷分被阻断）")
    elif pts_at_register > 0:
        ev("S3", "确认缺陷：注册即发邀请奖励（可批量注册刷分）")
    ev("S3", f"残余套利面：单假号仍可领新人券 ¥{new_coupon.get('amount') if new_coupon else 0:.0f}（新人券未绑首单/设备）")

    # ---------- S4 枚举成本（连续 60 次扫码/对比） ----------
    errs = 0
    t0 = time.time()
    for i in range(30):
        st, d = call("GET", f"/products/scan?code=69{i:08d}0")
        if d.get("message") not in ("条码无效，请扫描商品包装上的条码", "未找到该商品，可能不在本店销售"):
            errs += 1
        st, d = call("GET", f"/products/compare?ids={1+i%10},{2+i%10}")
        if d.get("code") not in (200, 500):
            errs += 1
    elapsed = time.time() - t0
    ev("S4", f"60 次扫码/对比耗时 {elapsed:.2f}s，非预期响应 {errs} 个（无 429/限流迹象则枚举成本 ≈ {(elapsed/60)*1000:.0f}ms/次）")

    print("\n== EVIDENCE 汇总 ==")
    for e in EVIDENCE:
        print(e)


if __name__ == "__main__":
    main()
