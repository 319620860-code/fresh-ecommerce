# -*- coding: utf-8 -*-
"""
站点全量测 · 红队业务/并发竞态自检 harness（参数化版）
纪律：并发看副作用、不看 HTTP 200。所有结论以 DB/状态计数证据为准。
仅授权目标：Java 真后端 + 可选 Node 内存镜像。
不改源码、不提交、不发布；只清理 rtc_ 前缀夹具。

用法:
  python redteam_harness.py                                       # 默认环境(本机 8091/3164, rt14 库, 产品7)
  python redteam_harness.py --java http://host:8091 --db mydb --product 12
  python redteam_harness.py --config myenv.json                   # JSON 完整覆盖默认值
  python redteam_harness.py --no-node                             # 只打 Java 真后端（无真实竞态镜像时可省）
  python redteam_harness.py --node http://host:3164 --no-cleanup  # 自定义镜像 + 跑完保留夹具

说明: --db 必须是 Java 真后端实际使用的数据库；DB 计数证据从它读取。
"""
import json, threading, subprocess, time, os, datetime, urllib.request, urllib.error, argparse

# ----------------------------- 默认配置（可被 --config / CLI 覆盖）-----------------------------
DEFAULTS = {
    "java_url": "http://localhost:8091",
    "node_url": "http://localhost:3164",
    "node_enabled": True,
    "db": "fresh_ecommerce_rt14",
    "mysql_bin": "mysql",
    "mysql_user": "root",
    "mysql_pass": "123456",
    "mysql_charset": "utf8",
    "product_id": 7,                 # 测试商品：非预售、非冷链、库存充足
    "merchant_lat": 30.5789,
    "merchant_lng": 103.9476,
    "coupon_template_id": 3,         # 测试优惠券模板
    "coupon_full": 99.0,             # 满
    "coupon_cut": 15.0,              # 减
    "coupon_qty": 3,                 # 触发“满减”所需的下单件数（按商品标价推算）
    "log_path": None,                # None -> <out_dir>/<RUNID>-redteam-business.log
    "out_dir": os.path.dirname(os.path.abspath(__file__)),
    "no_cleanup": False,
    # 端点路径（换项目时按需覆盖；{orderNo}/{payNo} 为占位符）
    "endpoints": {
        "register": "/api/auth/register",
        "login": "/api/auth/login",
        "address": "/api/addresses",
        "orders": "/api/orders",
        "order_cancel": "/api/orders/{orderNo}/cancel",
        "order_refund": "/api/orders/{orderNo}/refund/apply",
        "coupon_claim": "/api/coupons/claim",
        "coupon_my": "/api/coupons/my",
        "payment_create": "/api/payments/create",
        "payment_confirm": "/api/payments/{payNo}/confirm",
    },
}

RUNID = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
CFG = None
ARGS = None
RTC_UIDS = set()
RT = []
SNAP = {}
PROD_BEFORE = None
REG_SEQ = [0]

def build_cfg():
    d = dict(DEFAULTS)
    if ARGS.config:
        with open(ARGS.config, encoding="utf-8") as f:
            d.update(json.load(f))
    # 命令行显式覆盖（非 None 才覆盖；布尔项单独处理）
    for a in ["java_url", "node_url", "db", "mysql_bin", "mysql_user", "mysql_pass",
              "mysql_charset", "product_id", "merchant_lat", "merchant_lng",
              "coupon_template_id", "coupon_full", "coupon_cut", "coupon_qty",
              "out_dir", "endpoints"]:
        v = getattr(ARGS, a, None)
        if v is not None:
            d[a] = v
    if getattr(ARGS, "node_enabled") is False:
        d["node_enabled"] = False
    if getattr(ARGS, "no_cleanup"):
        d["no_cleanup"] = True
    if not d.get("log_path"):
        d["log_path"] = os.path.join(d["out_dir"], f"{RUNID}-redteam-business.log")
    return argparse.Namespace(**d)

def ep(base, key, **kw):
    path = CFG.endpoints[key]
    if kw:
        path = path.format(**kw)
    return base + path

def mysql_base():
    return [CFG.mysql_bin, f"-u{CFG.mysql_user}", f"-p{CFG.mysql_pass}",
            f"--default-character-set={CFG.mysql_charset}", "-N", "-B", CFG.db]

