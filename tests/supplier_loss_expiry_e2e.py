#!/usr/bin/env python3
"""鲜达生鲜 · 后端侧「供应商履约评分 / 报损原因与损耗结构 / 两级效期预警」专项回归。

对应本轮第 5、6、7 项能力。镜像侧已有三份 check
（supplier_scorecard_check.cjs / loss_structure_check.cjs / expiry_two_tier_check.cjs），
Java 侧改了实现（SupplierScore.java、LossReasons.java、StockScanTask 两档递进 +
scanOnce() 无锁手动巡检）却没有接口级断言，本文件补上，全部走手动触发接口，不等定时窗口。

覆盖
----
  E 供应商履约评分：退货率 60% + 过期未售率 40% → 0-100 分与 A/B/C/D；
    任一比率超 10% 标记需关注；未合作过的供应商不冒充满分。
    两侧损耗量口径统一到「过期未售量」（product_batch 里 expires_at 已过、available_qty 剩余），
    因为 Java 的 EXPIRE 流水不带 batchId，回溯不到供应商。
  F 报损原因枚举化 + 损耗结构表：五类原因码各带一条改进动作；自由文本降级为补充说明；
    历史无原因码流水单列「未标注原因」，不混进五类带偏结论。
  G 两级效期预警：到期当天升级第二档 EXPIRING_URGENT，同时推店长与平台管理员；
    一级 EXPIRING 保留（递进不是替换）；重复巡检不二次建档（幂等）。
  H 降权不禁止：补货建议里被降权的问题供应商仍然给出（一家不剩时不能不推荐），
    并带得出提示文案。

运行
----
    python tests/supplier_loss_expiry_e2e.py
    BASE=http://127.0.0.1:8091 MYSQL="mysql -uroot -p123456 fresh_ecommerce_rt14" \\
      python tests/supplier_loss_expiry_e2e.py
"""
import json
import os
import re
import subprocess
import time
import urllib.error
import urllib.request

import fixture_product as fx

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://localhost:8081"
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

# 与 LossReasons.CODES 一致的五类原因码
CODES = ["INCOMING_QUALITY", "STORAGE", "SLOW_SHELF", "OVER_ORDER", "CUSTOMER"]

