#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
红队自检 · 第 N+2 轮（前缀 rtx_）：地址 IDOR / 评价链 / 秒杀限购并发 / 上传防护 / 购物车边界 / 通知 IDOR
仅对 Java 真后端（8091 / 库 fresh_ecommerce_rt14）取证，不改任何源码。
纪律：并发看副作用（DB 计数/状态/库存），不看 HTTP 200；探针自清理 remain=0。
"""
import json, urllib.request, urllib.error, subprocess, threading, random, string, os, uuid

BASE = os.environ.get("RT_BASE", "http://127.0.0.1:8091")
DB = os.environ.get("RT_DB", "fresh_ecommerce_rt14")
MYSQL = ["mysql", "-h127.0.0.1", "-P3306", "-uroot", "-p123456", "--default-character-set=utf8", DB, "-N", "-e"]
RUNID = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
REG_SEQ = [0]
LOG_PATH = os.path.join(os.path.dirname(__file__), "20261029-redteam-deep-dive.log")

findings = []
def log(*a):
    line = " ".join(str(x) for x in a)
    with open(LOG_PATH, "a", encoding="utf-8") as f:
        f.write(line + "\n")
    print(line)
def finding(tag, sev, endpoint, attack, phenom, evidence, loss, root, fix, status="待复核"):
    findings.append((tag, sev, endpoint, attack, phenom, evidence, loss, root, fix, status))
    log(f"[FIND] {tag} | {sev} | {endpoint} | {attack} | {phenom} | {evidence} | 资损={loss} | 根因={root} | 修法={fix} | {status}")
def guard(tag, cond, note):
    log(f"[{'PASS' if cond else 'FAIL'}] {tag} {note}")
    return cond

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

def http(method, path, token=None, body=None, raw_body=None, headers=None):
    data = raw_body if raw_body is not None else (json.dumps(body).encode() if body is not None else None)
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token: req.add_header("Authorization", "Bearer " + token)
    for k, v in (headers or {}).items(): req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        try: return e.code, json.loads(e.read().decode("utf-8", "replace"))
        except: return e.code, {"raw": e.read().decode("utf-8", "replace")[:200]}
    except Exception as e:
        return -1, {"error": str(e)}
def ok(r):
    return r[1].get("code") == 200 and r[1].get("data") is not None
def accepted(r):
    return r[1].get("code") == 200
def denied(r):
    return r[1].get("code") != 200

def reg(tag):
    REG_SEQ[0] += 1
    u = f"rtx_{tag}_{RUNID}_{REG_SEQ[0]}"
    s, d = http("POST", "/api/auth/register", body={"username": u, "password": "123456", "nickName": u, "phone": "139" + str(random.randint(10**7, 10**8-1))})
    s2, d2 = http("POST", "/api/auth/login", body={"username": u, "password": "123456"})
    if ok((s2, d2)):
        return u, d2["data"]["token"], d2["data"]["user"]["id"]
    log(f"[reg] FAIL {u}"); return u, None, None

def mk_addr(tk):
    s, d = http("POST", "/api/addresses", token=tk, body={
        "receiver": "测", "phone": "13800000000", "province": "四川省", "city": "成都市",
        "district": "武侯区", "detail": "科华北路66号", "latitude": 30.5789, "longitude": 103.9476, "inColdZone": 1})
    return d["data"] if ok((s, d)) else None

def conc(fns):
    n = len(fns); barrier = threading.Barrier(n); results = [None]*n
    def wrap(i):
        try: barrier.wait(); results[i] = fns[i]()
        except Exception as e: results[i] = ("ERR", str(e))
    ts = [threading.Thread(target=wrap, args=(i,)) for i in range(n)]
    [t.start() for t in ts]; [t.join() for t in ts]
    return results

VICTIM_ADDR_ID = 503      # 属 user 545 的默认地址
OI_DONE, OI_PAID = 516, 468  # COMPLETED / PAID 订单明细
REVIEW_BASE = dbv("SELECT COUNT(*) FROM review")
SECKILL_STOCK_BASE = dbv("SELECT seckill_stock FROM seckill_activity WHERE id=6")

log(f"=== rtx_ 深挖轮 RUNID={RUNID} BASE={BASE} DB={DB} ===")
log(f"基线: review_cnt={REVIEW_BASE} act6_stock={SECKILL_STOCK_BASE}")

# ============================================================
# BIZ-23 地址 IDOR：attacker 对 victim 地址 update/remove/setDefault
# ============================================================
log("\n--- BIZ-23 地址 IDOR ---")
_, atk_tk, atk_id = reg("addr")
before = db(f"SELECT receiver, phone, is_default FROM address WHERE id={VICTIM_ADDR_ID}")[0]
r1 = http("PUT", f"/api/addresses/{VICTIM_ADDR_ID}", token=atk_tk, body={
    "receiver": "黑客", "phone": "19999999999", "province": "四川省", "city": "成都市",
    "district": "武侯区", "detail": "被篡改", "inColdZone": 0, "isDefault": 0})
r2 = http("DELETE", f"/api/addresses/{VICTIM_ADDR_ID}", token=atk_tk)
r3 = http("PUT", f"/api/addresses/{VICTIM_ADDR_ID}/default", token=atk_tk)
after = db(f"SELECT receiver, phone, is_default FROM address WHERE id={VICTIM_ADDR_ID}")[0]
guard("BIZ-23", denied(r1) and denied(r2) and denied(r3) and before == after,
      f"PUT={r1[1].get('code')} DEL={r2[1].get('code')} DEF={r3[1].get('code')} 地址未变={before==after}")
if not (denied(r1) and denied(r2) and denied(r3) and before == after):
    finding("BIZ-23", "高", f"/api/addresses/{VICTIM_ADDR_ID}", "横向 IDOR 改/删/设默认他人地址",
            "接受未授权修改", str(r1+r2+r3), "用户地址数据被篡改/删除", "update/remove 缺 getOwned 校验", "全部走 getOwned(userId, addressId)")

# ============================================================
# BIZ-24 评价链：IDOR / 状态机 / rating 越界 / 对照组
# ============================================================
log("\n--- BIZ-24 评价链 ---")
s, d = http("POST", "/api/auth/login", body={"username": "shop", "password": "123456"})
# victim：需要一个非 COMPLETED 订单的本人——直接注册新用户无既有订单，改用状态机探针：
# attacker 对别人(他人 order_item 516)评价 → 拒；对 PAID 明细评价（需要本人）→ 拒也成立（先撞归属）。
# 为覆盖状态机，给 attacker 下一单并模拟发货收货前评价。
r_idor = http("POST", "/api/reviews", token=atk_tk, body={"orderItemId": OI_DONE, "rating": 5, "content": "红队", "anonymous": 0})
guard("BIZ-24a", denied(r_idor), f"评价他人明细 code={r_idor[1].get('code')} msg={str(r_idor[1].get('message'))[:40]}")
# rating 越界（attacker 无权明细也行，Bean Validation 先拦；再借下单买家试 service 层）
_, buy_tk, buy_id = reg("buy")
buy_addr = mk_addr(buy_tk)
s, d = http("POST", "/api/orders", token=buy_tk, body={"addressId": buy_addr, "productId": 7, "quantity": 1, "remark": "rtx"})
order_no = d["data"]["orderNo"] if ok((s, d)) else None
guard("BIZ-24-prep", order_no is not None, f"下单 {order_no}")
oi_id = dbv(f"SELECT id FROM order_item WHERE order_id=(SELECT id FROM `order` WHERE order_no='{order_no}') LIMIT 1")
r_oob = http("POST", "/api/reviews", token=buy_tk, body={"orderItemId": oi_id, "rating": 6, "content": "越界", "anonymous": 0})
r_oob2 = http("POST", "/api/reviews", token=buy_tk, body={"orderItemId": oi_id, "rating": 0, "content": "越界", "anonymous": 0})
guard("BIZ-24b", denied(r_oob) and denied(r_oob2), f"rating=6 code={r_oob[1].get('code')} rating=0 code={r_oob2[1].get('code')}")
# 状态机：PENDING 订单明细不能评价
r_state = http("POST", "/api/reviews", token=buy_tk, body={"orderItemId": oi_id, "rating": 5, "content": "未收货", "anonymous": 0})
guard("BIZ-24c", denied(r_state), f"PENDING 评价 code={r_state[1].get('code')} msg={str(r_state[1].get('message'))[:40]}")
# 对照组：模拟发货→收货→评价成功→清理
http("POST", f"/api/orders/{order_no}/pay", token=buy_tk, body={"channel": "ALIPAY"}) if False else None
db(f"UPDATE `order` SET status='DELIVERED' WHERE order_no='{order_no}'")
r_ok = http("POST", "/api/reviews", token=buy_tk, body={"orderItemId": oi_id, "rating": 5, "content": "rtx对照组", "anonymous": 0})
dup = http("POST", "/api/reviews", token=buy_tk, body={"orderItemId": oi_id, "rating": 4, "content": "重复", "anonymous": 0})
guard("BIZ-24d", accepted(r_ok) and denied(dup), f"正常评价 code={r_ok[1].get('code')} 重复评价 code={dup[1].get('code')}")
db(f"DELETE FROM review WHERE order_item_id={oi_id}")
after_cnt = dbv("SELECT COUNT(*) FROM review")
guard("BIZ-24-cleanup", after_cnt == REVIEW_BASE, f"review 恢复基线 {after_cnt}=={REVIEW_BASE}")

# ============================================================
# BIZ-25 秒杀：场次外 / 未开始 / 限购并发 / 取消释放
# ============================================================
log("\n--- BIZ-25 秒杀 ---")
_, sk_tk, sk_id = reg("seckill")
sk_addr = mk_addr(sk_tk)
r_end = http("POST", "/api/seckills/6/kill", token=sk_tk, body={"addressId": sk_addr})   # 已结束 21:00
r_future = http("POST", "/api/seckills/2/kill", token=sk_tk, body={"addressId": sk_addr}) # 明天开始
guard("BIZ-25a", denied(r_end) and denied(r_future),
      f"已结束 code={r_end[1].get('code')} msg={str(r_end[1].get('message'))[:30]} 未开始 code={r_future[1].get('code')}")
# 临时把活动 6 调成进行中
db("UPDATE seckill_activity SET start_time=DATE_SUB(NOW(), INTERVAL 10 MINUTE), end_time=DATE_ADD(NOW(), INTERVAL 50 MINUTE) WHERE id=6")
stock_pre = dbv("SELECT seckill_stock FROM seckill_activity WHERE id=6")
def kill_one(_i):
    return http("POST", "/api/seckills/6/kill", token=sk_tk, body={"addressId": sk_addr})
rs = conc([lambda i=i: kill_one(i) for i in range(4)])
succ = [r for r in rs if ok(r)]
my_orders = dbv(f"SELECT COUNT(*) FROM seckill_order WHERE activity_id=6 AND user_id={sk_id}")
stock_after = dbv("SELECT seckill_stock FROM seckill_activity WHERE id=6")
guard("BIZ-25b", len(succ) == 1 and my_orders == 1 and stock_after == stock_pre - 1,
      f"4并发 成功={len(succ)} seckill_order={my_orders} stock {stock_pre}->{stock_after}")
# 取消释放后再抢（对照组）：取消秒杀订单 → 名额释放 → 可再抢
if succ:
    order_no_sk = succ[0][1]["data"]["orderNo"]
    r_cancel = http("POST", f"/api/orders/{order_no_sk}/cancel", token=sk_tk)
    r_again = http("POST", "/api/seckills/6/kill", token=sk_tk, body={"addressId": sk_addr})
    guard("BIZ-25c", accepted(r_cancel) and ok(r_again), f"取消={r_cancel[1].get('code')} 再抢={r_again[1].get('code')}")
    order_no_sk2 = r_again[1]["data"]["orderNo"] if ok(r_again) else None
    # 清理：取消第二个订单 + 删除 seckill_order 记录 + 恢复库存与时间
    if order_no_sk2: http("POST", f"/api/orders/{order_no_sk2}/cancel", token=sk_tk)
    db(f"DELETE FROM seckill_order WHERE activity_id=6 AND user_id={sk_id}")
    db(f"UPDATE seckill_activity SET seckill_stock={SECKILL_STOCK_BASE}, start_time='2026-10-29 17:00:00', end_time='2026-10-29 21:00:00' WHERE id=6")
else:
    db(f"UPDATE seckill_activity SET seckill_stock={SECKILL_STOCK_BASE}, start_time='2026-10-29 17:00:00', end_time='2026-10-29 21:00:00' WHERE id=6")
# 订单残留：秒杀/评价订单全部取消（CANCELLED 保留可接受，但纪律要 remain=0 → 删）
# 先回补下单扣减的库存，再删订单明细/订单（DB 直删不走 cancel 不会自动回补）
db(f"UPDATE product p SET p.stock = p.stock + (SELECT IFNULL(SUM(oi.quantity),0) FROM order_item oi JOIN `order` o ON o.id=oi.order_id WHERE o.user_id IN ({sk_id},{buy_id},{atk_id}) AND oi.product_id=p.id)")
db(f"DELETE oi FROM order_item oi JOIN `order` o ON o.id=oi.order_id WHERE o.user_id IN ({sk_id},{buy_id},{atk_id})")
db(f"DELETE FROM `order` WHERE user_id IN ({sk_id},{buy_id},{atk_id})")
# 只删本 run 探针用户产生的评价，不做全局孤儿清理（历史悬空数据归属不明，避免误伤）
db(f"DELETE FROM review WHERE user_id IN ({sk_id},{buy_id},{atk_id})")
db(f"DELETE FROM cart_item WHERE user_id IN ({sk_id},{buy_id},{atk_id})")
sk_stock_final = dbv("SELECT seckill_stock FROM seckill_activity WHERE id=6")
guard("BIZ-25-cleanup", sk_stock_final == SECKILL_STOCK_BASE, f"act6 stock 恢复 {sk_stock_final}=={SECKILL_STOCK_BASE}")

# ============================================================
# BIZ-26 上传防护：买家角色拒 / 伪 PNG 魔数拒
# ============================================================
log("\n--- BIZ-26 上传防护 ---")
png = bytes.fromhex("89504e470d0a1a0a0000000d4948445200000001000000010806000000")  # 非完整 PNG 魔数+残体
evil_html = b"<html><script>alert(1)</script></html>"  # HTML 内容伪装
def mp_upload(path, token, content, ctype, fname):
    boundary = "----rtx" + uuid.uuid4().hex
    body = (f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{fname}\"\r\n"
            f"Content-Type: {ctype}\r\n\r\n").encode() + content + f"\r\n--{boundary}--\r\n".encode()
    return http("POST", path, token=token, raw_body=body,
                headers={"Content-Type": f"multipart/form-data; boundary={boundary}"})
r_role = mp_upload("/api/upload/image", atk_tk, png, "image/png", "a.png")
guard("BIZ-26a", denied(r_role), f"买家上传 code={r_role[0]}/{r_role[1].get('code')} msg={str(r_role[1].get('message'))[:40]}")
r_fake = mp_upload("/api/upload/report", s if False else None, evil_html, "image/png", "evil.png")  # 占位
# 商家登录传伪 PNG
r_m = http("POST", "/api/auth/login", body={"username": "shop", "password": "123456"})
m_tk = r_m[1]["data"]["token"] if ok(r_m) else None
if m_tk:
    r_fake = mp_upload("/api/upload/report", m_tk, evil_html, "image/png", "evil.png")
    guard("BIZ-26b", denied(r_fake), f"商家传伪PNG code={r_fake[1].get('code')} msg={str(r_fake[1].get('message'))[:40]}")
else:
    guard("BIZ-26b", False, "商家登录失败，未测")

# ============================================================
# BIZ-27 购物车边界：0 / 负数 / 预售商品
# ============================================================
log("\n--- BIZ-27 购物车边界 ---")
r0 = http("POST", "/api/cart", token=atk_tk, body={"productId": 7, "quantity": 0})
rn = http("POST", "/api/cart", token=atk_tk, body={"productId": 7, "quantity": -3})
presale_pid = dbv("SELECT product_id FROM presale_activity WHERE status=1 AND end_time>NOW() LIMIT 1")
rp = http("POST", "/api/cart", token=atk_tk, body={"productId": presale_pid, "quantity": 1}) if presale_pid else (None, {"code": -99})
guard("BIZ-27", denied(r0) and denied(rn) and (presale_pid is None or denied(rp)),
      f"qty0={r0[1].get('code')} qty-3={rn[1].get('code')} 预售(p{presale_pid})={rp[1].get('code')}")
r_big = http("POST", "/api/cart", token=atk_tk, body={"productId": 7, "quantity": 99999})
big_qty = dbv(f"SELECT quantity FROM cart_item WHERE user_id={atk_id} LIMIT 1")
stock7 = dbv("SELECT stock FROM product WHERE id=7")
guard("BIZ-27b", accepted(r_big) and big_qty is not None and big_qty <= stock7,
      f"qty99999 code={r_big[1].get('code')} 落库={big_qty} <= stock={stock7}（后端 LEAST 自动封顶）")

# ============================================================
# BIZ-28 通知 IDOR：attacker 标记 victim 的通知已读
# ============================================================
log("\n--- BIZ-28 通知 IDOR ---")
notif_victim = db("SELECT id, user_id, is_read FROM notification WHERE user_id=545 AND is_read=0 ORDER BY id LIMIT 1")
if notif_victim and notif_victim[0] and notif_victim[0][0]:
    nid, nuid, nread = notif_victim[0]
    r_n = http("PUT", f"/api/notifications/{nid}/read", token=atk_tk)
    nread_after = dbv(f"SELECT is_read FROM notification WHERE id={nid}")
    guard("BIZ-28", denied(r_n) and nread_after == int(nread) if nread else denied(r_n),
          f"标记他人通知 code={r_n[1].get('code')} is_read {nread}->{nread_after}")
else:
    guard("BIZ-28", True, "无可用的 victim 未读通知，跳过（无攻击面样本）")

# ============================================================
# 收尾核查
# ============================================================
log("\n--- 收尾 ---")
final_review = dbv("SELECT COUNT(*) FROM review")
final_addr = db(f"SELECT receiver, phone, is_default FROM address WHERE id={VICTIM_ADDR_ID}")[0]
final_sk = dbv("SELECT seckill_stock FROM seckill_activity WHERE id=6")
guard("FINAL", final_review == REVIEW_BASE and final_addr == before and final_sk == SECKILL_STOCK_BASE,
      f"review {final_review}/{REVIEW_BASE} addr不变={final_addr==before} act6stock {final_sk}/{SECKILL_STOCK_BASE}")
log(f"\n=== 完成：{len(findings)} 个 finding ===")