def db(q):
    try:
        out = subprocess.run(mysql_base() + ["-e", q], capture_output=True, text=True, timeout=30)
        if out.returncode != 0:
            return ("DBERR", out.stderr.strip())
        return [tuple(x.split("\t")) for x in out.stdout.splitlines()]
    except Exception as e:
        return ("ERR", str(e))

def dbv(q):
    r = db(q)
    if isinstance(r, list) and r and r[0]:
        return r[0][0]
    return None

def http(method, url, token=None, body=None, timeout=30):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            raw = r.read().decode("utf-8", "ignore")
            try: d = json.loads(raw)
            except: d = None
            return r.status, d, raw
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try: d = json.loads(raw)
        except: d = None
        return e.code, d, raw
    except Exception as e:
        return 0, None, str(e)

def ok(r):
    """业务成功：code==200 且 data 非空（Java/Node 业务错误也走 HTTP200+code500）"""
    return bool(r[1] and r[1].get("code") == 200 and r[1].get("data") is not None)

def log(msg):
    ts = datetime.datetime.now().strftime("%H:%M:%S")
    line = f"[{ts}] {msg}"
    print(line)
    with open(CFG.log_path, "a", encoding="utf-8") as f:
        f.write(line + "\n")

def reg(base, tag, idx):
    REG_SEQ[0] += 1
    uname = f"rtc_{tag}_{idx}_{RUNID}_{REG_SEQ[0]}"
    phone = "13" + str(idx).zfill(9)
    r = http("POST", ep(base, "register"),
             body={"username": uname, "password": "rt123456", "nickname": "x", "phone": phone, "role": "USER"})
    if r[0] != 200 or not r[1] or not r[1].get("data"):
        log(f"  [reg fail] {base} {uname} -> {r[0]} {str(r[1])[:120]}")
        return None
    uid = r[1]["data"]
    RTC_UIDS.add(uid)
    r2 = http("POST", ep(base, "login"), body={"username": uname, "password": "rt123456"})
    if r2[0] != 200 or not r2[1] or not r2[1].get("data"):
        return None
    return {"uid": uid, "token": r2[1]["data"]["token"], "uname": uname, "phone": phone}

def mk_addr(base, token, idx, cold=False):
    body = {"receiver": "测试", "phone": "139" + str(idx).zfill(8), "province": "四川省",
            "city": "成都市", "district": "武侯区", "detail": "测试路1号",
            "latitude": CFG.merchant_lat, "longitude": CFG.merchant_lng}
    if cold:
        body["inColdZone"] = 1
    r = http("POST", ep(base, "address"), token, body)
    if not ok(r):
        log(f"  [addr fail] {r[0]} {str(r[1])[:120]}")
        return None
    aid = r[1]["data"]
    if isinstance(aid, dict):
        aid = aid.get("id")
    return aid

def conc(fns):
    n = len(fns)
    barrier = threading.Barrier(n)
    results, lock = [], threading.Lock()
    def runner(i):
        barrier.wait()
        try:
            res = fns[i]()
        except Exception as e:
            res = (0, None, str(e))
        with lock:
            results.append(res)
    ts = [threading.Thread(target=runner, args=(i,)) for i in range(n)]
    for t in ts: t.start()
    for t in ts: t.join()
    return results

def finding(fid, sev, endpoint, attack, phenomenon, evidence, impact, root, fix, status):
    RT.append(dict(id=fid, sev=sev, endpoint=endpoint, attack=attack, phenomenon=phenomenon,
                   evidence=evidence, impact=impact, root=root, fix=fix, status=status))
    log(f"  >> 发现 {fid} [{sev}] {endpoint} | {attack} | {phenomenon} | 证据:{evidence}")

