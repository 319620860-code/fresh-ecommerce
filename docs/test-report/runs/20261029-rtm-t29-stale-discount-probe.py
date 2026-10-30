#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T29：临期折扣价与商品改价后的价格一致性（授权自检，Java 与镜像同查）

假设：两侧都在「读取时」用临期折扣价覆盖商品售价。
  Java  ProductServiceImpl#toVO/toDetailVO → discount != null ? discount.getDiscountPrice() : p.getPrice()
        折扣行 discount_reminder.discount_price 是「建折扣那一刻」按当时价冻结的快照。
  镜像  domain.js#effPrice → p.discountPrice ?? p.price（同样冻结在种子时刻）
        且 Java 侧读折扣时带 status=1 + start<now<end 窗口，镜像 discountPrice 分支无任何窗口。
商家随后把售价改到折扣价之下时，折扣快照反而高于现价 ⇒ 顾客按「高于店里标价」成交。

判据（不看 HTTP 200，看落地金额）：
  A. 商家改价到 ¥30.00 后，消费者可见的商品详情/列表价应为 30.00；> 30.00 即失真。
  B. 用该商品下 1 件订单，payAmount（不含运费）应 ≤ 30.00；= 折扣快照即「按高于标价收款」。
  C. Java 折扣窗口到期后价格应回落；镜像 discountPrice 分支无到期概念（窗口对照）。
纪律：只在隔离实例（Java :8091 / 库 fresh_ecommerce_rt14、镜像 :3163 PERSIST=0）上跑；
      夹具前缀 rtm12_；商品改完立即恢复原价；订单创建后立刻取消；不触碰演示站与 state.json。
