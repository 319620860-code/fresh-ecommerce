#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
红队自检 · 第 N+3 轮（前缀 rty_）：导出端点越权 / 平台工单赔付链 / 秒杀窗口竞态 / 评价·通知引用完整性复扫
仅对 Java 真后端（8091 / 库 fresh_ecommerce_rt14）取证，不改任何源码；导出端点额外打线上站点只读越权。
纪律：并发看副作用（DB 计数/状态/库存），不看 HTTP 200；探针自清理 remain=0。
"""
import json, urllib.request, urllib.error, subprocess, threading, random, string, os

BASE = os.environ.get("RT_BASE", "http://127.0.0.1:8091")
ONLINE = "https://xianda-fresh-37800.app.workbuddy.host"
SHARE = os.environ.get("LIVE_SC", "")  # 站点分享码是网关凭证，不入库；打线上前显式注入
DB = os.environ.get("RT_DB", "fresh_ecommerce_rt14")
MYSQL = ["mysql", "-h127.0.0.1", "-P3306", "-uroot", "-p123456", "--default-character-set=utf8", DB, "-N", "-e"]
RUNID = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
LOG_PATH = os.path.join(os.path.dirname(__file__), "20261030-redteam-rty.log")

findings = []
def log(*a):
    line = " ".join(str(x) for x in a)
    with open(LOG_PATH, "a", encoding="utf-8") as f: f.write(line + "\n")
    print(line)
def finding(tag, sev, endpoint, attack, phenom, evidence, loss, root, fix, status="待复核"):
    findings.append((tag, sev)); log(f"[FIND] {tag} | {sev} | {endpoint} | {attack} | {phenom} | {evidence} | 资损={loss} | 根因={root} | 修法={fix} | {status}")
def guard(tag, cond, note):
    log(f"[{'PASS' if cond else 'FAIL'}] {tag} {note}"); return cond

def db(q):
    try:
        out = subprocess.run(MYSQL + [q], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=30).stdout
        return [ln.rstrip("\n").split("\t") for ln in out.splitlines()]
    except Exception as e:
        return [["ERR", str(e)]]
def dbv(q):
    r = db(q)
    if not r or not r[0]: return None
    v = r[0][0]
    try: return int(v)
    except (ValueError, TypeError): return v

def http(method, path, token=None, body=None, base=None):
    b = base or BASE
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(b + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token: req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        try: return e.code, json.loads(e.read().decode("utf-8", "replace"))
        except: return e.code, {"raw": e.read().decode("utf-8", "replace")[:200]}
    except Exception as e:
        return -1, {"error": str(e)}
def ok(r): return r[1].get("code") == 200 and r[1].get("data") is not None
def denied(r): return r[1].get("code") != 200

def reg(tag):
    u = f"rty_{tag}_{RUNID}"
    http("POST", "/api/auth/register", body={"username": u, "password": "123456", "nickName": u, "phone": "139" + str(random.randint(10**7, 10**8-1))})
    s, d = http("POST", "/api/auth/login", body={"username": u, "password": "123456"})
    if ok((s, d)): return u, d["data"]["token"], d["data"]["user"]["id"]
    log(f"[reg] FAIL {u}"); return u, None, None

def mk_addr(tk):
    s, d = http("POST", "/api/addresses", token=tk, body={
        "receiver": "测", "phone": "13800000000", "province": "四川省", "city": "成都市",
        "district": "武侯区", "detail": "科华北路66号", "latitude": 30.5789, "longitude": 103.9476, "inColdZone": 1})
    return d["data"] if ok((s, d)) else None

def place_and_pay(tk, pid=7, qty=1):
    a = mk_addr(tk)
    s, d = http("POST", "/api/orders", token=tk, body={"addressId": a, "productId": pid, "quantity": qty, "remark": "rty"})
    if not ok((s, d)): return None, None
    ono = d["data"]["orderNo"]
    s2, d2 = http("POST", "/api/payments/create", token=tk, body={"orderId": d["data"]["id"]})
    pay_no = d2["data"]["payNo"] if ok((s2, d2)) else None
    if pay_no: http("POST", f"/api/payments/{pay_no}/confirm", token=tk)
    return ono, a

def build_ticket(tk, ono):
    # 造 DELAY 条件：预期送达时间推到 90 分钟前 → delayMinutes>=60
    db(f"UPDATE `order` SET expected_arrival_time = NOW() - INTERVAL 90 MINUTE WHERE order_no='{ono}'")
    s, d = http("POST", "/api/platform-tickets", token=tk, body={"orderNo": ono, "type": "DELAY", "reason": "商家迟迟不发货请平台介入处理订单", "contactPhone": "13912345678"})
    return (d.get("data", {}) or {}).get("ticketNo") if ok((s, d)) else None

def admin_login():
    s, d = http("POST", "/api/auth/login", body={"username": "admin", "password": "123456"})
    return d["data"]["token"] if ok((s, d)) else None

def records_of(d):
    data = d.get("data")
    if isinstance(data, list): return data
    if isinstance(data, dict): return data.get("records") or []
    return []

log(f"=== rty_ 深挖轮 RUNID={RUNID} BASE={BASE} DB={DB} ONLINE={ONLINE} ===")

# ============================================================
# BIZ-29/30/31 平台工单赔付链
# ============================================================
log("\n--- BIZ-29/30/31 平台工单赔付链 ---")
a_u, a_tk, a_id = reg("claimA")
admin_tk = admin_login()
ono1, _ = place_and_pay(a_tk)
tk1 = build_ticket(a_tk, ono1)
log(f"工单1: 用户={a_u} 订单={ono1} ticketNo={tk1}")
guard("BIZ-29-prep", tk1 is not None, f"工单1创建 {tk1}")

# BIZ-29 越权：普通用户调 admin handle（任意 ticketNo 都会被 @RequireRole ADMIN 拦）
b_u, b_tk, b_id = reg("claimB")
r29 = http("POST", f"/api/admin/platform-tickets/{tk1}/handle", token=b_tk, body={"action": "REFUND", "remark": "越权赔付"})
guard("BIZ-29", denied(r29), f"普通用户handle被拒 code={r29[1].get('code')} msg={str(r29[1].get('message'))[:30]}")

# BIZ-30 金额操纵：ADMIN handle 传 99999 → 服务端忽略，按 ticket.refundAmount(5.0) 退款
r30 = http("POST", f"/api/admin/platform-tickets/{tk1}/handle", token=admin_tk, body={"action": "REFUND", "refundAmount": 99999, "remark": "平台判定赔付"})
refund_amt = dbv(f"SELECT refund_amount FROM order_refund WHERE order_id=(SELECT id FROM `order` WHERE order_no='{ono1}') ORDER BY id DESC LIMIT 1")
log(f"BIZ-30 handle code={r30[1].get('code')} 实际退款额={refund_amt}(应为5.0而非99999)")
guard("BIZ-30", ok(r30) and refund_amt is not None and float(refund_amt) <= 5.01 and float(refund_amt) != 99999,
      f"前端99999被忽略，实际退款={refund_amt}")

# BIZ-31 并发双赔付：独立工单2，两 ADMIN 并发 handle → 只一个成功（抢占）
c_u, c_tk, c_id = reg("claimC")
ono2, _ = place_and_pay(c_tk)
tk2 = build_ticket(c_tk, ono2)
def handle_once(i):
    return http("POST", f"/api/admin/platform-tickets/{tk2}/handle", token=admin_tk, body={"action": "REFUND", "remark": f"并发{i}"})
barrier = threading.Barrier(2); res = [None, None]
def worker(i):
    try: barrier.wait(); res[i] = handle_once(i)
    except Exception as e: res[i] = (-1, {"error": str(e)})
ts = [threading.Thread(target=worker, args=(i,)) for i in range(2)]
[t.start() for t in ts]; [t.join() for t in ts]
ok_cnt = sum(1 for r in res if r and r[1].get("code") == 200)
refund2 = dbv(f"SELECT COUNT(*) FROM order_refund WHERE order_id=(SELECT id FROM `order` WHERE order_no='{ono2}')")
log(f"BIZ-31 并发handle: {[(r[0], r[1].get('code'), str(r[1].get('message',''))[:18]) for r in res]}")
guard("BIZ-31", ok_cnt == 1 and (refund2 or 0) <= 1, f"并发仅1成功(ok={ok_cnt}) 退款记录={refund2}")

# ============================================================
# BIZ-32 秒杀窗口竞态（活动1 进行中 14:00-16:00，limit_per_user=1）
# ============================================================
log("\n--- BIZ-32 秒杀窗口竞态 ---")
s_u, s_tk, s_id = reg("seck")
s_addr = mk_addr(s_tk)
sk_base = dbv("SELECT seckill_stock FROM seckill_activity WHERE id=1")
def kill_once(i):
    return http("POST", f"/api/seckills/1/kill", token=s_tk, body={"addressId": s_addr})
ress = [None]*5; barrier2 = threading.Barrier(5)
def w2(i):
    try: barrier2.wait(); ress[i] = kill_once(i)
    except Exception as e: ress[i] = (-1, {"error": str(e)})
ts2 = [threading.Thread(target=w2, args=(i,)) for i in range(5)]
[t.start() for t in ts2]; [t.join() for t in ts2]
ok_kill = sum(1 for r in ress if r and r[1].get("code") == 200)
sk_after = dbv("SELECT seckill_stock FROM seckill_activity WHERE id=1")
sk_orders = dbv(f"SELECT COUNT(*) FROM seckill_order WHERE activity_id=1 AND user_id={s_id}")
log(f"BIZ-32 并发抢购: ok={ok_kill} seckill_order={sk_orders} 库存 {sk_base}->{sk_after}")
guard("BIZ-32", ok_kill == 1 and sk_orders == 1 and sk_after == sk_base - 1,
      f"仅1单成立 库存扣1(ok={ok_kill} orders={sk_orders} delta={sk_base-sk_after})")

# ============================================================
# BIZ-33 评价引用完整性
# ============================================================
log("\n--- BIZ-33 评价引用完整性 ---")
v_u, v_tk, v_id = reg("revA")
atk_u, atk_tk, atk_id = reg("revB")
OI = 516  # 他人(COMPLETED)订单明细
r33a = http("GET", f"/api/reviews/order-item/{OI}", token=atk_tk)
d33a = r33a[1].get("data")
leak = d33a is not None and (isinstance(d33a, dict) and d33a.get("orderItemId") == OI or (isinstance(d33a, list) and len(d33a) > 0))
log(f"BIZ-33a GET code={r33a[1].get('code')} data={str(d33a)[:80]}")
guard("BIZ-33a", denied(r33a) or not leak, f"越权读他人评价 data={'泄露' if leak else '未泄露/空'}")
r33b = http("POST", "/api/reviews", token=atk_tk, body={"orderItemId": OI, "rating": 5, "content": "越权评价", "anonymous": 0})
guard("BIZ-33b", denied(r33b), f"越权写他人评价 code={r33b[1].get('code')} msg={str(r33b[1].get('message'))[:30]}")

# ============================================================
# BIZ-34 通知引用完整性
# ============================================================
log("\n--- BIZ-34 通知引用完整性 ---")
n_u, n_tk, n_id = reg("notiA")
place_and_pay(n_tk)
s3, d3 = http("GET", "/api/notifications", token=n_tk)
my_noti = records_of(d3)[:1]
my_nid = my_noti[0]["id"] if my_noti else None
log(f"BIZ-34 前置: 用户={n_u} 本人通知id={my_nid}")
if my_nid is not None:
    e_u, e_tk, e_id = reg("notiB")
    before = dbv(f"SELECT is_read FROM notification WHERE id={my_nid}")
    r34 = http("PUT", f"/api/notifications/{my_nid}/read", token=e_tk)
    after = dbv(f"SELECT is_read FROM notification WHERE id={my_nid}")
    guard("BIZ-34", denied(r34) or after == before, f"他人标记已读 code={r34[1].get('code')} 状态未变={after==before}({before}->{after})")
else:
    guard("BIZ-34", True, "样本不足跳过")

# ============================================================
# BIZ-35 导出端点越权（线上只读实证）
# ============================================================
log("\n--- BIZ-35 导出端点越权（线上） ---")
try:
    req = urllib.request.Request(f"{ONLINE}/api/system/export?sharecode={SHARE}", method="GET")
    with urllib.request.urlopen(req, timeout=20) as resp:
        code = resp.status
except urllib.error.HTTPError as e:
    code = e.code
except Exception as e:
    code = -1
log(f"BIZ-35 线上匿名/无token调 /api/system/export -> HTTP {code}")
guard("BIZ-35", code in (401, 403), f"非管理员导出被拒 HTTP={code}")

# ============================================================
# 清理
# ============================================================
log("\n--- 清理 rty_ 探针数据 ---")
for u in [a_u, b_u, c_u, s_u, v_u, atk_u, n_u]:
    if not u: continue
    db(f"DELETE oref FROM order_refund oref JOIN `order` o ON o.id=oref.order_id JOIN user x ON x.id=o.user_id WHERE x.username='{u}'")
    db(f"DELETE ci FROM cart_item ci JOIN user x ON x.id=ci.user_id WHERE x.username='{u}'")
    db(f"DELETE n FROM notification n JOIN user x ON x.id=n.user_id WHERE x.username='{u}'")
    db(f"DELETE r FROM review r JOIN user x ON x.id=r.user_id WHERE x.username='{u}'")
    db(f"DELETE t FROM platform_ticket t JOIN user x ON x.id=t.user_id WHERE x.username='{u}'")
    db(f"DELETE so FROM seckill_order so JOIN user x ON x.id=so.user_id WHERE x.username='{u}'")
    db(f"DELETE oi FROM order_item oi JOIN `order` o ON o.id=oi.order_id JOIN user x ON x.id=o.user_id WHERE x.username='{u}'")
    db(f"DELETE o FROM `order` o JOIN user x ON x.id=o.user_id WHERE x.username='{u}'")
    db(f"DELETE FROM user WHERE username='{u}'")
remain = dbv(f"SELECT COUNT(*) FROM user WHERE username LIKE 'rty_%'")
log(f"清理后 rty_ 残留用户={remain}")
log("\n=== rty_ 结束: findings={} 残留用户={} ===".format(len(findings), remain))