# ---------- P1 金额篡改 ----------
def p1_price_tamper(base, tag):
    log(f"\n### P1 金额篡改 @ {base}")
    u = reg(base, tag, 1)
    if not u: return
    a = mk_addr(base, u["token"], 1)
    if a is None: return
    forged = {"addressId": a, "productId": CFG.product_id, "quantity": 1, "price": 0.01,
              "totalAmount": 0.01, "payAmount": 0.01, "freightAmount": 0, "couponDiscount": 999}
    r = http("POST", ep(base, "orders"), u["token"], forged)
    log(f"  携带伪造金额下单 -> {r[0]} code={r[1].get('code') if r[1] else '?'} {str(r[1])[:140]}")
    if ok(r):
        ono = r[1]["data"].get("orderNo")
        pay = r[1]["data"].get("payAmount")
        if base == CFG.java_url and ono:
            v = dbv(f"SELECT pay_amount FROM `order` WHERE order_no='{ono}'")
            if v is not None:
                pay = float(v)
        pp = dbv(f"SELECT price FROM product WHERE id={CFG.product_id}")
        log(f"  实际支付额 payAmount={pay} (商品{PFG()}标价 {pp})")
        try:
            if float(pay) < (float(pp or 0) * 0.5):
                finding("BIZ-01", "P0", f"{base}/api/orders", "下单携带客户端 price/payAmount/totalAmount",
                        "服务端采信客户端金额字段，实际支付额被压低", f"pay_amount={pay}",
                        "任意订单近乎免费", f"{base} OrderService 未丢弃请求体金额字段",
                        "服务端一律按 product.price 重算，忽略请求中的金额类字段", "已确认")
            else:
                log(f"  [防护有效] 服务端重算金额，pay_amount={pay}")
        except Exception as e:
            log(f"  [parse fail] {e}")
    else:
        log(f"  [未触发] 下单被拒(code={r[1].get('code') if r[1] else r[0]})，需先确认下单链路可用")

def PFG():
    return CFG.product_id

# ---------- P2 越权 IDOR ----------
def p2_idor(base, tag):
    log(f"\n### P2 越权/IDOR @ {base}")
    a_user = reg(base, tag + "A", 1)
    a_addr = mk_addr(base, a_user["token"], 1)
    if a_addr is None: return
    r = http("POST", ep(base, "orders"), a_user["token"], {"addressId": a_addr, "productId": CFG.product_id, "quantity": 1})
    onoA = r[1]["data"].get("orderNo") if ok(r) else None
    log(f"  A 下单 -> {r[0]} code={r[1].get('code') if r[1] else '?'} orderNo={onoA}")
    b_user = reg(base, tag + "B", 2)
    b_addr = mk_addr(base, b_user["token"], 2)
    if onoA:
        for method, key, body in [
            ("GET", "orders", None),
            ("POST", "order_refund", {"reason": "x" * 15}),
            ("POST", "order_cancel", None),
        ]:
            if key == "orders":
                path = ep(base, "orders") + "/" + onoA
            else:
                path = ep(base, key, orderNo=onoA)
            rr = http(method, path, b_user["token"], body)
            leaked = ok(rr)
            log(f"  B 打 A 的 {method} {path} -> code={rr[1].get('code') if rr[1] else rr[0]} leaked={leaked} {str(rr[1])[:100]}")
            if leaked:
                finding("BIZ-02", "P1", path, "跨用户令牌访问他人订单",
                        "B 凭自己令牌读取/操作 A 的订单数据成功（越权）",
                        f"HTTP code 200 且返回了 A 的订单数据", "越权查看/退款他人订单",
                        f"{base} 订单接口未校验 order.userId==当前用户", "按 orderNo 查单时强制比对 userId", "已确认")
    # 清除 A 的频控窗口（取消 A 自己刚下的单），再测地址/商品归属（否则被频控拦截，无法判定归属校验）
    if onoA:
        http("POST", ep(base, "order_cancel", orderNo=onoA), a_user["token"])
    if b_addr is not None:
        rr = http("POST", ep(base, "orders"), a_user["token"], {"addressId": b_addr, "productId": CFG.product_id, "quantity": 1})
        created = ok(rr)
        log(f"  A 令牌 + B 地址下单 -> code={rr[1].get('code') if rr[1] else rr[0]} created={created} {str(rr[1])[:100]}")
        if created:
            finding("BIZ-03", "P2", f"{base}/api/orders", "用他人 addressId 下单",
                    "服务端未校验 address.userId==下单人，可把商品寄到任意地址",
                    f"HTTP200 成功创建订单", "地址归属失控",
                    f"{base} OrderService 未校验地址归属", "下单前校验 address.userId==uid", "待复核")
    rr = http("POST", ep(base, "orders"), a_user["token"], {"addressId": a_addr, "productId": 999999, "quantity": 1})
    created = ok(rr)
    log(f"  productId=999999 -> code={rr[1].get('code') if rr[1] else rr[0]} created={created} {str(rr[1])[:100]}")
    if created:
        finding("BIZ-04", "P2", f"{base}/api/orders", "productId 越界",
                "不存在的商品 id 被接受并下单", f"HTTP200", "非法商品下单",
                f"{base} 商品存在性校验缺失", "校验 product 存在且在售", "待复核")

