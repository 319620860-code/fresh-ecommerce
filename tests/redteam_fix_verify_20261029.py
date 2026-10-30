#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队确认缺陷修复复测（Java:8093 / Node:3172，均为隔离实例）。

覆盖修复项：
  V1 优惠券每人限领并发（SELECT ... FOR UPDATE 串行化）
  V2 优惠券总量超发并发（库存条件更新 + 行锁）
  V3 下单 10s 频控并发（原子 compute 抢占）
  V4 冷链覆盖区绕过（服务端按 delivery_zone 城市核对，不再信任客户端 inColdZone 单字段）
  V5 冷链对照：成都市地址仍可正常下单（防过修）
  V6 质检报告 PDF 保存（放行 .pdf，拦截 .. 路径穿越）
  V7 缺参 search-suggest 返回 400 语义（Java）

纪律：结论看 DB 副作用；夹具 rtf_ 前缀，收尾清理并断言 remain=0。
用法：python tests/redteam_fix_verify_20261029.py [java|node|all]
"""
import json
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from datetime import datetime

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

MODE = (sys.argv[1] if len(sys.argv) > 1 else "all").lower()
JAVA = "http://localhost:8093/api"
NODE = "http://localhost:3172/api"
DB = "fresh_ecommerce_rt15"
RUN = datetime.now().strftime("%H%M%S")
TAG = "rtf_" + RUN
LOG_PATH = r"D:\biyesheji\fresh-ecommerce\docs\test-report\runs\20261029-fix-verify.log"

VERDICTS = []


def log(msg):
    line = "[%s] %s" % (datetime.now().strftime("%H:%M:%S"), msg)
    print(line, flush=True)
    with open(LOG_PATH, "a", encoding="utf-8") as f:
        f.write(line + "\n")


def section(title):
    log("")
    log("=" * 78)
    log(title)
    log("=" * 78)


def verdict(item, passed, detail):
    VERDICTS.append((item, passed, detail))
    log("  %s %s -> %s  %s" % (item, "PASS" if passed else "FAIL", "通过" if passed else "未通过", detail))


def http(method, url, token=None, body=None, timeout=40):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", "ignore")
            st = resp.status
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        st = e.code
    except Exception as e:
        return 0, {"raw": str(e)}
    try:
        return st, json.loads(raw)
    except Exception:
        return st, {"raw": raw[:300]}


def db(sql):
    p = subprocess.run(
        ["mysql", "-uroot", "-p123456", "--default-character-set=utf8mb4", "-N", "-B", DB, "-e", sql],
        capture_output=True)
    out = p.stdout.decode("utf-8", "replace").strip()
    err = p.stderr.decode("utf-8", "replace").strip()
    if p.returncode != 0 and ("ERROR" in err):
        return "ERR:" + err.splitlines()[-1][:200]
    return out


def num(sql):
    v = db(sql)
    try:
        return int(str(v).splitlines()[0].split("\t")[0])
    except Exception:
        return None


def storm(n, fn):
    barrier = threading.Barrier(n)
    out = [None] * n

    def run(i):
        try:
            barrier.wait(timeout=20)
            out[i] = fn(i)
        except Exception as e:
            out[i] = (0, {"raw": "EXC " + str(e)})

    ts = [threading.Thread(target=run, args=(i,)) for i in range(n)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    return out


def ok(r):
    return bool(r) and r[0] == 200 and isinstance(r[1], dict) and r[1].get("code") == 200


def msg(r):
    try:
        return str(r[1].get("message"))[:120]
    except Exception:
        return str(r)


def succ(res):
    return [r for r in res if ok(r)]


class U:
    def __init__(self, name, uid, token):
        self.name = name
        self.id = uid
        self.token = token
        self.addr = None


def register(base, suffix, phone_tail):
    name = "%s_%s" % (TAG, suffix)
    st, r = http("POST", base + "/auth/register", body={
        "username": name, "password": "rt123456", "nickname": "rtf",
        "phone": "138%08d" % phone_tail, "role": "USER"})
    if st != 200 or (r or {}).get("code") != 200:
        raise RuntimeError("register %s failed: %s %s" % (name, st, msg((st, r))))
    st, r = http("POST", base + "/auth/login", body={"username": name, "password": "rt123456"})
    d = (r or {}).get("data") or {}
    return U(name, (d.get("user") or {}).get("id"), d.get("token"))


def login(base, name, pwd):
    st, r = http("POST", base + "/auth/login", body={"username": name, "password": pwd})
    d = (r or {}).get("data") or {}
    return (d.get("user") or {}).get("id"), d.get("token")


def add_addr(base, u, city="成都市", district="武侯区", cold=1, lat=None, lng=None):
    body = {"receiver": "rtf", "phone": "13800000000", "province": "四川省",
            "city": city, "district": district, "detail": "rtf 复测地址",
            "inColdZone": cold, "isDefault": 1}
    if lat is not None:
        body["latitude"] = lat
        body["longitude"] = lng
    st, r = http("POST", base + "/addresses", u.token, body)
    if not ok((st, r)):
        raise RuntimeError("address failed %s" % msg((st, r)))
    d = r.get("data")
    u.addr = d.get("id") if isinstance(d, dict) else d
    return u.addr


def create_order(base, u, **kw):
    body = {"addressId": u.addr}
    body.update(kw)
    return http("POST", base + "/orders", u.token, body)


def cancel_order(base, u, order_no):
    return http("POST", base + "/orders/%s/cancel" % order_no, u.token, {"reason": "rtf 复测清理"})


def new_coupon_template(base, admin_tok, name, per_limit, total):
    st, r = http("POST", base + "/admin/coupons", admin_tok, {
        "name": name, "type": "FULL_REDUCTION", "threshold": 0, "amount": 1,
        "perLimit": per_limit, "totalCount": total, "validDays": 2, "scope": "ALL"})
    return st, r


def java_tpl_id(name):
    return num("select id from coupon_template where name='%s' order by id desc limit 1" % name)


def java_cleanup(users, tpl_ids, product_ids):
    ids = ",".join(str(u.id) for u in users if u.id)
    if ids:
        sub = "SELECT id FROM `order` WHERE user_id IN (%s)" % ids
        stmts = [
            "DELETE FROM order_item_batch WHERE order_item_id IN (SELECT id FROM order_item WHERE order_id IN (%s))" % sub,
            "DELETE FROM order_refund_item WHERE refund_id IN (SELECT id FROM order_refund WHERE order_id IN (%s))" % sub,
            "DELETE FROM order_refund WHERE order_id IN (%s)" % sub,
            "DELETE FROM payment WHERE order_id IN (%s)" % sub,
            "DELETE FROM logistics_trace WHERE order_id IN (%s)" % sub,
            "DELETE FROM invoice WHERE order_id IN (%s)" % sub,
            "DELETE FROM aftersale_ticket WHERE order_id IN (%s)" % sub,
            "DELETE FROM merchant_settlement WHERE order_id IN (%s)" % sub,
            "DELETE FROM temperature_record WHERE order_id IN (%s)" % sub,
            "DELETE FROM presale_order WHERE user_id IN (%s)" % ids,
            "DELETE FROM seckill_order WHERE user_id IN (%s)" % ids,
            "DELETE FROM order_item WHERE order_id IN (%s)" % sub,
            "DELETE FROM `order` WHERE user_id IN (%s)" % ids,
            "DELETE FROM cart_item WHERE user_id IN (%s)" % ids,
            "DELETE FROM user_coupon WHERE user_id IN (%s)" % ids,
            "DELETE FROM points_ledger WHERE user_id IN (%s)" % ids,
            "DELETE FROM stock_log WHERE user_id IN (%s)" % ids,
            "DELETE FROM user_behavior WHERE user_id IN (%s)" % ids,
            "DELETE FROM notification WHERE user_id IN (%s)" % ids,
            "DELETE FROM address WHERE user_id IN (%s)" % ids,
            "DELETE FROM user WHERE id IN (%s)" % ids,
        ]
        for s in stmts:
            db("SET FOREIGN_KEY_CHECKS=0; %s; SET FOREIGN_KEY_CHECKS=1;" % s)
    if tpl_ids:
        t = ",".join(map(str, tpl_ids))
        db("DELETE FROM user_coupon WHERE template_id IN (%s); DELETE FROM coupon_template WHERE id IN (%s);" % (t, t))
    db("DELETE FROM coupon_template WHERE name LIKE 'rtf\\_%%'")
    if product_ids:
        p = ",".join(map(str, product_ids))
        db("DELETE FROM product_batch WHERE product_id IN (%s)" % p)
        db("DELETE FROM product_stock_log WHERE product_id IN (%s)" % p)
        db("DELETE FROM product WHERE id IN (%s)" % p)
    db("DELETE FROM product WHERE name LIKE 'rtf\\_%%'")


def run_java():
    section("Java 修复复测 :8093 (DB %s) run=%s" % (DB, TAG))
    admin_id, admin_tok = login(JAVA, "admin", "123456")
    shop_id, shop_tok = login(JAVA, "shop", "123456")
    log("登录 admin=%s shop=%s" % (admin_id, shop_id))
    if not admin_tok:
        log("admin 登录失败，终止 Java 复测")
        verdict("JAVA-BOOT", False, "admin 登录失败")
        return

    users = []
    tail = (int(RUN) % 9000) * 10
    for i, sfx in enumerate(["a", "b", "c", "d", "e", "f", "g", "h"]):
        users.append(register(JAVA, sfx, tail + i))
    for u in users:
        add_addr(JAVA, u)
    A, B, C, D, E, F, G, H = users
    # 火星市：客户端自证 inColdZone=1 且无坐标（原 T10 绕过路径）
    add_addr(JAVA, A, city="火星市", district="外地", cold=1)
    log("夹具就绪: %s" % ",".join("%s=%s" % (u.name[-1], u.id) for u in users))

    tpl_ids = []
    product_ids = []
    stock_before = {pid: num("select stock from product where id=%d" % pid) for pid in (3, 7)}

    # ---------- V1 每人限领并发 ----------
    section("V1 优惠券每人限领并发：同一用户 N=8 打 perLimit=1 模板")
    name1 = TAG + "_limit"
    st, r = new_coupon_template(JAVA, admin_tok, name1, 1, 100)
    log("  建券: %s %s" % (st, msg((st, r))))
    tpl1 = java_tpl_id(name1)
    tpl_ids.append(tpl1)
    time.sleep(1.3)
    res = storm(8, lambda i: http("POST", JAVA + "/coupons/claim", A.token, {"templateId": tpl1}))
    rows = num("select count(*) from user_coupon where user_id=%d and template_id=%s" % (A.id, tpl1))
    verdict("V1", rows == 1, "user_coupon 行数=%s（期望 1），成功响应=%d/8" % (rows, len(succ(res))))

    # ---------- V2 总量超发并发 ----------
    section("V2 优惠券总量超发并发：totalCount=1，8 个用户同时抢")
    name2 = TAG + "_stock"
    st, r = new_coupon_template(JAVA, admin_tok, name2, 10, 1)
    log("  建券: %s %s" % (st, msg((st, r))))
    tpl2 = java_tpl_id(name2)
    tpl_ids.append(tpl2)
    time.sleep(1.3)
    res = storm(8, lambda i: http("POST", JAVA + "/coupons/claim", users[i].token, {"templateId": tpl2}))
    issued = num("select count(*) from user_coupon where template_id=%s" % tpl2)
    claimed = num("select claimed_count from coupon_template where id=%s" % tpl2)
    verdict("V2", issued == 1 and claimed == 1,
            "发券行数=%s claimed_count=%s（期望 1/1），成功响应=%d/8" % (issued, claimed, len(succ(res))))

    # ---------- V3 下单频控并发 ----------
    section("V3 下单 10s 频控并发：同一用户 N=5 同时下单")
    o_before = num("select count(*) from `order` where user_id=%d" % C.id)
    res = storm(5, lambda i: create_order(JAVA, C, productId=7, quantity=1))
    time.sleep(0.4)
    o_after = num("select count(*) from `order` where user_id=%d" % C.id)
    losses = sorted({msg(r) for r in res if not ok(r)})
    verdict("V3", o_after == o_before + 1,
            "订单数 %s->%s（期望 +1），成功响应=%d/5，拒绝文案=%s"
            % (o_before, o_after, len(succ(res)), losses[:2]))

    # ---------- V4 冷链覆盖区绕过 ----------
    section("V4 冷链覆盖区：火星市 + inColdZone=1 + 无坐标 下单冷链商品(3)")
    far = num("select id from address where user_id=%d and city='火星市' limit 1" % A.id)
    st, r = create_order(JAVA, A, productId=3, quantity=1, addressId=far)
    blocked = (not ok((st, r))) and ("冷链" in msg((st, r)))
    verdict("V4", blocked, "HTTP %s code=%s msg=%s" % (st, (r or {}).get("code"), msg((st, r))))

    # ---------- V5 冷链对照：成都市仍可下单 ----------
    section("V5 冷链对照：成都市 + inColdZone=1 下单冷链商品(3) 应成功")
    st, r = create_order(JAVA, B, productId=3, quantity=1)
    good = ok((st, r))
    ono5 = (r.get("data") or {}).get("orderNo") if good else None
    verdict("V5", good, "HTTP %s msg=%s order=%s" % (st, msg((st, r)), ono5))
    if ono5:
        cancel_order(JAVA, B, ono5)

    # ---------- V6 质检报告 PDF ----------
    section("V6 质检报告：无扩展名白名单时代只放行图片，现应放行 .pdf、拦截 .. 穿越")
    base_body = {"name": TAG + "_pdf", "categoryId": 1, "price": 9.9, "stock": 5,
                 "qualityReportName": "rtf 质检报告"}
    st, r = http("POST", JAVA + "/merchant/products", shop_tok, dict(
        base_body, qualityReportUrl="/products/rtf-qa-%s.pdf" % RUN))
    saved = ok((st, r))
    pid = (r.get("data") or {}).get("id") if saved else None
    if pid:
        product_ids.append(pid)
    db_url = db("select ifnull(quality_report_url,'') from product where name='%s_pdf' order by id desc limit 1" % TAG) if saved else ""
    verdict("V6.1", saved and str(db_url).endswith(".pdf"),
            "保存合法 PDF: HTTP %s msg=%s db=%s" % (st, msg((st, r)), db_url))
    st, r = http("POST", JAVA + "/merchant/products", shop_tok, dict(
        base_body, name=TAG + "_evil", qualityReportUrl="/products/../etc/passwd.pdf"))
    blocked = (not ok((st, r))) and ("非法" in msg((st, r)))
    log("  穿越用例: HTTP %s msg=%s" % (st, msg((st, r))))
    verdict("V6.2", blocked, "路径穿越 qualityReportUrl 被拒=%s" % blocked)
    stale = db("select id from product where name='%s_evil'" % TAG)
    if stale and not str(stale).startswith("ERR") and stale.strip().isdigit():
        product_ids.append(int(stale.strip()))
    # 对照：原有图片 URL 仍放行
    st, r = http("POST", JAVA + "/merchant/products", shop_tok, dict(
        base_body, name=TAG + "_img", mainImage="/products/rtf-%s.svg" % RUN))
    ok_img = ok((st, r))
    if ok_img:
        product_ids.append((r.get("data") or {}).get("id"))
    verdict("V6.3", ok_img, "图片 URL 对照: HTTP %s msg=%s" % (st, msg((st, r))))

    # ---------- V7 缺参 search-suggest ----------
    section("V7 缺少 keyword 的 search-suggest：应为 400 语义而非 500 系统繁忙")
    st, r = http("GET", JAVA + "/products/search-suggest")
    v7 = (r or {}).get("code") == 400 and "keyword" in msg((st, r))
    verdict("V7.1", v7, "HTTP %s code=%s msg=%s" % (st, (r or {}).get("code"), msg((st, r))))
    st, r = http("GET", JAVA + "/products/search-suggest?keyword=%E8%8D%89%E8%8E%93")
    verdict("V7.2", ok((st, r)), "带参对照: HTTP %s code=%s" % (st, (r or {}).get("code")))

    # ---------- V8 未知城市不再免运费放行 ----------
    section("V8 配送范围：火星市地址下单普通商品(12) 应拒绝而非零运费放行")
    st, r = create_order(JAVA, A, productId=12, quantity=1, addressId=far)
    v8 = (not ok((st, r))) and ("配送范围" in msg((st, r)))
    verdict("V8", v8, "HTTP %s msg=%s" % (st, msg((st, r))))

    # ---------- V9 成都对照：起送价与正常下单仍工作 ----------
    section("V9 成都对照：9.90 商品应被起送价拦截；35.80 商品应下单成功")
    st, r = create_order(JAVA, D, productId=12, quantity=1)
    v9a = (not ok((st, r))) and ("起送价" in msg((st, r)))
    verdict("V9.1", v9a, "起送价拦截: HTTP %s msg=%s" % (st, msg((st, r))))
    st, r = create_order(JAVA, E, productId=7, quantity=1)
    v9b = ok((st, r))
    if v9b:
        cancel_order(JAVA, E, (r.get("data") or {}).get("orderNo"))
    verdict("V9.2", v9b, "正常下单: HTTP %s msg=%s" % (st, msg((st, r))))

    # ---------- V10 超大分页参数不再 500 ----------
    section("V10 分页极值：page=Long.MAX 不应返回系统繁忙")
    st, r = http("GET", JAVA + "/products?page=9223372036854775807&size=100&keyword=%E8%8B%B9%E6%9E%9C")
    st2, r2 = http("GET", JAVA + "/products?page=9223372036854775807&size=100&sort=price_asc")
    st3, r3 = http("GET", JAVA + "/products?page=9223372036854775807&size=9223372036854775807")
    v10 = all((x or {}).get("code") == 200 for x in (r, r2, r3))
    verdict("V10", v10, "keyword/sort/size 极值 code=%s/%s/%s（期望全 200）"
            % ((r or {}).get("code"), (r2 or {}).get("code"), (r3 or {}).get("code")))

    # ---------- V11 超长入参返回 400 而非 500 ----------
    section("V11 入库前长度校验：300 字昵称注册应 400 语义")
    st, r = http("POST", JAVA + "/auth/register", body={
        "username": TAG + "_long", "password": "rt123456", "nickname": "超" * 300,
        "phone": "138%08d" % (tail + 90), "role": "USER"})
    v11 = (st == 400) or ((r or {}).get("code") == 400)
    verdict("V11", v11, "HTTP %s code=%s msg=%s" % (st, (r or {}).get("code"), msg((st, r))))

    # ---------- V12 质检报告魔数校验 ----------
    section("V12 上传伪装文件：HTML 冒充 image/png 应拒；真 PDF 魔数应过")
    import tempfile, os
    html_path = os.path.join(tempfile.gettempdir(), "rtf_fake_%s.png" % RUN)
    pdf_path = os.path.join(tempfile.gettempdir(), "rtf_real_%s.pdf" % RUN)
    with open(html_path, "wb") as f:
        f.write(b"<html><script>alert(1)</script></html>")
    with open(pdf_path, "wb") as f:
        f.write(b"%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n")

    def curl_upload(path, mime):
        p = subprocess.run(["curl", "-s", "-X", "POST", JAVA + "/upload/report",
                            "-H", "Authorization: Bearer " + shop_tok,
                            "-F", "file=@%s;type=%s" % (path, mime)],
                           capture_output=True)
        try:
            return json.loads(p.stdout.decode("utf-8", "ignore"))
        except Exception:
            return {"raw": p.stdout.decode("utf-8", "ignore")[:200]}

    fake = curl_upload(html_path, "image/png")
    real = curl_upload(pdf_path, "application/pdf")
    v12a = fake.get("code") != 200 and ("格式" in str(fake.get("message")))
    v12b = real.get("code") == 200 and str(real.get("data") or "").endswith(".pdf")
    verdict("V12.1", v12a, "伪装 PNG: code=%s msg=%s" % (fake.get("code"), fake.get("message")))
    verdict("V12.2", v12b, "真 PDF: code=%s data=%s" % (real.get("code"), real.get("data")))
    for p in (html_path, pdf_path):
        try:
            os.remove(p)
        except Exception:
            pass
    if v12b:
        try:
            os.remove(os.path.join("uploads", "products", str(real.get("data")).split("/")[-1]))
        except Exception:
            pass

    # ---------- V13 actuator 暴露面收敛 ----------
    section("V13 Actuator：仅 health 可匿名访问，metrics/info 应 404")
    import urllib.request as _u
    def raw_resp(url):
        try:
            with _u.urlopen(url, timeout=10) as resp:
                return resp.status, resp.read(400).decode("utf-8", "ignore")
        except urllib.error.HTTPError as e:
            return e.code, e.read(400).decode("utf-8", "ignore")
        except Exception:
            return 0, ""
    s_health, b_health = raw_resp("http://localhost:8093/actuator/health")
    s_metrics, b_metrics = raw_resp("http://localhost:8093/actuator/metrics")
    s_info, b_info = raw_resp("http://localhost:8093/actuator/info")
    health_ok = s_health == 200 and "\"status\"" in b_health and "UP" in b_health
    # 未暴露的端点经全局 404 回退会返回 SPA HTML（状态码 200），按响应体裁判定：不得返回 JSON 指标数据
    metrics_closed = not b_metrics.lstrip().startswith("{")
    info_closed = not b_info.lstrip().startswith("{")
    v13 = health_ok and metrics_closed and info_closed
    brief = lambda b: b[:40].replace("\n", " ").replace("\r", "")
    verdict("V13", v13, "health=%s(%s...) metrics=%s(%s...) info=%s(%s...)"
            % (s_health, brief(b_health), s_metrics, brief(b_metrics), s_info, brief(b_info)))

    # ---------- 收尾 ----------
    section("收尾：取消未支付订单回补库存 → 清理 rtf_ 夹具")
    ids = ",".join(str(u.id) for u in users)
    onos = db("select order_no from `order` where user_id in (%s) and status='CREATED'" % ids)
    if onos and not str(onos).startswith("ERR"):
        for ono in str(onos).splitlines():
            ono = ono.strip()
            for u in users:
                if num("select count(*) from `order` where order_no='%s' and user_id=%d" % (ono, u.id)):
                    cancel_order(JAVA, u, ono)
                    break
        time.sleep(0.3)
    java_cleanup(users, tpl_ids, [p for p in product_ids if p])
    remain_u = num("select count(*) from user where username like 'rtf\\_%%'")
    remain_t = num("select count(*) from coupon_template where name like 'rtf\\_%%'")
    remain_p = num("select count(*) from product where name like 'rtf\\_%%'")
    log("剩余夹具断言: 用户=%s 券模板=%s 商品=%s（期望全 0）" % (remain_u, remain_t, remain_p))
    for pid in (3, 7):
        now = num("select stock from product where id=%d" % pid)
        log("  product %s stock %s->%s %s" % (pid, stock_before[pid], now,
                                             "OK" if stock_before[pid] == now else "DIFF"))


def run_node():
    section("Node 镜像修复复测 :3172 (PERSIST=0) run=%s" % TAG)
    admin_id, admin_tok = login(NODE, "admin", "123456")
    shop_id, shop_tok = login(NODE, "shop", "123456")
    log("登录 admin=%s shop=%s" % (admin_id, shop_id))
    if not admin_tok:
        verdict("NODE-BOOT", False, "admin 登录失败")
        return

    users = []
    tail = (int(RUN) % 9000) * 10 + 50
    for i, sfx in enumerate(["na", "nb", "nc", "nd", "ne", "nf", "ng", "nh"]):
        users.append(register(NODE, sfx, tail + i))
    for u in users:
        add_addr(NODE, u)
    NA, NB, NC = users[0], users[1], users[2]
    add_addr(NODE, NA, city="火星市", district="外地", cold=1)

    name1 = TAG + "_nlimit"
    st, r = new_coupon_template(NODE, admin_tok, name1, 1, 100)
    log("  建券: %s %s" % (st, msg((st, r))))
    st, r = http("GET", NODE + "/admin/coupons", admin_tok)
    tpl1 = next((t["id"] for t in (r.get("data") or []) if t.get("name") == name1), None)
    res = storm(8, lambda i: http("POST", NODE + "/coupons/claim", NA.token, {"templateId": tpl1}))
    st, r = http("GET", NODE + "/coupons/my", NA.token)
    mine = len([c for c in (r.get("data") or []) if c.get("templateId") == tpl1])
    verdict("N1", mine == 1, "单用户领取=%s 张（期望 1），成功响应=%d/8" % (mine, len(succ(res))))

    name2 = TAG + "_nstock"
    st, r = new_coupon_template(NODE, admin_tok, name2, 10, 1)
    st, r = http("GET", NODE + "/admin/coupons", admin_tok)
    tpl2 = next((t["id"] for t in (r.get("data") or []) if t.get("name") == name2), None)
    res = storm(8, lambda i: http("POST", NODE + "/coupons/claim", users[i].token, {"templateId": tpl2}))
    st, r = http("GET", NODE + "/admin/coupons", admin_tok)
    t2 = next((t for t in (r.get("data") or []) if t.get("id") == tpl2), {})
    verdict("N2", t2.get("claimedCount") == 1,
            "claimedCount=%s（期望 1），成功响应=%d/8" % (t2.get("claimedCount"), len(succ(res))))

    res = storm(5, lambda i: create_order(NODE, NC, productId=7, quantity=1))
    st, r = http("GET", NODE + "/orders?page=1&size=50", NC.token)
    d = r.get("data") or {}
    recs = d.get("records") or []
    verdict("N3", len(recs) == 1, "并发下单落库=%d 单（期望 1），成功响应=%d/5" % (len(recs), len(succ(res))))

    st, r = create_order(NODE, NA, productId=3, quantity=1)
    blocked = (not ok((st, r))) and ("冷链" in msg((st, r)))
    verdict("N4", blocked, "火星市冷链: HTTP %s msg=%s" % (st, msg((st, r))))
    st, r = create_order(NODE, NB, productId=3, quantity=1)
    good = ok((st, r))
    verdict("N5", good, "成都冷链对照: HTTP %s msg=%s" % (st, msg((st, r))))
    if good:
        cancel_order(NODE, NB, (r.get("data") or {}).get("orderNo"))

    base_body = {"name": TAG + "_npdf", "categoryId": 1, "price": 9.9, "stock": 5,
                 "qualityReportName": "rtf 质检"}
    st, r = http("POST", NODE + "/merchant/products", shop_tok, dict(
        base_body, qualityReportUrl="/products/rtf-nqa-%s.pdf" % RUN))
    saved = ok((st, r))
    st2, r2 = http("GET", NODE + "/merchant/products?keyword=" + TAG + "_npdf", shop_tok)
    rec = ((r2.get("data") or {}).get("records") or [{}])[0]
    verdict("N6.1", saved and str(rec.get("qualityReportUrl") or "").endswith(".pdf"),
            "PDF 报告保存: HTTP %s url=%s" % (st, rec.get("qualityReportUrl")))
    st, r = http("POST", NODE + "/merchant/products", shop_tok, dict(
        base_body, name=TAG + "_nevil", qualityReportUrl="/products/../etc/passwd.pdf"))
    verdict("N6.2", (not ok((st, r))) and ("非法" in msg((st, r))),
            "穿越拦截: HTTP %s msg=%s" % (st, msg((st, r))))

    st, r = create_order(NODE, NA, productId=12, quantity=1)
    verdict("N7", (not ok((st, r))) and ("配送范围" in msg((st, r))),
            "未知城市免运费放行应拒绝: HTTP %s msg=%s" % (st, msg((st, r))))
    st, r = create_order(NODE, NB, productId=7, quantity=1)
    good = ok((st, r))
    if good:
        cancel_order(NODE, NB, (r.get("data") or {}).get("orderNo"))
    verdict("N8", good, "成都正常下单对照: HTTP %s msg=%s" % (st, msg((st, r))))
    st, r = http("GET", NODE + "/system/diag")
    d = (r or {}).get("data") or {}
    verdict("N9", ("counts" not in d) and ("lastUserId" not in d) and ("persist" in d),
            "diag 字段=%s（应无 counts/lastUserId，保留 persist）" % sorted(d.keys()))


def main():
    section("20261029 修复复测 模式=%s  目标 Java=%s Node=%s" % (MODE.upper(), JAVA, NODE))
    if MODE in ("java", "all"):
        run_java()
    if MODE in ("node", "all"):
        run_node()

    section("复测结论汇总")
    passed = [v for v in VERDICTS if v[1]]
    failed = [v for v in VERDICTS if not v[1]]
    for item, p, detail in VERDICTS:
        log("  %-6s %s  %s" % (item, "PASS" if p else "FAIL", detail))
    log("合计: %d 项，通过 %d，未通过 %d" % (len(VERDICTS), len(passed), len(failed)))
    sys.exit(0 if not failed else 1)


if __name__ == "__main__":
    main()
