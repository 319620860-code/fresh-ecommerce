#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 批次级库存（FEFO）端到端验证（stdlib + mysql CLI）。
覆盖：
  B1 采购入库生成批次，商品到期日对齐最早批次
  B2 下单按先到期先出（FEFO）分配批次并落 order_item_batch 台账
  B3 早批次耗尽后商品到期日滚动到晚批次
  B4 取消订单按台账精确回补批次（不串批、不多补）
  B5 到期批次自动报废：批次清零 + 库存扣减 + EXPIRE 流水带 batch_id
依赖：后端 8081（`stock.expiry-writeoff-interval-ms` 建议调到 10000 便于观察 B5）、MySQL。
"""
import urllib.request, urllib.error, urllib.parse, json, sys, os, subprocess, time, datetime

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://127.0.0.1:8081"
# 库名跟着 run_all 下发的 MYSQL 命令串走（旧别名 MYSQL_DB 优先）：写死 fresh_ecommerce 时，
# BASE 指向隔离后端而 db() 仍去读主库，断言全空、报成业务失败（2026-10-28 实测）。
DB = (os.environ.get("MYSQL_DB")
      or (os.environ["MYSQL"].split()[-1] if os.environ.get("MYSQL") else "fresh_ecommerce"))
PW = "123456"
STAMP = datetime.datetime.now().strftime("%m%d%H%M%S")

results = []


def req(method, path, body=None, token=None):
    url = BASE + path
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=30) as resp:
            return resp.status, json.loads(resp.read().decode())
    except urllib.error.HTTPError as e:
        try:
            b = json.loads(e.read().decode())
        except Exception:
            b = {"raw": "http %d" % e.code}
        return e.code, b


def db(sql):
    p = subprocess.run(["mysql", "-uroot", "-p123456", DB, "-N", "-B", "-e", sql],
                       capture_output=True, text=True)
    if p.returncode != 0:
        raise RuntimeError("mysql failed: %s" % p.stderr)
    return p.stdout.strip()


def login(username):
    st, d = req("POST", "/api/auth/login", {"username": username, "password": PW})
    tok = (d.get("data") or {}).get("token")
    if st != 200 or not tok:
        raise RuntimeError("login %s failed: %s %s" % (username, st, d))
    return tok


def check(name, cond, detail=""):
    results.append((name, bool(cond), detail))
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", name, (" :: " + str(detail)) if detail else ""))


# 本套件自建的夹具（商品/供应商）必须在结束时删除：
# B1e 校验的是全库不变式 SUM(product_batch.available_qty)=product.stock，
# 遗留夹具会把下一轮 B1e 直接顶红，也会在商家端商品列表里堆垃圾行。
FIXTURE_PRODUCTS = []
FIXTURE_SUPPLIERS = []


def purge_fixtures():
    if not FIXTURE_PRODUCTS and not FIXTURE_SUPPLIERS:
        return
    ids = ",".join(str(i) for i in FIXTURE_PRODUCTS)
    if ids:
        db("DELETE FROM stock_log WHERE product_id IN (%s);" % ids)
        db("DELETE FROM product_batch WHERE product_id IN (%s);" % ids)
        db("DELETE FROM purchase_order WHERE product_id IN (%s);" % ids)
        db("DELETE FROM product WHERE id IN (%s);" % ids)
    sup = ",".join(str(i) for i in FIXTURE_SUPPLIERS)
    if sup:
        db("DELETE FROM supplier WHERE id IN (%s);" % sup)
    print("[CLEANUP] 夹具已回收：商品 %d 个、供应商 %d 家" % (len(FIXTURE_PRODUCTS), len(FIXTURE_SUPPLIERS)))


def iso(days):
    return (datetime.datetime.now() + datetime.timedelta(days=days)).strftime("%Y-%m-%dT%H:%M:%S")


def new_product(shop, name, expiry=None):
    body = {"name": name, "categoryId": 1, "price": 9.9, "stock": 0,
            "freshnessLevel": "FRESH", "coldChainRequired": 0, "description": "batch e2e"}
    if expiry:
        body["expiryDate"] = expiry
    st, d = req("POST", "/api/merchant/products", body, shop)
    pid = (d.get("data") or {}).get("id")
    if d.get("code") != 200 or not pid:
        raise RuntimeError("create product failed: %s" % d)
    FIXTURE_PRODUCTS.append(pid)
    req("PUT", "/api/merchant/products/%s/status?status=1" % pid, None, shop)
    return pid


def purchase_receive(shop, pid, supplier_id, qty, batch_no, expires_at):
    st, d = req("POST", "/api/merchant/purchases", {
        "productId": pid, "quantity": qty, "supplierId": supplier_id, "unitPrice": 5.5,
        "batchNo": batch_no, "producedAt": iso(-1), "expiresAt": expires_at, "remark": "batch-e2e"
    }, shop)
    po = d.get("data") or {}
    if d.get("code") != 200 or not po.get("id"):
        raise RuntimeError("create purchase failed: %s" % d)
    st, d = req("POST", "/api/merchant/purchases/%s/receive" % po["id"], None, shop)
    if d.get("code") != 200:
        raise RuntimeError("receive purchase failed: %s" % d)
    return po["id"]


def main():
    shop = login("shop")
    user = login("user")
    st, d = req("POST", "/api/merchant/suppliers", {
        "name": "批次E2E供应商-" + STAMP, "contact": "测试", "phone": "13800000000"}, shop)
    supplier_id = (d.get("data") or {}).get("id")
    check("B0 创建供应商", d.get("code") == 200 and supplier_id, d.get("message"))
    if not supplier_id:
        return
    FIXTURE_SUPPLIERS.append(supplier_id)

    # ---------- B1 采购入库 → 批次与商品到期日 ----------
    pid = new_product(shop, "FEFO测试商品-" + STAMP)
    early_date = (datetime.date.today() + datetime.timedelta(days=2)).isoformat()
    late_date = (datetime.date.today() + datetime.timedelta(days=10)).isoformat()
    purchase_receive(shop, pid, supplier_id, 5, "EARLY-" + STAMP, iso(2))
    st, d = req("GET", "/api/merchant/products?page=1&size=100", None, shop)
    prod = next((r for r in ((d.get("data") or {}).get("records") or []) if r.get("id") == pid), {})
    check("B1a 首批入库后库存=5", prod.get("stock") == 5, "stock=%s" % prod.get("stock"))
    exp1 = db("SELECT DATE_FORMAT(MIN(expires_at),'%%Y-%%m-%%d') FROM product_batch "
              "WHERE product_id=%d AND available_qty>0;" % pid)
    check("B1b 商品到期日=最早批次到期日", exp1 == early_date, "batch_exp=%s expect=%s" % (exp1, early_date))

    purchase_receive(shop, pid, supplier_id, 5, "LATE-" + STAMP, iso(10))
    stock = db("SELECT stock FROM product WHERE id=%d;" % pid)
    check("B1c 二批入库后库存=10", stock == "10", "stock=%s" % stock)
    exp2 = db("SELECT DATE_FORMAT(expiry_date,'%%Y-%%m-%%d') FROM product WHERE id=%d;" % pid)
    check("B1d 商品到期日仍取最早批次", exp2 == early_date, "product_exp=%s" % exp2)
    drift = db("SELECT COUNT(*) FROM (SELECT p.id FROM product p JOIN product_batch b ON b.product_id=p.id "
               "GROUP BY p.id, p.stock HAVING p.stock <> SUM(b.available_qty)) t;")
    check("B1e 批次合计=商品库存（无漂移）", drift == "0", "drift_products=%s" % drift)
    # B1f 孤儿批次：B1e 用 JOIN 只看"有批次的商品"，商品行被删掉而批次行残留时
    # 两边都不红，但全库 SUM(available_qty) 会永远大于 SUM(stock)，
    # 库存报表与损耗口径就此对不上（历史上一次中途中断的跑批就留下过一条残留）。
    orphan = db("SELECT COUNT(*) FROM product_batch b LEFT JOIN product p ON p.id=b.product_id "
                "WHERE p.id IS NULL;")
    check("B1f 无孤儿批次（商品行已不存在的批次）", orphan == "0", "orphan_batches=%s" % orphan)

    # ---------- B2 下单 FEFO 分配 ----------
    st, d = req("POST", "/api/cart", {"productId": pid, "quantity": 6}, user)
    cart = (d.get("data") or [])
    st, d = req("GET", "/api/cart", None, user)
    mine = [it for it in (d.get("data") or []) if it.get("productId") == pid]
    check("B2a 加购 6 件", d.get("code") == 200 and mine and mine[0].get("quantity") == 6, "cart=%s" % mine)
    st, d = req("GET", "/api/addresses", None, user)
    addrs = d.get("data") or []
    if not addrs:
        st, d = req("POST", "/api/addresses", {"receiver": "测试", "phone": "13800000000",
                                               "province": "上海市", "city": "上海市", "district": "浦东新区",
                                               "detail": "E2E 路 1 号", "inColdZone": 1, "isDefault": 1}, user)
        addrs = [{"id": d.get("data")}]
    addr_id = addrs[0]["id"]
    st, d = req("POST", "/api/orders", {"addressId": addr_id,
                                        "cartItemIds": [mine[0]["id"]], "remark": "batch-e2e"}, user)
    # 频控保护（默认 10 秒 1 单）：紧随其它套件运行时同一账号可能刚下过单，
    # 撞上频控就等窗口后重试，避免把环境时序当成业务失败
    for _ in range(3):
        if d.get("code") == 200 or "下单过于频繁" not in str(d.get("message")):
            break
        time.sleep(10.5)
        st, d = req("POST", "/api/orders", {"addressId": addr_id,
                                            "cartItemIds": [mine[0]["id"]], "remark": "batch-e2e"}, user)
    order = d.get("data") or {}
    oid, ono = order.get("id"), order.get("orderNo")
    check("B2b 创建订单（6 件）", d.get("code") == 200 and oid and ono, "resp=%s" % d)
    if not oid:
        return

    alloc = db("SELECT pb.batch_no, oib.quantity FROM order_item_batch oib "
               "JOIN product_batch pb ON pb.id=oib.batch_id WHERE oib.order_id=%d "
               "ORDER BY pb.expires_at;" % oid)
    got = [line.split("\t") for line in alloc.splitlines() if line.strip()]
    expect = [["EARLY-" + STAMP, "5"], ["LATE-" + STAMP, "1"]]
    check("B2c FEFO：早批次先扣满 5、晚批次扣 1", got == expect, "alloc=%s" % got)
    total = db("SELECT SUM(quantity) FROM order_item_batch WHERE order_id=%d;" % oid)
    check("B2d 台账合计=下单量 6", total == "6", "total=%s" % total)
    avail = db("SELECT GROUP_CONCAT(batch_no,':',available_qty ORDER BY expires_at) "
               "FROM product_batch WHERE product_id=%d AND available_qty>0;" % pid)
    check("B2e 早批次清零、晚批次余 4",
          avail == "EARLY-%s:0,LATE-%s:4" % (STAMP, STAMP) or avail == "LATE-%s:4" % STAMP, "avail=%s" % avail)
    exp3 = db("SELECT DATE_FORMAT(expiry_date,'%%Y-%%m-%%d') FROM product WHERE id=%d;" % pid)
    check("B2f 早批次耗尽后商品到期日滚动到晚批次", exp3 == late_date, "product_exp=%s" % exp3)

    # ---------- B3 取消订单 → 精确回补 ----------
    st, d = req("POST", "/api/orders/%s/cancel" % ono, None, user)
    check("B3a 取消待支付订单", d.get("code") == 200, d.get("message"))
    left = db("SELECT COUNT(*) FROM order_item_batch WHERE order_id=%d;" % oid)
    check("B3b 取消后台账行已回销", left == "0", "rows=%s" % left)
    a1 = db("SELECT available_qty FROM product_batch WHERE product_id=%d AND batch_no='EARLY-%s';" % (pid, STAMP))
    a2 = db("SELECT available_qty FROM product_batch WHERE product_id=%d AND batch_no='LATE-%s';" % (pid, STAMP))
    check("B3c 批次精确回补为 5/5", a1 == "5" and a2 == "5", "early=%s late=%s" % (a1, a2))
    stock = db("SELECT stock FROM product WHERE id=%d;" % pid)
    check("B3d 商品库存回到 10", stock == "10", "stock=%s" % stock)
    exp4 = db("SELECT DATE_FORMAT(expiry_date,'%%Y-%%m-%%d') FROM product WHERE id=%d;" % pid)
    check("B3e 商品到期日回退到最早批次", exp4 == early_date, "product_exp=%s" % exp4)

    # ---------- B4 到期批次自动报废 ----------
    epid = new_product(shop, "FEFO到期测试-" + STAMP)
    epo_id = purchase_receive(shop, epid, supplier_id, 3, "EXP-" + STAMP, iso(1))
    db("UPDATE product_batch SET expires_at = DATE_SUB(CURDATE(), INTERVAL 1 DAY) WHERE product_id=%d;" % epid)
    db("UPDATE product SET expiry_date = DATE_SUB(CURDATE(), INTERVAL 1 DAY) WHERE id=%d;" % epid)
    # 定时任务 5 分钟一轮，靠等待窗口判定等于掷骰子；改用管理端手动触发接口，用例可确定性复跑
    admin = login("admin")
    st, d = req("POST", "/api/admin/expiry-writeoff/scan", None, admin)
    check("B4z 管理端手动触发到期报废扫描", st == 200 and (d.get("data") or 0) >= 1,
          "http=%s resp=%s" % (st, d))
    deadline = time.time() + 15
    while time.time() < deadline:
        s = db("SELECT stock FROM product WHERE id=%d;" % epid)
        if s == "0":
            break
        time.sleep(3)
    stock = db("SELECT stock FROM product WHERE id=%d;" % epid)
    bavail = db("SELECT available_qty FROM product_batch WHERE product_id=%d;" % epid)
    check("B4a 到期批次被自动清零", stock == "0" and bavail == "0", "stock=%s batch_avail=%s" % (stock, bavail))
    log = db("SELECT biz_type, change_qty, batch_id FROM stock_log WHERE product_id=%d ORDER BY id DESC LIMIT 1;" % epid)
    parts = log.split("\t") if log else []
    check("B4b 生成 EXPIRE 流水且带 batch_id",
          len(parts) == 3 and parts[0] == "EXPIRE" and parts[1] == "-3" and parts[2] not in ("", "NULL"),
          "log=%s" % log)
    pexp = db("SELECT IFNULL(DATE_FORMAT(expiry_date,'%%Y-%%m-%%d'),'NULL') FROM product WHERE id=%d;" % epid)
    check("B4c 无可用批次后商品到期日置空", pexp == "NULL", "product_exp=%s" % pexp)
    # B4d 商家「批次库存」剩余量随报废归零（采购行本身不能继续显示有货）
    st, d = req("GET", "/api/merchant/purchases/batches", None, shop)
    row = next((x for x in (d.get("data") or []) if x.get("id") == epo_id), None)
    check("B4d 批次库存剩余量随报废归零",
          st == 200 and row is not None and row.get("remaining") == 0,
          "http=%s row=%s" % (st, row))


if __name__ == "__main__":
    try:
        main()
    finally:
        purge_fixtures()
    # 提前 return 的路径（如建单失败）也必须以非 0 退出，否则失败会被当成通过
    ok = sum(1 for _, c, _ in results if c)
    print("\n===== %d/%d PASS =====" % (ok, len(results)))
    sys.exit(0 if ok == len(results) else 1)