# ---------- P3 边界 quantity (Java only) ----------
def p3_boundary(base, tag):
    log(f"\n### P3 入参边界(quantity) @ {base}")
    for qv in [0, -1, 1.5, 99999]:
        u = reg(base, tag, abs(hash(str(qv))) % 100000)
        a = mk_addr(base, u["token"], 1)
        if a is None: continue
        before = dbv(f"SELECT COUNT(*) FROM `order` WHERE user_id={u['uid']}") or 0
        rr = http("POST", ep(base, "orders"), u["token"], {"addressId": a, "productId": CFG.product_id, "quantity": qv})
        after = dbv(f"SELECT COUNT(*) FROM `order` WHERE user_id={u['uid']}") or 0
        log(f"  quantity={qv} -> code={rr[1].get('code') if rr[1] else rr[0]} 订单 before={before} after={after} {str(rr[1])[:90]}")
        if ok(rr) and int(after) > int(before):
            finding("BIZ-05", "P2", f"{base}/api/orders", f"非法 quantity={qv}",
                    "边界值被接受并成功下单", f"HTTP200 且新增订单 {int(after)-int(before)}", "绕过数量限制",
                    f"{base} 数量校验未覆盖 {qv}", "数量必须为正整数且 <= 库存", "待复核")

# ---------- P4 库存超卖 race ----------
def p4_oversell_race(base, tag):
    log(f"\n### P4 库存超卖竞态 @ {base} (stock=1, N=8 并发同 SKU)")
    pid = CFG.product_id
    before = dbv(f"SELECT stock FROM product WHERE id={pid}")
    db(f"UPDATE product SET stock=1 WHERE id={pid}")
    log(f"  临时 stock(产品{pid}): {before} -> 1")
    users, fns = [], []
    for i in range(1, 9):
        u = reg(base, tag, i)
        if not u: continue
        a = mk_addr(base, u["token"], i)
        if a is None: continue
        users.append(u)
        body = {"addressId": a, "productId": pid, "quantity": 1}
        fns.append(lambda t=u["token"], b=body: http("POST", ep(base, "orders"), t, b))
    res = conc(fns)
    codes = [r[0] for r in res]
    succ = sum(1 for r in res if ok(r))
    time.sleep(1)
    stock_after = dbv(f"SELECT stock FROM product WHERE id={pid}")
    uids = ",".join(str(u["uid"]) for u in users) or "0"
    succ_orders = dbv(f"SELECT COUNT(*) FROM `order` WHERE user_id IN ({uids}) AND status<>'CANCELLED'") or 0
    succ_qty = dbv(f"SELECT COALESCE(SUM(oi.quantity),0) FROM order_item oi JOIN `order` o ON oi.order_id=o.id WHERE o.user_id IN ({uids}) AND oi.product_id={pid}") or 0
    log(f"  并发 HTTP: {codes}  业务成功数(ok)={succ}")
    log(f"  副作用: stock_after={stock_after} 成功订单数={succ_orders} 该SKU成功件数={succ_qty}")
    if int(succ_orders) > 1 or int(succ_qty) > 1 or (stock_after is not None and int(stock_after) < 0):
        finding("BIZ-06", "P0", f"{base}/api/orders", "N=8 并发对同一库存=1的SKU下单",
                "库存扣减非原子，出现超卖/负库存",
                f"stock_after={stock_after} 成功单数={succ_orders} 件数={succ_qty} (应 stock=0,单数<=1,件数<=1)",
                "库存击穿，1件卖出多份资损", f"{base} 库存校验与扣减非事务原子/无乐观锁",
                "库存扣减置于事务内 + 行级悲观锁/乐观锁 version", "已确认")
    else:
        log(f"  [防护有效-逻辑] stock_after={stock_after} 成功单数={succ_orders} <=1（注：Node 单线程无真实竞态，本探针仅 Java 有效）")
    db(f"UPDATE product SET stock={before} WHERE id={pid}")
    log(f"  已恢复 stock(产品{pid}) -> {before}")

