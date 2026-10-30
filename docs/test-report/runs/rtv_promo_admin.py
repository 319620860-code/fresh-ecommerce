#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
红队自检 · 第 N+1 轮（前缀 rtv_）：多券叠加 / 积分抵扣竞态 / 同券并发核销 / admin 越权 / 发票 IDOR / 运费回归
仅对 Java 真后端（8091 / 库 fresh_ecommerce_rt14）取证，不改任何源码。
纪律：并发看副作用（DB 计数/状态/余额），不看 HTTP 200；探针自清理 remain=0。
"""
import json, urllib.request, urllib.error, subprocess, threading, random, string, os

BASE = os.environ.get("RT_BASE", "http://127.0.0.1:8091")
DB = os.environ.get("RT_DB", "fresh_ecommerce_rt14")
MYSQL = ["mysql", "-h127.0.0.1", "-P3306", "-uroot", "-p123456", "--default-character-set=utf8", DB, "-N", "-e"]
PROD = 7                      # 散养土鸡蛋 ¥35.80，非预售非冷链
RUNID = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
REG_SEQ = [0]
LOG_PATH = os.path.join(os.path.dirname(__file__), "20261029-redteam-promo-admin.log")

findings = []
def log(*a):
    line = " ".join(str(x) for x in a)
    with open(LOG_PATH, "a", encoding="utf-8") as f:
        f.write(line + "\n")
    print(line)
def finding(tag, sev, endpoint, attack, phenom, evidence, loss, root, fix, status="待复核"):
    findings.append((tag, sev, endpoint, attack, phenom, evidence, loss, root, fix, status))
    log(f"[FIND] {tag} | {sev} | {endpoint} | {attack} | {phenom} | {evidence} | 资损={loss} | 根因={root} | 修法={fix} | {status}")

def db(q):
    try:
        out = subprocess.run(MYSQL + [q], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=30).stdout
        return [ln.rstrip("\n").split("\t") for ln in out.splitlines()]
    except Exception as e:
        return [["ERR", str(e)]]
def dbv(q):
    r = db(q)
    return r[0][0] if r and r[0] else None

def http(method, path, token=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, method=method)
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
def ok(r):
    return r[1].get("code") == 200 and r[1].get("data") is not None

def reg(tag):
    REG_SEQ[0] += 1
    u = f"rtv_{tag}_{RUNID}_{REG_SEQ[0]}"
    s, d = http("POST", "/api/auth/register", body={"username": u, "password": "123456", "nickName": u, "phone": "139" + str(random.randint(10**7, 10**8-1))})
    s2, d2 = http("POST", "/api/auth/login", body={"username": u, "password": "123456"})
    if ok((s2, d2)):
        return u, d2["data"]["token"], d2["data"]["user"]["id"]
    log(f"[reg] FAIL {u}"); return u, None, None

def mk_addr(tk, city="成都市"):
    s, d = http("POST", "/api/addresses", token=tk, body={
        "receiver": "测", "phone": "13800000000", "province": "四川省", "city": city,
        "district": "武侯区", "detail": "科华北路66号", "latitude": 30.5789, "longitude": 103.9476, "inColdZone": 1})
    return d["data"] if ok((s, d)) else None

def grant_coupon(uid, tpl_id):
    code = "RTV" + "".join(random.choices(string.ascii_uppercase + string.digits, k=10))
    db(f"INSERT INTO user_coupon (user_id, template_id, coupon_code, status, claimed_at, expire_at, created_at) "
       f"VALUES ({uid}, {tpl_id}, '{code}', 'UNUSED', NOW(), DATE_ADD(NOW(), INTERVAL 7 DAY), NOW())")
    return dbv(f"SELECT id FROM user_coupon WHERE coupon_code='{code}'")

def conc(fns):
    n = len(fns); barrier = threading.Barrier(n); results = [None]*n
    def wrap(i):
        try: barrier.wait(); results[i] = fns[i]()
        except Exception as e: results[i] = ("ERR", str(e))
    ts = [threading.Thread(target=wrap, args=(i,)) for i in range(n)]
    [t.start() for t in ts]; [t.join() for t in ts]
    return results

# ================= probes =================
def p17_same_coupon_race():
    log("\n===== BIZ-17 同一张券 N=6 并发核销 =====")
    u, tk, uid = reg("c17")
    addr = mk_addr(tk)
    ucid = grant_coupon(uid, 3)          # 满99减15
    stock0 = int(dbv(f"SELECT stock FROM product WHERE id={PROD}"))
    log(f"[setup] uid={uid} ucid={ucid} stock0={stock0}")
    def fire():
        return http("POST", "/api/orders", token=tk, body={
            "productId": PROD, "quantity": 3, "addressId": addr, "couponId": ucid})
    res = conc([fire]*6)
    codes = [r[1].get("code") for r in res]
    succ = [r for r in res if ok(r)]
    uc_status = dbv(f"SELECT status FROM user_coupon WHERE id={ucid}")
    used_orders = dbv(f"SELECT COUNT(*) FROM `order` WHERE user_id={uid} AND coupon_id={ucid}")
    disc = dbv(f"SELECT MAX(coupon_discount) FROM `order` WHERE user_id={uid} AND coupon_id={ucid}")
    stock1 = int(dbv(f"SELECT stock FROM product WHERE id={PROD}"))
    log(f"[P17] codes={codes} 成功单={len(succ)} 券状态={uc_status} 带券订单数={used_orders} 最大抵扣={disc} stock {stock0}->{stock1}")
    if uc_status == "USED" and int(used_orders) == 1 and len(succ) == 1 and stock1 == stock0 - 3:
        finding("BIZ-17", "低", "POST /api/orders (couponId)", "同券 N=6 并发下单",
                "恰好 1 单享 15 元抵扣，其余 5 单 CAS 拒绝且回滚（库存还原）",
                f"succ=1/6 uc=USED used_orders=1 disc={disc} stock还原={stock1==stock0-3}", "无",
                "markUsed CAS(eq status=UNUSED)+事务回滚", "无需修复（防护有效）", "防护有效")
    else:
        finding("BIZ-17", "高", "POST /api/orders (couponId)", "同券 N=6 并发下单",
                f"疑似重复核销：成功={len(succ)} 券={uc_status} 带券单={used_orders}",
                f"codes={codes} stock {stock0}->{stock1}", "同券多单抵扣",
                "markUsed 非CAS或事务缺失", "核销加 status=UNUSED 条件+失败回滚", "需修复")
    return stock0, stock1

def p18_points_race():
    log("\n===== BIZ-18 积分余额 N=4 并发抵扣 =====")
    u, tk, uid = reg("c18")
    addr = mk_addr(tk)
    db(f"UPDATE user SET points=100 WHERE id={uid}")
    def fire():
        return http("POST", "/api/orders", token=tk, body={
            "productId": PROD, "quantity": 1, "addressId": addr, "usePoints": True})
    res = conc([fire]*4)
    codes = [r[1].get("code") for r in res]
    succ = [r for r in res if ok(r)]
    bal = int(dbv(f"SELECT points FROM user WHERE id={uid}"))
    spend_rows = dbv(f"SELECT COUNT(*) FROM points_ledger WHERE user_id={uid} AND change_type='SPEND'")
    spend_sum = dbv(f"SELECT COALESCE(SUM(points),0) FROM points_ledger WHERE user_id={uid} AND change_type='SPEND'")
    neg = dbv(f"SELECT COUNT(*) FROM points_ledger WHERE user_id={uid} AND balance<0")
    log(f"[P18] codes={codes} 成功单={len(succ)} 余额={bal} SPEND行={spend_rows} SPEND合计={spend_sum} 负balance行={neg}")
    if bal == 0 and spend_rows == "1" and spend_sum == "100" and neg == "0" and len(succ) == 1:
        finding("BIZ-18", "低", "POST /api/orders (usePoints)", "积分 N=4 并发抵扣(余额100)",
                "恰好 1 单成功扣 100 分，其余 3 单 CAS 拒绝（余额不足）回滚；无负余额",
                f"bal=0 SPEND=1行/100分 neg=0 succ=1/4", "无",
                "spendPoints CAS(WHERE points>=?) + 事务回滚 (R-03)", "无需修复（防护有效）", "防护有效")
    elif int(spend_sum or 0) > 100 or bal < 0:
        finding("BIZ-18", "高", "POST /api/orders (usePoints)", "积分 N=4 并发抵扣",
                f"积分超花：SPEND合计={spend_sum} 余额={bal}",
                f"codes={codes}", "积分超花", "扣分非CAS", "改原子扣减 WHERE points>=?", "需修复")
    else:
        finding("BIZ-18", "中", "POST /api/orders (usePoints)", "积分 N=4 并发抵扣",
                f"行为偏离预期需人工复核：bal={bal} SPEND={spend_rows}/{spend_sum} succ={len(succ)}",
                f"codes={codes}", "待定", "待定", "待定", "待复核")

def p19_stacking():
    log("\n===== BIZ-19 多券叠加（两张满减券→仅最优一张） =====")
    u, tk, uid = reg("c19")
    addr = mk_addr(tk)
    uc3 = grant_coupon(uid, 3)      # 满99减15
    uc4 = grant_coupon(uid, 4)      # 满199减40
    s, d = http("POST", "/api/orders", token=tk, body={
        "productId": PROD, "quantity": 6, "addressId": addr, "couponIds": [uc3, uc4]})
    if not ok((s, d)):
        log(f"[P19] 下单失败 msg={d.get('message')}")
        finding("BIZ-19", "中", "POST /api/orders (couponIds)", "多券叠加", f"下单被拒：{d.get('message')}",
                f"uc3={uc3} uc4={uc4}", "无（功能不可用）", "多券入口被禁用或校验过严", "确认产品口径", "待复核")
        return
    o = d["data"]
    st3 = dbv(f"SELECT status FROM user_coupon WHERE id={uc3}")
    st4 = dbv(f"SELECT status FROM user_coupon WHERE id={uc4}")
    disc = dbv(f"SELECT discount_amount, pay_amount FROM `order` WHERE order_no='{o['orderNo']}'")
    log(f"[P19] 订单{o['orderNo']} pay={o.get('payAmount')} 券3={st3} 券4={st4} DB[discount,pay]={disc}")
    # 期望：仅 40 元最优满减生效；uc3 仍 UNUSED
    if st4 == "USED" and st3 == "UNUSED" and abs(float(o.get("payAmount", 0)) - 174.80) < 0.01:
        finding("BIZ-19", "低", "POST /api/orders (couponIds)", "两张满减券叠加",
                "同类券取最优（40 元），另一张保持 UNUSED，未双重抵扣",
                f"pay=174.80(214.80-40) uc3=UNUSED uc4=USED", "无",
                "calculate 同类取最优一张", "无需修复（设计如此且实现正确）", "防护有效")
    else:
        finding("BIZ-19", "高", "POST /api/orders (couponIds)", "多券叠加",
                f"疑似超发：pay={o.get('payAmount')} 券状态3={st3}/4={st4}",
                f"DB={disc}", "多券双重抵扣", "calculate 未按同类取最优", "同类取最优+封顶", "需修复")

def p20_admin_matrix():
    log("\n===== BIZ-20 USER/MERCHANT token 打 admin 端点矩阵 =====")
    u, tk_u, uid = reg("c20")
    s, d = http("POST", "/api/auth/login", body={"username": "shop", "password": "123456"})
    tk_m = d["data"]["token"] if ok((s, d)) else None
    eps = [
        ("GET",  "/api/admin/overview", None),
        ("GET",  "/api/admin/fulfillment/sla", None),
        ("POST", "/api/admin/coupons", {"name": "rtv越权券", "type": "FULL_REDUCTION", "threshold": 1, "amount": 1, "totalCount": 1, "perLimit": 1, "startAt": "2026-10-29 00:00:00", "endAt": "2026-11-29 23:59:59"}),
        ("POST", "/api/admin/points/expire-scan", None),
        ("POST", "/api/admin/member-level/review", {"userId": uid, "approve": True}),
    ]
    leaks = []
    for method, ep, body in eps:
        for who, tk in [("USER", tk_u), ("MERCHANT", tk_m)]:
            if tk is None: continue
            r = http(method, ep, token=tk, body=body)
            passed = not (r[1].get("code") == 200 and r[1].get("data") is not None) and not (r[1].get("code") == 200)
            # void 接口：code==200 即算通过 → 越权成功
            if r[1].get("code") == 200:
                leaks.append((who, method, ep))
            log(f"  [{'BLOCKED' if r[1].get('code') != 200 else '!!! LEAK'}] {who} {method} {ep} -> code={r[1].get('code')} msg={(r[1].get('message') or '')[:36]}")
    # 副作用核对：无 rtv 越权券被创建
    fake_coupon = dbv("SELECT COUNT(*) FROM coupon_template WHERE name LIKE '%rtv越权券%'")
    if not leaks and fake_coupon == "0":
        finding("BIZ-20", "低", "/api/admin/**", "USER/MERCHANT 越权打 admin 端点矩阵(5端点×2角色)",
                "全部被 @RequireRole+RoleInterceptor 拒绝，无副作用（未创建券）",
                f"leaks=0 fake_coupon=0", "无",
                "角色注解+拦截器统一校验", "无需修复（防护有效）", "防护有效")
    else:
        finding("BIZ-20", "P0-阻断", "/api/admin/**", "admin 越权",
                f"越权可达：{leaks} 越权券={fake_coupon}",
                "见上", "管理面接管", "角色校验缺失", "补 @RequireRole(ADMIN)", "需修复")

def p21_invoice_idor():
    log("\n===== BIZ-21 发票 IDOR =====")
    ua, tka, ida = reg("inv_a")
    ub, tkb, idb = reg("inv_b")
    addr = mk_addr(tka)
    s, d = http("POST", "/api/orders", token=tka, body={"productId": PROD, "quantity": 1, "addressId": addr})
    o = d["data"]; ono = o["orderNo"]
    s, d = http("POST", "/api/payments/create", token=tka, body={"orderId": o["id"]})
    pay_no = d["data"]["payNo"]
    http("POST", f"/api/payments/{pay_no}/confirm", token=tka)
    r1 = http("POST", "/api/invoices", token=tkb, body={"orderNo": ono, "type": "PERSONAL", "title": "越权抬头", "email": "x@x.com"})
    r2 = http("GET", f"/api/invoices/order/{ono}", token=tkb)
    r3 = http("POST", "/api/invoices", token=tka, body={"orderNo": ono, "type": "PERSONAL", "title": "本人抬头", "email": "a@a.com"})
    leak_apply = r1[1].get("code") == 200 and r1[1].get("data") is not None
    leak_read = ok(r2)
    ctrl = ok(r3)
    log(f"[P21] B申请开A票 code={r1[1].get('code')} msg={(r1[1].get('message') or '')[:30]} | B读A票 data={'有' if leak_read else '无'} | 对照A自开={ctrl}")
    if not leak_apply and not leak_read and ctrl:
        finding("BIZ-21", "低", "/api/invoices", "发票 IDOR（B 开/读 A 订单发票）",
                "申请被拒（订单不存在）+ 读取不可见 + 对照组（本人开票）成功",
                f"apply_code={r1[1].get('code')} read_null={not leak_read} ctrl={ctrl}", "无",
                "apply/byOrderNo 均按 userId 归属过滤", "无需修复（防护有效）", "防护有效")
    else:
        finding("BIZ-21", "高", "/api/invoices", "发票 IDOR",
                f"越权可达 apply={leak_apply} read={leak_read}",
                "", "他人开票信息泄露", "归属校验缺失", "按 userId 过滤", "需修复")

def p22_freight_regression():
    log("\n===== BIZ-22 运费回归（假城市 + 配送费口径） =====")
    u, tk, uid = reg("c22")
    addr_bad = mk_addr(tk, city="火星市")
    r_bad = http("POST", "/api/orders", token=tk, body={"productId": PROD, "quantity": 1, "addressId": addr_bad})
    addr_ok = mk_addr(tk, city="成都市")
    r_ok = http("POST", "/api/orders", token=tk, body={"productId": PROD, "quantity": 1, "addressId": addr_ok})
    bad_rejected = r_bad[1].get("code") != 200
    freight_ok = False
    if ok(r_ok):
        o = r_ok[1]["data"]
        pay = float(o.get("payAmount", 0)); total = float(o.get("totalAmount", 0)); fr = float(o.get("freightAmount", 0))
        freight_ok = abs((total + fr) - pay) < 0.01 and fr >= 0
        log(f"[P22] 正常单 pay={pay} total={total} freight={fr} 口径一致={freight_ok}")
    log(f"[P22] 火星市单 code={r_bad[1].get('code')} msg={(r_bad[1].get('message') or '')[:36]} 拒绝={bad_rejected}")
    if bad_rejected and freight_ok:
        finding("BIZ-22", "低", "POST /api/orders", "运费/配送区回归",
                "假城市（火星市）被显式拒绝（第十一轮修复保持）；正常单 pay=total+freight 口径成立",
                f"bad_rejected={bad_rejected} freight_ok={freight_ok}", "无",
                "calcFreight zone==null 显式拒绝 (R-13)", "无需修复（防护有效）", "防护有效")
    else:
        finding("BIZ-22", "高", "POST /api/orders", "运费/配送区回归",
                f"回归！假城市拒绝={bad_rejected} 运费口径={freight_ok}",
                "", "配送区绕过/运费错账", "calcFreight 回归", "复核 R-13 修复", "需修复")

# ================= main =================
def main():
    open(LOG_PATH, "w", encoding="utf-8").close()
    log(f"==== 红队 rtv_ 轮 · {DB} @ {BASE} · RUNID={RUNID} ====")
    stock0 = int(dbv(f"SELECT stock FROM product WHERE id={PROD}"))
    log(f"[base] product{PROD} stock={stock0}")
    p17_same_coupon_race()
    p18_points_race()
    p19_stacking()
    p20_admin_matrix()
    p21_invoice_idor()
    p22_freight_regression()

    # ---------- cleanup ----------
    log("\n===== cleanup =====")
    uids = db("SELECT id FROM user WHERE username LIKE 'rtv\\_%'")
    uids = [int(r[0]) for r in uids if r and r[0] and r[0].isdigit()]
    if uids:
        inu = ",".join(map(str, uids))
        db(f"DELETE oi FROM order_item oi JOIN `order` o ON oi.order_id=o.id WHERE o.user_id IN ({inu})")
        db(f"DELETE FROM order_refund WHERE user_id IN ({inu})")
        db(f"DELETE FROM invoice WHERE user_id IN ({inu})")
        db(f"DELETE FROM points_ledger WHERE user_id IN ({inu})")
        db(f"DELETE FROM payment WHERE user_id IN ({inu})")
        db(f"DELETE FROM `order` WHERE user_id IN ({inu})")
        db(f"DELETE FROM user_coupon WHERE user_id IN ({inu})")
        db(f"DELETE FROM address WHERE user_id IN ({inu})")
        db(f"DELETE FROM cart_item WHERE user_id IN ({inu})")
        db(f"DELETE FROM user WHERE id IN ({inu})")
    remain_u = dbv("SELECT COUNT(*) FROM user WHERE username LIKE 'rtv\\_%'")
    stock1 = int(dbv(f"SELECT stock FROM product WHERE id={PROD}"))
    if stock1 != stock0:
        db(f"UPDATE product SET stock={stock0} WHERE id={PROD}")
        log(f"[cleanup] product{PROD} stock {stock1} -> {stock0} (基线回写)")
    remain_u2 = dbv("SELECT COUNT(*) FROM user WHERE username LIKE 'rtv\\_%'")
    remain_inv = dbv("SELECT COUNT(*) FROM invoice WHERE user_id NOT IN (SELECT id FROM user)")
    log(f"[cleanup] rtv_ 用户 remain={remain_u}->{remain_u2} invoice孤儿={remain_inv}")
    log(f"\n===== 结论：{len(findings)} 条 =====")
    for f in findings:
        log(f"  {f[0]} | {f[1]} | {f[9]}")

if __name__ == "__main__":
    main()
