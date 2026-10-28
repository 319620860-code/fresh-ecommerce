#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 供应商资质与准入校验 端到端验证（stdlib + mysql CLI）。
覆盖：
  S1 资质字段保存与状态推导（待完善 / 已核验 / 已过期）
  S2 信用代码格式校验
  S3 过期供应商：建单即拦；「建单后才过期」的存量单在入库侧被第二道守卫拦下（单据保持 PENDING）
  S4 换证恢复资质后，同一采购单重试入库成功
  S5 资质巡检（走管理端手动触发接口，不等 6 小时窗口）：过期/临期供应商生成幂等站内信并回写状态
  S6 主体四要素（法定代表人/开户行）建档、更新与落库——离线核验工具的台账来源
依赖：后端 8081、MySQL。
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


def day(offset):
    return (datetime.date.today() + datetime.timedelta(days=offset)).isoformat()


def create_supplier(shop, name, **kw):
    body = {"name": name, "contact": "资质测试", "phone": "13800000000"}
    body.update(kw)
    st, d = req("POST", "/api/merchant/suppliers", body, shop)
    sid = (d.get("data") or {}).get("id")
    if sid:
        FIXTURE_SUPPLIERS.append(sid)
    return d


# 夹具自建的商品/供应商结束时必须回收：商家端档案列表会一直堆这些测试行，
# 且遗留批次会让 batch_stock_e2e 的 B1e 全库不变式校验下一轮直接变红。
FIXTURE_PRODUCTS = []
FIXTURE_SUPPLIERS = []


def purge_fixtures():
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