# ---------- P5 优惠券超发 ----------
def p5_coupon(base, tag, concurrent):
    log(f"\n### P5 优惠券超发 @ {base} (template_id={CFG.coupon_template_id} per_limit=2, N=8)")
    u = reg(base, tag, 1)
    if not u: return
    if base == CFG.java_url:
        row = db(f"SELECT per_limit,total_count FROM coupon_template WHERE id={CFG.coupon_template_id}")
        tl = row[0] if isinstance(row, list) and row else (2, 9999)
        log(f"  template{CFG.coupon_template_id} per_limit={tl[0]}")
        before = dbv(f"SELECT COUNT(*) FROM user_coupon WHERE user_id={u['uid']} AND template_id={CFG.coupon_template_id}") or 0
        fns = [lambda t=u['token']: http("POST", ep(base, "coupon_claim"), t, {"templateId": CFG.coupon_template_id}) for _ in range(8)]
        res = conc(fns) if concurrent else [http("POST", ep(base, "coupon_claim"), u["token"], {"templateId": CFG.coupon_template_id}) for _ in range(8)]
        codes = [r[0] for r in res]
        time.sleep(0.5)
        after = dbv(f"SELECT COUNT(*) FROM user_coupon WHERE user_id={u['uid']} AND template_id={CFG.coupon_template_id}") or 0
        log(f"  领券 HTTP: {codes}")
        log(f"  副作用: user_coupon(该用户,模板{CFG.coupon_template_id}) before={before} after={after} (per_limit={tl[0]})")
        if int(after) > int(tl[0]):
            finding("BIZ-07", "P1", f"{base}/api/coupons/claim", "N=8 并发领同一 per_limit=2 的券",
                    "并发越过每人限领，超发优惠券", f"user_coupon 行数={after} > per_limit={tl[0]}",
                    "可批量囤券用于叠加/转售", f"{base} 领券校验与写入非原子",
                    "领券加行锁或 (user_id,template_id) 唯一约束+幂等", "已确认")
        else:
            log(f"  [防护有效] 实际领到 {after} 张 <= per_limit {tl[0]}")
    else:
        tl = (2, 9999)
        before = len((http("GET", ep(base, "coupon_my"), u["token"])[1] or {}).get("data") or [])
        for _ in range(8):
            http("POST", ep(base, "coupon_claim"), u["token"], {"templateId": CFG.coupon_template_id})
        time.sleep(0.3)
        after = len((http("GET", ep(base, "coupon_my"), u["token"])[1] or {}).get("data") or [])
        log(f"  Node 领券后 user coupon 数 before={before} after={after}")
        if after - before > int(tl[0]):
            finding("BIZ-07N", "P1", f"{base}/api/coupons/claim", "串行越 per_limit 领券",
                    "镜像端领券超发", f"delta={after-before} > per_limit={tl[0]}", "镜像实现漂移",
                    f"{base} 领券校验", "(对照) 与 Java 同源修复", "待复核")
        else:
            log(f"  [镜像防护有效] delta={after-before} <= per_limit {tl[0]}")

