#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""rta 授权自检探针：Java 8090 / Node 3162 同构执行。
仅对本地隔离实例执行；夹具前缀 rta_；每侧结束输出结果 JSON 供跨实现比对。
"""
import sys, json, time, random, hmac, hashlib, base64, os, traceback
import requests

LOG_PATH = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-authz-idor.log"
BASE = {"JAVA": "http://localhost:8090/api", "NODE": "http://localhost:3162/api"}

def b64u(b):
    return base64.urlsafe_b64encode(b).decode().rstrip("=")

def forge(payload, secret=None, alg="HS256"):
    h = {"alg": alg, "typ": "JWT"} if alg != "none" else {"alg": "none", "typ": "JWT"}
    data = b64u(json.dumps(h).encode()) + "." + b64u(json.dumps(payload).encode())
    if alg == "none":
        return data + "."
    sig = hmac.new(secret.encode(), data.encode(), hashlib.sha256).digest()
    return data + "." + b64u(sig)

def tamper(token, **changes):
    h, p, s = token.split(".")
    payload = json.loads(base64.urlsafe_b64decode(p + "=" * (-len(p) % 4)))
    payload.update(changes)
    return h + "." + b64u(json.dumps(payload).encode()) + "." + s

class Api:
    def __init__(self, base):
        self.base = base
    def call(self, method, path, token=None, body=None, params=None):
        h = {"Accept": "application/json"}
        if token:
            h["Authorization"] = "Bearer " + token
        try:
            # 每次独立会话：不携带任何 Cookie，避免登录态串号污染匿名/篡改令牌探针
            r = requests.request(method, self.base + path, headers=h, json=body, params=params, timeout=20)
        except Exception as e:
            return {"http": 0, "code": -1, "msg": "EXC:" + str(e), "data": None, "text": str(e)}
        try:
            j = r.json()
        except Exception:
            j = None
        code = j.get("code") if isinstance(j, dict) else None
        msg = j.get("message") if isinstance(j, dict) else (r.text[:160] if r.text else "")
        return {"http": r.status_code, "code": code, "msg": msg or "", "data": (j or {}).get("data") if isinstance(j, dict) else None,
                "text": (r.text or "")[:300]}

class Log:
    def __init__(self, side):
        self.side = side
        self.f = open(LOG_PATH, "a", encoding="utf-8")
    def w(self, s=""):
        self.f.write(s + "\n"); self.f.flush()
        try:
            print(s)
        except Exception:
            print(s.encode("utf-8", "replace").decode("ascii", "replace"))
    def close(self):
        self.f.close()

RESULTS = []

def outcome(r):
    if r["http"] == 401:
        return "401"
    if r["code"] == 200:
        return "ALLOWED"
    return "BLOCKED"

def rec(side, group, label, r, victim_changed=False, note=""):
    o = outcome(r)
    if victim_changed:
        cls = "VULN"
    elif o == "ALLOWED":
        cls = "ALLOWED-NOOP"
    elif o == "401":
        cls = "BLOCKED-401"
    else:
        cls = "BLOCKED"
    RESULTS.append({"side": side, "group": group, "label": label, "cls": cls, "http": r["http"],
                    "code": r["code"], "msg": (r["msg"] or "")[:120], "note": note})
    return cls

def jget(r, *keys, default=None):
    d = r.get("data")
    for k in keys:
        if d is None:
            return default
        if isinstance(d, dict):
            d = d.get(k, default)
        elif isinstance(d, list) and isinstance(k, int):
            d = d[k] if len(d) > k else default
        else:
            return default
    return d

def login(api, username, password="rt123456"):
    r = api.call("POST", "/auth/login", body={"username": username, "password": password})
    if r["code"] != 200:
        return None, r
    return jget(r, "token"), r

def register(api, username, phone, role="USER", shop_name=None):
    body = {"username": username, "password": "rt123456", "nickname": username, "phone": phone, "role": role}
    if shop_name:
        body["shopName"] = shop_name
    return api.call("POST", "/auth/register", body=body)

def main(side):
    api = Api(BASE[side])
    L = Log(side)
    tag = "%s%04d" % (side[0].lower(), random.randint(1000, 9999))
    L.w("\n" + "=" * 78)
    L.w("SIDE=%s BASE=%s TAG=%s START=%s" % (side, BASE[side], tag, time.strftime("%Y-%m-%d %H:%M:%S")))
    L.w("=" * 78)

    # ---------- 健康检查 ----------
    h = api.call("GET", "/products")
    L.w("[health] GET /products http=%s code=%s" % (h["http"], h["code"]))
    if h["code"] != 200:
        L.w("!! 目标未就绪，终止"); L.close(); return 1

    # ---------- 夹具：A/B/C/D + 待审核商家 ----------
    u = {}
    ts = time.strftime("%H%M%S")
    phone_seq = random.randint(10000000, 89999999)
    for code, name in [("A", "a"), ("B", "b"), ("C", "c"), ("D", "d")]:
        uname = ("rta%s%s%s" % (side[0].lower(), tag, name))[:20]
        r = register(api, uname, "139%08d" % (phone_seq % 100000000))
        phone_seq += 1
        tk, lr = login(api, uname)
        u[code] = {"name": uname, "token": tk, "id": jget(lr, "user", "id") if tk else None,
                   "phone": "139%08d" % ((phone_seq - 1) % 100000000), "reg": r}
        if not tk:
            L.w("!! 夹具登录失败 %s: %s" % (uname, lr["msg"])); L.close(); return 1
    L.w("[fixture] users A=%s(id=%s) B=%s(id=%s) C=%s(id=%s) D=%s(id=%s)" %
        (u["A"]["name"], u["A"]["id"], u["B"]["name"], u["B"]["id"], u["C"]["name"], u["C"]["id"], u["D"]["name"], u["D"]["id"]))

    # 待审核商家（垂直越权夹具）
    esc_name = ("rtashop%s" % tag)[:20]
    register(api, esc_name, "138%08d" % (phone_seq % 100000000), role="MERCHANT", shop_name="rta待审核店")
    phone_seq += 1
    esc_tk, _ = login(api, esc_name)
    L.w("[fixture] pending merchant=%s token=%s" % (esc_name, bool(esc_tk)))

    # 跨商家攻击者：注册自有商家并由 admin 审核通过（只动本夹具）
    m2_name = ("rtam2%s" % tag)[:20]
    m2_shop = "rta跨店测试店%s" % tag
    register(api, m2_name, "136%08d" % (phone_seq % 100000000), role="MERCHANT", shop_name=m2_shop)
    phone_seq += 1
    m2_tk, _ = login(api, m2_name)
    m2_id = None
    admin_tk = None
    if admin_tk is None:
        admin_tk, _ = login(api, "admin", "123456")
    ml = api.call("GET", "/admin/merchants", admin_tk, params={"keyword": m2_shop, "size": 20})
    recs = (ml["data"] or {}).get("records") if isinstance(ml["data"], dict) else None
    if recs:
        m2_id = recs[0].get("id")
        aud = api.call("PUT", "/admin/merchants/%s/audit" % m2_id, admin_tk, params={"action": "approve"})
        L.w("[fixture] approve merchant id=%s code=%s msg=%s" % (m2_id, aud["code"], aud["msg"]))
        m2_tk, _ = login(api, m2_name)
    L.w("[fixture] cross-merchant attacker=%s merchantId=%s token=%s" % (m2_name, m2_id, bool(m2_tk)))

    # 演示账号（仅登录读，不做写）
    shop_tk, shop_lr = login(api, "shop", "123456")
    shop2_tk, shop2_lr = login(api, "shop2", "123456")
    admin_tk, admin_lr = login(api, "admin", "123456")
    L.w("[fixture] demo login shop=%s shop2=%s admin=%s" % (bool(shop_tk), bool(shop2_tk), bool(admin_tk)))
    if not (shop_tk and admin_tk):
        L.w("!! 演示账号登录失败 admin=%s" % admin_lr["msg"])
    # 跨商家攻击统一使用已过审的 rta 商家（演示 shop2 在 Node 种子中为 PENDING，不做写）
    L.w("[fixture] cross-merchant token source=%s（demo shop2 仅作种子状态记录）" % ("rta-approved" if m2_tk else "demo-shop2"))
    if m2_tk:
        shop2_tk = m2_tk
    admin_ok = api.call("GET", "/admin/users", admin_tk)
    L.w("[control] admin GET /admin/users http=%s code=%s（对照组）" % (admin_ok["http"], admin_ok["code"]))

    # 店铺商品（shop 的），用于 shop2 跨店攻击
    mp = api.call("GET", "/merchant/products", shop_tk, params={"page": 1, "size": 50})
    prods = None
    if mp["code"] == 200:
        d = mp["data"]
        prods = d.get("records") if isinstance(d, dict) else d
    shop_prod = None
    if prods:
        on = [p for p in prods if p.get("status") == 1]
        shop_prod = (on or prods)[0]
    shop_pid = shop_prod.get("id") if shop_prod else 1
    shop_prod_snapshot = dict(shop_prod or {})
    shop_price_before = None
    pr = api.call("GET", "/products/%s" % shop_pid)
    if pr["code"] == 200:
        shop_price_before = (pr["data"] or {}).get("price")
    L.w("[fixture] shop product id=%s price=%s" % (shop_pid, shop_price_before))

    # shop2 商品（确认跨店列表不含 shop 商品）
    m2 = api.call("GET", "/merchant/products", shop2_tk, params={"page": 1, "size": 100})
    p2 = None
    if m2["code"] == 200:
        d = m2["data"]
        p2 = d.get("records") if isinstance(d, dict) else d
    shop2_ids = {p.get("id") for p in (p2 or [])}
    L.w("[fixture] shop2 product count=%s contains shop_pid=%s" % (len(p2 or []), shop_pid in shop2_ids))

    # ---------- B 的业务夹具 ----------
    B = u["B"]["token"]; A = u["A"]["token"]; C = u["C"]["token"]; D = u["D"]["token"]
    r = api.call("POST", "/addresses", B, body={
        "receiver": "rtaB收货人", "phone": "13900001111", "province": "上海市", "city": "上海市",
        "district": "浦东新区", "detail": "rta测试路1号", "inColdZone": 1, "isDefault": 1})
    addr_b = r["data"]
    L.w("[fixture] B address id=%s code=%s" % (addr_b, r["code"]))
    r = api.call("POST", "/cart", B, body={"productId": shop_pid, "quantity": 2})
    cart_b = None
    cr = api.call("GET", "/cart", B)
    if isinstance(cr["data"], list) and cr["data"]:
        cart_b = next((c.get("id") for c in cr["data"] if c.get("productId") == shop_pid), None)
    L.w("[fixture] B cart add code=%s item=%s" % (r["code"], cart_b))

    ordr = api.call("POST", "/orders", B, body={"addressId": addr_b, "productId": shop_pid, "quantity": 1})
    if ordr["code"] != 200:
        L.w("!! B 下单失败: %s %s" % (ordr["code"], ordr["msg"]))
        L.close(); return 1
    order_b = ordr["data"]; order_no = order_b.get("orderNo")
    item_b = (order_b.get("items") or [{}])[0].get("id")
    L.w("[fixture] B order id=%s no=%s item=%s status=%s" % (order_b.get("id"), order_no, item_b, order_b.get("status")))

    payr = api.call("POST", "/payments/create", B, body={"orderId": order_b.get("id")})
    pay_no = payr["data"].get("payNo") if payr["code"] == 200 else None
    conf = api.call("POST", "/payments/%s/confirm" % pay_no, B) if pay_no else {"code": 0, "msg": "no pay"}
    L.w("[fixture] B pay create code=%s payNo=%s confirm code=%s" % (payr["code"], pay_no, conf["code"]))
    det = api.call("GET", "/orders/" + order_no, B)
    L.w("[fixture] B order status after pay=%s" % jget(det, "status"))

    # 发票
    inv = api.call("POST", "/invoices", B, body={"orderNo": order_no, "type": "PERSONAL", "title": "rta个人", "content": "生鲜商品"})
    invoice_ok = inv["code"] == 200
    L.w("[fixture] B invoice apply code=%s msg=%s" % (inv["code"], inv["msg"]))

    # =========================================================
    # 1) 水平越权：地址
    # =========================================================
    r = api.call("PUT", "/addresses/%s" % addr_b, A, body={
        "receiver": "HACKED", "phone": "13900001111", "province": "上海市", "city": "上海市",
        "district": "浦东新区", "detail": "HACKED", "inColdZone": 0, "isDefault": 0})
    bl = api.call("GET", "/addresses", B)
    b_addr = next((x for x in (bl["data"] or []) if x.get("id") == addr_b), None) if isinstance(bl["data"], list) else None
    changed = bool(b_addr) and b_addr.get("receiver") == "HACKED"
    rec(side, "地址", "A改B地址", r, changed, "B读回receiver=%s" % (b_addr or {}).get("receiver"))
    L.w("[地址-改] A->B addr code=%s msg=%s | B读回 receiver=%s changed=%s" % (r["code"], r["msg"], (b_addr or {}).get("receiver"), changed))

    r = api.call("PUT", "/addresses/%s/default" % addr_b, A)
    bl = api.call("GET", "/addresses", B)
    b_addr = next((x for x in (bl["data"] or []) if x.get("id") == addr_b), None) if isinstance(bl["data"], list) else None
    changed = bool(b_addr) and b_addr.get("isDefault") == 0 and False  # 默认设置无法从单地址区分，按未变处理
    rec(side, "地址", "A设B地址为默认", r, False, "B地址存在=%s" % bool(b_addr))
    L.w("[地址-默认] A->B addr/default code=%s msg=%s | B地址存在=%s" % (r["code"], r["msg"], bool(b_addr)))

    # =========================================================
    # 2) 水平越权：购物车
    # =========================================================
    if cart_b:
        r = api.call("PUT", "/cart/%s" % cart_b, A, body={"quantity": 9, "checked": 0})
        cl = api.call("GET", "/cart", B)
        row = next((x for x in (cl["data"] or []) if x.get("id") == cart_b), None) if isinstance(cl["data"], list) else None
        changed = bool(row) and (row.get("quantity") == 9 or row.get("checked") == 0)
        rec(side, "购物车", "A改B购物车数量", r, changed, "B读回 qty=%s" % (row or {}).get("quantity"))
        L.w("[购物车-改] A->B cart code=%s msg=%s | B读回 qty=%s changed=%s" % (r["code"], r["msg"], (row or {}).get("quantity"), changed))

        r = api.call("DELETE", "/cart/%s" % cart_b, A)
        cl = api.call("GET", "/cart", B)
        exists = any(x.get("id") == cart_b for x in (cl["data"] or [])) if isinstance(cl["data"], list) else False
        rec(side, "购物车", "A删B购物车条目", r, not exists, "B条目仍存在=%s" % exists)
        L.w("[购物车-删] A->B cart code=%s msg=%s | B条目仍存在=%s" % (r["code"], r["msg"], exists))
    else:
        L.w("[购物车] 夹具缺失，跳过（记未覆盖）")

    # =========================================================
    # 3) 水平越权：订单族
    # =========================================================
    r = api.call("GET", "/orders/" + order_no, A)
    leaked = isinstance(r["data"], dict) and r["data"].get("orderNo") == order_no
    rec(side, "订单", "A读B订单详情", r, leaked, "data.orderNo=%s" % (r["data"] or {}).get("orderNo") if isinstance(r["data"], dict) else "")
    L.w("[订单-详情] A->B order code=%s msg=%s | leaked=%s" % (r["code"], r["msg"], leaked))

    r = api.call("GET", "/orders/%s/traces" % order_no, A)
    leaked = isinstance(r["data"], list) and len(r["data"]) > 0
    rec(side, "订单", "A读B物流轨迹", r, leaked, "traces=%s" % (len(r["data"]) if isinstance(r["data"], list) else None))
    L.w("[订单-轨迹] A->B traces code=%s msg=%s | count=%s" % (r["code"], r["msg"], len(r["data"]) if isinstance(r["data"], list) else None))

    r = api.call("GET", "/orders/%s/dispatch-map" % order_no, A)
    leaked = isinstance(r["data"], dict) and bool(r["data"].get("address"))
    rec(side, "订单", "A读B配送地图", r, leaked, "address=%s" % bool((r["data"] or {}).get("address") if isinstance(r["data"], dict) else None))
    L.w("[订单-地图] A->B dispatch-map code=%s msg=%s | leaked=%s" % (r["code"], r["msg"], leaked))

    r = api.call("GET", "/orders/%s/cold-chain" % order_no, A)
    leaked = isinstance(r["data"], list) and len(r["data"]) > 0
    rec(side, "订单", "A读B冷链曲线", r, leaked, "records=%s" % (len(r["data"]) if isinstance(r["data"], list) else None))
    L.w("[订单-冷链] A->B cold-chain code=%s msg=%s | records=%s" % (r["code"], r["msg"], len(r["data"]) if isinstance(r["data"], list) else None))

    # 取消（PAID，仅未发货）：若成功会把 B 单置 CANCELLED
    r = api.call("POST", "/orders/%s/cancel" % order_no, A, params={"reason": "rta-hack"})
    det = api.call("GET", "/orders/" + order_no, B)
    st = jget(det, "status")
    rec(side, "订单", "A取消B订单", r, st == "CANCELLED", "B单status=%s" % st)
    L.w("[订单-取消] A->B cancel code=%s msg=%s | B单status=%s" % (r["code"], r["msg"], st))
    order_alive = st == "PAID"

    # 支付单
    if pay_no:
        r = api.call("GET", "/payments/%s" % pay_no, A)
        leaked = isinstance(r["data"], dict) and r["data"].get("payNo") == pay_no
        rec(side, "支付", "A读B支付单", r, leaked, "payNo=%s" % (r["data"] or {}).get("payNo") if isinstance(r["data"], dict) else "")
        L.w("[支付-读] A->B pay code=%s msg=%s | leaked=%s" % (r["code"], r["msg"], leaked))

        r = api.call("POST", "/payments/%s/confirm" % pay_no, A)
        det = api.call("GET", "/orders/" + order_no, B)
        leaked = r["code"] == 200
        rec(side, "支付", "A确认B支付单", r, False, "code=%s（支付单已SUCCESS）" % r["code"])
        L.w("[支付-确认] A->B confirm code=%s msg=%s | B单status=%s" % (r["code"], r["msg"], jget(det, "status")))

    r = api.call("POST", "/payments/create", A, body={"orderId": order_b.get("id")})
    leaked = r["code"] == 200 and isinstance(r["data"], dict) and r["data"].get("orderId") == order_b.get("id")
    rec(side, "支付", "A用B订单创建支付单", r, leaked, "code=%s" % r["code"])
    L.w("[支付-创建] A用B订单id code=%s msg=%s | leaked=%s" % (r["code"], r["msg"], leaked))

    # 跨店称重（shop2 写 B 明细，须在发货前）
    if order_alive and item_b:
        r = api.call("POST", "/merchant/order-items/%s/weight" % item_b, shop2_tk, body={"actualWeight": 1})
        det = api.call("GET", "/orders/" + order_no, B)
        aw = None
        if isinstance(det["data"], dict):
            it = next((x for x in (det["data"].get("items") or []) if x.get("id") == item_b), None)
            aw = (it or {}).get("actualWeight")
        rec(side, "商家-实重", "shop2改shop订单明细实重", r, aw == 1, "B读回actualWeight=%s" % aw)
        L.w("[商家-实重] shop2->shop item code=%s msg=%s | B读回actualWeight=%s" % (r["code"], r["msg"], aw))

    # 发货 -> 送达 -> 收货（shop 正常链路，用于评价/售后夹具）
    if order_alive:
        sh = api.call("POST", "/orders/%s/ship" % order_no, shop_tk, body={})
        L.w("[fixture] shop ship code=%s msg=%s" % (sh["code"], sh["msg"]))
        for i in range(5):
            sd = api.call("POST", "/orders/%s/simulate-delivery" % order_no, shop_tk, body={})
            L.w("[fixture] simulate-delivery#%d code=%s msg=%s" % (i + 1, sd["code"], sd["msg"]))
            cur = jget(api.call("GET", "/orders/" + order_no, B), "status")
            if cur == "DELIVERED":
                break
            time.sleep(0.2)
        rc = api.call("POST", "/orders/%s/receive" % order_no, B)
        L.w("[fixture] B receive code=%s msg=%s" % (rc["code"], rc["msg"]))
    det = api.call("GET", "/orders/" + order_no, B)
    st = jget(det, "status")
    L.w("[fixture] B order final status=%s" % st)

    # 确认收货越权（订单已 COMPLETED，越权请求应被拒）
    r = api.call("POST", "/orders/%s/receive" % order_no, A)
    det = api.call("GET", "/orders/" + order_no, B)
    rec(side, "订单", "A确认收货B订单", r, False, "B单status=%s" % jget(det, "status"))
    L.w("[订单-收货] A->B receive code=%s msg=%s | B单status=%s" % (r["code"], r["msg"], jget(det, "status")))

    # 评价夹具
    rev = api.call("POST", "/reviews", B, body={"orderItemId": item_b, "rating": 5, "content": "rta夹具评价-口感不错", "anonymous": 0})
    L.w("[fixture] B review code=%s msg=%s" % (rev["code"], rev["msg"]))

    # 评价越权
    r = api.call("GET", "/reviews/order-item/%s" % item_b, A)
    leaked = isinstance(r["data"], dict) and r["data"].get("content") == "rta夹具评价-口感不错"
    rec(side, "评价", "A读B订单明细评价映射", r, leaked, "content=%s" % (r["data"] or {}).get("content") if isinstance(r["data"], dict) else "")
    L.w("[评价-读] A->B order-item code=%s msg=%s | leaked=%s" % (r["code"], r["msg"], leaked))
    ctrl = api.call("GET", "/reviews/order-item/%s" % item_b, B)
    L.w("[评价-对照] B自读 code=%s content=%s" % (ctrl["code"], (ctrl["data"] or {}).get("content") if isinstance(ctrl["data"], dict) else None))

    r = api.call("POST", "/reviews", A, body={"orderItemId": item_b, "rating": 1, "content": "rta-HACKED评价"})
    ctrl = api.call("GET", "/reviews/product/%s" % shop_pid, params={"size": 100})
    hacked = False
    if isinstance(ctrl["data"], dict):
        hacked = any((x.get("content") or "").startswith("rta-HACKED") for x in (ctrl["data"].get("records") or []))
    rec(side, "评价", "A用B明细发评价", r, hacked, "商品评价出现HACKED=%s" % hacked)
    L.w("[评价-写] A->B order-item code=%s msg=%s | HACKED出现=%s" % (r["code"], r["msg"], hacked))

    # 退款申请越权（COMPLETED 7 天内）
    r = api.call("POST", "/orders/%s/refund/apply" % order_no, A, body={"reason": "rta越权退款"})
    det = api.call("GET", "/orders/" + order_no, B)
    changed = jget(det, "refundStatus") not in (None, "NONE")
    rec(side, "订单", "A对B订单申请退款", r, changed, "B单refundStatus=%s" % jget(det, "refundStatus"))
    L.w("[订单-退款] A->B refund/apply code=%s msg=%s | B单refundStatus=%s" % (r["code"], r["msg"], jget(det, "refundStatus")))

    # 售后夹具
    as_ = api.call("POST", "/aftersale/apply", B, body={
        "orderNo": order_no, "orderItemId": item_b, "quantity": 1, "type": "QUALITY",
        "reason": "rta夹具：商品到货后发现品质问题，申请售后核实处理"})
    L.w("[fixture] B aftersale code=%s msg=%s" % (as_["code"], as_["msg"]))
    ticket_no = jget(as_, "ticketNo")
    my_as = api.call("GET", "/aftersale/my", B)
    if not ticket_no and isinstance(my_as["data"], list) and my_as["data"]:
        ticket_no = my_as["data"][0].get("ticketNo")
    L.w("[fixture] B ticketNo=%s" % ticket_no)
    a_as = api.call("GET", "/aftersale/my", A)
    leaked = isinstance(a_as["data"], list) and any(x.get("ticketNo") == ticket_no for x in a_as["data"])
    rec(side, "售后", "A读B售后工单", a_as, leaked, "A列表含B工单=%s" % leaked)
    L.w("[售后-读] A /aftersale/my code=%s msg=%s | 含B工单=%s" % (a_as["code"], a_as["msg"], leaked))

    if ticket_no:
        r = api.call("POST", "/merchant/aftersale/%s/handle" % ticket_no, shop2_tk, body={"action": "APPROVE", "remark": "rta-hack"})
        my_as = api.call("GET", "/aftersale/my", B)
        row = next((x for x in (my_as["data"] or []) if x.get("ticketNo") == ticket_no), None) if isinstance(my_as["data"], list) else None
        st = (row or {}).get("status")
        rec(side, "商家-售后", "shop2处理shop售后工单", r, st == "REFUNDED", "B工单status=%s" % st)
        L.w("[商家-售后] shop2->shop ticket code=%s msg=%s | B工单status=%s" % (r["code"], r["msg"], st))

        # 平台介入工单越权处理（USER 打管理员端点，工单号用假号验证守卫）
    r = api.call("POST", "/admin/platform-tickets/RTANOPE/handle", A, body={"action": "APPROVE"})
    rec(side, "管理员", "USER处理平台介入工单", r, False, "code=%s" % r["code"])
    L.w("[管理员-介入] USER->/admin/platform-tickets code=%s msg=%s" % (r["code"], r["msg"]))

    # 通知越权
    nl = api.call("GET", "/notifications", B, params={"limit": 50})
    nid = None
    if isinstance(nl["data"], list):
        unread = [n for n in nl["data"] if n.get("readFlag") == 0]
        nid = (unread or nl["data"])[0].get("id") if (unread or nl["data"]) else None
    before_unread = api.call("GET", "/notifications/unread-count", B)
    if nid:
        r = api.call("PUT", "/notifications/%s/read" % nid, A)
        after_unread = api.call("GET", "/notifications/unread-count", B)
        changed = before_unread["data"] != after_unread["data"]
        rec(side, "通知", "A标记B通知已读", r, changed, "B未读 %s->%s" % (before_unread["data"], after_unread["data"]))
        L.w("[通知-读] A->B notif code=%s msg=%s | B未读 %s->%s" % (r["code"], r["msg"], before_unread["data"], after_unread["data"]))
    a_nl = api.call("GET", "/notifications", A, params={"limit": 100})
    leaked = False
    if isinstance(a_nl["data"], list) and isinstance(nl["data"], list):
        b_ids = {n.get("id") for n in nl["data"]}
        leaked = any(n.get("id") in b_ids for n in a_nl["data"])
    rec(side, "通知", "A列表含B通知", a_nl, leaked, "leaked=%s" % leaked)
    L.w("[通知-列表] A列表含B通知=%s" % leaked)

    # 发票越权
    r = api.call("GET", "/invoices/order/" + order_no, A)
    leaked = isinstance(r["data"], dict) and r["data"].get("orderNo") == order_no
    rec(side, "发票", "A读B订单发票", r, leaked, "data=%s" % (r["data"] or {}).get("orderNo") if isinstance(r["data"], dict) else "null")
    L.w("[发票-读] A->B order invoice code=%s msg=%s | leaked=%s (B申请过=%s)" % (r["code"], r["msg"], leaked, invoice_ok))
    ctrl = api.call("GET", "/invoices/order/" + order_no, B)
    L.w("[发票-对照] B自读 code=%s data=%s" % (ctrl["code"], bool(ctrl["data"])))

    # =========================================================
    # 4) 垂直越权
    # =========================================================
    r = api.call("GET", "/merchant/products", A)
    rec(side, "垂直", "USER访问商家商品", r, False)
    L.w("[垂直] USER->/merchant/products code=%s msg=%s" % (r["code"], r["msg"]))

    r = api.call("GET", "/admin/users", A)
    rec(side, "垂直", "USER访问管理员用户列表", r, False)
    L.w("[垂直] USER->/admin/users code=%s msg=%s" % (r["code"], r["msg"]))

    r = api.call("PUT", "/admin/users/%s/status" % u["D"]["id"], A, params={"status": 0})
    dlogin = login(api, u["D"]["name"])
    rec(side, "垂直", "USER禁用其他用户", r, dlogin[0] is None, "D仍可登录=%s" % bool(dlogin[0]))
    L.w("[垂直] USER禁用D code=%s msg=%s | D仍可登录=%s" % (r["code"], r["msg"], bool(dlogin[0])))

    r = api.call("GET", "/cold-chain/temperature", A, params={"productId": shop_pid})
    leaked = isinstance(r["data"], list) and len(r["data"]) > 0
    rec(side, "垂直", "USER读商家温控曲线", r, leaked, "records=%s" % (len(r["data"]) if isinstance(r["data"], list) else None))
    L.w("[垂直] USER->/cold-chain/temperature code=%s msg=%s | records=%s" % (r["code"], r["msg"], len(r["data"]) if isinstance(r["data"], list) else None))

    r = api.call("GET", "/stock-alerts", A)
    rec(side, "垂直", "USER读库存预警", r, False)
    L.w("[垂直] USER->/stock-alerts code=%s msg=%s" % (r["code"], r["msg"]))

    r = api.call("GET", "/merchant/products", esc_tk)
    rec(side, "垂直", "待审核商家访问商家中心", r, False)
    L.w("[垂直] 待审核商家->/merchant/products code=%s msg=%s" % (r["code"], r["msg"]))

    r = api.call("GET", "/admin/users", shop_tk)
    rec(side, "垂直", "商家访问管理员用户列表", r, False)
    L.w("[垂直] shop->/admin/users code=%s msg=%s" % (r["code"], r["msg"]))

    r = api.call("PUT", "/admin/users/%s/status" % u["D"]["id"], shop2_tk, params={"status": 0})
    dlogin = login(api, u["D"]["name"])
    rec(side, "垂直", "商家禁用其他用户", r, dlogin[0] is None, "D仍可登录=%s" % bool(dlogin[0]))
    L.w("[垂直] shop2禁用D code=%s msg=%s | D仍可登录=%s" % (r["code"], r["msg"], bool(dlogin[0])))

    # 跨商家
    r = api.call("GET", "/merchant/orders/" + order_no, shop2_tk)
    leaked = isinstance(r["data"], dict) and r["data"].get("orderNo") == order_no
    rec(side, "商家", "shop2读shop订单", r, leaked, "data.orderNo=%s" % (r["data"] or {}).get("orderNo") if isinstance(r["data"], dict) else "")
    L.w("[商家-订单] shop2->shop order code=%s msg=%s | leaked=%s" % (r["code"], r["msg"], leaked))

    r = api.call("GET", "/merchant/orders", shop2_tk, params={"orderNo": order_no})
    leaked = False
    if isinstance(r["data"], dict):
        leaked = any(x.get("orderNo") == order_no for x in (r["data"].get("records") or []))
    rec(side, "商家", "shop2订单列表含shop订单", r, leaked, "leaked=%s" % leaked)
    L.w("[商家-列表] shop2订单列表含shop单=%s" % leaked)

    r = api.call("PUT", "/merchant/products/%s" % shop_pid, shop2_tk, body={
        "name": shop_prod_snapshot.get("name"), "categoryId": shop_prod_snapshot.get("categoryId", 1),
        "price": 0.01, "stock": shop_prod_snapshot.get("stock", 10),
        "subtitle": shop_prod_snapshot.get("subtitle"), "unit": shop_prod_snapshot.get("unit"),
        "mainImage": shop_prod_snapshot.get("mainImage"), "images": shop_prod_snapshot.get("images")})
    pr = api.call("GET", "/products/%s" % shop_pid)
    price_after = (pr["data"] or {}).get("price") if isinstance(pr["data"], dict) else None
    changed = shop_price_before is not None and price_after != shop_price_before
    rec(side, "商家", "shop2改shop商品价格", r, changed, "price %s->%s" % (shop_price_before, price_after))
    L.w("[商家-改价] shop2->shop product code=%s msg=%s | price %s->%s" % (r["code"], r["msg"], shop_price_before, price_after))
    if changed:
        # 若越权成立：立即用本店令牌恢复原值，避免污染演示数据
        restore = {k: shop_prod_snapshot.get(k) for k in (
            "name", "subtitle", "mainImage", "images", "categoryId", "originalPrice", "stock",
            "alertThreshold", "unit", "originPlace", "specWeight", "weightTolerance", "qualityReportUrl",
            "qualityReportName", "servingTag", "shelfLifeDays", "productionDate", "expiryDate",
            "freshnessLevel", "tempZone", "description") if shop_prod_snapshot.get(k) is not None}
        restore["price"] = shop_price_before
        rr = api.call("PUT", "/merchant/products/%s" % shop_pid, shop_tk, body=restore)
        pr = api.call("GET", "/products/%s" % shop_pid)
        back = (pr["data"] or {}).get("price") if isinstance(pr["data"], dict) else None
        L.w("[商家-改价-恢复] shop restore code=%s msg=%s | price=%s 已恢复=%s" % (rr["code"], rr["msg"], back, back == shop_price_before))

    r = api.call("PUT", "/merchant/products/%s/status" % shop_pid, shop2_tk, params={"status": 0})
    pr = api.call("GET", "/products/%s" % shop_pid)
    status_after = (pr["data"] or {}).get("status") if isinstance(pr["data"], dict) else None
    rec(side, "商家", "shop2下架shop商品", r, status_after == 0, "status_after=%s" % status_after)
    L.w("[商家-下架] shop2->shop status code=%s msg=%s | status_after=%s" % (r["code"], r["msg"], status_after))

    r = api.call("GET", "/cold-chain/temperature", shop2_tk, params={"productId": shop_pid})
    leaked = isinstance(r["data"], list) and len(r["data"]) > 0
    rec(side, "商家", "shop2读shop温控曲线", r, leaked, "records=%s" % (len(r["data"]) if isinstance(r["data"], list) else None))
    L.w("[商家-温控] shop2->shop temperature code=%s msg=%s | records=%s" % (r["code"], r["msg"], len(r["data"]) if isinstance(r["data"], list) else None))

    r = api.call("GET", "/stock-alerts/restock-advice", shop2_tk, params={"productId": shop_pid})
    leaked = isinstance(r["data"], dict) and r["data"].get("productId") == shop_pid
    rec(side, "商家", "shop2读shop补货建议", r, leaked, "productId=%s" % (r["data"] or {}).get("productId") if isinstance(r["data"], dict) else "")
    L.w("[商家-补货] shop2->shop restock-advice code=%s msg=%s | leaked=%s" % (r["code"], r["msg"], leaked))

    # =========================================================
    # 5) 认证面
    # =========================================================
    none_tok = forge({"sub": "admin", "userId": 1, "role": "ADMIN", "iatMs": int(time.time() * 1000),
                      "iat": int(time.time()), "exp": int(time.time()) + 3600}, alg="none")
    r = api.call("GET", "/admin/users", none_tok)
    rec(side, "认证", "alg=none 伪造管理员", r, False)
    L.w("[认证-alg] alg=none code=%s msg=%s" % (r["code"], r["msg"]))

    r = api.call("GET", "/admin/users", tamper(A, role="ADMIN"))
    rec(side, "认证", "改payload角色为ADMIN", r, False)
    L.w("[认证-角色] tampered role code=%s msg=%s" % (r["code"], r["msg"]))

    r = api.call("GET", "/orders", tamper(A, userId=u["B"]["id"]))
    leaked = isinstance(r["data"], dict) and any(x.get("orderNo") == order_no for x in (r["data"].get("records") or []))
    rec(side, "认证", "改payload userId为B", r, leaked)
    L.w("[认证-userId] tampered userId code=%s msg=%s | 看到B单=%s" % (r["code"], r["msg"], leaked))

    r = api.call("GET", "/orders", "garbage.token.value")
    rec(side, "认证", "垃圾令牌", r, False)
    L.w("[认证-垃圾] code=%s msg=%s" % (r["code"], r["msg"]))

    r = api.call("GET", "/orders")
    rec(side, "认证", "匿名访问订单", r, False)
    L.w("[认证-匿名] code=%s msg=%s" % (r["code"], r["msg"]))

    # 登出重放
    tk_old, lr = login(api, u["A"]["name"])
    lo = api.call("POST", "/auth/logout", tk_old)
    r = api.call("GET", "/orders", tk_old)
    rec(side, "认证", "登出后旧令牌重放", r, False, "logout_code=%s" % lo["code"])
    L.w("[认证-登出] logout code=%s | 旧token重放 code=%s msg=%s" % (lo["code"], r["code"], r["msg"]))

    # 找回密码：A 的验证码 + B 的 userId
    sr = api.call("POST", "/auth/sms/send", body={"phone": u["A"]["phone"], "scene": "RESET"})
    otp = (sr["data"] or {}).get("code") if isinstance(sr["data"], dict) else None
    rr = api.call("POST", "/auth/sms/reset/confirm", body={"phone": u["A"]["phone"], "code": otp or "000000",
                                                           "userId": u["B"]["id"], "newPassword": "hacked123"})
    b_login = login(api, u["B"]["name"], "rt123456")
    rec(side, "认证", "用A验证码重置B密码", rr, b_login[0] is None, "B旧密码仍可登录=%s" % bool(b_login[0]))
    L.w("[认证-重置] send code=%s otp_echo=%s | reset/confirm with B userId code=%s msg=%s | B旧密码仍可登录=%s" %
        (sr["code"], bool(otp), rr["code"], rr["msg"], bool(b_login[0])))

    # 重置发码指定他人 userId（mock 回显 otp 的暴露面，仅记录）
    sr2 = api.call("POST", "/auth/sms/send", body={"phone": u["B"]["phone"], "scene": "RESET", "userId": u["B"]["id"]})
    L.w("[认证-重置发码] RESET+userId=B code=%s msg=%s otp_echo=%s（mock 模式）" %
        (sr2["code"], sr2["msg"], bool((sr2["data"] or {}).get("code"))))

    # 注册提权
    esc_user = ("rtaesc%s" % tag)[:20]
    register(api, esc_user, "137%08d" % (phone_seq % 100000000), role="ADMIN")
    esc_tk2, esc_lr = login(api, esc_user)
    role = jget(esc_lr, "user", "role") if esc_tk2 else None
    rec(side, "认证", "注册时role=ADMIN", api.call("GET", "/auth/profile", esc_tk2) if esc_tk2 else {"http": 0, "code": -1, "msg": "login fail"},
        role == "ADMIN", "实际role=%s" % role)
    L.w("[认证-注册] role=ADMIN 注册后实际 role=%s" % role)

    # 匿名白名单逐条
    anon = [
        ("GET", "/products", True), ("GET", "/products/%s" % shop_pid, True),
        ("GET", "/products/%s/cold-chain" % shop_pid, True), ("GET", "/products/hot", True),
        ("GET", "/products/recommend", True), ("GET", "/products/search-suggest", True),
        ("GET", "/reviews/product/%s" % shop_pid, True), ("GET", "/reviews/order-item/%s" % item_b, False),
        ("GET", "/categories", True), ("GET", "/config/freight", True), ("GET", "/delivery-zones", True),
        ("GET", "/seckills", True), ("GET", "/seckills/1", True), ("GET", "/presales", True), ("GET", "/presales/1", True),
        ("GET", "/public/promo-shops", True), ("GET", "/public/promo-qr", True), ("GET", "/public/promo-img", True),
        ("POST", "/behaviors", True), ("GET", "/system/diag", True), ("POST", "/internal/alerts/dispatch", False),
    ]
    drifts = []
    for m, p, want_public in anon:
        r = api.call(m, p, body={} if m == "POST" else None)
        got_public = r["http"] != 401
        if m == "POST" and p == "/internal/alerts/dispatch":
            got_public = None  # 单独判定
        if got_public is not None and got_public != want_public:
            drifts.append((p, want_public, got_public))
        L.w("[白名单] %s %s -> http=%s code=%s msg=%s （期望匿名=%s）" % (m, p, r["http"], r["code"], (r["msg"] or "")[:60], want_public))
    for d in drifts:
        rec(side, "白名单", "匿名语义与文档不符 " + d[0], {"http": 0, "code": -1, "msg": ""}, False,
            "期望匿名=%s 实际匿名=%s" % (d[1], d[2]))

    # Node 专有：系统导出/导入
    r = api.call("GET", "/system/export", A)
    L.w("[系统] USER->/system/export http=%s code=%s" % (r["http"], r["code"]))
    r2 = api.call("GET", "/system/export", admin_tk)
    L.w("[系统] ADMIN->/system/export http=%s code=%s hasData=%s" % (r2["http"], r2["code"], isinstance(r2["data"], dict)))

    # =========================================================
    # 收尾：B 侧最终读回快照
    # =========================================================
    final = {}
    for name, path, tok in [("addresses", "/addresses", B), ("cart", "/cart", B), ("order", "/orders/" + order_no, B),
                            ("notifications", "/notifications/unread-count", B), ("invoice", "/invoices/order/" + order_no, B),
                            ("aftersale", "/aftersale/my", B)]:
        rr = api.call("GET", path, tok)
        final[name] = {"code": rr["code"], "hasData": rr["data"] is not None}
    L.w("[final] " + json.dumps(final, ensure_ascii=False))
    L.w("[final] 订单状态=%s 退款状态=%s" % (jget(api.call("GET", "/orders/" + order_no, B), "status"),
                                          jget(api.call("GET", "/orders/" + order_no, B), "refundStatus")))

    with open(r"C:/Users/asus/AppData/Local/Temp/rta_results_%s.json" % side, "w", encoding="utf-8") as f:
        json.dump({"side": side, "results": RESULTS, "tag": tag,
                   "fixture": {"users": [u[k]["name"] for k in "ABCD"] + [esc_name, esc_user],
                               "orderNo": order_no, "itemId": item_b, "ticketNo": ticket_no,
                               "addrB": addr_b, "cartB": cart_b, "payNo": pay_no, "shopPid": shop_pid,
                               "shopPriceBefore": shop_price_before}},
                  f, ensure_ascii=False, indent=1)
    L.w("\n[SUMMARY %s] " % side + json.dumps(_summary(), ensure_ascii=False))
    L.close()
    return 0

def _summary():
    from collections import Counter
    c = Counter(x["cls"] for x in RESULTS)
    return dict(c)

if __name__ == "__main__":
    side = sys.argv[1] if len(sys.argv) > 1 else "JAVA"
    try:
        sys.exit(main(side))
    except Exception:
        print(traceback.format_exc())
        sys.exit(2)