PASS = FAIL = 0
SKIPPED = []            # 前置不足导致整组没跑：必须显式登记并让退出码非 0（静默 return 就是假绿）
CLEAN_SQL = []          # 收尾按登记顺序反向执行，把夹具改动的行还原
FIXTURE_PIDS = []       # 自建商品行：CLEAN_SQL 只清了批次/采购单，商品行漏登记会把夹具
                        # 永久留在现售目录（实测残留 6 行「评分/效期回归商品」，其中 25 元
                        # 那两件低于区域起送价，后来把 sla_ticket 的选品池整个带崩）。


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=25) as x:
            return json.loads(x.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return json.loads(raw)
        except Exception:
            return {"code": e.code, "message": raw[:120]}
    except Exception as e:
        return {"code": 0, "message": str(e)}


def db(sql):
    out = subprocess.run(MYSQL.split() + ["-N", "--default-character-set=utf8", "-e", sql],
                         capture_output=True, timeout=30)
    if out.returncode != 0:
        raise RuntimeError("mysql 执行失败：%s\n%s" % (sql, out.stderr.decode("utf-8", "ignore")))
    return out.stdout.decode("utf-8", "ignore").strip()


def scalar(sql, default=""):
    v = db(sql)
    return v if v else default


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-46s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-46s %s" % (name, detail))


def group(title):
    print("\n" + "=" * 100)
    print("【%s】" % title)


def login(username, password, role=None):
    b = {"username": username, "password": password}
    if role:
        b["role"] = role
    return (req("POST", "/auth/login", body=b).get("data") or {}).get("token")


def notify_count(biz_no):
    return int(scalar("SELECT COUNT(*) FROM notification WHERE biz_no='%s'" % biz_no, "0") or 0)


def main():
    shop_tok = login("shop", "123456", "MERCHANT")
    admin_tok = login("admin", "123456")
    check("登录 shop / admin", bool(shop_tok and admin_tok))
    if not (shop_tok and admin_tok):
        return 1
    mid = int(scalar("SELECT id FROM merchant WHERE user_id="
                     "(SELECT id FROM user WHERE username='shop')", "0"))
    shop_uid = int(scalar("SELECT id FROM user WHERE username='shop'", "0"))
    check("本店 merchant_id 就绪", mid > 0, "merchant=%s" % mid)

    # ================================================================
    group("E 供应商履约评分：60/40 加权、观察线、口径统一到过期未售量")
    sup_name = "回归夹具供应商 %d" % (int(time.time()) % 1000000)
    db("INSERT INTO supplier (merchant_id, name, contact, phone, remark) "
       "VALUES (%d, '%s', '回归联系人', '13700000000', 'e2e 夹具')" % (mid, sup_name))
    sup = int(scalar("SELECT id FROM supplier WHERE name='%s'" % sup_name, "0"))
    CLEAN_SQL.append("DELETE FROM supplier WHERE id=%d" % sup)
    check("自建一次性供应商夹具", sup > 0, "supplierId=%s" % sup)
    pid = fx.provision(db, merchant_id=mid, price=30.00, stock=10, name="评分回归商品")
    if not pid or not sup:
        SKIPPED.append("E/F 两组（供应商或商品夹具未建起来）")
        return 1
    pid = int(pid)
    FIXTURE_PIDS.append(pid)

    pc = req("POST", "/merchant/purchases", shop_tok,
             {"productId": pid, "quantity": 20, "supplierId": sup, "unitPrice": 10.00,
              "remark": "评分回归采购"})
    po = pc.get("data") or {}
    check("建采购单并入库（形成 20 件合作量）", pc.get("code") == 200 and po.get("id"),
          pc.get("message") or "purchaseId=%s" % po.get("id"))
    rc = req("POST", "/merchant/purchases/%s/receive" % po.get("id"), shop_tok)
    check("采购单入库成功", rc.get("code") == 200, rc.get("message") or "")

    # 证据：退货 4 件（returned_qty 在采购单上）+ 过期未售 5 件（批次上）。
    # 批次余量与商品库存必须一起动，否则 SUM(product_batch.available_qty)=product.stock
    # 会被 batch_stock_e2e 的 B1e 报成 drift，看起来像 FEFO 缺陷。
    db("UPDATE purchase_order SET returned_qty=4 WHERE id=%s" % po.get("id"))
    db("UPDATE product_batch SET expires_at=DATE_SUB(CURDATE(), INTERVAL 1 DAY), "
       "available_qty=5 WHERE product_id=%d AND supplier_id=%d" % (pid, sup))
    db("UPDATE product SET stock=GREATEST(stock-15,0) WHERE id=%d" % pid)
    CLEAN_SQL.append("DELETE FROM product_batch WHERE product_id=%d" % pid)
    CLEAN_SQL.append("DELETE FROM purchase_order WHERE id=%s" % po.get("id"))
    check("批次已过期且剩 5 件（过期未售口径的证据）",
          int(scalar("SELECT COUNT(*) FROM product_batch WHERE product_id=%d "
                     "AND expires_at<CURDATE() AND available_qty=5 AND supplier_id=%d"
                     % (pid, sup), "0")) >= 1)

    card = req("GET", "/merchant/suppliers/scorecard", shop_tok)
    rows = card.get("data") or []
    me = next((x for x in rows if x.get("supplierId") == sup), None)
    check("评分接口返回该供应商一行", bool(me), "共 %d 行" % len(rows))
    if not me:
        SKIPPED.append("E 组后半段（评分行缺失）")
        return 1
    check("行字段齐平（含比率/评分/等级/需关注/无数据）",
          all(k in me for k in ("supplierId", "purchaseCount", "purchaseQty", "returnedQty",
                                "lossQty", "returnRate", "lossRate", "score", "grade",
                                "watch", "noData")), json.dumps(me, ensure_ascii=False)[:90])
    check("采购总量=20、退货=4、过期未售=5",
          me.get("purchaseQty") == 20 and me.get("returnedQty") == 4 and me.get("lossQty") == 5,
          "qty=%s ret=%s loss=%s" % (me.get("purchaseQty"), me.get("returnedQty"), me.get("lossQty")))
    check("两个比率分别按采购总量算（0.20 / 0.25）",
          abs(me.get("returnRate", 0) - 0.2) < 1e-6 and abs(me.get("lossRate", 0) - 0.25) < 1e-6,
          "returnRate=%s lossRate=%s" % (me.get("returnRate"), me.get("lossRate")))
    want = round(100 - (me["returnRate"] * 0.6 + me["lossRate"] * 0.4) * 100, 1)
    check("评分按 60%%/40%% 加权复算一致（期望 %s）" % want,
          abs(float(me.get("score") or 0) - want) < 0.15, "接口 score=%s" % me.get("score"))
    check("等级分档 A≥90/B≥75/C≥60/D<60 与评分一致",
          me.get("grade") == ("A" if want >= 90 else "B" if want >= 75 else "C" if want >= 60 else "D"),
          "grade=%s（score=%s）" % (me.get("grade"), me.get("score")))
    check("超 10% 观察线即标记需关注", me.get("watch") is True,
          "returnRate=%s lossRate=%s" % (me.get("returnRate"), me.get("lossRate")))
    clean = next((x for x in rows if x.get("supplierId") != sup and not x.get("noData")
                  and (x.get("returnedQty") or 0) == 0 and (x.get("lossQty") or 0) == 0), None)
    if clean:
        check("零退货零损耗的供应商满分且不标记需关注",
              clean.get("score") == 100 and clean.get("grade") == "A" and clean.get("watch") is False,
              json.dumps(clean, ensure_ascii=False)[:80])
    nodata = next((x for x in rows if x.get("noData")), None)
    if nodata:
        check("未合作过的供应商不冒充满分", nodata.get("grade") == "N" and nodata.get("score") is None,
              json.dumps(nodata, ensure_ascii=False)[:70])
    order_ok = [x for x in rows if not x.get("noData")]
    check("问题供应商排在前面（运营先看得到，评分升序）",
          all(float(order_ok[i].get("score") or 0) <= float(order_ok[i + 1].get("score") or 0)
              for i in range(len(order_ok) - 1)),
          " ".join(str(x.get("score")) for x in order_ok[:6]))

    # ================================================================
    group("F 报损原因枚举化 + 损耗结构表")
    reg_ok = 0
    for i, code in enumerate(CODES):
        r = req("POST", "/merchant/stock-logs/loss", shop_tok,
                {"productId": pid, "quantity": 1, "lossType": "DAMAGE" if i % 2 == 0 else "EXPIRE",
                 "reason": "自由文本补充说明 %s" % code, "reasonCode": code})
        reg_ok += 1 if r.get("code") == 200 else 0
        if r.get("code") != 200:
            check("登记原因码 %s 的报损" % code, False, r.get("message") or "")
    check("五类原因码各登记成功", reg_ok == 5, "成功 %d/5" % reg_ok)
    free_only = req("POST", "/merchant/stock-logs/loss", shop_tok,
                    {"productId": pid, "quantity": 1, "lossType": "DAMAGE",
                     "reason": "历史习惯：只写自由文本不选原因"})
    check("只写自由文本（无原因码）也能登记", free_only.get("code") == 200,
          free_only.get("message") or "")
    check("自由文本降级为补充说明：流水仍存 remark，原因另按枚举码归类",
          int(scalar("SELECT COUNT(*) FROM stock_log WHERE product_id=%d AND reason_code IS NULL "
                     "AND remark LIKE '%%自由文本%%'" % pid, "0")) >= 1)
    bad = req("POST", "/merchant/stock-logs/loss", shop_tok,
              {"productId": pid, "quantity": 1, "lossType": "DAMAGE", "reason": "非法码测试",
               "reasonCode": "NOT_A_CODE"})
    check("非法原因码在边界就被拒（按枚举校验，不静默收下单）",
          bad.get("code") != 200 and "枚举" in str(bad.get("message") or ""),
          bad.get("message") or "")

    st = req("GET", "/merchant/loss/structure?days=30", shop_tok)
    sv = st.get("data") or {}
    buckets = sv.get("rows") or []
    check("损耗结构表接口返回聚合行", st.get("code") == 200 and len(buckets) > 0,
          "桶数 %d，总件数 %s" % (len(buckets), sv.get("totalQty")))
    got = {b.get("code"): b for b in buckets}
    check("五类原因码都成桶", all(c in got for c in CODES), ",".join(sorted(got.keys())))
    check("每桶都带得出改进动作且互不相同",
          all((got.get(c) or {}).get("action") for c in CODES)
          and len({(got.get(c) or {}).get("action") for c in CODES}) == 5)
    check("未标注原因单列一档，不混进五类",
          any(b.get("code") not in CODES for b in buckets)
          and int(scalar("SELECT COUNT(*) FROM stock_log WHERE product_id=%d "
                         "AND reason_code IS NULL AND biz_type IN ('DAMAGE','EXPIRE')" % pid, "0")) >= 1,
          "非五类桶 %s" % [b.get("label") for b in buckets if b.get("code") not in CODES])
    share_sum = round(sum(float(b.get("share") or 0) for b in buckets), 2)
    check("占比是百分数且合计收敛到 100（六桶四舍五入后 99.9 属正常）",
          abs(share_sum - 100) <= 0.6 and all(0 <= float(b.get("share") or 0) <= 100 for b in buckets),
          "合计 %s" % share_sum)
    qty_sum = sum(int(b.get("qty") or 0) for b in buckets)
    check("逐桶件数合计 = 总件数", qty_sum == int(sv.get("totalQty") or 0),
          "%s vs %s" % (qty_sum, sv.get("totalQty")))
    top = sv.get("topProducts") or []
    check("损耗 Top 商品能定位到名称与数量",
          len(top) > 0 and all(t.get("productName") and t.get("qty") is not None for t in top),
          json.dumps(top[:1], ensure_ascii=False)[:80])
    dom = sv.get("dominantCode")
    biggest = max(buckets, key=lambda b: float(b.get("share") or 0)) if buckets else {}
    check("占比最高者带出对应动作（dominant 与 action 自洽）",
          dom == biggest.get("code") and sv.get("action") == biggest.get("action"),
          "dominant=%s action=%s" % (dom, str(sv.get("action"))[:24]))
    check("货值按成本折算而非售价（有值可算）",
          all(float(b.get("value") or 0) >= 0 for b in buckets)
          and float(sv.get("totalValue") or 0) > 0, "totalValue=%s" % sv.get("totalValue"))
    empty = req("GET", "/merchant/loss/structure?days=1",
                login("shop2", "123456", "MERCHANT") or shop_tok)
    check("空窗口不炸并给出「没有报损」说明", empty.get("code") == 200
          and (empty.get("data") or {}).get("totalQty", -1) >= 0,
          str((empty.get("data") or {}).get("action"))[:30])

    # ================================================================
    group("G 两级效期预警：到期当天升第二档并双推，一级保留")
    pid2 = fx.provision(db, merchant_id=mid, price=25.00, stock=8, name="效期回归商品")
    if not pid2:
        SKIPPED.append("G 组（效期商品夹具未建起来）")
        return 1
    pid2 = int(pid2)
    FIXTURE_PIDS.append(pid2)
    db("UPDATE product SET expiry_date=CURDATE() WHERE id=%d" % pid2)
    CLEAN_SQL.append("DELETE FROM stock_alert WHERE product_id=%d" % pid2)
    CLEAN_SQL.append("DELETE FROM notification WHERE biz_no='STOCK_URGENT:%d' "
                     "OR biz_no LIKE 'STOCK_URGENT_ADMIN:%d:%%'" % (pid2, pid2))
    scan1 = req("POST", "/admin/stock-scan/run", admin_tok)
    d1 = scan1.get("data") or {}
    check("手动巡检接口返回三档计数", scan1.get("code") == 200
          and {"lowCreated", "expiringCreated", "urgentCreated"} <= set(d1),
          json.dumps(d1, ensure_ascii=False))
    check("到期当天生成第二档 EXPIRING_URGENT",
          int(scalar("SELECT COUNT(*) FROM stock_alert WHERE product_id=%d "
                     "AND alert_type='EXPIRING_URGENT' AND status='PENDING'" % pid2, "0")) == 1,
          "urgentCreated=%s" % d1.get("urgentCreated"))
    check("第一档 EXPIRING 同时存在（递进不是替换）",
          int(scalar("SELECT COUNT(*) FROM stock_alert WHERE product_id=%d "
                     "AND alert_type='EXPIRING'" % pid2, "0")) >= 1)
    check("店长收到最后提醒站内信", notify_count("STOCK_URGENT:%d" % pid2) == 1)
    # 管理员通知 bizNo 现为 STOCK_URGENT_ADMIN:<商品>:<管理员>（StockScanTask.notifyUrgent），
    # 兼容旧格式 STOCK_URGENT_ADMIN:<商品>
    check("平台管理员同时收到提醒",
          int(scalar("SELECT COUNT(*) FROM notification n JOIN user u ON u.id=n.user_id "
                     "WHERE (n.biz_no='STOCK_URGENT_ADMIN:%d' OR n.biz_no LIKE 'STOCK_URGENT_ADMIN:%d:%%') "
                     "AND u.role='ADMIN'" % (pid2, pid2), "0")) >= 1)
    scan2 = req("POST", "/admin/stock-scan/run", admin_tok)
    d2 = scan2.get("data") or {}
    check("重复巡检不二次建档（幂等）",
          int(d2.get("urgentCreated") or 0) == 0
          and int(scalar("SELECT COUNT(*) FROM stock_alert WHERE product_id=%d "
                         "AND alert_type='EXPIRING_URGENT'" % pid2, "0")) == 1,
          "第二次 urgentCreated=%s" % d2.get("urgentCreated"))
    check("手动巡检不等定时窗口即可复跑（返回码 200 且计数非负）",
          all(isinstance(v, int) and v >= 0 for v in d1.values()), json.dumps(d1, ensure_ascii=False))

    # ================================================================
    group("H 降权不禁止：补货建议仍给出供应商，只是带提示")
    # 反证「降权不禁止」需要一个「有履约污点、且正好在补货建议里」的供应商。
    # 实测 rt14 里建议涉及的供应商都没有在库采购单（评分整列空），所以先替它建一单再注入退货证据。
    # 注入只动 returned_qty；后面为把商品压回建议池会动 available_qty，动完按批次合计重算库存，
    # SUM(批次余量)=商品库存 不变式（batch_stock_e2e 的 B1e）在本组内闭环。
    sug = req("GET", "/stock-alerts/restock-suggestions", shop_tok)
    srows = sug.get("data") or []
    check("补货建议接口可用", sug.get("code") == 200 and len(srows) > 0, "返回 %d 条建议" % len(srows))
    probe = next((x for x in srows if x.get("supplierId") is not None), None)
    if not probe:
        SKIPPED.append("H 组（建议里没有带供应商归属的行）")
    else:
        sid, spid = int(probe["supplierId"]), int(probe["productId"])
        # 收尾第 0 步先注册「按批次合计重算库存」：CLEAN_SQL 逆序执行 ⇒ 它最后跑，
        # 本组下面怎么动批次，退场时库存都会回到自洽值，不给 batch_stock_e2e 的 B1e 留 drift。
        CLEAN_SQL.append("UPDATE product p SET p.stock=(SELECT COALESCE(SUM(b.available_qty),0) "
                         "FROM product_batch b WHERE b.product_id=p.id AND b.status=1) "
                         "WHERE p.id=%d" % spid)
        pois = [v for v in db("SELECT id FROM purchase_order WHERE supplier_id=%d "
                              "AND status='STOCKED' AND merchant_id=%s ORDER BY id"
                              % (sid, mid)).split() if v.strip().isdigit()]
        if not pois:
            mk = req("POST", "/merchant/purchases", shop_tok,
                     {"productId": spid, "quantity": 20, "supplierId": sid, "unitPrice": 10.00,
                      "remark": "降权回归采购"})
            mk_id = (mk.get("data") or {}).get("id")
            if mk.get("code") == 200 and mk_id:
                req("POST", "/merchant/purchases/%s/receive" % mk_id, shop_tok)
                pois = [str(mk_id)]
                CLEAN_SQL.append("DELETE FROM product_batch WHERE purchase_id=%s" % mk_id)
                CLEAN_SQL.append("DELETE FROM purchase_order WHERE id=%s" % mk_id)
        if not pois:
            SKIPPED.append("H 组（为该供应商建在库采购单失败）")
        else:
            for x in pois[:3]:
                orig = scalar("SELECT returned_qty FROM purchase_order WHERE id=%s" % x, "0")
                q = int(float(scalar("SELECT quantity FROM purchase_order WHERE id=%s" % x, "0") or 0))
                ret = max(1, int(q * 0.4))
                db("UPDATE purchase_order SET returned_qty=%d WHERE id=%s" % (ret, x))
                CLEAN_SQL.append("UPDATE purchase_order SET returned_qty=%s WHERE id=%s" % (orig, x))
            card2 = req("GET", "/merchant/suppliers/scorecard", shop_tok).get("data") or []
            row2 = next((y for y in card2 if y.get("supplierId") == sid), {})
            check("注入退货证据后该供应商被标记需关注（退货率超 10% 观察线）",
                  row2.get("watch") is True and (row2.get("returnRate") or 0) > 0.1,
                  "score=%s grade=%s 退货率=%s" % (row2.get("score"), row2.get("grade"),
                                                  row2.get("returnRate")))
            # 夹具自消耗护栏（2026-11-02 隔离库实测到「建议=None 分」假红）：本轮 receive 把 20 件
            # 加回库存、或上一轮残留抬高库存，都会让这个商品跌出补货建议池，row3 取不到行。
            # 把它的全部在效批次压到 1 件并按同量对齐库存（批次合计=商品库存，不变式不破），
            # 原始余量登记在案，退场时先还原再重算库存。
            b_before = [r for r in db("SELECT CONCAT(id,'=',available_qty) FROM product_batch "
                                      "WHERE product_id=%d AND status=1" % spid).split() if "=" in r]
            if b_before:
                db("UPDATE product_batch SET available_qty=1 WHERE product_id=%d AND status=1" % spid)
                db("UPDATE product SET stock=%d WHERE id=%d" % (len(b_before), spid))
            for _kv in b_before:
                _bid, _qty = _kv.split("=")
                CLEAN_SQL.append("UPDATE product_batch SET available_qty=%s WHERE id=%s" % (_qty, _bid))
            sug2 = req("GET", "/stock-alerts/restock-suggestions", shop_tok).get("data") or []
            check("降权不禁止：所有建议行都保留供应商归属（没有一行被置空）",
                  len(sug2) > 0 and all(x.get("supplierId") is not None for x in sug2),
                  "%d 条建议，supplierId 缺失 %d 条"
                  % (len(sug2), sum(1 for x in sug2 if x.get("supplierId") is None)))
            row3 = next((y for y in sug2 if y.get("productId") == spid), None)
            mine2 = next((y for y in (req("GET", "/merchant/suppliers/scorecard", shop_tok)
                                      .get("data") or []) if y.get("supplierId") == sid), {})
            # 两种形态都算对：这家商品只有那一家供应商时建议必须仍指向它（不禁止）；
            # 有多个候选时改指更优的供应商，正是「降权」生效。两者都不允许把商品判成无供应商。
            kept = bool(row3) and row3.get("supplierId") == sid
            replaced = (bool(row3) and row3.get("supplierId") != sid
                        and float(row3.get("supplierScore") or 0) > float(mine2.get("score") or 0))
            check("该商品的建议要么仍指向被降权供应商（不禁止），要么改指评分更高的供应商（降权生效）",
                  bool(row3) and (kept or replaced),
                  "仍指向=%s 改指更优=%s（本供应商 %s 分 → 建议 %s 分）"
                  % (kept, replaced, mine2.get("score"), row3 and row3.get("supplierScore")))
            warns = [y.get("supplierWarning") for y in sug2 if y.get("supplierWarning")]
            check("补货建议里降权提示通路是活的（至少一条带得出提示）",
                  len(warns) > 0, "%d/%d 条带提示" % (len(warns), len(sug2)))
            check("提示文案含比率与评分（可直接执行，不是「建议关注」这种空话）",
                  all(re.search(r"退货率|损耗率", w) and "评分" in str(w) for w in warns),
                  str(warns[:1])[:80])
            scored = [float(x["supplierScore"]) for x in sug2 if x.get("supplierScore") is not None]
            check("建议里给出的评分都在 0~100 合法区间",
                  bool(scored) and all(0 <= v <= 100 for v in scored),
                  "%d 条带评分，样例 %s" % (len(scored), scored[:4]))
    return 0


if __name__ == "__main__":
    code = 1
    try:
        code = main()
    finally:
        for sql in reversed(CLEAN_SQL):
            try:
                db(sql)
            except Exception as e:
                check("夹具清理语句执行（%s…）" % sql[:28], False, str(e)[:70])
        # 商品行排在 CLEAN_SQL 之后收：那时本轮测试订单已删，dispose 才能删行而不是只下架
        for fpid in FIXTURE_PIDS:
            mode, clean = fx.dispose(db, fpid)
            check("自备夹具商品已回收（id=%s→%s）" % (fpid, mode), clean)
        if SKIPPED:
            print("\033[31m[未执行组]\033[0m %s" % "、".join(SKIPPED))
        ok = FAIL == 0 and not SKIPPED
        color = "\033[32m" if ok else "\033[31m"
        print("\n" + "=" * 100)
        print("%ssupplier_loss_expiry_e2e 结果：PASS %d / FAIL %d / 未执行组 %d\033[0m"
              % (color, PASS, FAIL, len(SKIPPED)))
    raise SystemExit(code or (0 if (FAIL == 0 and not SKIPPED) else 1))