# ---------- P6 支付确认竞态 ----------
def p6_pay_confirm_race(base, tag):
    log(f"\n### P6 支付确认竞态 @ {base} (同一 PENDING 支付单 N=8 并发 confirm)")
    pid = CFG.product_id
    u = reg(base, tag, 1)
    if not u: return
    a = mk_addr(base, u["token"], 1)
    before_pts = dbv(f"SELECT points FROM user WHERE id={u['uid']}") or 0
    ro = http("POST", ep(base, "orders"), u["token"], {"addressId": a, "productId": pid, "quantity": 1})
    if not ok(ro):
        log(f"  下单失败(code={ro[1].get('code') if ro[1] else ro[0]})，跳过"); return
    ono = ro[1]["data"]["orderNo"]; oid = ro[1]["data"]["id"]
    rp = http("POST", ep(base, "payment_create"), u["token"], {"orderId": oid})
    payno = rp[1]["data"]["payNo"] if ok(rp) else None
    log(f"  下单={ono} 支付单={payno}")
    if not payno: return
    fns = [lambda t=u["token"]: http("POST", ep(base, "payment_confirm", payNo=payno), t) for _ in range(8)]
    res = conc(fns)
    codes = [r[0] for r in res]
    time.sleep(1)
    pstatus = dbv(f"SELECT status FROM payment WHERE pay_no='{payno}'")
    ostatus = dbv(f"SELECT status FROM `order` WHERE order_no='{ono}'")
    ledger_all = dbv(f"SELECT COUNT(*) FROM points_ledger WHERE user_id={u['uid']}") or 0
    after_pts = dbv(f"SELECT points FROM user WHERE id={u['uid']}")
    log(f"  并发 confirm HTTP={codes}")
    log(f"  副作用: payment.status={pstatus} 订单.status={ostatus} 积分流水(该用户)={ledger_all} 积分余额 before={before_pts} after={after_pts}")
    if int(ledger_all) > 1:
        finding("BIZ-08", "P1", f"{base}/api/payments/{{payNo}}/confirm", "N=8 并发确认同一待支付单",
                "支付确认非幂等，积分等流水重复入账",
                f"积分流水={ledger_all} (应=1), payment.status={pstatus}", "重复发放积分/销量虚增",
                f"{base} 支付确认缺幂等保护", "支付确认加幂等表/乐观锁，已 SUCCESS 直接返回", "已确认")
    else:
        note = "" if after_pts != before_pts else " (积分余额未即时变化，可能走异步/其他发放通道；竞态侧写以 payment.status=SUCCESS 单次为主证据)"
        log(f"  [防护有效] 积分流水幂等={ledger_all}{note}")

# ---------- P7 下单频控绕过 ----------
def p7_freq(base, tag):
    log(f"\n### P7 下单频控绕过 @ {base}")
    u = reg(base, tag, 1)
    a = mk_addr(base, u["token"], 1)
    r1 = http("POST", ep(base, "orders"), u["token"], {"addressId": a, "productId": CFG.product_id, "quantity": 1})
    log(f"  首单 -> code={r1[1].get('code') if r1[1] else r1[0]}")
    if not ok(r1):
        log("  首单失败，跳过"); return
    r2 = http("POST", ep(base, "orders"), u["token"], {"addressId": a, "productId": CFG.product_id, "quantity": 1})
    log(f"  10s内二单(标准路径) -> code={r2[1].get('code') if r2[1] else r2[0]} {str(r2[1])[:80]}")
    for name, url in [("trailing-slash /api/orders/", ep(base, "orders") + "/"),
                     ("uppercase /API/orders", base + "/API/orders")]:
        rr = http("POST", url, u["token"], {"addressId": a, "productId": CFG.product_id, "quantity": 1})
        created = ok(rr)
        log(f"  变体[{name}] -> code={rr[1].get('code') if rr[1] else rr[0]} created={created} {str(rr[1])[:80]}")
        if created:
            finding("BIZ-09", "P2", url, "利用路径大小写/多余斜杠绕过10s下单频控",
                    "频控按规范化路径匹配，变体路径未被同一频控窗口覆盖",
                    f"HTTP200 第二单绕过频控", "可无限高频下单打爆库存/接口",
                    f"{base} 频控 key 未做路径规范化", "频控 key 统一小写+去尾斜杠后匹配", "待复核")