def main():
    shop = login("shop")
    st, d = req("POST", "/api/merchant/products", {
        "name": "供应商资质测试商品-" + STAMP, "categoryId": 1, "price": 12.5, "stock": 0,
        "freshnessLevel": "FRESH", "coldChainRequired": 0, "description": "supplier qual e2e"}, shop)
    pid = (d.get("data") or {}).get("id")
    if d.get("code") != 200 or not pid:
        raise RuntimeError("create product failed: %s" % d)
    FIXTURE_PRODUCTS.append(pid)

    # ---------- S1 状态推导 ----------
    d = create_supplier(shop, "资质待完善-" + STAMP)
    check("S1a 未录入资质 → 待完善", d.get("code") == 200
          and (d.get("data") or {}).get("qualificationStatus") == "UNVERIFIED", d.get("data"))
    plain_sid = (d.get("data") or {}).get("id")

    d = create_supplier(shop, "资质齐全-" + STAMP, creditCode="91310115MA1K4X8N2T",
                        licenseNo="LIC-" + STAMP, licenseExpiry=day(365),
                        foodLicenseNo="FOOD-" + STAMP, foodLicenseExpiry=day(365))
    check("S1b 三证齐全未过期 → 已核验", d.get("code") == 200
          and (d.get("data") or {}).get("qualificationStatus") == "VERIFIED", d.get("data"))
    verified_sid = (d.get("data") or {}).get("id")

    d = create_supplier(shop, "资质已过期-" + STAMP, creditCode="91310115MA1K4X8N3U",
                        licenseNo="LIC-EXP-" + STAMP, licenseExpiry=day(-3),
                        foodLicenseNo="FOOD-EXP-" + STAMP, foodLicenseExpiry=day(365))
    expired_sup = d.get("data") or {}
    sid = expired_sup.get("id")
    check("S1c 营业执照过期 → 已过期", d.get("code") == 200
          and expired_sup.get("qualificationStatus") == "EXPIRED", expired_sup)

    # ---------- S2 信用代码校验 ----------
    d = create_supplier(shop, "信用代码非法-" + STAMP, creditCode="abc123")
    check("S2a 非法信用代码被拒绝", d.get("code") != 200 and "信用代码" in (d.get("message") or ""),
          "code=%s msg=%s" % (d.get("code"), d.get("message")))
    check("S2b 非法请求未落库", db("SELECT COUNT(*) FROM supplier WHERE name='信用代码非法-%s';" % STAMP) == "0")

    # ---------- S3 过期供应商：建单即拦（阶段 24 收紧后的口径） ----------
    # 旧断言写的是「过期供应商可建采购单（待入库）」，与现在的产品口径相反：
    # 建单侧就拦（PurchaseServiceImpl:186），避免生成一张必然卡在入库的采购单。
    def new_purchase(supplier_id):
        return req("POST", "/api/merchant/purchases", {
            "productId": pid, "quantity": 4, "supplierId": supplier_id, "unitPrice": 8.8,
            "batchNo": "SUPQUAL-" + STAMP, "expiresAt": (datetime.datetime.now()
                                                         + datetime.timedelta(days=30)).strftime("%Y-%m-%dT%H:%M:%S"),
            "remark": "supplier qual e2e"}, shop)

    st, d = new_purchase(sid)
    check("S3a 过期供应商建采购单被拦截", d.get("code") != 200 and "资质已过期" in (d.get("message") or ""),
          "code=%s msg=%s" % (d.get("code"), d.get("message")))
    check("S3b 拦截后未生成采购单",
          db("SELECT COUNT(*) FROM purchase_order WHERE product_id=%d AND supplier_id=%d;" % (pid, sid)) == "0")
    check("S3c 拦截后库存未增加", db("SELECT stock FROM product WHERE id=%d;" % pid) == "0")

    # ---------- S3d 入库侧第二道守卫：建单后才过期的存量采购单 ----------
    st, d = new_purchase(verified_sid)
    po_id = (d.get("data") or {}).get("id")
    check("S3d 资质齐全供应商可建单", d.get("code") == 200 and po_id, d.get("message"))
    if not po_id:
        return
    st, d = req("PUT", "/api/merchant/suppliers/%s" % verified_sid, {
        "name": "资质齐全-" + STAMP, "contact": "资质测试", "phone": "13800000000",
        "creditCode": "91310115MA1K4X8N2T", "licenseNo": "LIC-" + STAMP, "licenseExpiry": day(-1),
        "foodLicenseNo": "FOOD-" + STAMP, "foodLicenseExpiry": day(365)}, shop)
    check("S3e 证照改成过期后状态回写 EXPIRED", d.get("code") == 200
          and (d.get("data") or {}).get("qualificationStatus") == "EXPIRED", d.get("data"))
    st, d = req("POST", "/api/merchant/purchases/%s/receive" % po_id, None, shop)
    check("S3f 入库被资质校验拦截", d.get("code") != 200 and "资质已过期" in (d.get("message") or ""),
          "code=%s msg=%s" % (d.get("code"), d.get("message")))
    check("S3g 拦截后采购单仍为 PENDING",
          db("SELECT status FROM purchase_order WHERE id=%d;" % po_id) == "PENDING")
    check("S3h 拦截后库存未增加", db("SELECT stock FROM product WHERE id=%d;" % pid) == "0")

    # ---------- S4 更新资质后可入库 ----------
    st, d = req("PUT", "/api/merchant/suppliers/%s" % sid, {
        "name": expired_sup.get("name"), "contact": "资质测试", "phone": "13800000000",
        "creditCode": "91310115MA1K4X8N3U", "licenseNo": "LIC-RENEW-" + STAMP, "licenseExpiry": day(365),
        "foodLicenseNo": "FOOD-RENEW-" + STAMP, "foodLicenseExpiry": day(365),
        "remark": "换证"}, shop)
    check("S4a 换证后状态恢复已核验", d.get("code") == 200
          and (d.get("data") or {}).get("qualificationStatus") == "VERIFIED", d.get("data"))
    st, d = req("PUT", "/api/merchant/suppliers/%s" % verified_sid, {
        "name": "资质齐全-" + STAMP, "contact": "资质测试", "phone": "13800000000",
        "creditCode": "91310115MA1K4X8N2T", "licenseNo": "LIC-RENEW2-" + STAMP, "licenseExpiry": day(365),
        "foodLicenseNo": "FOOD-RENEW2-" + STAMP, "foodLicenseExpiry": day(365),
        "remark": "换证"}, shop)
    check("S4b 存量供应商补证后恢复已核验", d.get("code") == 200
          and (d.get("data") or {}).get("qualificationStatus") == "VERIFIED", d.get("data"))
    st, d = req("POST", "/api/merchant/purchases/%s/receive" % po_id, None, shop)
    check("S4c 同一采购单重试入库成功", d.get("code") == 200, d.get("message"))
    check("S4d 入库后库存 +4", db("SELECT stock FROM product WHERE id=%d;" % pid) == "4")
    check("S4e 批次已生成", db("SELECT COUNT(*) FROM product_batch WHERE product_id=%d "
                                "AND batch_no='SUPQUAL-%s';" % (pid, STAMP)) == "1")

    # ---------- S5 巡检任务：站内信 + 状态回写 ----------
    # 另造「已过期」与「临期」各一家，等待定时任务提醒
    d = create_supplier(shop, "资质过期巡检-" + STAMP, creditCode="91310115MA1K4X8N5W",
                        licenseNo="LIC-EXP2-" + STAMP, licenseExpiry=day(-2),
                        foodLicenseNo="FOOD-EXP2-" + STAMP, foodLicenseExpiry=day(365))
    watch_sid = (d.get("data") or {}).get("id")
    d = create_supplier(shop, "资质临期-" + STAMP, creditCode="91310115MA1K4X8N4V",
                        licenseNo="LIC-SOON-" + STAMP, licenseExpiry=day(10),
                        foodLicenseNo="FOOD-SOON-" + STAMP, foodLicenseExpiry=day(10))
    soon_sid = (d.get("data") or {}).get("id")
    # 巡检默认 6 小时一轮，靠等待窗口判定等于掷骰子；改用管理端手动触发接口，用例可确定性复跑
    admin = login("admin")
    st, d = req("POST", "/api/admin/supplier-qualification/scan", None, admin)
    check("S5z 管理端手动触发资质巡检", st == 200 and (d.get("data") or 0) >= 2,
          "http=%s resp=%s" % (st, d))
    exp_biz = "SUPPLIER_QUAL:EXPIRED:%s:%s" % (watch_sid, day(-2))
    soon_biz_prefix = "SUPPLIER_QUAL:EXPIRING:%s:" % soon_sid
    check("S5a 过期供应商收到站内信（bizNo 幂等）",
          db("SELECT COUNT(*) FROM notification WHERE biz_no='%s';" % exp_biz) == "1")
    check("S5b 临期供应商收到站内信",
          db("SELECT COUNT(*) FROM notification WHERE biz_no LIKE '%s%%';" % soon_biz_prefix) == "1")
    check("S5c 过期状态已回写",
          db("SELECT qualification_status FROM supplier WHERE id=%d;" % watch_sid) == "EXPIRED")
    check("S5d 站内信跳转商家供应商页",
          db("SELECT link FROM notification WHERE biz_no='%s';" % exp_biz) == "/merchant/suppliers")

    # ---------- S6 主体四要素（供 tools/supplier_identity_vet.py 台账侧导出） ----------
    d = create_supplier(shop, "主体四要素-" + STAMP, creditCode="91310115MA1K4X8N7Y",
                        legalRepresentative="陈建国", bankName="中国银行福州鼓楼支行")
    ident = d.get("data") or {}
    check("S6a 建档可写法定代表人与开户行", d.get("code") == 200
          and ident.get("legalRepresentative") == "陈建国"
          and ident.get("bankName") == "中国银行福州鼓楼支行", d.get("message"))
    ident_sid = ident.get("id")
    check("S6b 四要素落库（与 schema/实体列名一致）",
          db("SELECT CONCAT(IFNULL(legal_representative,'|'),'#',IFNULL(bank_name,'|')) "
             "FROM supplier WHERE id=%s;" % ident_sid) == "陈建国#中国银行福州鼓楼支行")
    st, d = req("PUT", "/api/merchant/suppliers/%s" % ident_sid, {
        "name": "主体四要素-" + STAMP, "contact": "资质测试", "phone": "13800000000",
        "creditCode": "91310115MA1K4X8N7Y", "legalRepresentative": "陈建斌",
        "bankName": "招商银行深圳分行"}, shop)
    check("S6c 换法人/换开户行可更新", d.get("code") == 200
          and (d.get("data") or {}).get("legalRepresentative") == "陈建斌", d.get("message"))
    check("S6d 更新后开户行同步",
          db("SELECT bank_name FROM supplier WHERE id=%s;" % ident_sid) == "招商银行深圳分行")
    check("S6e 四要素齐全不影响资质状态推导",
          db("SELECT qualification_status FROM supplier WHERE id=%s;" % ident_sid) == "UNVERIFIED")

    ok = sum(1 for _, c, _ in results if c)
    print("\n===== %d/%d PASS =====" % (ok, len(results)))
    sys.exit(0 if ok == len(results) else 1)


if __name__ == "__main__":
    try:
        main()
    finally:
        purge_fixtures()
