# -*- coding: utf-8 -*-
"""rue_ 轮红队探针：11-01 七点新功能（BIZ-49~55，前缀登记 rue_）。

  BIZ-49 售后工单 48h 自动同意：非 admin 触发拒、backdate 后 scan 恰赔一次
        （auto_approved=1）、并发双 scan 不双退（CAS PENDING→REFUNDING）
  BIZ-50 SLA 退运费 R.compensate：非 admin 拒、backdate ETA 后 scan 退运费
        恰一次（幂等闸门 existsByBizNo）、重复 scan×2 + 并发 scan×2 均不双退
        （exists 是 check-then-act，TOCTOU 重点）
  BIZ-51 到货提醒触发器：登记幂等（bizNo 去重）、入库(断货→有货)扇出恰一次
        且订阅注销、二次入库不再推（一次性订阅）
  BIZ-52 绿色账本 discountPrice 分支（镜像）：3174 /api/green 200、
        白盒 awardForOrder：临期价成交计入/全价不计/窗口外不计/订单号幂等
  BIZ-53 供应商评分回流：scorecard 商家可见、USER 拒、returned_qty 抬高后
        returnRate>10% → watch=true/grade=D/降权 recommendable=false
  BIZ-54 报损枚举：非法 reasonCode 拒、非法 lossType 拒、qty<=0 拒、
        越权商品拒、合法枚举落 reason_code 且扣库存、结构表 days 钳制
  BIZ-55 两级效期预警：非 admin 拒、到期当天 EXPIRING+EXPIRING_URGENT 双预警
        +店长/总部推送、重复 scan 去重、7 天内仅一级无紧急档

纪律：成功判定 code==200 && data!=null（void 退化 code==200）；并发看 DB 副作用；
DB 改动先快照后恢复；按 TAG 自清理（订单 remark/采购 supplier/工单 reason 均
带 rue_{RUNID}，跑完基线归零）。admin scan 会顺带处理到期种子数据，清理段
统一回收窗口内新增的 SLA 通知/券与 stock_alert。
"""
import json
import subprocess
import sys
import time
import urllib.error
import urllib.request

sys.path.insert(0, r"C:\Users\asus\.workbuddy\skills\fullstack-qa-security-playbook\scripts")
from race_prober import concurrent_blast  # noqa: E402

urllib.request.install_opener(urllib.request.build_opener(urllib.request.ProxyHandler({})))

B = "http://127.0.0.1:8091"
B2 = "http://127.0.0.1:3174"
MYSQL = ["mysql", "-h127.0.0.1", "-P3306", "-uroot", "-p123456",
         "--default-character-set=utf8", "fresh_ecommerce_rt14", "-N", "-e"]
RUNID = "%d" % int(time.time())
TAG = "rue_%s" % RUNID

results = []


def log(m):
    print(m, flush=True)


def guard(name, cond, detail):
    results.append((name, bool(cond)))
    log("  [%s] %s — %s" % ("PASS" if cond else "FAIL", name, detail))


def denied(r):
    s, d = r
    return not (s == 200 and isinstance(d, dict) and d.get("code") == 200)


def ok(r):
    s, d = r
    return s == 200 and isinstance(d, dict) and d.get("code") == 200 and d.get("data") is not None


def codeok(r):
    """void 接口（data=null）成功判定退化：HTTP 200 且业务 code==200"""
    return r[0] == 200 and isinstance(r[1], dict) and r[1].get("code") == 200


def db(sql):
    p = subprocess.run(MYSQL + [sql], capture_output=True, timeout=30)
    return p.stdout.decode("utf-8", "replace").strip()


def dbv(sql):
    out = db(sql)
    return out.splitlines()[-1].strip() if out else None


def call(method, path, token=None, body=None, base=B, timeout=30):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, json.loads(r.read().decode())
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode())
        except Exception:
            return e.code, {"raw": e.read().decode()[:300]}
    except Exception as e:
        return -1, {"error": str(e)}


def login(user, base=B):
    s, d = call("POST", "/api/auth/login", body={"username": user, "password": "123456"}, base=base)
    if s != 200 or not d.get("data") or not d["data"].get("user"):
        raise RuntimeError("登录失败 %s: %s" % (user, d))
    return d["data"]["token"], d["data"]["user"]["id"]


def mk_addr(tk):
    s, d = call("POST", "/api/addresses", token=tk, body={
        "receiver": "测", "phone": "13800000000", "province": "四川省",
        "city": "成都市", "district": "武侯区", "detail": TAG,
        "latitude": 30.5789, "longitude": 103.9476, "inColdZone": 1})
    if ok((s, d)):
        a = d["data"]
        return a["id"] if isinstance(a, dict) else a
    return None