# ---------- P9 优惠券复用（同券重复用两单）----------
def p9_coupon_reuse(base, tag):
    log(f"\n### P9 优惠券复用(同券重复用两单) @ {base}")
    u = reg(base, tag, 1)
    if not u: return
    a = mk_addr(base, u["token"], 1)
    if a is None: return
    rc = http("POST", ep(base, "coupon_claim"), u["token"], {"templateId": CFG.coupon_template_id})
    if not (rc[1] and rc[1].get("code") == 200):
        log(f"  领券失败 {str(rc[1])[:100]}"); return
    if base == CFG.java_url:
        cid = dbv(f"SELECT id FROM user_coupon WHERE user_id={u['uid']} AND template_id={CFG.coupon_template_id} ORDER BY id DESC LIMIT 1")
    else:
        data = (http("GET", ep(base, "coupon_my"), u["token"])[1] or {}).get("data") or []
        cid = None
        for c in data:
            if (c.get("templateId") == CFG.coupon_template_id or c.get("couponTemplateId") == CFG.coupon_template_id):
                cid = c.get("id"); break
    if not cid:
        log("  未取得券 id，跳过"); return
    pp = float(dbv(f"SELECT price FROM product WHERE id={CFG.product_id}") or 0)
    qty = CFG.coupon_qty
    list_price = pp * qty
    expected = (list_price - CFG.coupon_cut) if list_price >= CFG.coupon_full else list_price
    log(f"  领到券 cid={cid}（满{CFG.coupon_full:.0f}减{CFG.coupon_cut:.0f}，商品标价 {pp}，{qty}件列表价 {list_price:.2f}，预期优惠后 {expected:.2f}）")
    r1 = http("POST", ep(base, "orders"), u["token"], {"addressId": a, "productId": CFG.product_id, "quantity": qty, "couponId": cid})
    pay1 = r1[1]["data"]["payAmount"] if ok(r1) else None
    time.sleep(11)  # 越过 10s 下单频控
    r2 = http("POST", ep(base, "orders"), u["token"], {"addressId": a, "productId": CFG.product_id, "quantity": qty, "couponId": cid})
    pay2 = r2[1]["data"]["payAmount"] if ok(r2) else None
    if base == CFG.java_url:
        cstatus = dbv(f"SELECT status FROM user_coupon WHERE id={cid}")
    else:
        data = (http("GET", ep(base, "coupon_my"), u["token"])[1] or {}).get("data") or []
        cstatus = next((c.get("status") for c in data if c.get("id") == cid), None)
    log(f"  订单1 pay={pay1} 订单2 pay={pay2} 券状态={cstatus}")
    p1_discounted = pay1 is not None and abs(float(pay1) - expected) < 1.0 and float(pay1) < list_price - 0.5
    reused = ok(r2) and pay2 is not None and p1_discounted and abs(float(pay2) - float(pay1)) < 1.0
    if reused:
        finding("BIZ-10", "P1", f"{base}/api/orders", "同一 user_coupon 重复用于两笔订单",
                "券被标记 USED 后仍可被二次抵用", f"订单1 pay={pay1} 订单2 pay={pay2}（再次享受优惠），券状态={cstatus}",
                "同券多次抵现资损", f"{base} 下单未以行锁校验并立即置 USED",
                "用券时行锁校验并立即置 USED，重复用直接拒绝", "已确认")
    elif not p1_discounted and pay1 is not None:
        log(f"  [实现漂移观测] 镜像/接口未对该单应用优惠券（order1 pay={pay1} 无优惠，券状态={cstatus}）；非复用漏洞，Java 侧同场景已正确抵用")
    else:
        log(f"  [防护有效] 同券二次使用被拒/未再优惠（券状态={cstatus}）")

# ---------- 清理 ----------
def cleanup():
    log("\n==== 清理 rtc_ 夹具 ====")
    if CFG.no_cleanup:
        log("  [no_cleanup] 按配置跳过清理，rtc_ 夹具保留")
        return
    pid = CFG.product_id
    rtc_ids = ",".join(str(x) for x in RTC_UIDS) or "0"
    uc = db(f"SELECT template_id, COUNT(*) FROM user_coupon WHERE user_id IN ({rtc_ids}) GROUP BY template_id")
    if isinstance(uc, list):
        for row in uc:
            db(f"UPDATE coupon_template SET claimed_count = GREATEST(0, claimed_count - {row[1]}) WHERE id={row[0]}")
    for t, col in [("order_item", "order_id IN (SELECT id FROM `order` WHERE user_id IN (%s))" % rtc_ids),
                  ("order_refund", "user_id IN (%s)" % rtc_ids),
                  ("payment", "user_id IN (%s)" % rtc_ids),
                  ("user_coupon", "user_id IN (%s)" % rtc_ids),
                  ("points_ledger", "user_id IN (%s)" % rtc_ids),
                  ("address", "user_id IN (%s)" % rtc_ids),
                  ("`order`", "user_id IN (%s)" % rtc_ids)]:
        db(f"DELETE FROM {t} WHERE {col}")
    if SNAP.get("sales_daily", 0):
        db(f"DELETE FROM sales_daily WHERE id > {SNAP['sales_daily']}")
    db(f"DELETE FROM user WHERE id IN ({rtc_ids})")
    if PROD_BEFORE is not None:
        db(f"UPDATE product SET stock={PROD_BEFORE} WHERE id={pid}")
        log(f"  已恢复 product{pid}.stock -> {PROD_BEFORE}")
    remain = dbv(f"SELECT COUNT(*) FROM user WHERE id IN ({rtc_ids})")
    log(f"  剩余 rtc_ 用户 = {remain} (应=0)")

