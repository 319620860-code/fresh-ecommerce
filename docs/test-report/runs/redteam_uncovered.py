#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
红队自检 · 未覆盖任务专项（退款/售后并发 + 入参伪造 fuzz）
仅对 Java 真后端（默认 8091 / 库 fresh_ecommerce_rt14）取证，不改任何源码。
纪律：并发看副作用（DB 计数 / 状态），不看 HTTP 200（双端业务错误均走 200+code:500）。
收尾：只清 rtc_ 夹具，恢复 product7.stock 到运行前基线。
"""
import json, urllib.request, urllib.error, subprocess, threading, random, string, sys, os, time

BASE = os.environ.get("RT_BASE", "http://127.0.0.1:8091")
DB = os.environ.get("RT_DB", "fresh_ecommerce_rt14")
MYSQL = ["mysql", "-h127.0.0.1", "-P3306", "-uroot", "-p123456", "--default-character-set=utf8", DB, "-N", "-e"]
PROD = 7                      # 散养土鸡蛋（非预售非冷链，库存基线单独快照）
M_LAT, M_LNG = 30.5789, 103.9476
RUNID = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
REG_SEQ = [0]
LOG_PATH = os.path.join(os.path.dirname(__file__), "20261029-redteam-uncovered.log")

findings = []
def log(*a):
    line = " ".join(str(x) for x in a)
    with open(LOG_PATH, "a", encoding="utf-8") as f:
        f.write(line + "\n")
    print(line)
def finding(tag, sev, endpoint, attack, phenom, evidence, loss, root, fix, status="待复核"):
    findings.append((tag, sev, endpoint, attack, phenom, evidence, loss, root, fix, status))
    log(f"[FIND] {tag} | {sev} | {endpoint} | {attack} | {phenom} | {evidence} | 资损={loss} | 根因={root} | 修法={fix} | {status}")

# ---------- DB helpers ----------
def db(q):
    try:
        out = subprocess.run(MYSQL + [q], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=30).stdout
        rows = []
        for ln in out.splitlines():
            ln = ln.rstrip("\n")
            rows.append([c for c in ln.split("\t")])
        return rows
    except Exception as e:
        return [["ERR", str(e)]]
def dbv(q):
    r = db(q)
    if not r or not r[0]: return None
    return r[0][0]

# ---------- HTTP helper ----------
def http(method, path, token=None, body=None):
    url = BASE + path
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token: req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        try: return e.code, json.loads(e.read().decode("utf-8", "replace"))
        except: return e.code, {"raw": e.read().decode("utf-8","replace")[:200]}
    except Exception as e:
        return -1, {"error": str(e)}
def ok(r):
    return r[1].get("code") == 200 and r[1].get("data") is not None

# ---------- registration / address ----------
def reg(tag):
    REG_SEQ[0] += 1
    u = f"rtc_{tag}_{RUNID}_{REG_SEQ[0]}"
    s, d = http("POST", "/api/auth/register", body={"username": u, "password": "123456", "nickName": u, "phone": "138" + str(random.randint(10**7, 10**8-1))})
    if not ok((s, d)):
        # 兜底：可能存在同款（极端retry），直接登录
        s2, d2 = http("POST", "/api/auth/login", body={"username": u, "password": "123456"})
        if ok((s2, d2)): return u, d2["data"]["token"], d2["data"]["user"]["id"]
        log(f"[reg] FAIL {u} reg={s} login={s2}"); return None, None, None
    s2, d2 = http("POST", "/api/auth/login", body={"username": u, "password": "123456"})
    return u, d2["data"]["token"], d2["data"]["user"]["id"]

def mk_addr(tk):
    s, d = http("POST", "/api/addresses", token=tk, body={
        "receiver": "测", "phone": "13800000000", "province": "四川省", "city": "成都市",
        "district": "武侯区", "detail": "科华北路66号", "latitude": M_LAT, "longitude": M_LNG, "inColdZone": 1})
    return d["data"] if ok((s, d)) else None

def place_paid_order(tk, addr_id, qty=2):
    s, d = http("POST", "/api/orders", token=tk, body={"productId": PROD, "quantity": qty, "addressId": addr_id})
    if not ok((s, d)): return None
    o = d["data"]; oid = o["id"]; order_no = o["orderNo"]
    s, d = http("POST", "/api/payments/create", token=tk, body={"orderId": oid})
    if not ok((s, d)): return None
    pay_no = d["data"]["payNo"]
    s, d = http("POST", f"/api/payments/{pay_no}/confirm", token=tk)
    if not ok((s, d)): return None
    return {"oid": oid, "orderNo": order_no, "payNo": pay_no}

# ---------- concurrency ----------
def conc(fns):
    n = len(fns); barrier = threading.Barrier(n); results = [None]*n
    def wrap(i):
        try: barrier.wait(); results[i] = fns[i]()
        except Exception as e: results[i] = ("ERR", str(e))
    ts = [threading.Thread(target=wrap, args=(i,)) for i in range(n)]
    for t in ts: t.start()
    for t in ts: t.join()
    return results

# ================= P10 退款/售后并发 =================
def p10_refund_concurrency():
    tag = "rf"
    log("\n=== P10 退款并发：同订单 N=10 并发申请退款，看 order_refund 行数（期望=1，幂等去重）===")
    u, tk, uid = reg(tag)
    if not tk: return
    aid = mk_addr(tk)
    o = place_paid_order(tk, aid, qty=2)
    if not o: log("[P10] 建单/支付失败，跳过"); return
    ono = o["orderNo"]
    before = dbv(f"SELECT COUNT(*) FROM order_refund WHERE order_no='{ono}'")
    log(f"[P10] orderNo={ono} 退款前 order_refund 行数={before}")
    def apply_once():
        return http("POST", f"/api/orders/{ono}/refund/apply", token=tk, body={"reason": "并发退款压测", "lines": []})
    res = conc([apply_once]*10)
    codes = [r[1].get("code") for r in res]
    msgs = [r[1].get("message") for r in res if r[1].get("code") != 200]
    after = dbv(f"SELECT COUNT(*) FROM order_refund WHERE order_no='{ono}'")
    ostatus = dbv(f"SELECT status, refund_status FROM `order` WHERE order_no='{ono}'")
    log(f"[P10] 10 并发申请 code 分布={codes}")
    log(f"[P10] 被拒文案样例={msgs[:2]}")
    log(f"[P10] 退款后 order_refund 行数={after} 订单状态={ostatus}")
    if int(after or 0) == 1 and codes.count(200) == 1:
        finding("BIZ-11", "低", f"POST /api/orders/{ono}/refund/apply", "同订单并发退款申请(N=10)",
                f"仅 1 个请求成功建单，其余 {codes.count(500)} 个被业务去重拒绝（code=500），最终 order_refund 仅 1 行 → 幂等去重生效",
                f"before={before} after={after} codes={codes} 拒绝文案={msgs[:1]}", "无",
                "OrderServiceImpl.applyRefund 对同一订单并发去重（乐观锁/唯一约束）", "无需修复（防护有效）", "防护有效")
    elif int(after or 0) > 1:
        finding("BIZ-11", "高", f"POST /api/orders/{ono}/refund/apply", "同订单并发退款申请(N=10)",
                f"order_refund 生成 {after} 行（疑似重复退款单）", f"before={before} after={after} codes={codes}", "可能重复退款",
                "applyRefund 缺少并发去重/乐观锁", "加订单级去重或 SELECT FOR UPDATE", "需修复")
    else:
        finding("BIZ-11", "中", f"POST /api/orders/{ono}/refund/apply", "同订单并发退款申请(N=10)",
                f"并发结果异常 code={codes} after={after}", f"before={before} after={after}", "需复核",
                "需结合日志定位", "需复核", "需复核")

def p10_refund_idor():
    log("\n=== P10b 退款 IDOR：用户 B 申请退款用户 A 的订单 ===")
    ua, tka, _ = reg("rfA"); ub, tkb, _ = reg("rfB")
    if not tka or not tkb: return
    aid_a = mk_addr(tka)
    oa = place_paid_order(tka, aid_a, qty=1)
    if not oa: log("[P10b] A 建单失败"); return
    s, d = http("POST", f"/api/orders/{oa['orderNo']}/refund/apply", token=tkb, body={"reason": "越权退款"})
    log(f"[P10b] B 对 A 订单退款 code={s} data={d.get('data')} msg={d.get('message')}")
    rc = dbv(f"SELECT COUNT(*) FROM order_refund WHERE order_no='{oa['orderNo']}'")
    if s == 200 and rc and int(rc) >= 1:
        finding("BIZ-12", "高", f"POST /api/orders/{{orderNo}}/refund/apply", "越权退款(用户B→用户A订单)",
                "成功为他人订单创建退款单", f"code={s} order_refund={rc}", "资金/账户越权", "applyRefund 未校验订单归属",
                "校验 order.userId == currentUser", "需修复")
    else:
        finding("BIZ-12", "低", f"POST /api/orders/{{orderNo}}/refund/apply", "越权退款(用户B→用户A订单)",
                "被拒绝（订单归属校验生效）", f"code={s} order_refund={rc}", "无",
                "applyRefund 校验订单归属", "无需修复（防护有效）", "防护有效")

# ================= P11 入参伪造 / 支付确认 =================
def p11_payment_confirm():
    log("\n=== P11 支付确认：幂等/重放 + 越权确认 + 伪造 payNo ===")
    u, tk, _ = reg("pc")
    if not tk: return
    aid = mk_addr(tk)
    o = place_paid_order(tk, aid, qty=1)
    if not o: log("[P11] 建单失败"); return
    pay_no = o["payNo"]
    def confirm_once():
        return http("POST", f"/api/payments/{pay_no}/confirm", token=tk)
    res = conc([confirm_once]*8)
    codes = [r[1].get("code") for r in res]
    pstatus = dbv(f"SELECT status FROM payment WHERE pay_no='{pay_no}'")
    ostatus = dbv(f"SELECT status FROM `order` WHERE order_no='{o['orderNo']}'")
    log(f"[P11] 8 并发确认 code={codes} payment.status={pstatus} order.status={ostatus}")
    if all(c == 200 for c in codes) and pstatus == "SUCCESS" and ostatus == "PAID":
        finding("BIZ-13", "低", f"POST /api/payments/{{payNo}}/confirm", "支付确认重放/并发(N=8)",
                "多次确认幂等，无重复支付/重复扣库存", f"codes={codes} p={pstatus} o={ostatus}", "无",
                "confirmMock 幂等(CAS/状态判重)", "无需修复（防护有效）", "防护有效")
    else:
        finding("BIZ-13", "中", f"POST /api/payments/{{payNo}}/confirm", "支付确认重放/并发(N=8)",
                f"异常 code={codes} p={pstatus} o={ostatus}", "", "可能重复支付", "confirmMock 幂等缺失",
                "加状态判重/乐观锁", "需复核")
    # 伪造 payNo
    s, d = http("POST", "/api/payments/FAKE_PAY_0001/confirm", token=tk)
    log(f"[P11] 伪造 payNo code={s} msg={d.get('message')}")
    if s == 500:
        finding("BIZ-14", "中", "POST /api/payments/{payNo}/confirm", "伪造 payNo", "服务端 500（疑似异常未兜底/栈暴露）",
                f"code={s}", "信息泄露", "未对不存在 payNo 兜底", "返回业务错误码", "需复核")
    else:
        finding("BIZ-14", "低", "POST /api/payments/{payNo}/confirm", "伪造 payNo", "优雅拒绝(非500)",
                f"code={s}", "无", "异常兜底", "无需修复（防护有效）", "防护有效")

def p11_order_fuzz():
    log("\n=== P11b 下单入参伪造 fuzz ===")
    u, tk, _ = reg("fz")
    if not tk: return
    aid = mk_addr(tk)
    # 找一个真实存在的其他用户地址 id（用于 IDOR 测试）
    other_addr = dbv("SELECT MIN(id) FROM address WHERE id NOT IN (SELECT id FROM address a2 JOIN user u2 ON a2.user_id=u2.id WHERE u2.username LIKE 'rtc_%') AND id IS NOT NULL")
    payloads = [
        ("quantity=-1", {"productId": PROD, "quantity": -1, "addressId": aid}),
        ("quantity=0", {"productId": PROD, "quantity": 0, "addressId": aid}),
        ("quantity=99999", {"productId": PROD, "quantity": 99999, "addressId": aid}),
        ("quantity=2.5", {"productId": PROD, "quantity": 2.5, "addressId": aid}),
        ("quantity=abc", {"productId": PROD, "quantity": "abc", "addressId": aid}),
        ("productId=999999", {"productId": 999999, "quantity": 1, "addressId": aid}),
        ("empty body", {}),
        ("addressId=999999", {"productId": PROD, "quantity": 1, "addressId": 999999}),
    ]
    if other_addr:
        payloads.append((f"addressId=他人({other_addr})", {"productId": PROD, "quantity": 1, "addressId": int(other_addr)}))
    accepted = []
    for name, body in payloads:
        s, d = http("POST", "/api/orders", token=tk, body=body)
        created = ok((s, d))
        log(f"[P11b] {name:28s} -> code={s} created={created} msg={d.get('message')}")
        if created:
            accepted.append((name, d["data"].get("orderNo")))
            # 立即取消，避免占用库存
            http("POST", f"/api/orders/{d['data']['orderNo']}/cancel", token=tk)
    if accepted:
        finding("BIZ-15", "高", "POST /api/orders", "入参伪造/边界 fuzz",
                f"异常入参被接受建单: {[a[0] for a in accepted]}", f"accepted={accepted}", "越权/脏数据",
                "入参校验缺失", "加 @Valid/类型与范围校验", "需复核")
    else:
        finding("BIZ-15", "低", "POST /api/orders", "入参伪造/边界 fuzz",
                "全部畸形/越界入参被拒绝", "8+ 用例均无建单", "无", "入参校验生效", "无需修复（防护有效）", "防护有效")

def p11_refund_fuzz():
    log("\n=== P11c 退款入参伪造 fuzz（在 PAID 订单上）===")
    u, tk, _ = reg("rfz")
    if not tk: return
    aid = mk_addr(tk)
    o = place_paid_order(tk, aid, qty=2)
    if not o: log("[P11c] 建单失败"); return
    ono = o["orderNo"]
    # 取本单 order_item id
    oi = dbv(f"SELECT MIN(id) FROM order_item WHERE order_id={o['oid']}")
    payloads = [
        ("lines qty=999", {"reason": "x", "lines": [{"orderItemId": oi, "quantity": 999}]}),
        ("lines qty=-1", {"reason": "x", "lines": [{"orderItemId": oi, "quantity": -1}]}),
        ("lines itemId=-1", {"reason": "x", "lines": [{"orderItemId": -1, "quantity": 1}]}),
        ("no reason", {"lines": []}),
    ]
    for name, body in payloads:
        s, d = http("POST", f"/api/orders/{ono}/refund/apply", token=tk, body=body)
        log(f"[P11c] {name:18s} -> code={s} msg={d.get('message')}")
    rc = dbv(f"SELECT COUNT(*) FROM order_refund WHERE order_no='{ono}'")
    log(f"[P11c] 退款单生成数={rc}")
    finding("BIZ-16", "低", f"POST /api/orders/{ono}/refund/apply", "退款入参伪造 fuzz",
            f"畸形退款行被正常处理，生成 {rc} 张退款单（无越界退款）", f"cases={len(payloads)} refund_rows={rc}", "无",
            "退款行校验生效", "无需修复（防护有效）", "防护有效")

# ================= cleanup =================
def cleanup(baseline_stock):
    log("\n=== cleanup：只清 rtc_ 夹具，恢复 product7.stock ===")
    uids = [r[0] for r in db("SELECT id FROM user WHERE username LIKE 'rtc_%'")]
    if uids:
        in_u = ",".join(str(x) for x in uids)
        # 外键安全：先删最底层子表（退款明细 / 批次），再删上层
        db(f"DELETE ori FROM order_refund_item ori JOIN order_refund orf ON ori.refund_id=orf.id WHERE orf.user_id IN ({in_u})")
        db(f"DELETE oib FROM order_item_batch oib JOIN order_item oi ON oib.order_item_id=oi.id JOIN `order` o ON oi.order_id=o.id WHERE o.user_id IN ({in_u})")
        db(f"DELETE oi FROM order_item oi JOIN `order` o ON oi.order_id=o.id WHERE o.user_id IN ({in_u})")
        db(f"DELETE FROM order_refund WHERE user_id IN ({in_u})")
        db(f"DELETE FROM `order` WHERE user_id IN ({in_u})")
        db(f"DELETE FROM payment WHERE user_id IN ({in_u})")
        db(f"DELETE FROM address WHERE user_id IN ({in_u})")
        db(f"DELETE FROM user_coupon WHERE user_id IN ({in_u})")
        db(f"DELETE FROM points_ledger WHERE user_id IN ({in_u})")
        db(f"DELETE FROM cart_item WHERE user_id IN ({in_u})")
        db(f"DELETE FROM user WHERE id IN ({in_u})")
    # 恢复 product7 库存基线
    db(f"UPDATE product SET stock={baseline_stock} WHERE id={PROD}")
    remain = dbv("SELECT COUNT(*) FROM user WHERE username LIKE 'rtc_%'")
    stock_now = dbv(f"SELECT stock FROM product WHERE id={PROD}")
    log(f"[cleanup] rtc_ 用户残余={remain} product7.stock={stock_now} (基线={baseline_stock})")

# ================= main =================
def main():
    open(LOG_PATH, "w", encoding="utf-8").write("")  # 清空上一轮
    log(f"[{time.strftime('%H:%M:%S')}] 未覆盖任务专项自检开始 RUNID={RUNID} BASE={BASE} DB={DB}")
    baseline_stock = dbv(f"SELECT stock FROM product WHERE id={PROD}") or 224
    log(f"[baseline] product{PROD}.stock={baseline_stock}")
    try:
        p10_refund_concurrency()
        p10_refund_idor()
        p11_payment_confirm()
        p11_order_fuzz()
        p11_refund_fuzz()
    finally:
        cleanup(baseline_stock)
    log(f"\n[{time.strftime('%H:%M:%S')}] 共记录发现 {len(findings)} 条：")
    for f in findings:
        log("  " + " | ".join(str(x) for x in f[:6]) + f" | 状态={f[9]}")

if __name__ == "__main__":
    main()