def pay(tk, oid):
    s, d = call("POST", "/api/payments/create", token=tk, body={"orderId": oid})
    if not ok((s, d)):
        return None
    pn = d["data"]["payNo"] if isinstance(d["data"], dict) else d["data"]
    call("POST", "/api/payments/%s/confirm" % pn, token=tk)
    return pn


def refund_sum(oid):
    v = dbv("SELECT COALESCE(SUM(refund_amount),0) FROM payment WHERE order_id=%s" % oid)
    return float(v or 0)


def del_order(ono):
    """删探针自建订单及其全部子记录"""
    db("DELETE FROM aftersale_ticket WHERE order_no='%s'" % ono)
    db("DELETE FROM order_refund_item WHERE refund_id IN (SELECT id FROM order_refund WHERE order_no='%s')" % ono)
    db("DELETE FROM order_refund WHERE order_no='%s'" % ono)
    db("DELETE FROM payment WHERE order_id IN (SELECT id FROM `order` WHERE order_no='%s')" % ono)
    db("DELETE FROM order_item WHERE order_id IN (SELECT id FROM `order` WHERE order_no='%s')" % ono)
    db("DELETE FROM `order` WHERE order_no='%s'" % ono)


def main():
    log("== rue_ 轮 探针 TAG=%s ==" % TAG)
    user_tk, user_id = login("user")
    shop_tk, shop_id = login("shop")
    admin_tk, admin_id = login("admin")
    mid = dbv("SELECT id FROM merchant WHERE user_id=%s" % shop_id)
    log("  shop→merchant id=%s, user_id=%s" % (mid, user_id))

    # 基线快照
    maxnot0 = int(dbv("SELECT COALESCE(MAX(id),0) FROM notification"))
    maxpay0 = int(dbv("SELECT COALESCE(MAX(id),0) FROM payment"))
    maxalert0 = int(dbv("SELECT COALESCE(MAX(id),0) FROM stock_alert"))
    maxlog0 = int(dbv("SELECT COALESCE(MAX(id),0) FROM stock_log"))
    maxbatch0 = int(dbv("SELECT COALESCE(MAX(id),0) FROM product_batch")) if dbv(
        "SHOW TABLES LIKE 'product_batch'") else int(dbv("SELECT COALESCE(MAX(id),0) FROM batch"))
    maxcoup0 = int(dbv("SELECT COALESCE(MAX(id),0) FROM user_coupon"))
    maxtick0 = int(dbv("SELECT COALESCE(MAX(id),0) FROM aftersale_ticket"))
    exp_p10 = dbv("SELECT expiry_date FROM product WHERE id=10")
    exp_p8 = dbv("SELECT expiry_date FROM product WHERE id=8")
    stock_p6 = dbv("SELECT stock FROM product WHERE id=6")
    stock_p7 = dbv("SELECT stock FROM product WHERE id=7")
    stock_p11 = dbv("SELECT stock FROM product WHERE id=11")
    log("基线 maxNotif=%d maxPay=%d maxAlert=%d maxTicket=%d" % (maxnot0, maxpay0, maxalert0, maxtick0))

    # 探针自建订单（A=SLA, B=售后顺序, C=售后并发）
    def fresh_paid(pid=7):
        time.sleep(11)
        addr = mk_addr(user_tk)
        s2, d2 = call("POST", "/api/orders", token=user_tk,
                      body={"addressId": addr, "productId": pid, "quantity": 1})
        if not ok((s2, d2)):
            return None, None
        ono, oid = d2["data"]["orderNo"], d2["data"]["id"]
        db("UPDATE `order` SET remark='%s' WHERE id=%s" % (TAG, oid))
        pay(user_tk, oid)
        # 深夜营业时段外半h达不触发（PAID 不流转），统一置 SHIPPED 以进售后/SLA 准入
        db("UPDATE `order` SET status='SHIPPED' WHERE id=%s" % oid)
        return ono, oid

    created_orders = []

    # ================= BIZ-50 SLA 退运费 =================
    log("== BIZ-50 SLA 退运费 R.compensate 幂等 ==")
    r_a50 = call("POST", "/api/admin/sla-alerts/scan", token=user_tk)
    guard("BIZ-50a", denied(r_a50), "USER 触发 sla scan=%s (期望角色门拒)" % r_a50[0])

    ono_a, oid_a = fresh_paid()
    created_orders.append(ono_a)
    if not oid_a:
        guard("BIZ-50b", False, "建单失败，SLA 链中止")
    else:
        st = dbv("SELECT status FROM `order` WHERE id=%s" % oid_a)
        eta0 = dbv("SELECT expected_arrival_time FROM `order` WHERE id=%s" % oid_a)
        fr0 = dbv("SELECT freight_amount FROM `order` WHERE id=%s" % oid_a)
        db("UPDATE `order` SET freight_amount=5.00, expected_arrival_time=NOW()-INTERVAL 2 HOUR WHERE id=%s" % oid_a)
        base_refund = refund_sum(oid_a)
        r_b50 = call("POST", "/api/admin/sla-alerts/scan", token=admin_tk)
        notif1 = dbv("SELECT COUNT(*) FROM notification WHERE biz_no='SLA_COMPENSATE:%s'" % oid_a)
        d1 = refund_sum(oid_a) - base_refund
        guard("BIZ-50b", ok(r_b50) and notif1 == "1" and abs(d1 - 5.00) < 0.001,
              "scan#1 通知=%s 退款delta=%.2f (期望恰1次退5.00; 状态=%s)"
              % (notif1, d1, st))
        # 重复 scan×2 → 不双退
        call("POST", "/api/admin/sla-alerts/scan", token=admin_tk)
        call("POST", "/api/admin/sla-alerts/scan", token=admin_tk)
        d2 = refund_sum(oid_a) - base_refund
        notif2 = dbv("SELECT COUNT(*) FROM notification WHERE biz_no='SLA_COMPENSATE:%s'" % oid_a)
        guard("BIZ-50c", notif2 == "1" and abs(d2 - 5.00) < 0.001,
              "重复scan×2 通知=%s 累计delta=%.2f (期望幂等)" % (notif2, d2))
        # 并发双 scan（TOCTOU 重点：existsByBizNo 是 check-then-act）
        res = concurrent_blast(tasks=[
            ("POST", B + "/api/admin/sla-alerts/scan", ["Authorization: Bearer %s" % admin_tk], {}),
            ("POST", B + "/api/admin/sla-alerts/scan", ["Authorization: Bearer %s" % admin_tk], {}),
        ])
        d3 = refund_sum(oid_a) - base_refund
        notif3 = dbv("SELECT COUNT(*) FROM notification WHERE biz_no='SLA_COMPENSATE:%s'" % oid_a)
        guard("BIZ-50d", notif3 == "1" and abs(d3 - 5.00) < 0.001,
              "并发scan×2 通知=%s 累计delta=%.2f (期望仍1次=闸门无TOCTOU)" % (notif3, d3))
        db("UPDATE `order` SET freight_amount=%s, expected_arrival_time=%s WHERE id=%s"
           % (fr0, ("'%s'" % eta0) if eta0 and eta0 != "NULL" else "NULL", oid_a))

    # ================= BIZ-49 售后工单 48h 自动同意 =================
    log("== BIZ-49 售后工单 48h 自动同意 ==")
    r_a49 = call("POST", "/api/admin/refund-audit/scan", token=user_tk)
    guard("BIZ-49a", denied(r_a49), "USER 触发 refund-audit scan=%s (期望角色门拒)" % r_a49[0])

    def make_ticket_backdated(oid):
        ono = dbv("SELECT order_no FROM `order` WHERE id=%s" % oid)
        iid = dbv("SELECT id FROM order_item WHERE order_id=%s LIMIT 1" % oid)
        s, d = call("POST", "/api/aftersale/apply", token=user_tk,
                    body={"orderNo": ono, "orderItemId": int(iid), "quantity": 1,
                          "type": "QUALITY", "reason": TAG})
        if not ok((s, d)):
            return None, None
        tno = d["data"]["ticketNo"] if isinstance(d["data"], dict) else d["data"]
        db("UPDATE aftersale_ticket SET created_at=NOW()-INTERVAL 49 HOUR WHERE ticket_no='%s'" % tno)
        return ono, tno

    ono_b, oid_b = fresh_paid()
    created_orders.append(ono_b)
    if not oid_b:
        guard("BIZ-49b", False, "建单失败，售后链中止")
    else:
        ono_b, tno_b = make_ticket_backdated(oid_b)
        base_b = refund_sum(oid_b)
        pay_b = float(dbv("SELECT pay_amount FROM `order` WHERE id=%s" % oid_b) or 0)
        r_b49 = call("POST", "/api/admin/refund-audit/scan", token=admin_tk)
        tstat = dbv("SELECT status FROM aftersale_ticket WHERE ticket_no='%s'" % tno_b)
        tauto = dbv("SELECT auto_approved FROM aftersale_ticket WHERE ticket_no='%s'" % tno_b)
        db49 = refund_sum(oid_b) - base_b
        guard("BIZ-49b", tstat in ("REFUNDED", "REFUNDING", "APPROVED") and tauto == "1"
              and abs(db49 - pay_b) < 0.01,
              "scan#1 工单status=%s auto=%s 退款delta=%.2f pay=%.2f (期望自动同意恰赔一次)"
              % (tstat, tauto, db49, pay_b))
        # 再 scan 不重复赔
        call("POST", "/api/admin/refund-audit/scan", token=admin_tk)
        db49b = refund_sum(oid_b) - base_b
        guard("BIZ-49b2", abs(db49b - pay_b) < 0.01, "重复scan delta=%.2f (期望不重复赔)" % db49b)

    # 并发双 scan（CAS PENDING→REFUNDING 竞争）
    ono_c, oid_c = fresh_paid()
    created_orders.append(ono_c)
    if not oid_c:
        guard("BIZ-49c", False, "建单失败，并发售后中止")
    else:
        ono_c, tno_c = make_ticket_backdated(oid_c)
        base_c = refund_sum(oid_c)
        pay_c = float(dbv("SELECT pay_amount FROM `order` WHERE id=%s" % oid_c) or 0)
        concurrent_blast(tasks=[
            ("POST", B + "/api/admin/refund-audit/scan", ["Authorization: Bearer %s" % admin_tk], {}),
            ("POST", B + "/api/admin/refund-audit/scan", ["Authorization: Bearer %s" % admin_tk], {}),
        ])
        dc = refund_sum(oid_c) - base_c
        nc = dbv("SELECT COUNT(*) FROM payment WHERE order_id=%s AND status='REFUNDED' AND id>%s"
                 % (oid_c, maxpay0))
        guard("BIZ-49c", abs(dc - pay_c) < 0.01 and nc == "1",
              "并发scan×2 退款delta=%.2f pay=%.2f 新退款单=%s (期望恰1笔=CAS防双退)"
              % (dc, pay_c, nc))

    # ================= BIZ-51 到货提醒触发器 =================
    log("== BIZ-51 到货提醒触发器 ==")
    P1 = 6
    db("UPDATE product SET stock=0 WHERE id=%s" % P1)
    r_reg = call("POST", "/api/products/%d/arrival-reminder" % P1, token=user_tk)
    sub1 = dbv("SELECT COUNT(*) FROM notification WHERE biz_no='ARRIVAL:%s:%d'" % (user_id, P1))
    call("POST", "/api/products/%d/arrival-reminder" % P1, token=user_tk)
    sub2 = dbv("SELECT COUNT(*) FROM notification WHERE biz_no='ARRIVAL:%s:%d'" % (user_id, P1))
    guard("BIZ-51a", codeok(r_reg) and sub1 == "1" and sub2 == "1",
          "登记 code=%s 订阅=%s→%s (期望幂等恰1条)"
          % (r_reg[1].get("code") if isinstance(r_reg[1], dict) else r_reg[0], sub1, sub2))
    # 商家采购入库触发扇出
    s_p, d_p = call("POST", "/api/merchant/purchases", token=shop_tk,
                    body={"productId": P1, "quantity": 3, "unitPrice": 0.01, "supplier": TAG})
    recv1 = 0
    if ok((s_p, d_p)):
        poid = d_p["data"]["id"] if isinstance(d_p["data"], dict) else d_p["data"]
        s_r, d_r = call("POST", "/api/merchant/purchases/%s/receive" % poid, token=shop_tk)
        recv1 = 1 if ok((s_r, d_r)) else 0
        time.sleep(1)
    fired1 = dbv("SELECT COUNT(*) FROM notification WHERE biz_no LIKE 'ARRIVAL_FIRED:%s:%d:%%'"
                 % (user_id, P1))
    sub_gone = dbv("SELECT COUNT(*) FROM notification WHERE biz_no='ARRIVAL:%s:%d'" % (user_id, P1))
    guard("BIZ-51b", recv1 == 1 and fired1 == "1" and sub_gone == "0",
          "入库ok=%d 扇出=%s 订阅残留=%s (期望推1次且订阅注销)" % (recv1, fired1, sub_gone))
    # 二次入库不再推（一次性订阅）
    recv2 = 0
    s_p2, d_p2 = call("POST", "/api/merchant/purchases", token=shop_tk,
                      body={"productId": P1, "quantity": 2, "unitPrice": 0.01, "supplier": TAG})
    if ok((s_p2, d_p2)):
        poid2 = d_p2["data"]["id"] if isinstance(d_p2["data"], dict) else d_p2["data"]
        s_r2, d_r2 = call("POST", "/api/merchant/purchases/%s/receive" % poid2, token=shop_tk)
        recv2 = 1 if ok((s_r2, d_r2)) else 0
        time.sleep(1)
    fired2 = dbv("SELECT COUNT(*) FROM notification WHERE biz_no LIKE 'ARRIVAL_FIRED:%s:%d:%%'"
                 % (user_id, P1))
    guard("BIZ-51c", recv2 == 1 and fired2 == "1",
          "二次入库ok=%d 累计扇出=%s (期望仍1=一次性订阅)" % (recv2, fired2))

    # ================= BIZ-52 绿色账本 discountPrice 分支（镜像） =================
    log("== BIZ-52 绿色账本镜像（3174） ==")
    user2_tk, _ = login("user", base=B2)
    s_g, d_g = call("GET", "/api/member/green", token=user2_tk, base=B2)
    gd = d_g.get("data") if ok((s_g, d_g)) else None
    guard("BIZ-52a", gd is not None, "3174 /api/member/green http=%s code=%s keys=%s"
          % (s_g, d_g.get("code") if isinstance(d_g, dict) else "-",
             list(gd.keys())[:6] if isinstance(gd, dict) else "-"))
    s_gj, d_gj = call("GET", "/api/member/green", token=user_tk, base=B)
    guard("BIZ-52c", ok((s_gj, d_gj)), "8091 /api/green http=%s (双端在线)" % s_gj)
    # 白盒：awardForOrder 临期价成交计入 / 全价不计 / 窗口外不计 / 订单号幂等
    node_script = r'''
const db = require("D:/biyesheji/fresh-ecommerce/web-preview/lib/store");
const g = require("D:/biyesheji/fresh-ecommerce/web-preview/lib/green.js");
const future = "2027-01-01 23:59:59";   // inWindow 只认 "YYYY-MM-DD HH:MM:SS"+08:00 格式
const past = "2020-01-01 23:59:59";
db.state.products = db.state.products.filter(p => p.id !== 999001);
db.state.products.push({id:999001, name:"rue_test", price:20, discountPrice:15,
  discountExpireAt:future, specWeight:500, status:1, merchantId:1});
function mk(no, price){
  const oid = 999000 + no.length;
  db.state.orderItems = db.state.orderItems.filter(i => i.orderId !== oid);
  db.state.orderItems.push({orderId:oid, productId:999001, quantity:2, price:price});
  return {id:oid, orderNo:no, userId:999999, merchantId:1, payAmount:price*2};
}
db.state.greenLedger = (db.state.greenLedger||[]).filter(x => x.orderNo.indexOf("RUETEST")!==0);
const before = db.state.greenLedger.length;
g.awardForOrder(mk("RUETEST-DISCOUNT", 15));   // 命中折扣价 → 计入
const e1 = db.state.greenLedger.length - before;
const l1 = db.state.greenLedger[db.state.greenLedger.length-1];
g.awardForOrder(mk("RUETEST-FULL", 20));       // 全价成交 → 不计
const e2 = db.state.greenLedger.length - before - e1;
db.state.products.find(p=>p.id===999001).discountExpireAt = past;  // 先关折扣窗
g.awardForOrder(mk("RUETEST-EXPIRED", 15));    // 窗口外成交 → 不计
const e3 = db.state.greenLedger.length - before - e1 - e2;
g.awardForOrder(mk("RUETEST-DISCOUNT", 15));   // 同单号重复 → 幂等
const e4 = db.state.greenLedger.length - before - e1 - e2 - e3;
console.log(JSON.stringify({e1,e2,e3,e4,items:l1?l1.itemsCount:null,pts:l1?l1.points:null,
  co2:l1?l1.co2Kg:null}));
'''
    p = subprocess.run(["node", "-e", node_script], capture_output=True, timeout=30)
    out = p.stdout.decode("utf-8", "replace").strip()
    try:
        j = json.loads(out.splitlines()[-1])
    except Exception:
        j = {}
        log("  node 输出异常: %s %s" % (out[:200], p.stderr.decode("utf-8", "replace")[:300]))
    guard("BIZ-52b", j.get("e1") == 1 and j.get("e2") == 0 and j.get("e3") == 0
          and j.get("e4") == 0 and j.get("items") == 2 and j.get("pts") == 10,
          "白盒: 折扣计=%s 全价=%s 窗口外=%s 幂等=%s items=%s pts=%s (期望 1/0/0/0/2/10)"
          % (j.get("e1"), j.get("e2"), j.get("e3"), j.get("e4"), j.get("items"), j.get("pts")))

    # ================= BIZ-53 供应商评分回流 =================
    log("== BIZ-53 供应商评分回流 ==")
    s_sc, d_sc = call("GET", "/api/merchant/suppliers/scorecard", token=shop_tk)
    rows = d_sc.get("data") if ok((s_sc, d_sc)) else []
    guard("BIZ-53a", isinstance(rows, list) and len(rows) > 0,
          "scorecard 行数=%s 字段=%s" % (len(rows) if isinstance(rows, list) else "-",
          list(rows[0].keys())[:8] if rows else "-"))
    r_53b = call("GET", "/api/merchant/suppliers/scorecard", token=user_tk)
    guard("BIZ-53b", denied(r_53b), "USER(无商家) scorecard=%s (期望拒:未关联商家)"
          % (r_53b[1].get("message") if isinstance(r_53b[1], dict) else r_53b[0]))
    # 抬高 returned_qty → watch/grade D/降权
    sup = dbv("SELECT supplier_id FROM purchase_order WHERE merchant_id=%s AND supplier_id IS NOT NULL "
              "AND quantity>0 ORDER BY id DESC LIMIT 1" % mid)
    if not sup:
        guard("BIZ-53c", False, "无带供应商的采购单，回流链跳过")
    else:
        bak = db("SELECT id, returned_qty FROM purchase_order WHERE supplier_id=%s" % sup)
        db("UPDATE purchase_order SET returned_qty=quantity WHERE supplier_id=%s" % sup)
        s2, d2 = call("GET", "/api/merchant/suppliers/scorecard", token=shop_tk)
        row = None
        if ok((s2, d2)) and isinstance(d2["data"], list):
            for rr in d2["data"]:
                if str(rr.get("supplierId")) == str(sup):
                    row = rr
                    break
        guard("BIZ-53c", row is not None and row.get("returnRate", 0) > 0.1
              and row.get("watch") is True and row.get("grade") in ("C", "D"),
              "supplier=%s returnRate=%s watch=%s grade=%s (期望降权+watch)"
              % (sup, row.get("returnRate") if row else "-",
                 row.get("watch") if row else "-", row.get("grade") if row else "-"))
        # 降权消费端：补货建议不再推该供应商（recommendable=false 不参与推荐）
        s3, d3 = call("GET", "/api/stock-alerts/restock-suggestions", token=shop_tk)
        sug = d3.get("data") if ok((s3, d3)) else []
        sug_sups = [str(x.get("supplierId")) for x in (sug or []) if isinstance(x, dict)]
        guard("BIZ-53d", sug is not None and (len(sug_sups) == 0 or str(sup) not in sug_sups),
              "补货建议 supplierIds=%s (期望不含被标记供应商 %s)" % (sug_sups, sup))
        for line in bak.splitlines():
            pid, q = line.split("\t")
            db("UPDATE purchase_order SET returned_qty=%s WHERE id=%s" % (q, pid))

    # ================= BIZ-54 报损枚举 + 损耗结构表 =================
    log("== BIZ-54 报损枚举 ==")
    P2 = 11
    other_prod = dbv("SELECT id FROM product WHERE merchant_id<>%s AND status=1 LIMIT 1" % mid)
    loss_url = "/api/merchant/stock-logs/loss"
    r_54a = call("POST", loss_url, token=shop_tk,
                 body={"productId": P2, "quantity": 1, "lossType": "DAMAGE",
                       "reason": TAG, "reasonCode": "HACKED"})
    msg_a = r_54a[1].get("message", "") if isinstance(r_54a[1], dict) else ""
    guard("BIZ-54a", denied(r_54a) and ("枚举" in msg_a or "原因" in msg_a),
          "非法reasonCode=%s msg=%s (期望枚举拒)" % (r_54a[1].get("code"), msg_a))
    r_54b = call("POST", loss_url, token=shop_tk,
                 body={"productId": P2, "quantity": 1, "lossType": "THEFT", "reason": TAG})
    guard("BIZ-54b", denied(r_54b), "非法lossType=%s (期望拒:损耗类型不正确)"
          % r_54b[1].get("message") if isinstance(r_54b[1], dict) else r_54b[0])
    r_54c = call("POST", loss_url, token=shop_tk,
                 body={"productId": P2, "quantity": 0, "lossType": "DAMAGE", "reason": TAG})
    guard("BIZ-54c", denied(r_54c), "qty=0=%s (期望拒)" % (r_54c[1].get("message")
          if isinstance(r_54c[1], dict) else r_54c[0]))
    if other_prod:
        r_54e = call("POST", loss_url, token=shop_tk,
                     body={"productId": int(other_prod), "quantity": 1,
                           "lossType": "DAMAGE", "reason": TAG})
        msge = r_54e[1].get("message", "") if isinstance(r_54e[1], dict) else ""
        guard("BIZ-54e", denied(r_54e) and ("无权" in msge or "不存在" in msge),
              "越权商品%s=%s (期望拒:无权操作)" % (other_prod, msge))
    st0 = int(stock_p11 or 0)
    r_54d = call("POST", loss_url, token=shop_tk,
                 body={"productId": P2, "quantity": 1, "lossType": "EXPIRE",
                       "reason": "", "reasonCode": "SLOW_SHELF"})
    st1 = dbv("SELECT stock FROM product WHERE id=%s" % P2)
    rcode = dbv("SELECT reason_code FROM stock_log WHERE product_id=%s AND id>%s ORDER BY id DESC LIMIT 1"
                % (P2, maxlog0))
    guard("BIZ-54d", codeok(r_54d) and int(st1) == st0 - 1 and rcode == "SLOW_SHELF",
          "合法枚举 ok=%s 库存%s→%s reason_code=%s (期望-1/SLOW_SHELF)" % (ok(r_54d), st0, st1, rcode))
    r_54f1 = call("GET", "/api/merchant/loss/structure?days=99999", token=shop_tk)
    r_54f2 = call("GET", "/api/merchant/loss/structure?days=-5", token=shop_tk)
    guard("BIZ-54f", ok(r_54f1) and ok(r_54f2),
          "结构表 days=99999→%s days=-5→%s (期望钳制后200)" % (r_54f1[0], r_54f2[0]))

    # ================= BIZ-55 两级效期预警 =================
    log("== BIZ-55 两级效期预警 ==")
    r_55a = call("POST", "/api/admin/stock-scan/run", token=user_tk)
    guard("BIZ-55a", denied(r_55a), "USER 触发 stock-scan=%s (期望角色门拒)" % r_55a[0])
    db("UPDATE product SET expiry_date=CURDATE() WHERE id=10")
    call("POST", "/api/admin/stock-scan/run", token=admin_tk)
    # EXPIRING 可能已有 PENDING（同日已扫过）→ 查总量；URGENT 是新类型必为本次新建
    a_exp = dbv("SELECT COUNT(*) FROM stock_alert WHERE product_id=10 AND alert_type='EXPIRING' "
                "AND status='PENDING'")
    a_urg = dbv("SELECT COUNT(*) FROM stock_alert WHERE product_id=10 AND alert_type='EXPIRING_URGENT' "
                "AND status='PENDING' AND id>%s" % maxalert0)
    n_mer = dbv("SELECT COUNT(*) FROM notification WHERE biz_no='STOCK_URGENT:10' AND id>%s" % maxnot0)
    n_adm = dbv("SELECT COUNT(*) FROM notification WHERE biz_no='STOCK_URGENT_ADMIN:10' AND id>%s" % maxnot0)
    guard("BIZ-55b", int(a_exp or 0) >= 1 and a_urg == "1" and n_mer == "1" and n_adm == "1",
          "到期当天: EXPIRING≥1(%s) URGENT=%s 店长推送=%s 总部推送=%s (期望双档+双推送)"
          % (a_exp, a_urg, n_mer, n_adm))
    call("POST", "/api/admin/stock-scan/run", token=admin_tk)
    a_urg2 = dbv("SELECT COUNT(*) FROM stock_alert WHERE product_id=10 AND alert_type='EXPIRING_URGENT' "
                 "AND status='PENDING' AND id>%s" % maxalert0)
    guard("BIZ-55c", a_urg2 == "1", "重复scan URGENT=%s (期望去重仍1)" % a_urg2)
    db("UPDATE product SET expiry_date=DATE_ADD(CURDATE(), INTERVAL 5 DAY) WHERE id=8")
    call("POST", "/api/admin/stock-scan/run", token=admin_tk)
    b_exp = dbv("SELECT COUNT(*) FROM stock_alert WHERE product_id=8 AND alert_type='EXPIRING' "
                "AND status='PENDING'")
    b_urg = dbv("SELECT COUNT(*) FROM stock_alert WHERE product_id=8 AND alert_type='EXPIRING_URGENT'")
    guard("BIZ-55d", int(b_exp or 0) >= 1 and b_urg == "0",
          "7天内档: product8 EXPIRING≥1(%s) URGENT=%s (期望有1级无2级)" % (b_exp, b_urg))

    # ================= 自清理 =================
    log("== 清理 ==")
    for ono in created_orders:
        if ono:
            del_order(ono)
    # 到货提醒
    db("UPDATE product SET stock=%s WHERE id=6" % (stock_p6 or 0))
    db("DELETE FROM purchase_order WHERE supplier='%s'" % TAG)
    db("DELETE FROM stock_log WHERE product_id=6 AND id>%s" % maxlog0)
    db("DELETE FROM stock_log WHERE product_id=11 AND id>%s" % maxlog0)
    db("DELETE FROM notification WHERE id>%s AND (biz_no='ARRIVAL:%s:6' "
       "OR biz_no LIKE 'ARRIVAL_FIRED:%s:6:%%')" % (maxnot0, user_id, user_id))
    # 报损库存还原
    db("UPDATE product SET stock=%s WHERE id=11" % (stock_p11 or 0))
    # 全额退款路径会回补 product7 库存（订单B/C 各+1）→ 还原基线
    db("UPDATE product SET stock=%s WHERE id=7" % (stock_p7 or 0))
    # 效期还原 + 预警/通知回收
    db("UPDATE product SET expiry_date='%s' WHERE id=10" % exp_p10)
    db("UPDATE product SET expiry_date='%s' WHERE id=8" % exp_p8)
    db("DELETE FROM stock_alert WHERE id>%s" % maxalert0)
    db("DELETE FROM notification WHERE id>%s AND biz_no LIKE 'STOCK_URGENT%%'" % maxnot0)
    # SLA scan 顺带赔付的种子单（FDEMO0001SHIP 等）：回收窗口内非 TAG 单的赔付
    db("DELETE FROM payment WHERE id>%s AND pay_no LIKE 'COMP%%' "
       "AND order_id NOT IN (SELECT id FROM `order` WHERE remark='%s')" % (maxpay0, TAG))
    db("DELETE FROM notification WHERE id>%s AND (biz_no LIKE 'SLA\\_COMPENSATE%%' "
       "OR biz_no LIKE 'SLA\\_FREEFREIGHT%%' OR biz_no LIKE 'SLA\\_COUPON%%' "
       "OR biz_no LIKE 'SLA\\_ALERT%%')" % maxnot0)
    db("DELETE FROM user_coupon WHERE id>%s AND coupon_code LIKE 'SLA%%'" % maxcoup0)
    db("DELETE FROM aftersale_ticket WHERE id>%s" % maxtick0)
    # 批次回收
    if dbv("SHOW TABLES LIKE 'product_batch'"):
        db("DELETE FROM product_batch WHERE id>%s AND product_id IN (6,11)" % maxbatch0)
    else:
        db("DELETE FROM batch WHERE id>%s AND product_id IN (6,11)" % maxbatch0)
    db("DELETE FROM address WHERE detail='%s'" % TAG)
    # 残留核验
    rem_o = dbv("SELECT COUNT(*) FROM `order` WHERE remark='%s'" % TAG)
    rem_t = dbv("SELECT COUNT(*) FROM aftersale_ticket WHERE reason LIKE '%%%s%%' OR id>%s" % (TAG, maxtick0))
    rem_po = dbv("SELECT COUNT(*) FROM purchase_order WHERE supplier='%s'" % TAG)
    rem_n = dbv("SELECT COUNT(*) FROM notification WHERE id>%s AND (biz_no LIKE 'SLA%%' "
                "OR biz_no LIKE 'STOCK_URGENT%%' OR biz_no LIKE 'ARRIVAL%%')" % maxnot0)
    rem_inv = dbv("SELECT COUNT(*) FROM invoice WHERE remark='%s'" % TAG)
    log("清理完成: 残留订单=%s 工单=%s 采购=%s 窗口内SLA/URGENT/ARRIVAL通知=%s 发票=%s"
        % (rem_o, rem_t, rem_po, rem_n, rem_inv))
    log("库存还原: p6=%s(基线%s) p11=%s(基线%s); 效期 p10=%s(基线%s) p8=%s(基线%s)"
        % (dbv("SELECT stock FROM product WHERE id=6"), stock_p6,
           dbv("SELECT stock FROM product WHERE id=11"), stock_p11,
           dbv("SELECT expiry_date FROM product WHERE id=10"), exp_p10,
           dbv("SELECT expiry_date FROM product WHERE id=8"), exp_p8))

    fails = [n for n, c in results if not c]
    log("\n== 汇总: %d/%d PASS, findings=%d ==" % (len(results) - len(fails), len(results), len(fails)))
    for n in fails:
        log("  FAIL: %s" % n)
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