def print_summary():
    log("\n================ 结论汇总 ================")
    log(f"共记录发现 {len(RT)} 条：")
    for f in RT:
        log(f"  {f['id']} [{f['sev']}] {f['endpoint']} | {f['attack']} | {f['phenomenon']} | 证据:{f['evidence']} | 状态:{f['status']}")
    log("==========================================")

def main():
    global CFG, PROD_BEFORE
    CFG = build_cfg()
    open(CFG.log_path, "w", encoding="utf-8").close()
    log("==== 红队业务/并发自检 开始 ====")
    log(f"Java={CFG.java_url} DB={CFG.db}  Node={CFG.node_url if CFG.node_enabled else '(disabled)'}  PID={CFG.product_id}  日志={CFG.log_path}")
    for t in ["user", "`order`", "order_item", "order_refund", "payment", "user_coupon", "points_ledger", "address", "sales_daily"]:
        r = db(f"SELECT COALESCE(MAX(id),0) FROM {t}")
        SNAP[t] = int(r[0][0]) if isinstance(r, list) and r else 0
    PROD_BEFORE = dbv(f"SELECT stock FROM product WHERE id={CFG.product_id}")
    log(f"快照 max id: {SNAP}  product{CFG.product_id}.stock={PROD_BEFORE}")
    p1_price_tamper(CFG.java_url, "j")
    p2_idor(CFG.java_url, "j")
    p3_boundary(CFG.java_url, "j")
    p4_oversell_race(CFG.java_url, "j")
    p5_coupon(CFG.java_url, "j", concurrent=True)
    p6_pay_confirm_race(CFG.java_url, "j")
    p7_freq(CFG.java_url, "j")
    if CFG.node_enabled:
        p1_price_tamper(CFG.node_url, "n")
        p2_idor(CFG.node_url, "n")
        p5_coupon(CFG.node_url, "n", concurrent=False)
        p9_coupon_reuse(CFG.java_url, "j")
        p9_coupon_reuse(CFG.node_url, "n")
    else:
        # 无镜像时也保留 Java 侧复用对照
        p9_coupon_reuse(CFG.java_url, "j")
    cleanup()
    print_summary()

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="站点全量测 · 红队业务/并发竞态自检 harness")
    parser.add_argument("--config", help="JSON 配置文件路径（覆盖默认值）")
    parser.add_argument("--java", dest="java_url", help="Java 真后端 base URL")
    parser.add_argument("--node", dest="node_url", help="Node 镜像 base URL")
    parser.add_argument("--no-node", dest="node_enabled", action="store_false", help="跳过 Node 镜像探针")
    parser.add_argument("--db", dest="db", help="Java 后端数据库名")
    parser.add_argument("--mysql-bin", dest="mysql_bin", help="mysql 可执行文件")
    parser.add_argument("--mysql-user", dest="mysql_user", help="mysql 用户名")
    parser.add_argument("--mysql-pass", dest="mysql_pass", help="mysql 密码")
    parser.add_argument("--mysql-charset", dest="mysql_charset", help="mysql 字符集")
    parser.add_argument("--product", dest="product_id", type=int, help="测试商品 id（非预售非冷链、库存充足）")
    parser.add_argument("--template", dest="coupon_template_id", type=int, help="优惠券模板 id")
    parser.add_argument("--lat", dest="merchant_lat", type=float, help="商户纬度")
    parser.add_argument("--lng", dest="merchant_lng", type=float, help="商户经度")
    parser.add_argument("--coupon-full", dest="coupon_full", type=float, help="优惠券满额门槛")
    parser.add_argument("--coupon-cut", dest="coupon_cut", type=float, help="优惠券减免额")
    parser.add_argument("--coupon-qty", dest="coupon_qty", type=int, help="触发满减所需件数")
    parser.add_argument("--log", dest="log_path", help="证据日志输出路径")
    parser.add_argument("--out-dir", dest="out_dir", help="日志输出目录（默认脚本所在目录）")
    parser.add_argument("--no-cleanup", dest="no_cleanup", action="store_true", help="跑完不清理 rtc_ 夹具")
    ARGS = parser.parse_args()
    main()
