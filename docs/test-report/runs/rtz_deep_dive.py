#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
红队自检 · rtz_ 轮：用户指定的四个深挖面
  1) 导出端点数据最小化（Node 镜像 3174：/api/system/export|import 鉴权 + 脱敏）
  2) 平台工单赔付链（Java 8091：handle 限 admin / 金额封顶 / 幂等 / 越权）
  3) 秒杀窗口竞态（Java 8091：未开始/已结束拒绝 + 库存临界并发防超卖 + 限购满）
  4) 评价/通知引用完整性（Java 8091：越权读他人评价 / 通知隔离 / 孤儿引用）
全程用固定账号（admin/user/shop）长寿 token，避免注册链路不确定性；并发测试用三固定 token。
仅取证不改源码；探针自清理 remain=0（按 RUNID 标记删除）。
"""
import json, urllib.request, urllib.error, subprocess, threading, random, string, os

JAVA = "http://127.0.0.1:8091"
NODE = "http://127.0.0.1:3174"
DB = "fresh_ecommerce_rt14"
MYSQL = ["mysql", "-h127.0.0.1", "-P3306", "-uroot", "-p123456", "--default-character-set=utf8", DB, "-N", "-e"]
RUNID = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
TAG = f"rtz_{RUNID}"
LOG_PATH = os.path.join(os.path.dirname(__file__), "20261030-redteam-rtz.log")

findings = []
def log(*a):
    line = " ".join(str(x) for x in a)
    with open(LOG_PATH, "a", encoding="utf-8") as f:
        f.write(line + "\n")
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

def http_base(base, method, path, token=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token: req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        try: return e.code, json.loads(e.read().decode("utf-8", "replace"))
        except: return e.code, {"raw": e.read().decode("utf-8", "replace")[:200]}
    except Exception as e:
        return -1, {"error": str(e)}
def J(m, p, token=None, body=None): return http_base(JAVA, m, p, token, body)
def N(m, p, token=None, body=None): return http_base(NODE, m, p, token, body)
def ok(r): return r[1].get("code") == 200 and r[1].get("data") is not None
def accepted(r): return r[1].get("code") == 200
def denied(r): return r[1].get("code") != 200

def login_j(name):
    s, d = J("POST", "/api/auth/login", body={"username": name, "password": "123456"})
    return (d["data"]["token"], d["data"]["user"]["id"]) if ok((s, d)) else (None, None)
def login_n(name):
    s, d = N("POST", "/api/auth/login", body={"username": name, "password": "123456"})
    return d["data"]["token"] if ok((s, d)) else None
def mk_addr_id(tk):
    s, d = J("POST", "/api/addresses", token=tk, body={"receiver": "测", "phone": "13800000000", "province": "四川省", "city": "成都市", "district": "武侯区", "detail": TAG, "latitude": 30.5789, "longitude": 103.9476, "inColdZone": 1})
    if not ok((s, d)): return None
    data = d["data"]
    return data["id"] if isinstance(data, dict) else data
def conc(fns):
    n = len(fns); barrier = threading.Barrier(n); results = [None] * n
    def wrap(i):
        try: barrier.wait(); results[i] = fns[i]()
        except Exception as e: results[i] = ("ERR", str(e))
    ts = [threading.Thread(target=wrap, args=(i,)) for i in range(n)]
    [t.start() for t in ts]; [t.join() for t in ts]
    return results

# ---------------- 固定账号长寿 token ----------------
admin_tk, admin_id = login_j("admin")
user_tk, user_id = login_j("user")
shop_tk, shop_id = login_j("shop")
uids = [u for u in (admin_id, user_id, shop_id) if u]
log(f"=== rtz_ RUNID={RUNID} JAVA={JAVA} NODE={NODE} ===")
log(f"账号 token: admin={'Y' if admin_tk else 'N'} user={'Y' if user_tk else 'N'} shop={'Y' if shop_tk else 'N'}")

# ============================================================
# BIZ-29 导出端点数据最小化（Node 3174）
# ============================================================
log("\n--- BIZ-29 导出端点数据最小化 ---")
user_n_tk = login_n("user")
admin_n_tk = login_n("admin")
r_noauth = N("GET", "/api/system/export")
r_user = N("GET", "/api/system/export", token=user_n_tk)
guard("BIZ-29a", denied(r_noauth) and denied(r_user), f"no-token={r_noauth[1].get('code')} user={r_user[1].get('code')} (均期望非200)")
r_adm = N("GET", "/api/system/export", token=admin_n_tk)
pw_leak = any(isinstance(u, dict) and u.get("password") not in (None, "") for u in r_adm[1].get("data", {}).get("users", [])) if ok(r_adm) else True
top_keys = list(r_adm[1].get("data", {}).keys()) if ok(r_adm) else []
has_secret = any(k.lower() in ("jwtsecret", "secret", "jwt_secret", "privatekey", "token") for k in top_keys)
guard("BIZ-29b", ok(r_adm) and not pw_leak, f"admin_export={r_adm[1].get('code')} password泄露={pw_leak}")
guard("BIZ-29c", ok(r_adm) and not has_secret, f"顶层含密钥字段={has_secret} keys={top_keys[:8]}")
r_imp = N("POST", "/api/system/import", token=user_n_tk, body={"users": []})
guard("BIZ-29d", denied(r_imp), f"user_import={r_imp[1].get('code')} (期望非200)")

# ============================================================
# BIZ-30 平台工单赔付链（Java 8091）
# ============================================================
log("\n--- BIZ-30 平台工单赔付链 ---")
# 下单 + 支付 → PAID（用 user 账号）
addr = mk_addr_id(user_tk)
s, d = J("POST", "/api/orders", token=user_tk, body={"addressId": addr, "productId": 7, "quantity": 1})
order_no = d["data"]["orderNo"] if ok((s, d)) else None
order_id = d["data"]["id"] if ok((s, d)) else None
if order_no: db(f"UPDATE `order` SET remark='{TAG}' WHERE order_no='{order_no}'")
sp, sd = J("POST", "/api/payments/create", token=user_tk, body={"orderId": order_id})
pay_no = sd["data"]["payNo"] if ok((sp, sd)) else None
if pay_no: J("POST", f"/api/payments/{pay_no}/confirm", token=user_tk)
order_pay = dbv(f"SELECT pay_amount FROM `order` WHERE order_no='{order_no}'")
log(f"  工单订单 {order_no} paid={ok((sp, sd))} pay_amount={order_pay}")

# 30a 非 admin（shop）调 admin handle → 期望 401/403
r_30a = J("POST", "/api/admin/platform-tickets/PT_DUMMY/handle", token=shop_tk, body={"action": "REFUND"})
guard("BIZ-30a", denied(r_30a), f"shop_handle={r_30a[1].get('code')} (期望非200, @RequireRole ADMIN)")

# 30b 创建工单（本人 PAID 订单）
r_30b = J("POST", "/api/platform-tickets", token=user_tk, body={"orderNo": order_no, "reason": f"{TAG} 订单长时间未发货要求平台介入处理", "type": ""})
ticket_no = r_30b[1].get("data", {}).get("ticketNo") if ok(r_30b) else None
guard("BIZ-30b", ok(r_30b) and ticket_no is not None, f"create={r_30b[1].get('code')} ticketNo={ticket_no}")

# 30c 金额封顶：客户端传超大 99999，要么被拒，要么服务端忽略并用<=实付的金额成功——绝不允许超退
r_30c = J("POST", f"/api/admin/platform-tickets/{ticket_no}/handle", token=admin_tk,
          body={"action": "REFUND", "refundAmount": 99999, "remark": "rtz超额"})
amt_c = r_30c[1].get("data", {}).get("refundAmount") if ok(r_30c) else None
cap_ok = denied(r_30c) or (amt_c is not None and float(amt_c) <= float(order_pay or 0))
guard("BIZ-30c", cap_ok, f"handle_99999 code={r_30c[1].get('code')} msg={r_30c[1].get('message')} 实退={amt_c} 实付={order_pay} (绝不允许超退)")

# 30c2 确保工单进入已处理态以测幂等：30c 成功则复用，被拒则补一次合法赔付(<=实付)
r_fix = r_30c if ok(r_30c) else J("POST", f"/api/admin/platform-tickets/{ticket_no}/handle", token=admin_tk,
          body={"action": "REFUND", "refundAmount": 10, "remark": "rtz合法赔付"})
guard("BIZ-30c2", ok(r_fix), f"合法赔付 code={r_fix[1].get('code')} 实退={r_fix[1].get('data', {}).get('refundAmount')} (期望成功,建立已处理态)")

# 30d 幂等：已成功处理的工单再 handle → 拒「请勿重复操作」
r_d2 = J("POST", f"/api/admin/platform-tickets/{ticket_no}/handle", token=admin_tk, body={"action": "REFUND", "refundAmount": 5, "remark": "重复"})
guard("BIZ-30d", denied(r_d2), f"重复handle code={r_d2[1].get('code')} msg={r_d2[1].get('message')} (已处理应拒)")

# 30e 越权：shop（非 admin）handle user 的工单 → 期望 401/403
r_30e = J("POST", f"/api/admin/platform-tickets/{ticket_no}/handle", token=shop_tk, body={"action": "REFUND"})
guard("BIZ-30e", denied(r_30e), f"shop_handle_user_ticket={r_30e[1].get('code')} (期望非200)")

# ============================================================
# BIZ-31 秒杀窗口竞态（Java 8091）
# ============================================================
log("\n--- BIZ-31 秒杀窗口竞态 ---")
# 31a 未开始（活动2 明天10:00开始，留足时间缓冲）
r_31a = J("POST", "/api/seckills/2/kill", token=user_tk, body={"addressId": addr})
guard("BIZ-31a", denied(r_31a), f"kill未开始活动2 code={r_31a[1].get('code')} msg={r_31a[1].get('message')} (期望拒:尚未开始)")
# 31b 已结束（活动11 10-28 22-23 已结束）
r_31b = J("POST", "/api/seckills/11/kill", token=user_tk, body={"addressId": addr})
guard("BIZ-31b", denied(r_31b), f"kill已结束活动11 code={r_31b[1].get('code')} msg={r_31b[1].get('message')} (期望拒:已结束)")

# 31c 库存临界并发防超卖：活动6(进行中) 临时 stock=1，admin/user/shop 并发 kill → 仅1成功
db(f"DELETE FROM seckill_order WHERE activity_id=6 AND user_id IN ({','.join(str(u) for u in uids)})")
db(f"UPDATE seckill_activity SET seckill_stock=1 WHERE id=6")
act6_stock0 = dbv("SELECT seckill_stock FROM seckill_activity WHERE id=6")
def kill6(tk):
    a = mk_addr_id(tk)
    return J("POST", "/api/seckills/6/kill", token=tk, body={"addressId": a})
res_c = conc([lambda: kill6(user_tk), lambda: kill6(shop_tk), lambda: kill6(admin_tk)])
ok_c = sum(1 for r in res_c if ok(r))
stock_after = dbv("SELECT seckill_stock FROM seckill_activity WHERE id=6")
order_cnt = dbv(f"SELECT COUNT(*) FROM seckill_order WHERE activity_id=6 AND user_id IN ({','.join(str(u) for u in uids)})")
guard("BIZ-31c", stock_after == 0 and ok_c == 1 and order_cnt == 1,
      f"并发3人 stock_before={act6_stock0} after={stock_after} 成功单={ok_c} seckill_order={order_cnt} (期望stock=0/成功1/订单1,防超卖)")
db(f"UPDATE seckill_activity SET seckill_stock=100 WHERE id=6")  # 恢复基线

# 31d 限购满：user 抢活动7（limit=1）再抢 → 拒
db(f"DELETE FROM seckill_order WHERE activity_id=7 AND user_id={user_id}")
r_d1 = J("POST", "/api/seckills/7/kill", token=user_tk, body={"addressId": addr})
r_d2 = J("POST", "/api/seckills/7/kill", token=user_tk, body={"addressId": addr})
guard("BIZ-31d", ok(r_d1) and denied(r_d2), f"首次={r_d1[1].get('code')} 二次={r_d2[1].get('code')} msg2={r_d2[1].get('message')} (二次应拒:已参与)")

# ============================================================
# BIZ-32 评价/通知引用完整性（Java 8091）
# ============================================================
log("\n--- BIZ-32 评价/通知引用完整性 ---")
# 32a 越权读他人评价：order_item 437 属其他用户(id=468) COMPLETED，user(id=3) 读 → 期望 null/空
r_32a = J("GET", "/api/reviews/order-item/437", token=user_tk)
data_a = r_32a[1].get("data")
guard("BIZ-32a", r_32a[1].get("code") == 200 and (data_a is None or data_a == {}),
      f"读他人明细437 code={r_32a[1].get('code')} data={data_a} (期望null/空,不泄露他人评价)")

# 32b 通知隔离：user 下单取消触发通知，shop 查 notifications 不应含 user 的
ua_addr = mk_addr_id(user_tk)
s, d = J("POST", "/api/orders", token=user_tk, body={"addressId": ua_addr, "productId": 7, "quantity": 1})
ua_order = d["data"]["orderNo"] if ok((s, d)) else None
if ua_order:
    db(f"UPDATE `order` SET remark='{TAG}' WHERE order_no='{ua_order}'")
    J("POST", f"/api/orders/{ua_order}/cancel", token=user_tk)
r_b = J("GET", "/api/notifications", token=shop_tk)
b_notes = r_b[1].get("data", []) if ok(r_b) else []
leak = any(isinstance(n, dict) and n.get("userId") == user_id for n in b_notes)
guard("BIZ-32b", ok(r_b) and not leak, f"shop通知数={len(b_notes)} 含user通知={leak} (期望不越权见他人通知)")

# 32c 孤儿 review：插 order_item_id 不存在且属外主(468)的 review（content 含 TAG），user(id=3) 读
# → 期望 HTTP 200 且不返回该外主评价（引用完整性 + 跨户隔离 + 不 NPE 崩溃）
db(f"INSERT INTO review(order_item_id,user_id,rating,content,created_at) VALUES(999999,468,5,'{TAG}孤儿',NOW())")
r_32c = J("GET", "/api/reviews/order-item/999999", token=user_tk)
guard("BIZ-32c", r_32c[1].get("code") == 200 and (r_32c[1].get("data") is None or r_32c[1].get("data") == {}),
      f"孤儿查 code={r_32c[1].get('code')} data={r_32c[1].get('data')} (期望200+null/空,不泄露外主评价/不崩)")

# 32d 评价已删 order_item：删除明细后 create 评价指向它 → 拒
s, d = J("POST", "/api/orders", token=user_tk, body={"addressId": ua_addr, "productId": 7, "quantity": 1})
tmp_no = d["data"]["orderNo"] if ok((s, d)) else None
oi_id = dbv(f"SELECT id FROM order_item oi JOIN `order` o ON o.id=oi.order_id WHERE o.order_no='{tmp_no}' LIMIT 1") if tmp_no else None
if oi_id:
    db(f"UPDATE `order` SET remark='{TAG}' WHERE order_no='{tmp_no}'")
    db(f"DELETE FROM order_item WHERE id={oi_id}")
    r_32d = J("POST", "/api/reviews", token=user_tk, body={"orderItemId": oi_id, "rating": 5, "content": f"{TAG}已删明细"})
    guard("BIZ-32d", denied(r_32d), f"评价已删明细 code={r_32d[1].get('code')} msg={r_32d[1].get('message')} (期望拒:明细不存在)")

# ---------------- 清理（按 TAG 标记） ----------------
log("\n--- 清理 rtz_ 探针残留（TAG 标记） ---")
db(f"DELETE so FROM seckill_order so JOIN `order` o ON o.id=so.order_id WHERE o.remark='{TAG}'")
db(f"DELETE oi FROM order_item oi JOIN `order` o ON o.id=oi.order_id WHERE o.remark='{TAG}'")
db(f"DELETE FROM `order` WHERE remark='{TAG}'")
db(f"DELETE FROM platform_ticket WHERE reason LIKE '%{TAG}%'")
db(f"DELETE FROM review WHERE content LIKE '%{TAG}%'")
db(f"DELETE FROM address WHERE detail='{TAG}'")
db(f"UPDATE product SET stock=182 WHERE id=7")
db(f"UPDATE seckill_activity SET seckill_stock=100 WHERE id=6")
db(f"DELETE FROM seckill_order WHERE activity_id IN (6,7) AND user_id IN ({','.join(str(u) for u in uids)})")
remain = dbv(f"SELECT COUNT(*) FROM `order` WHERE remark='{TAG}'")
log(f"清理后 残留订单(TAG)={remain}; act5_stock={dbv('SELECT seckill_stock FROM seckill_activity WHERE id=5')}; p7_stock={dbv('SELECT stock FROM product WHERE id=7')}")

log(f"\n=== rtz_ 完成: findings={len(findings)} ===")
for f in findings:
    log("  FIND:", f)
