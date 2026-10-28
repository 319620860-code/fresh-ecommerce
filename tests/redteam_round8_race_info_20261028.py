#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 授权红队自检第八轮：极速赔并发竞态 + 信息暴露与端点面收尾。

  H1 缺重补差「同明细累计封顶」在并发下是否仍然成立（第七轮顺序组已证上限本身有效）
  H2 文件上传内容校验：/api/upload/report 原样落盘 vs /aftersale/evidence 像素校验；伪装类型/超大/非法类型
  H3 内部告警入口 /api/internal/** 免 JWT，只靠 X-Alert-Token —— 未配置时必须整体关闭
  H4 收件人手机号脱敏口径横扫（商家侧/平台侧/消费者侧三类视图同一字段三种口径 = 口径漂移）
  H5 匿名可达面：actuator / api-docs / error 页 / 500 响应体是否泄露栈或内部结构

判据只看数据库副作用与真实响应体。注意 SPA history 兜底：非 /api 未知路径也返回 200 + index.html，
所以状态码不能单独作为结论，必须比对响应体长度与是否含 HTML 骨架。
"""
import glob
import io
import json
import os
import re
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

BASE = os.environ.get("BASE", "http://localhost:8088")
API = BASE + "/api"
DB = os.environ.get("MYSQL_DB", "fresh_ecommerce_iso")
UPLOAD_DIR = os.environ.get("UPLOAD_DIR", "D:/biyesheji/fresh-ecommerce/backend/uploads")
THROTTLE = 11
LOCK = threading.Lock()
PASS = FAIL = SKIP = 0
MADE_FILES = []


def check(name, ok, detail="", severity=None, finding=""):
    global PASS, FAIL
    print("  [%s] %s %s" % ("PASS" if ok else "FAIL", name, detail))
    if ok:
        PASS += 1
    else:
        FAIL += 1
        if severity:
            print("      └─ %s｜%s" % (severity, finding))
    return ok


def skip(name, why):
    global SKIP
    SKIP += 1
    print("  [SKIP] %s —— %s" % (name, why))


def req(method, path, token=None, body=None, raw=None, ctype=None, full=False):
    url = (BASE + path) if full else (API + path)
    data = raw if raw is not None else (json.dumps(body).encode("utf-8") if body is not None else None)
    r = urllib.request.Request(url, data=data, method=method)
    if ctype:
        r.add_header("Content-Type", ctype)
    elif data is not None:
        r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=40) as x:
            return _try(x.read().decode("utf-8", "ignore")), x.status, dict(x.headers)
    except urllib.error.HTTPError as e:
        return _try(e.read().decode("utf-8", "ignore")), e.code, dict(e.headers)
    except Exception as e:
        return {"raw": str(e)}, 0, {}


def R(method, path, token=None, body=None, **kw):
    b, st, hd = req(method, path, token, body, **kw)
    return b, st


def _try(s):
    try:
        return json.loads(s)
    except Exception:
        return {"_nonjson": s[:300]}


def db(sql):
    out = subprocess.run(["mysql", "-uroot", "-N", "--default-character-set=utf8mb4", "-e", sql, DB],
                         capture_output=True, text=True, timeout=40,
                         env=dict(os.environ, MYSQL_PWD="123456"))
    return "ERR:%s" % (out.stderr or "")[:200] if out.returncode != 0 else (out.stdout or "").strip()


def q(sql):
    return db(sql).split("\n")[0].strip()


RT = "rt8\\_%"
TS = int(time.time()) % 100000


def purge():
    ids = q("SELECT GROUP_CONCAT(id) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % RT)
    if ids and ids != "NULL":
        db("DELETE FROM order_refund_item WHERE refund_id IN (SELECT id FROM order_refund WHERE order_id IN (%s))" % ids)
        for t in ("order_refund", "aftersale_ticket", "sla_alert", "platform_ticket",
                  "payment", "logistics_trace", "order_item"):
            db("DELETE FROM %s WHERE order_id IN (%s)" % (t, ids))
        db("DELETE FROM `order` WHERE id IN (%s)" % ids)
    for t in ("user_coupon", "address", "notification", "cart_item", "points_ledger"):
        db("DELETE FROM %s WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % (t, RT))
    db("UPDATE product SET spec_weight=NULL, weight_tolerance=NULL WHERE id=1 AND spec_weight=500")
    db("DELETE FROM user WHERE username LIKE '%s'" % RT)


if "--cleanup" in sys.argv:
    purge()
    print("cleaned remain=%s files=%d" % (q("SELECT COUNT(*) FROM user WHERE username LIKE '%s'" % RT), len(MADE_FILES)))
    sys.exit(0)

print("=== 前置（先清上一轮残留）===")
purge()
hb, hs = R("GET", "/products/1")
if hs != 200:
    print("  实例不可用（HTTP %s），终止" % hs)
    sys.exit(2)


def login(u, pw):
    b, st = R("POST", "/auth/login", body={"username": u, "password": pw})
    d = b.get("data") or {}
    return d.get("token") if isinstance(d, dict) else None


shop = login("shop", "123456")
admin = None
for pw in ("admin123456", "123456", "admin"):
    admin = login("admin", pw)
    if admin:
        break


def new_user(i):
    u = "rt8_u%d_%d" % (i, TS)
    ph = "13" + "%09d" % ((TS + i * 104729) % 10 ** 9)
    R("POST", "/auth/register", body={"username": u, "password": "rt123456", "nickname": "红队八轮",
                                      "phone": ph, "role": "USER"})
    return u, login(u, "rt123456")


def add_address(t, i, city="成都"):
    b, st = R("POST", "/addresses", t, body={"receiver": "红队八轮收件", "phone": "13" + "%09d" % ((TS + 500 + i) % 10 ** 9),
                                            "province": "四川省", "city": city, "district": "武侯区",
                                            "detail": "八轮测试路 %d 号" % ((TS + i) % 100000),
                                            "inColdZone": 1, "isDefault": 1})
    d = b.get("data")
    return d if isinstance(d, int) else None


def order_pay_ship(t, addr, prod, qty):
    for _ in range(2):
        b, st = R("POST", "/orders", t, body={"addressId": addr, "productId": prod, "quantity": qty})
        if "频繁" not in str(b.get("message") or ""):
            break
        time.sleep(THROTTLE)
    d = b.get("data") or {}
    no = d.get("orderNo") if isinstance(d, dict) else None
    if not no:
        return None, None, str(b.get("message"))[:40]
    oid = q("SELECT id FROM `order` WHERE order_no='%s'" % no)
    pb, _ = R("POST", "/payments/create", t, body={"orderId": int(oid)})
    pd = pb.get("data") or {}
    pn = pd.get("payNo") if isinstance(pd, dict) else None
    if pn:
        R("POST", "/payments/%s/confirm" % pn, t)
    return no, oid, None


PNG = bytes.fromhex("89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489"
                   "0000000a49444154789c63000100000500010d0a2db40000000049454e44ae426082")


def multipart(field, filename, ctype, payload):
    bd = "----rt8boundary"
    part = ("--%s\r\nContent-Disposition: form-data; name=\"%s\"; filename=\"%s\"\r\n"
            "Content-Type: %s\r\n\r\n" % (bd, field, filename, ctype)).encode()
    part += payload + ("\r\n--%s--\r\n" % bd).encode()
    return part, "multipart/form-data; boundary=" + bd


# =========================================================== H1 并发极速赔
print("\n=== H1 · 缺重补差并发竞态：6 线程同时索赔同一明细 ===")
db("UPDATE product SET spec_weight=500, weight_tolerance=0.00 WHERE id=1")
uA, tA = new_user(1)
addrA = add_address(tA, 1)
no, oid, err = order_pay_ship(tA, addrA, 1, 4)
check("H1 下单+支付（前提）", no is not None, "orderNo=%s err=%s" % (no, err))
shipped = False
if no:
    sb, sc = R("POST", "/orders/%s/ship" % no, shop)
    shipped = sb.get("code") == 200
    check("H1 商家发货（前提）", shipped, "code=%s msg=%s" % (sb.get("code"), str(sb.get("message") or "")[:30]))
item = q("SELECT id FROM order_item WHERE order_id=%s LIMIT 1" % oid) if oid else None
item_paid = q("SELECT price*quantity FROM order_item WHERE id=%s" % item) if item else None
ev = None
if shipped and item:
    part, ctype = multipart("file", "scale.png", "image/png", PNG)
    eb, es = R("POST", "/aftersale/evidence", tA, raw=part, ctype=ctype)
    ev = eb.get("data") if isinstance(eb.get("data"), str) else None
    check("H1 凭证上传（前提）", ev is not None, "data=%s" % str(ev)[:40])
if shipped and item and ev:
    res = []
    bar = threading.Barrier(6)

    def fire(i):
        bar.wait()
        b, st = R("POST", "/aftersale/apply", tA, body={
            "orderNo": no, "type": "WEIGHT", "orderItemId": int(item), "quantity": 1,
            "reason": "红队八轮 H1 电子秤实测缺重需按缺口补差 %d" % i,
            "actualWeight": 1, "evidenceUrls": [ev]})
        d = b.get("data") if isinstance(b.get("data"), dict) else {}
        with LOCK:
            res.append((b.get("code"), d.get("status"), d.get("applyAmount"), str(b.get("message") or "")[:18]))

    th = [threading.Thread(target=fire, args=(i,)) for i in range(6)]
    [x.start() for x in th]
    [x.join(timeout=60) for x in th]
    time.sleep(1.0)
    for r in res:
        print("      ticket code=%s status=%s applyAmount=%s msg=%s" % r)
    refunded = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id=%s AND status='REFUNDED'" % oid)
    ticket_sum = q("SELECT COALESCE(SUM(apply_amount),0) FROM aftersale_ticket WHERE order_id=%s AND status='REFUNDED'" % oid)
    comp_sum = q("SELECT COALESCE(SUM(refund_amount),0) FROM payment WHERE order_id=%s AND pay_no LIKE 'COMP%%'" % oid)
    comp_cnt = q("SELECT COUNT(*) FROM payment WHERE order_id=%s AND pay_no LIKE 'COMP%%'" % oid)
    order_paid = q("SELECT pay_amount FROM `order` WHERE id=%s" % oid)
    print("      明细实付=%s 订单实付=%s；REFUNDED 工单=%s 合计=%s；COMP 笔数=%s 金额=%s"
          % (item_paid, order_paid, refunded, ticket_sum, comp_cnt, comp_sum))
    try:
        over = float(comp_sum) > float(item_paid)
    except Exception:
        over = None
    check("并发极速赔累计 ≤ 该明细实付（同明细封顶在并发下仍成立）", over is False,
          "COMP 合计=%s > 明细实付=%s，超退 ¥%.2f" % (comp_sum, item_paid, float(comp_sum) - float(item_paid))
          if over else "未超退",
          severity="P1-严重",
          finding="AfterSaleServiceImpl.apply:373-388 的「同明细累计赔付封顶」先 SELECT 已 REFUNDED 工单求和，"
                  "再在内存里夹 estimate，最后才 insert——并发线程各自读到 already=0，谓词全部通过，"
                  "6 笔同时索赔即可把补差打到明细实付的 N 倍。修法：把剩余额度做成条件更新/行锁"
                  "（SELECT ... FOR UPDATE 锁 order_item 行，或 UPDATE 带 amount 约束），并以「插入成功才赔付」为闸门。")
    check("并发索赔未突破 7 日次数风控", int(refunded or 0) <= 4,
          "REFUNDED 工单=%s（风控阈值参考配置 aftersale.fast.max-count-7d）" % refunded,
          severity="P1-严重", finding="风控同样基于读时快照计数，并发下形同虚设")
else:
    skip("并发极速赔", "前置（发货单/凭证）未就绪")

# =========================================================== H2 上传内容校验
print("\n=== H2 · 文件上传内容校验与落盘面 ===")
if shop:
    probes = [
        ("伪装 PDF 的脚本内容（Content-Type: application/pdf）",
         b"%PDF-1.4 fake\n<script>alert('rt8')</script>\n<?php echo 1; ?>",
         "application/pdf", ".pdf"),
        ("伪装 PNG 的脚本内容（Content-Type: image/png）",
         b"<% out.println(1); %>nonimage", "image/png", ".png"),
        ("纯文本（Content-Type: text/plain）", b"hello", "text/plain", ".txt"),
    ]
    for name, payload, ctype, _ext in probes:
        part, mct = multipart("file", "report" + _ext, ctype, payload)
        b, st = R("POST", "/upload/report", shop, raw=part, ctype=mct)
        path = b.get("data") if isinstance(b.get("data"), str) else None
        print("      %-42s code=%s 落盘=%s" % (name[:42], b.get("code"), path))
        if path:
            MADE_FILES.append(path)
            # 匿名回读：确认公开静态目录可达、以及响应 Content-Type 是否会把内容当页面渲染
            fb, fs, fh = req("GET", path, full=True)
            ct = fh.get("Content-Type", "")
            raw = req("GET", path, full=True)[0].get("_nonjson") if isinstance(fb, dict) else None
            body_txt = raw if isinstance(raw, str) else str(fb)
            check(name.split("（")[0] + " → 回读不会被当 HTML 渲染", "text/html" not in ct,
                  "匿名 http=%s Content-Type=%s 含 script 标签=%s" % (fs, ct, "<script>" in body_txt),
                  severity="中危-低",
                  finding="落盘内容未做 magic-number 校验（/upload/report 原样保存），公开静态目录可放任意字节流；"
                          "扩展名受白名单约束所以不会被当 HTML/脚本执行，但恶意/伪造质检报告可无成本入库展示")
            if ".pdf" in (path or "") and b.get("code") == 200:
                check("伪装 PDF 的非 PDF 字节被拒（质检报告应校验文件头）", False,
                      "接口接受了 %d 字节任意内容并返回 %s" % (len(payload), path),
                      severity="低",
                      finding="FileUploadController.uploadReport:76-92 只按 Content-Type 选扩展名后 Files.write 原样落盘，"
                              "没有像 /aftersale/evidence 那样做 isRealImage/文件头校验；"
                              "可把伪造「质检报告」挂到商品详情页对外展示")
            else:
                check("非 PDF 分支落盘扩展名仍在白名单内" if b.get("code") == 200 else "非法类型「%s」被拒" % ctype,
                      b.get("code") != 200 or re.match(r"^/products/p_[0-9a-f]{16}\.(png|webp|jpg)$", path or ""),
                      "code=%s data=%s" % (b.get("code"), path))
    # 超大文件
    big = b"%PDF-1.4\n" + b"A" * (5 * 1024 * 1024 + 1024)
    part, mct = multipart("file", "big.pdf", "application/pdf", big)
    b, st = R("POST", "/upload/report", shop, raw=part, ctype=mct)
    check("超过 5MB 被拒", b.get("code") != 200, "code=%s msg=%s" % (b.get("code"), str(b.get("message") or "")[:26]))
    # 凭证接口的像素校验（对照组，证明另一条链有校验）
    part, mct = multipart("file", "evil.png", "image/png", b"<?php system($_GET['c']); ?>not-an-image")
    b, st = R("POST", "/aftersale/evidence", tA, raw=part, ctype=mct)
    check("售后凭证对伪装图片做内容校验并拒绝", b.get("code") != 200,
          "code=%s msg=%s" % (b.get("code"), str(b.get("message") or "")[:30]))
    # 文件名不参与落盘名：构造穿越名验证
    part, mct = multipart("file", "../../../../tmp/pwned.png", "image/png", PNG)
    b, st = R("POST", "/aftersale/evidence", tA, raw=part, ctype=mct)
    p2 = b.get("data") if isinstance(b.get("data"), str) else ""
    check("穿越文件名不影响落盘（服务端随机命名）", bool(re.match(r"^/evidence/e_[0-9a-f]{16}\.png$", p2 or "")),
          "data=%s" % p2)
    if p2:
        MADE_FILES.append(p2)
else:
    skip("文件上传", "无商家令牌")

# =========================================================== H3 内部入口
print("\n=== H3 · 免 JWT 的内部告警入口鉴权 ===")
for name, tok, body in [
    ("无 token", None, {"eventKey": "RT8:X", "targetUserId": 1, "title": "红队探针", "content": "探针"}),
    ("猜测 token", "do-not-use-in-prod", {"eventKey": "RT8:Y", "targetUserId": 1, "title": "红队探针", "content": "探针"}),
    ("空 body", "x", None),
]:
    hh = {"Content-Type": "application/json"}
    if tok:
        hh["X-Alert-Token"] = tok
    r = urllib.request.Request(BASE + "/api/internal/alerts/dispatch",
                               data=json.dumps(body).encode() if body is not None else b"{}",
                               method="POST", headers=hh)
    try:
        with urllib.request.urlopen(r, timeout=20) as x:
            code, payload = x.status, x.read().decode("utf-8", "ignore")
    except urllib.error.HTTPError as e:
        code, payload = e.code, e.read().decode("utf-8", "ignore")
    except Exception as e:
        code, payload = 0, str(e)
    accepted = '"code":200' in payload.replace(" ", "")
    check(name + " 被拒（内部入口默认关闭）", not accepted, "http=%s body=%s" % (code, payload[:90]))
n8 = q("SELECT COUNT(*) FROM notification WHERE biz_no LIKE '%%RT8%%'")
check("探针未写入任何站内信", n8 == "0", "biz_no LIKE '%%RT8%%' → %s" % n8)

# =========================================================== H4 脱敏口径横扫
print("\n=== H4 · 收件人手机号脱敏口径横扫（同一字段三种口径 = 漂移） ===")
RAW = re.compile(r'"(receiverPhone|phone|contactPhone|riderPhone|receiver_phone)"\s*:\s*"(1[3-9]\d{9})"')
uX, tX = new_user(2)
addrX = add_address(tX, 2)
noX, oidX, errX = order_pay_ship(tX, addrX, 1, 1)
if noX:
    R("POST", "/orders/%s/ship" % noX, shop)
    sweeps = [
        ("消费者·我的订单详情", "/orders/%s" % noX, tX),
        ("商家·订单列表", "/merchant/orders?page=1&size=5", shop),
        ("商家·订单详情", "/merchant/orders/%s" % noX, shop),
        ("商家·履约成本汇总", "/merchant/fulfillment/cost-summary", shop),
        ("商家·SLA 告警", "/merchant/sla-alerts", shop),
        ("平台·工单列表", "/platform-tickets", admin),
        ("平台·SLA 告警", "/admin/sla-alerts", admin),
        ("平台·控制台总览", "/admin/overview", admin),
    ]
    hits = []
    for name, path, tok in sweeps:
        if not tok:
            skip(name, "缺令牌")
            continue
        b, st = R("GET", path, tok)
        txt = json.dumps(b, ensure_ascii=False)
        m = RAW.findall(txt)
        masked = len(re.findall(r'"(receiverPhone|phone|contactPhone|riderPhone)"\s*:\s*"1[3-9]\d\*{4}\d{4}"', txt))
        print("      %-20s http=%s code=%s 明文=%d 脱敏=%d" % (name, st, b.get("code"), len(m), masked))
        for fld, val in m:
            hits.append((name, fld, val))
    for name, fld, val in hits:
        print("        ⚠ %s → \"%s\":\"%s\"" % (name, fld, val))
    check("全站视图手机号口径一致（不得有明文）", len(hits) == 0,
          "明文命中 %d 处：%s" % (len(hits), sorted({h[0] for h in hits})),
          severity="P2-高危",
          finding="OrderServiceImpl:493 收件手机号入库即明文（receiver_phone），:1526 商家侧 VO 直接透出不脱敏，"
                  "而 /auth/me、平台工单、SLA 视图都做了掩码——同一字段多处口径漂移（2026-10-25 G2 同类）")
else:
    skip("脱敏口径横扫", "测试订单未建成")

# =========================================================== H5 匿名可达面
print("\n=== H5 · 匿名可达面（状态码不可单独作数，比对响应体） ===")
targets = ["/actuator", "/actuator/env", "/actuator/metrics", "/actuator/heapdump",
           "/actuator/httptrace", "/v3/api-docs", "/swagger-ui/index.html", "/error",
           "/druid/index.html", "/api/../actuator/env"]
for t in targets:
    b, st, hd = req("GET", t, full=True)
    txt = b.get("_nonjson") if isinstance(b, dict) else json.dumps(b, ensure_ascii=False)
    txt = txt or ""
    is_spa = "<div id=\"app\">" in txt or "<!DOCTYPE" in txt.upper()[:40]
    interesting = any(k in txt for k in ("java.", "Traceback", "\"hikaricp", "disk.free", "password", "secret", "token"))
    print("      %-28s http=%s len=%-6d %s%s" % (t, st, len(txt), "SPA兜底页 " if is_spa else "",
                                                 "⚠疑似内部信息" if interesting else ""))
    check("%s 不暴露内部信息" % t, not interesting,
          "http=%s len=%d 前 60 字=%s" % (st, len(txt), txt[:60].replace("\n", " ")),
          severity="低", finding="匿名可读 actuator 指标（jvm/disk/hikaricp 内部容量信息）")
    if t == "/actuator/heapdump" and st == 200 and not is_spa:
        check("heapdump 未被下载（内存对象含令牌/密码）", False, "http=200 且非 SPA 兜底，疑似真产物",
              severity="P0-阻断", finding="管理端点未关闭")

# 500 响应体是否含栈
b, st = R("POST", "/orders/%s/refund/apply" % (noX or "X"), tX, body={"lines": [{"orderItemId": 1, "quantity": "abc"}]})
txt = json.dumps(b, ensure_ascii=False)
check("业务异常响应不含堆栈/SQL", ("at com.fresh" not in txt) and ("SQLException" not in txt),
      "body=%s" % txt[:110])

# =========================================================== 收尾
print("\n=== 收尾：清理测试数据与上传探针文件 ===")
for p in MADE_FILES:
    for root in (UPLOAD_DIR, os.path.join(os.getcwd(), "uploads")):
        f = os.path.normpath(os.path.join(root, p.lstrip("/")))
        if os.path.isfile(f):
            try:
                os.remove(f)
                print("      删除探针文件 %s" % f)
            except Exception as e:
                print("      删除失败 %s: %s" % (f, e))
purge()
left_u = q("SELECT COUNT(*) FROM user WHERE username LIKE '%s'" % RT)
left_o = q("SELECT COUNT(*) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % RT)
left_c = q("SELECT COUNT(*) FROM payment WHERE pay_no LIKE 'COMP%' AND order_id NOT IN (SELECT id FROM `order`)")
left_t = q("SELECT COUNT(*) FROM aftersale_ticket WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % RT)
files_left = len(glob.glob(os.path.join(UPLOAD_DIR, "products", "report*"))) if os.path.isdir(
    os.path.join(UPLOAD_DIR, "products")) else 0
check("清理完成 remain=0", left_u == "0" and left_o == "0" and left_t == "0",
      "users=%s orders=%s tickets=%s 孤儿COMP=%s 残留探针文件=%s" % (left_u, left_o, left_t, left_c, files_left))

print("\n=== 汇总 ===")
print("PASS %d / FAIL %d / SKIP %d" % (PASS, FAIL, SKIP))
sys.exit(1 if FAIL else 0)
