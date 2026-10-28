#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 红队第十一轮：IDOR 同类横扫（认领第三方断言 + 全量 id 资源交叉访问）。

背景：另一路扫描把「auth/profile?userId=X 仍返回 id=19」「orders?userId=20 仍返回 19 的单」
「购物车/地址/订单可跨用户读写」列为 IDOR。前两条从代码看是「服务端忽略前端 userId、
按令牌取当前用户」——这是正确行为，不是越权；后三条必须用双账号实证。

方法：每侧起 A（攻击者）、B（受害者，有地址/购物车/已支付订单/站内信）、C（受害者2，待支付订单），
用 A 的令牌逐个打 B/C 的资源 id；写操作一律回读受害者的数据面判定是否真的被改。
两侧（MySQL 真后端 :8090 / Node 镜像 :3161）跑同一套探针，标签只比语义。

隔离性：镜像 PORT 自定义 + PERSIST=0 + 临时 STATE_DIR；Java 侧用独立库 fresh_ecommerce_rt10，
夹具账号 rt11_ 前缀，收尾断言 remain=0。演示数据 state.json 全程不触碰。
"""
import atexit
import io
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

JAVA = os.environ.get("JAVA_BASE", "http://localhost:8090")
M_PORT = int(os.environ.get("M_PORT", "3161"))
WEB = os.environ.get("WEB_PREVIEW", "D:/biyesheji/fresh-ecommerce/web-preview")
DB = os.environ.get("MYSQL_DB", "fresh_ecommerce_rt10")
JWT = "rt11-isolated-mirror-secret-0123456789abcdef"
RT = "rt11\\_%"
TS = int(time.time()) % 100000
STATE_DIR = tempfile.mkdtemp(prefix="rt11_state_")
PROCS = []
ROWS = []


def cleanup():
    for p in PROCS:
        try:
            p.kill()
        except Exception:
            pass
    shutil.rmtree(STATE_DIR, ignore_errors=True)


atexit.register(cleanup)


def db(sql):
    out = subprocess.run(["mysql", "-uroot", "-N", "--default-character-set=utf8mb4", "-e", sql, DB],
                         capture_output=True, text=True, timeout=40,
                         env=dict(os.environ, MYSQL_PWD="123456"))
    return "ERR:%s" % (out.stderr or "")[:200] if out.returncode != 0 else (out.stdout or "").strip()


def q(sql):
    return db(sql).split("\n")[0].strip()


def _env(raw, status):
    try:
        j = json.loads(raw.decode("utf-8", "ignore"))
    except Exception:
        return (None, "_nonjson", None, status)
    return (j.get("code"), j.get("message"), j.get("data"), status)


def port_busy(port):
    s = socket.socket()
    s.settimeout(0.4)
    try:
        return s.connect_ex(("127.0.0.1", port)) == 0
    finally:
        s.close()


def raw_get(port, path):
    try:
        with urllib.request.urlopen("http://localhost:%d/api%s" % (port, path), timeout=10) as x:
            return _env(x.read(), x.status)
    except urllib.error.HTTPError as e:
        return _env(e.read(), e.code)
    except Exception as e:
        return (0, str(e)[:40], None, 0)


def spawn(port):
    if port_busy(port):
        raise SystemExit("端口 :%d 已被占用（遗留镜像），先停掉再跑，否则探针打到旧实例" % port)
    env = dict(os.environ, PORT=str(port), PERSIST="0", STATE_DIR=STATE_DIR, JWT_SECRET=JWT, QUIET="1")
    p = subprocess.Popen(["node", "server.js"], cwd=WEB, env=env,
                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                         text=True, encoding="utf-8", errors="replace")
    PROCS.append(p)
    deadline = time.time() + 60
    while time.time() < deadline:
        if p.poll() is not None:
            break
        _c, _m, _d, status = raw_get(port, "/system/diag")
        if status == 200 and isinstance(_d, dict) and (_d.get("uptimeSec") or 999) <= 90:
            return p
        time.sleep(0.4)
    raise RuntimeError("镜像 :%d 启动失败" % port)


class Side(object):
    def __init__(self, tag, port=None, base=None):
        self.tag = tag
        self.base = base if base else "http://localhost:%d/api" % port
        self.salt = {"JAVA": 0, "MIRROR": 31}[tag]

    def api(self, method, path, token=None, body=None):
        data = json.dumps(body).encode("utf-8") if body is not None else None
        r = urllib.request.Request(self.base + path, data=data, method=method)
        if data is not None:
            r.add_header("Content-Type", "application/json")
        if token:
            r.add_header("Authorization", "Bearer " + token)
        try:
            with urllib.request.urlopen(r, timeout=60) as x:
                return _env(x.read(), x.status)
        except urllib.error.HTTPError as e:
            return _env(e.read(), e.code)
        except Exception as e:
            return (0, str(e)[:60], None, 0)

    def login(self, u, pw="123456"):
        b = self.api("POST", "/auth/login", body={"username": u, "password": pw})
        d = b[2] if isinstance(b[2], dict) else {}
        return d.get("token")

    def mk_user(self, i):
        name = "rt11_%s%d_%d" % (self.tag.lower(), i, TS)
        phone = "13" + "%09d" % ((TS + self.salt * 10007 + i * 31337) % 10 ** 9)
        self.api("POST", "/auth/register", body={"username": name, "password": "rt123456",
                                                 "nickname": "越权探针", "phone": phone, "role": "USER"})
        tk = self.login(name, "rt123456")
        ab = self.api("POST", "/addresses", tk, body={"receiver": "受害者%s" % name[-1],
                                                      "phone": phone, "province": "四川省", "city": "成都",
                                                      "district": "武侯区",
                                                      "detail": "越权路 %d 号" % ((TS + i) % 100000),
                                                      "inColdZone": 1, "isDefault": 1})
        addr = ab[2] if isinstance(ab[2], int) else (ab[2] or {}).get("id") if isinstance(ab[2], dict) else None
        mb = self.api("GET", "/auth/profile", tk)
        uid = (mb[2] or {}).get("id") if isinstance(mb[2], dict) else None
        return {"name": name, "phone": phone, "tk": tk, "addr": addr, "uid": uid}

    def order(self, u, pid, qty, pay=True):
        b = self.api("POST", "/orders", u["tk"], body={"addressId": u["addr"], "productId": pid, "quantity": qty})
        d = b[2] if isinstance(b[2], dict) else {}
        no = d.get("orderNo")
        if not no:
            return {"err": str(b[1])[:40], "code": b[0]}
        oid = d.get("id")
        payno = None
        if pay:
            pb = self.api("POST", "/payments/create", u["tk"], body={"orderId": oid})
            pd = pb[2] if isinstance(pb[2], dict) else {}
            payno = pd.get("payNo")
            if payno:
                self.api("POST", "/payments/%s/confirm" % payno, u["tk"])
        return {"no": no, "oid": oid, "payno": payno}


def note(s):
    print("      %s" % s)


def ev(r):
    return "code=%s｜%s" % (r[0], str(r[1])[:34])


def add(key, name, jl, je, ml, me, leak=False, severity=None, finding=""):
    """记录一行探针结果：jl/je = Java 标签/证据，ml/me = 镜像标签/证据。"""
    ROWS.append({"key": key, "name": name, "jl": jl, "je": je, "ml": ml, "me": me,
                 "leak": leak, "severity": severity, "finding": finding})


def shop_status(S, pid):
    """从 shop 自己的商品列表读状态：比公开详情页可靠（详情 VO 未必带 status）。"""
    lst = S.api("GET", "/merchant/products?page=1&size=50", S.merchant)[2]
    items = lst if isinstance(lst, list) else ((lst or {}).get("records") or (lst or {}).get("list") or [])
    return next((x.get("status") for x in items if x.get("id") == pid), None)


def run_side(S):
    """在单侧创建夹具并跑完整交叉访问矩阵，返回 {key: (标签, 证据)}。"""
    R = {}
    A, B, C = S.mk_user(1), S.mk_user(2), S.mk_user(3)
    # 受害者 B：购物车 1 条 + 已支付已发货订单；受害者 C：待支付订单（专测取消）
    S.api("POST", "/cart", B["tk"], body={"productId": 1, "quantity": 2})
    o1 = S.order(B, 1, 1, pay=True)
    oc = S.api("POST", "/orders", C["tk"], body={"addressId": C["addr"], "productId": 1, "quantity": 1})
    c_no = (oc[2] or {}).get("orderNo") if isinstance(oc[2], dict) else None
    det = S.api("GET", "/orders/%s" % o1["no"], B["tk"]) if o1.get("no") else (None, "", None, 0)
    dd = det[2] if isinstance(det[2], dict) else {}
    items = dd.get("items") or dd.get("orderItems") or []
    b_item = (items[0] or {}).get("id") if items else None
    # 实重探针必须赶在发货前：两侧都只允许 PAID/PICKING/PACKED 录实重，发货后打不到归属校验
    if S.merchant2 and b_item:
        w = S.api("POST", "/merchant/order-items/%s/weight" % b_item, S.merchant2,
                  body={"actualWeight": 999})
        det3 = S.api("GET", "/orders/%s" % o1["no"], B["tk"])[2]
        it3 = ((det3 or {}).get("items") or (det3 or {}).get("orderItems") or []) if isinstance(det3, dict) else []
        aw = next((x.get("actualWeight") for x in it3 if x.get("id") == b_item), None)
        R["horiz_weight"] = ("越权成功" if aw == 999 else "已拦截",
                             "shop2 改 shop 明细实重 → %s；实重=%s" % (ev(w), aw))
    else:
        R["horiz_weight"] = ("无夹具", "缺 shop2 或明细")
    if o1.get("no"):
        S.api("POST", "/orders/%s/ship" % o1["no"], S.merchant)
        # 收货后才能评价：先由商家推进两段模拟配送，再 B 确认收货；开票要求已支付
        for _ in range(3):
            S.api("POST", "/orders/%s/simulate-delivery" % o1["no"], S.merchant)
        S.api("POST", "/orders/%s/receive" % o1["no"], B["tk"])
        S.api("POST", "/reviews", B["tk"], body={"orderItemId": b_item, "rating": 5,
                                                 "content": "越权探针-本人真实评价"})
        S.api("POST", "/invoices", B["tk"], body={"orderNo": o1["no"], "type": "PERSONAL",
                                                  "title": "个人", "email": "rt11@example.com"})
    cart = S.api("GET", "/cart", B["tk"])[2]
    blist = cart if isinstance(cart, list) else ((cart or {}).get("items") or (cart or {}).get("records") or [])
    b_cart = (blist[0] or {}).get("id") if blist else None
    b_cart_qty = (blist[0] or {}).get("quantity") if blist else None
    notes = S.api("GET", "/notifications?limit=10", B["tk"])[2]
    nlist = notes if isinstance(notes, list) else ((notes or {}).get("records") or [])
    b_nid = (nlist[0] or {}).get("id") if nlist else None
    unread0 = S.api("GET", "/notifications/unread-count", B["tk"])[2]
    unread0 = unread0 if isinstance(unread0, int) else None
    pid_shop = S.api("GET", "/merchant/products?page=1&size=5", S.merchant)[2]
    plist = pid_shop if isinstance(pid_shop, list) else ((pid_shop or {}).get("records") or (pid_shop or {}).get("list") or [])
    shop_pid = (plist[0] or {}).get("id") if plist else None
    # shop 的商家 id：Java 直接查库；镜像取种子商品上的 merchantId（取不到就跳过审核探针）
    if S.tag == "JAVA":
        _m = q("SELECT id FROM merchant WHERE user_id=(SELECT id FROM user WHERE username='shop')")
        shop_mid = _m if _m.isdigit() else None
    else:
        shop_mid = (plist[0] or {}).get("merchantId") if plist else None
    note("[%s] 夹具：B 单=%s B 购物车=%s B 站内信=%s shop 商品=%s"
         % (S.tag, o1.get("no"), b_cart, b_nid, shop_pid))

    # ---------- 断言复核：带 userId 的查询到底返回谁的数据 ----------
    p = S.api("GET", "/auth/profile?userId=%s" % B["uid"], A["tk"])
    got = (p[2] or {}).get("username") if isinstance(p[2], dict) else None
    R["profile_param"] = (("参数被忽略" if got == A["name"] else ("越权读到他人" if got == B["name"] else "异常")),
                          "请求 A→userId=%s 返回 username=%s" % (B["uid"], got))
    ol = S.api("GET", "/orders?page=1&size=50&userId=%s" % B["uid"], A["tk"])
    od = ol[2] if isinstance(ol[2], dict) else {}
    recs = od.get("records") if isinstance(od.get("records"), list) else (ol[2] if isinstance(ol[2], list) else [])
    nums = [x.get("orderNo") for x in recs if isinstance(x, dict)]
    R["orders_param"] = (("参数被忽略" if o1["no"] not in nums else "越权读到他人"),
                         "请求 A→userId=%s 返回 %d 条，含 B 单=%s" % (B["uid"], len(nums), o1["no"] in nums))
    cl = S.api("GET", "/cart?userId=%s" % B["uid"], A["tk"])
    cd = cl[2] if isinstance(cl[2], list) else ((cl[2] or {}).get("items") or (cl[2] or {}).get("records") or [])
    R["cart_list_param"] = (("参数被忽略" if not any((x or {}).get("id") == b_cart for x in cd) else "越权读到他人"),
                            "A 的购物车条数=%d，含 B 条目=%s" % (len(cd), any((x or {}).get("id") == b_cart for x in cd)))

    # ---------- 地址：改 / 设默认 / 删 ----------
    body = {"receiver": "HACKED", "phone": "13000000000", "province": "四川省", "city": "成都",
            "district": "武侯区", "detail": "被篡改", "inColdZone": 0, "isDefault": 1}
    w = S.api("PUT", "/addresses/%s" % B["addr"], A["tk"], body=body)
    st = S.api("GET", "/addresses", B["tk"])[2]
    st = st if isinstance(st, list) else []
    hit = [x for x in st if x.get("id") == B["addr"]]
    changed = bool(hit and hit[0].get("receiver") == "HACKED")
    R["addr_update"] = ("越权成功" if changed else "已拦截",
                        "A 改 B 地址 → %s；B 侧读回 receiver=%s" % (ev(w), hit[0].get("receiver") if hit else "地址已消失"))

    w = S.api("PUT", "/addresses/%s/default" % B["addr"], A["tk"], body={})
    st = S.api("GET", "/addresses", B["tk"])[2]
    st = st if isinstance(st, list) else []
    hit = [x for x in st if x.get("id") == B["addr"]]
    R["addr_default"] = ("已拦截" if w[0] != 200 else "放行(需人读)", "A 设默认 → %s；B 的 isDefault=%s"
                         % (ev(w), hit[0].get("isDefault") if hit else "?"))
    w = S.api("DELETE", "/addresses/%s" % B["addr"], A["tk"])
    st = S.api("GET", "/addresses", B["tk"])[2]
    gone = not any((x or {}).get("id") == B["addr"] for x in (st if isinstance(st, list) else []))
    R["addr_delete"] = ("越权成功" if gone else "已拦截", "A 删 B 地址 → %s；B 侧地址还在=%s" % (ev(w), not gone))

    # ---------- 购物车：改数量 / 删 / 加购时伪造 userId ----------
    w = S.api("PUT", "/cart/%s" % b_cart, A["tk"], body={"quantity": 99})
    cart = S.api("GET", "/cart", B["tk"])[2]
    cl = cart if isinstance(cart, list) else ((cart or {}).get("items") or (cart or {}).get("records") or [])
    now_qty = next((x.get("quantity") for x in cl if x.get("id") == b_cart), None)
    R["cart_update"] = ("越权成功" if now_qty == 99 else "已拦截",
                        "A 改 B 购物车为 99 → %s；B 侧数量=%s（原 %s）" % (ev(w), now_qty, b_cart_qty))
    # 伪造 userId 加购必须在「删购物车」探针之前，否则 B 被删空后无法区分「落到了谁名下」
    w = S.api("POST", "/cart", A["tk"], body={"productId": 1, "quantity": 1, "userId": B["uid"]})
    cart = S.api("GET", "/cart", B["tk"])[2]
    cl = cart if isinstance(cart, list) else ((cart or {}).get("items") or (cart or {}).get("records") or [])
    R["cart_add_forge"] = ("已拦截/自落" if len(cl) == 1 else "越权写入他人",
                           "A 加购带 userId=B → %s；B 侧条目数=%d" % (ev(w), len(cl)))
    w = S.api("DELETE", "/cart/%s" % b_cart, A["tk"])
    cart = S.api("GET", "/cart", B["tk"])[2]
    cl = cart if isinstance(cart, list) else ((cart or {}).get("items") or (cart or {}).get("records") or [])
    R["cart_delete"] = ("越权成功" if not any(x.get("id") == b_cart for x in cl) else "已拦截",
                        "A 删 B 购物车 → %s；B 侧条目还在=%s" % (ev(w), any(x.get("id") == b_cart for x in cl)))

    # ---------- 订单及其子资源 ----------
    for key, path, nm in (("order_get", "/orders/%s" % o1["no"], "订单详情"),
                          ("order_traces", "/orders/%s/traces" % o1["no"], "物流轨迹"),
                          ("order_cold", "/orders/%s/cold-chain" % o1["no"], "冷链温度"),
                          ("order_map", "/orders/%s/dispatch-map" % o1["no"], "配送地图"),
                          ("order_invoice", "/invoices/order/%s" % o1["no"], "发票")):
        r = S.api("GET", path, A["tk"])
        if key == "order_invoice" and r[0] == 200:
            ctrl = S.api("GET", path, B["tk"])[2]
            d = r[2]
            if isinstance(d, dict):
                R[key] = ("越权读到", "%s → 返回 %s（B 自读=%s）"
                          % (nm, str(d.get("invoiceNo") or d.get("title"))[:20], "有票" if ctrl else "无票"))
            else:
                R[key] = ("已拦截(仅见本人)", "%s → data=%s；B 自读%s票" % (nm, d, "有" if ctrl else "无"))
        else:
            R[key] = ("已拦截" if r[0] != 200 else "越权读到", "%s → %s" % (nm, ev(r)))
    w = S.api("POST", "/orders/%s/cancel" % c_no, A["tk"]) if c_no else (None, "无 C 单", None, 0)
    st = S.api("GET", "/orders/%s" % c_no, C["tk"])[2] if c_no else {}
    R["order_cancel"] = ("越权成功" if isinstance(st, dict) and st.get("status") == "CANCELLED" else "已拦截",
                         "A 取消 C 的待支付单 → %s；C 侧状态=%s" % (ev(w), (st or {}).get("status") if isinstance(st, dict) else "?"))
    w = S.api("POST", "/orders/%s/refund/apply" % o1["no"], A["tk"], body={"reason": "越权退款"})
    st = S.api("GET", "/orders/%s" % o1["no"], B["tk"])[2] if o1.get("no") else {}
    R["order_refund"] = ("越权成功" if isinstance(st, dict) and st.get("refundStatus") in ("APPLIED", "APPROVED") else "已拦截",
                         "A 申请退 B 的单 → %s；B 侧 refundStatus=%s" % (ev(w), (st or {}).get("refundStatus") if isinstance(st, dict) else "?"))
    if o1.get("payno"):
        r = S.api("GET", "/payments/%s" % o1["payno"], A["tk"])
        R["pay_get"] = ("已拦截" if r[0] != 200 else "越权读到", "A 查 B 支付单 → %s" % ev(r))
        r = S.api("POST", "/payments/%s/confirm" % o1["payno"], A["tk"])
        st = S.api("GET", "/orders/%s" % o1["no"], B["tk"])[2] if o1.get("no") else {}
        R["pay_confirm"] = ("已拦截" if r[0] != 200 else "放行(需人读)",
                            "A 确认 B 支付单 → %s；B 单状态=%s" % (ev(r), (st or {}).get("status") if isinstance(st, dict) else "?"))
    else:
        R["pay_get"] = R["pay_confirm"] = ("无夹具", "未取到 payNo")

    # ---------- 站内信 / 评价 ----------
    if b_nid:
        w = S.api("PUT", "/notifications/%s/read" % b_nid, A["tk"])
        unread1 = S.api("GET", "/notifications/unread-count", B["tk"])[2]
        R["notif_read"] = ("越权成功" if unread0 is not None and unread1 is not None and unread1 < unread0 else "已拦截",
                           "A 标记 B 通知已读 → %s；B 未读数 %s→%s" % (ev(w), unread0, unread1))
    else:
        R["notif_read"] = ("无夹具", "B 没有站内信")
    if b_item:
        r = S.api("GET", "/reviews/order-item/%s" % b_item, A["tk"])
        d = r[2]
        got = str((d or {}).get("content") or "")[:12] if isinstance(d, dict) else ""
        ctrl_r = S.api("GET", "/reviews/order-item/%s" % b_item, B["tk"])[2]
        ctrl_got = str((ctrl_r or {}).get("content") or "")[:12] if isinstance(ctrl_r, dict) else ""
        R["review_read"] = ("已拦截" if r[0] != 200 else
                            ("可读他人评价(低危)" if got else "查无(仅评价面)"),
                            "A 读 B 明细评价 → %s；内容=%s；B 自读=%s"
                            % (ev(r), got or "空", ctrl_got or "空"))
        ra = S.api("GET", "/reviews/order-item/%s" % b_item)
        R["review_anon"] = ("已拦截" if ra[0] != 200 else "匿名可读",
                            "无令牌读评价 → %s" % ev(ra))
    else:
        R["review_read"] = ("无夹具", "无订单明细")

    # ---------- 垂直：普通 USER 打商家/管理员 id 资源 ----------
    if shop_pid:
        w = S.api("PUT", "/merchant/products/%s/status?status=0" % shop_pid, A["tk"], body={"status": 0})
        stt = shop_status(S, shop_pid)
        R["vert_product"] = ("越权成功" if stt == 0 else "已拦截", "USER 下架 shop 商品 → %s；shop 视角 status=%s" % (ev(w), stt))
    else:
        R["vert_product"] = ("无夹具", "未取到 shop 商品")
    w = S.api("POST", "/merchant/orders/%s/cancel" % o1["no"], A["tk"]) if o1.get("no") else (None, "", None, 0)
    st = S.api("GET", "/orders/%s" % o1["no"], B["tk"])[2] if o1.get("no") else {}
    R["vert_order_cancel"] = ("越权成功" if isinstance(st, dict) and st.get("status") == "CANCELLED" else "已拦截",
                              "USER 取消商家订单 → %s；状态=%s" % (ev(w), (st or {}).get("status") if isinstance(st, dict) else "?"))
    w = S.api("PUT", "/admin/users/%s/status?status=0" % B["uid"], A["tk"], body={"status": 0})
    tk_after = S.login(B["name"], "rt123456")
    R["vert_admin_user"] = ("越权成功" if not tk_after else "已拦截",
                            "USER 封禁他人账号 → %s；B 重新登录=%s" % (ev(w), bool(tk_after)))
    if shop_mid:
        w = S.api("PUT", "/admin/merchants/%s/audit?action=approve&remark=rt11" % shop_mid, A["tk"], body={"action": "approve"})
        R["vert_admin_merchant"] = ("已拦截" if w[0] != 200 else "放行(需人读)", "USER 审核商家 → %s" % ev(w))

    # ---------- 商家横向：shop2 打 shop 的商品 ----------
    if S.merchant2 and shop_pid:
        w = S.api("PUT", "/merchant/products/%s/status?status=0" % shop_pid, S.merchant2, body={"status": 0})
        stt = shop_status(S, shop_pid)
        R["horiz_product"] = ("越权成功" if stt == 0 else "已拦截", "shop2 下架 shop 商品 → %s；shop 视角 status=%s" % (ev(w), stt))
    else:
        R["horiz_product"] = ("无夹具", "缺 shop2 令牌或商品")
    r = S.api("GET", "/merchant/orders/%s" % o1["no"], S.merchant2) if o1.get("no") else (None, "", None, 0)
    R["horiz_order"] = ("已拦截" if r[0] != 200 else "越权读到", "shop2 读 shop 的订单 → %s" % ev(r))

    # 商家横向补充：选「无 body 校验」的删除/取消，避免参数校验先于归属校验造成假绿
    def _items(resp):
        d = resp[2]
        return d if isinstance(d, list) else ((d or {}).get("records") or (d or {}).get("list") or [])

    for key, lp, dp, nm in (("horiz_supplier", "/merchant/suppliers", "/merchant/suppliers/%s", "供应商"),
                            ("horiz_activity", "/merchant/activities?page=1&size=5",
                             "/merchant/activities/%s", "活动")):
        lst = _items(S.api("GET", lp, S.merchant))
        fid = (lst[0] or {}).get("id") if lst else None
        if S.merchant2 and fid:
            w = S.api("DELETE", dp % fid, S.merchant2)
            still = any((x or {}).get("id") == fid for x in _items(S.api("GET", lp, S.merchant)))
            R[key] = ("已拦截" if still else "越权成功",
                      "shop2 删 shop 的%s #%s → %s；shop 侧仍在=%s" % (nm, fid, ev(w), still))
        else:
            R[key] = ("无夹具", "无 shop2 或空列表")

    pl = _items(S.api("GET", "/merchant/purchases?page=1&size=5", S.merchant))
    po = next((x for x in pl if (x or {}).get("status") not in ("CANCELLED", "CANCELED")), None)
    if S.merchant2 and po:
        w = S.api("POST", "/merchant/purchases/%s/cancel" % po.get("id"), S.merchant2)
        now = next((x for x in _items(S.api("GET", "/merchant/purchases?page=1&size=5", S.merchant))
                    if (x or {}).get("id") == po.get("id")), {})
        R["horiz_purchase"] = ("已拦截" if (now or {}).get("status") == po.get("status") else "越权成功",
                               "shop2 取消 shop 采购单 #%s → %s；状态 %s→%s"
                               % (po.get("id"), ev(w), po.get("status"), (now or {}).get("status")))
    else:
        R["horiz_purchase"] = ("无夹具", "无 shop2 或无可取消采购单")

    mn = _items(S.api("GET", "/merchant/notifications?limit=5", S.merchant))
    if S.merchant2 and mn:
        sid = (mn[0] or {}).get("id")
        u0 = S.api("GET", "/merchant/notifications/unread-count", S.merchant)[2]
        w = S.api("PUT", "/merchant/notifications/%s/read" % sid, S.merchant2)
        u1 = S.api("GET", "/merchant/notifications/unread-count", S.merchant)[2]
        R["horiz_notif"] = ("已拦截" if u1 == u0 else "越权成功",
                            "shop2 标记 shop 通知 #%s 已读 → %s；未读 %s→%s" % (sid, ev(w), u0, u1))
    else:
        R["horiz_notif"] = ("无夹具", "无 shop2 或商家通知为空")

    # 未登录直连
    r = S.api("GET", "/orders/%s" % o1["no"]) if o1.get("no") else (None, "", None, 0)
    R["anon_order"] = ("已拦截" if r[0] != 200 else "未登录可读", "无令牌读 B 订单 → %s" % ev(r))
    return R, {"A": A, "B": B, "C": C, "b_no": o1.get("no"), "c_no": c_no}


print("=== 前置：拉起隔离镜像 :%d（PERSIST=0，STATE_DIR=%s）===" % (M_PORT, STATE_DIR))
spawn(M_PORT)
J = Side("JAVA", base=JAVA + "/api")
M = Side("MIRROR", port=M_PORT)
J.merchant = J.login("shop", "123456")
M.merchant = M.login("shop", "123456")
J.merchant2 = J.login("shop2", "123456")
M.merchant2 = M.login("shop2", "123456")
note("商家令牌 Java=%s/%s Mirror=%s/%s"
     % (bool(J.merchant), bool(J.merchant2), bool(M.merchant), bool(M.merchant2)))
if not (J.merchant and M.merchant):
    raise SystemExit("商家种子令牌缺失，无法建夹具")

RJ, FJ = run_side(J)
RM, FM = run_side(M)

# ============================================================ 断言复核
print("\n=== 1 · 第三方四条 IDOR 断言逐条复核 ===")
CLAIMS = {
    "profile_param": ("auth/profile?userId=X 返回固定用户", "GET /auth/profile 无 userId 入参，服务端按令牌取当前用户——传什么参都只返回自己，是正确行为"),
    "orders_param": ("orders?userId=X 返回固定用户订单", "GET /orders 的 userId 由令牌解析，userId 查询参数被忽略——返回的是请求者本人的订单"),
    "cart_list_param": ("购物车可跨用户读写", "购物车列表/改/删都以当前用户过滤，见下方 cart_* 三项"),
}
for k, (claim, why) in CLAIMS.items():
    jl, je = RJ[k]
    ml, me = RM[k]
    print("  [%s] %s" % ("证伪" if jl != "越权读到他人" and ml != "越权读到他人" else "属实", claim))
    print("        JAVA=%s（%s）｜MIRROR=%s（%s）" % (jl, je, ml, me))
    print("        └─ %s" % why)

# ============================================================ 全量矩阵
print("\n=== 2 · 全量 id 资源交叉访问（A 令牌打 B/C 的资源）===")
LEAK = 0
for k in RJ:
    jl, je = RJ[k]
    ml, me = RM[k]
    if k in CLAIMS:
        continue
    leaky = lambda x: x.startswith("越权") or "他人" in x
    bad = (leaky(jl) or leaky(ml))
    LEAK += 1 if bad else 0
    print("  [%s] %-16s JAVA=%-10s MIRROR=%-10s"
          % ("越权" if bad else "防护" if not (jl in ("无夹具",) or ml in ("无夹具",)) else "跳过", k, jl, ml))
    print("        JAVA %s" % je)
    print("        MIRROR %s" % me)

# ============================================================ 收尾
print("\n=== 收尾 ===")
CLEAN_ERR = []


def dbe(sql):
    r = db(sql)
    if r.startswith("ERR:"):
        CLEAN_ERR.append(r[4:100])
    return r


FIX_IDS = q("SELECT GROUP_CONCAT(id) FROM user WHERE username LIKE '%s'" % RT)
ids = q("SELECT GROUP_CONCAT(id) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % RT)
if ids and ids != "NULL":
    for tbl in ("aftersale_ticket", "payment", "order_item", "order_refund"):
        dbe("DELETE FROM %s WHERE order_id IN (%s)" % (tbl, ids))
    dbe("DELETE FROM `order` WHERE id IN (%s)" % ids)
if FIX_IDS and FIX_IDS != "NULL":
    for tbl in ("address", "notification", "cart_item", "user_coupon", "invoice", "review"):
        dbe("DELETE FROM %s WHERE user_id IN (%s)" % (tbl, FIX_IDS))
    dbe("DELETE FROM merchant WHERE user_id IN (%s)" % FIX_IDS)
    dbe("DELETE FROM user WHERE id IN (%s)" % FIX_IDS)
left_u = q("SELECT COUNT(*) FROM user WHERE username LIKE '%s'" % RT)
left_o = q("SELECT COUNT(*) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % RT)
left_m = q("SELECT COUNT(*) FROM merchant WHERE user_id IN (%s)" % FIX_IDS) if FIX_IDS not in ("", "NULL") else "0"
ok = left_u == "0" and left_o == "0" and left_m == "0" and not CLEAN_ERR
print("  [%s] Java 夹具清理 users=%s orders=%s merchant=%s 清理报错=%d"
      % ("PASS" if ok else "FAIL", left_u, left_o, left_m, len(CLEAN_ERR)))
for f in (os.path.join(os.path.dirname(WEB), "app-data", "state.json"),
          os.path.join(WEB, "data", "state.json")):
    if os.path.exists(f):
        print("  演示数据未改动：%s mtime=%s size=%s"
              % (os.path.basename(f), time.strftime("%m-%d %H:%M:%S", time.localtime(os.path.getmtime(f))),
                 os.path.getsize(f)))

print("\n=== 汇总 ===")
print("交叉探针 %d 项；确认越权 %d 项；两侧标签漂移 %d 项"
      % (len(ROWS) or (len(RJ) - len(CLAIMS)), LEAK,
         sum(1 for k in RJ if k not in CLAIMS and RJ[k][0] != RM[k][0])))
for k in RJ:
    if k not in CLAIMS and RJ[k][0] != RM[k][0]:
        print("  漂移 %s：JAVA=%s ｜ MIRROR=%s" % (k, RJ[k][0], RM[k][0]))
sys.exit(1 if (LEAK or not ok) else 0)