"""
import json
import os
import random
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

JAVA = "http://localhost:8091/api"
NODE = "http://localhost:3181/api"
DB = "fresh_ecommerce_rt14"
MIRROR_DIR = r"D:/biyesheji/fresh-ecommerce/web-preview"
PID = 4                      # 云南蓝莓：Java 有生效折扣行(79.90→55.93)，镜像种子同带 discountPrice=55.93
LOW_PRICE = "30.00"          # 改到折扣快照之下
PWD = "Rtm29Test1"
SFX = time.strftime("%H%M%S")
LOG = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-t29-stale-discount.log"
FINDINGS = []

_lf = open(LOG, "a", encoding="utf-8")


def log(msg):
    print(msg)
    _lf.write(msg + "\n")
    _lf.flush()


def finding(sev, tid, title, evidence, impact, root, fix):
    FINDINGS.append((sev, tid, title))
    log("  [确认缺陷 %s %s] %s" % (sev, tid, title))
    log("    实证: %s" % evidence)
    log("    影响: %s" % impact)
    log("    根因: %s" % root)
    log("    修法: %s" % fix)


def sql(q):
    r = subprocess.run(["mysql", "-uroot", "-p123456", "--default-character-set=utf8", DB,
                        "-N", "-e", q], capture_output=True)
    return r.stdout.decode("utf-8", "replace").strip()


class Api:
    def __init__(self, base, tag):
        self.base = base
        self.tag = tag
        self.token = None

    def call(self, method, path, body=None, params=None, token=None):
        url = self.base + path
        if params:
            url += "?" + urllib.parse.urlencode(params)
        data = None if body is None else json.dumps(body).encode("utf-8")
        req = urllib.request.Request(url, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        tok = self.token if token is None else token
        if tok:
            req.add_header("Authorization", "Bearer " + tok)
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                raw, http = r.read().decode("utf-8", "replace"), r.status
        except urllib.error.HTTPError as e:
            http, raw = e.code, e.read().decode("utf-8", "replace")
        except Exception as e:  # noqa: BLE001
            return {"http": 0, "code": None, "msg": "TRANSPORT %s" % e, "data": None}
        try:
            j = json.loads(raw)
        except Exception:  # noqa: BLE001
            return {"http": http, "code": None, "msg": "NON-JSON", "data": None}
        return {"http": http, "code": j.get("code"), "msg": j.get("message"), "data": j.get("data")}

    def login(self, username, password):
        r = self.call("POST", "/auth/login", {"username": username, "password": password})
        self.token = (r["data"] or {}).get("token")
        return r["code"] == 200 and self.token


def num(v):
    try:
        return round(float(v), 2)
    except (TypeError, ValueError):
        return None


def detail(C, pid):
    r = C.call("GET", "/products/%s" % pid)
    d = r["data"] or {}
    return {"code": r["code"], "msg": r["msg"], "price": num(d.get("price")),
            "discountPrice": num(d.get("discountPrice")), "discountRate": d.get("discountRate"),
            "origin": d.get("originalPrice")}


def merchant_product_body(C, pid):
    """取商家侧当前商品，拼一个合法的全量编辑表单（只改价）。"""
    r = C.call("GET", "/merchant/products", params={"page": 1, "size": 100})
    recs = ((r["data"] or {}).get("records") if isinstance(r["data"], dict) else r["data"]) or []
    p = next((x for x in recs if x.get("id") == pid), None)
    if not p:
        return None
    return {"name": p["name"], "subtitle": p.get("subtitle"), "categoryId": p["categoryId"],
            "price": LOW_PRICE, "originalPrice": p.get("originalPrice"),
            "stock": p.get("stock"), "unit": p.get("unit") or "盒",
            "mainImage": p.get("mainImage"), "description": p.get("description"),
            "shelfLifeDays": p.get("shelfLifeDays"), "expiryDate": p.get("expiryDate"),
            "freshnessLevel": p.get("freshnessLevel"), "coldChainRequired": p.get("coldChainRequired")}


def restore_price(C, pid, price):
    body = merchant_product_body(C, pid)
    if not body:
        return None
    body["price"] = price
    return C.call("PUT", "/merchant/products/%s" % pid, body)


def new_buyer(C, tag):
    un = "rtm12_%s_%s" % (tag, SFX)
    phone = "137" + "".join(random.choice("0123456789") for _ in range(8))
    r = C.call("POST", "/auth/register", {"username": un, "password": PWD, "phone": phone})
    if r["code"] != 200:
        log("    买家注册失败 %s %s" % (r["code"], r["msg"]))
        return None
    if not C.login(un, PWD):
        return None
    C.call("POST", "/addresses", {"receiver": "T29", "phone": phone, "province": "四川省",
                                  "city": "成都市", "district": "武侯区", "detail": "科华北路 66 号",
                                  "inColdZone": 1, "isDefault": 1})
    r = C.call("GET", "/addresses", params={"page": 1, "size": 10})
    d = r["data"]
    addrs = (d or {}).get("records") if isinstance(d, dict) else d
    return addrs[0]["id"] if addrs else None


def run_side(base, tag, admin_token=None):
    C = Api(base, tag)
    out = {"side": tag}
    log("\n### %s (%s)" % (tag, base))
    if not C.login("shop", "123456"):
        log("  商家登录失败，跳过")
        return out
    d0 = detail(C, PID)
    log("  ① 折扣生效中，消费者可见价: %s（discountPrice=%s rate=%s）" % (d0["price"], d0["discountPrice"], d0["discountRate"]))
    out["before"] = d0

    body = merchant_product_body(C, PID)
    if not body:
        log("  商家侧未找到商品 %s，跳过" % PID)
        return out
    r = C.call("PUT", "/merchant/products/%s" % PID, body)
    log("  ② 商家把售价改为 ¥%s -> code=%s %s" % (LOW_PRICE, r["code"], r["msg"]))
    if r["code"] != 200:
        return out
    out["merchantSetPrice"] = LOW_PRICE

    d1 = detail(C, PID)
    log("  ③ 改价后消费者可见价: %s（discountPrice=%s）" % (d1["price"], d1["discountPrice"]))
    out["after"] = d1

    # 列表页同样口径（搜索/排序/推荐都按列表价，且不受详情缓存影响）
    lp = list_price(C, "蓝莓", PID)
    log("  ③b 列表页价格: %s" % lp)
    out["listPrice"] = lp

    buyer = Api(base, tag + "-buyer")
    addr_id = new_buyer(buyer, tag)
    if addr_id:
        ro = buyer.call("POST", "/orders", {"productId": PID, "quantity": 1, "addressId": addr_id})
        od = ro["data"] or {}
        pay = num(od.get("payAmount"))
        goods = num(od.get("totalAmount"))
        log("  ④ 买家下单 1 件 -> code=%s totalAmount=%s payAmount=%s" % (ro["code"], goods, pay))
        out["order"] = {"code": ro["code"], "totalAmount": goods, "payAmount": pay,
                        "orderNo": od.get("orderNo")}
        if od.get("orderNo"):
            buyer.call("POST", "/orders/%s/cancel" % od["orderNo"])
    else:
        log("  ④ 买家/地址前置不足，跳过下单")

    # 复原
    rr = restore_price(C, PID, "79.90")
    log("  ⑤ 售价复原 -> code=%s" % rr["code"])
    out["restored"] = rr["code"]
    return out


def rearm_java_discount():
    """把 Java 侧的演示折扣恢复到「生效中」，让探针可重复跑（改价会失效折扣，见 T29-A 修法）。"""
    sql("update discount_reminder set status=1, reason='NEAR_EXPIRY', original_price=79.90, "
        "discount_rate=0.70, discount_price=55.93, start_time=now()-interval 1 hour, "
        "end_time=now()+interval 2 day where product_id=%s" % PID)
    if sql("select count(*) from discount_reminder where product_id=%s" % PID) in ("0", ""):
        sql("insert into discount_reminder(product_id,original_price,discount_rate,discount_price,"
            "reason,start_time,end_time,status) values(%s,79.90,0.70,55.93,'NEAR_EXPIRY',"
            "now()-interval 1 hour,now()+interval 2 day,1)" % PID)


def window_check_java():
    """C1：Java 折扣到期后价格必须回落。走列表口径（详情有 60s 进程内缓存，SQL 直改不会失效它）。"""
    C = Api(JAVA, "java")
    rearm_java_discount()
    inw = list_price(C, "蓝莓", PID)
    sql("update discount_reminder set end_time=now()-interval 1 minute where product_id=%s" % PID)
    expd = list_price(C, "蓝莓", PID)
    rearm_java_discount()
    ok = expd == 79.9
    log("  C1 [java] 折扣窗内列表价 ¥%s → 到期后 ¥%s（应回落原价 79.90）  %s"
        % (inw, expd, "✅" if ok else "❌"))
    return ok


def list_price(C, keyword, pid):
    r = C.call("GET", "/products", params={"keyword": keyword, "page": 1, "size": 10})
    recs = ((r["data"] or {}).get("records") if isinstance(r["data"], dict) else r["data"]) or []
    return next((num(x.get("price")) for x in recs if x.get("id") == pid), None)


def window_check_node():
    """C2：镜像 effPrice 必须同样校验折扣窗口（T29-B 修复点，直接调用 domain 纯函数断言）。"""
    script = (
        "const D=require('./lib/domain');"
        "const past=D.effPrice({price:79.90,discountPrice:55.93,discountExpireAt:'2020-01-01 00:00:00'});"
        "const future=D.effPrice({price:79.90,discountPrice:55.93,discountExpireAt:'2099-01-01 00:00:00'});"
        "console.log('T29C2='+past+'|'+future)"
    )
    env = dict(os.environ, PERSIST="0", STATE_FILE=os.path.join(tempfile.gettempdir(), "t29-state.json"))
    r = subprocess.run(["node", "-e", script], cwd=MIRROR_DIR, capture_output=True, env=env)
    out = r.stdout.decode("utf-8", "replace")
    hit = next((ln for ln in out.splitlines() if ln.startswith("T29C2=")), None)
    if not hit:
        log("  C2 [node] 断言脚本失败: %s" % (r.stderr.decode("utf-8", "replace") or out)[:200])
        return False
    past, _, future = hit[len("T29C2="):].partition("|")
    ok = past == "79.9" and future == "55.93"
    log("  C2 [node] effPrice 窗内=¥%s 窗口外=¥%s（应为 55.93 / 79.9）  %s"
        % (future, past, "✅" if ok else "❌"))
    return ok


def main():
    log("\n================ T29 临期折扣快照 vs 商家改价  %s ================" % time.strftime("%F %T"))
    rearm_java_discount()
    j = run_side(JAVA, "java")
    n = run_side(NODE, "node")

    log("\n### 判据 A：改价后价格一致性（缺陷 T29-A 判据）")
    rows = []
    for s in (j, n):
        if "after" not in s:
            continue
        exp = float(LOW_PRICE)
        bad_price = (s["after"]["price"] or 0) > exp + 0.001
        pay = (s.get("order") or {}).get("payAmount")
        bad_pay = pay is not None and pay > exp + 0.001
        log("  [%s] 现价 ¥%s → 详情显示 ¥%s %s；1 件成交 ¥%s %s"
            % (s["side"], exp, s["after"]["price"], "❌失真" if bad_price else "✅",
               pay, "❌高于标价" if bad_pay else "✅"))
        rows.append((s["side"], bad_price, bad_pay, s["after"]["price"], pay))

    if any(r[1] for r in rows):
        finding("P1", "T29-A",
                "商品改价后临期折扣快照不失效：消费者可见价与成交价可高于商家当前售价",
                "；".join("%s 现价 ¥%s 但详情/成交 ¥%s（pay=%s）" % (r[0], LOW_PRICE, r[3], r[4]) for r in rows),
                "① 顾客按高于店里标价收款（多收 86%：55.93 vs 30.00）；② 商家改价「不生效」，"
                "价格治理与 price_asc 排序、活动页展示全部与实际结算脱节；③ 商家可反向利用："
                "把标价改低赢搜索排序，实际按高折扣快照收款（挂低卖高）。",
                "折扣价是建折扣那一刻冻结的列（discount_reminder.discount_price / 镜像 p.discountPrice），"
                "读时直接覆盖现价，商家改价路径（Java MerchantConsoleServiceImpl#updateProduct、"
                "镜像 routes/merchant.js PUT /api/merchant/products/:id）不触碰折扣，也不比较现价。",
                "改价即失效（两侧同构）：商家更新 price 后把该商品生效中的折扣置为失效"
                "（Java discount_reminder.status=0；镜像清 discountPrice/discountRate/discountExpireAt "
                "与 dynamic* 三件套），演示折扣由启动自愈重新武装。")

    log("\n### 判据 B：目录重灌后折扣行 id 漂移（缺陷 T29-C 判据）")
    orphan = sql("select concat(d.product_id,'|',p.name,'|',d.status) from discount_reminder d "
                 "join product p on p.id=d.product_id "
                 "where d.reason='NEAR_EXPIRY' and d.status=1 and d.product_id<>%s" % PID)
    strawberry = detail(Api(JAVA, "java"), 3)["price"]
    log("  [java] 非目标商品的生效种子折扣行: %s；草莓可见价 ¥%s（镜像 ¥69.9）  %s"
        % (orphan or "无", strawberry, "✅" if not orphan and strawberry == 69.9 else "❌"))
    if orphan:
        finding("P2", "T29-C",
                "目录重灌后临期折扣行跟着商品 id 漂移到别的商品：被错标商品凭空多出一个 7 折",
                "discount_reminder 中 reason=NEAR_EXPIRY 的生效行指向 product_id=%s（应为 %s）" % (orphan, PID),
                "草莓被无端 7 折（69.90→48.93），镜像按 69.90 收款——同商品两侧差价 21 元，"
                "且种子判存只看「该商品是否有折扣行」，永远不会自愈。",
                "折扣行按 product_id 关联且无外键；重灌把 AUTO_INCREMENT 重置后，历史行落到了新商品上。",
                "initDiscountReminder 先回收指向非目标商品的 NEAR_EXPIRY 生效行，"
                "再把判存条件从「存在任意行」收紧为「存在生效行」，使演示折扣在失效后可重新武装。")

    log("\n### 判据 C：折扣生效窗口（缺陷 T29-B 判据）")
    okj = window_check_java()
    okn = window_check_node()
    if not (okj and okn):
        finding("P2", "T29-B",
                "镜像临期折扣缺生效窗口：discountPrice 永久生效，与 Java 的 status+时间窗口径不一致",
                "C1 java 窗口到期回落=%s；C2 node effPrice 窗口校验=%s" % (okj, okn),
                "线上演示站（镜像）的临期 7 折不随保质期到期回落原价，与后端真值分叉。",
                "镜像把折扣建模成商品上的静态字段，丢掉了 Java 折扣行的时间窗语义。",
                "镜像种子补 discountExpireAt（与 Java end_time 同口径 now+2d），effPrice 与 "
                "dynamicPrice 一样校验到期回落原价，productVO 的折扣字段同口径只在下发窗内值。")

    log("\n汇总：%d 条待修缺陷" % len(FINDINGS))
    for f in FINDINGS:
        log("  - %s %s %s" % f)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
