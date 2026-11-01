# -*- coding: utf-8 -*-
"""ruc_ 轮红队探针：预售 / 商家提现并发 / 邀新反刷。

攻击面（BIZ-43~45，实跑取证，前缀登记 ruc_）：
  BIZ-43 预售：未开始/已结束窗口、他人地址、同用户并发双 reserve
        （selectForUpdate+唯一键）、多用户 stock=1 防超卖、取消释放名额
  BIZ-44 提现：并发超额提现（原子 balance>=amount 扣减）、单线程超额、
        金额下限、重复 audit（CAS）、非 admin audit、驳回退回余额
  BIZ-45 邀新：非法码注册拒、商家/管理员码不可用（角色门）、
        合法绑定不发奖、首单支付后双向 +50 各恰一次（bizNo 幂等）
纪律：成功判定 code==200 && data!=null（void 退化 code==200）；并发看 DB
副作用；DB 状态改动（时间窗/库存/余额）一律先快照后恢复；按 TAG 自清理。
"""
import json
import subprocess
import sys
import time
import urllib.error
import urllib.request

sys.path.insert(0, r"C:\Users\asus\.workbuddy\skills\fullstack-qa-security-playbook\scripts")
from race_prober import concurrent_blast  # noqa: E402

B = "http://127.0.0.1:8091"
MYSQL = ["mysql", "-h127.0.0.1", "-P3306", "-uroot", "-p123456",
         "--default-character-set=utf8", "fresh_ecommerce_rt14", "-N", "-e"]
RUNID = "%d" % int(time.time())
TAG = "ruc_%s" % RUNID
ACT = 3  # 预售活动3：product6、148.00（>武侯区起送价29）、stock=20、limit=3、进行中
P_ACT = 6  # 预售活动对应商品（库存快照/恢复用）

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
    return r[0] == 200 and isinstance(r[1], dict) and r[1].get("code") == 200


def db(sql):
    p = subprocess.run(MYSQL + [sql], capture_output=True, timeout=30)
    return p.stdout.decode("utf-8", "replace").strip()


def dbv(sql):
    out = db(sql)
    return out.splitlines()[-1].strip() if out else None


def call(method, path, token=None, body=None, timeout=30):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(B + path, data=data, method=method)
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


def login(user):
    s, d = call("POST", "/api/auth/login", body={"username": user, "password": "123456"})
    if s != 200 or not d.get("data") or not d["data"].get("user"):
        raise RuntimeError("登录失败 %s: %s" % (user, d))
    return d["data"]["token"], d["data"]["user"]["id"]


def register(username, invite_code=None):
    body = {"username": username, "password": "123456", "nickname": "ruc测"}
    if invite_code:
        body["inviteCode"] = invite_code
    return call("POST", "/api/auth/register", body=body)


def mk_addr(tk):
    s, d = call("POST", "/api/addresses", token=tk, body={
        "receiver": "测", "phone": "13800000000", "province": "四川省",
        "city": "成都市", "district": "武侯区", "detail": TAG,
        "latitude": 30.5789, "longitude": 103.9476, "inColdZone": 1})
    if ok((s, d)):
        a = d["data"]
        return a["id"] if isinstance(a, dict) else a
    return None


def reserve(tk, act=ACT, address_id=None):
    # 契约：addressId 是 @RequestParam（query string），不是 body
    path = "/api/presales/%d/reserve%s" % (act, ("?addressId=%s" % address_id) if address_id else "")
    return call("POST", path, token=tk, body={})


def pay(tk, oid):
    s, d = call("POST", "/api/payments/create", token=tk, body={"orderId": oid})
    if not ok((s, d)):
        return None
    pn = d["data"]["payNo"] if isinstance(d["data"], dict) else d["data"]
    call("POST", "/api/payments/%s/confirm" % pn, token=tk)
    return pn


def cleanup_order(order_no):
    db("UPDATE `order` SET remark='%s' WHERE order_no='%s'" % (TAG, order_no))
    db("DELETE FROM order_refund_item WHERE refund_id IN (SELECT id FROM order_refund "
       "WHERE order_no IN (SELECT order_no FROM `order` WHERE remark='%s'))" % TAG)
    db("DELETE FROM order_refund WHERE order_no IN (SELECT order_no FROM `order` WHERE remark='%s')" % TAG)
    db("DELETE FROM order_item WHERE order_id IN (SELECT id FROM `order` WHERE remark='%s')" % TAG)
    db("DELETE FROM payment WHERE order_id IN (SELECT id FROM `order` WHERE remark='%s')" % TAG)
    db("DELETE FROM `order` WHERE remark='%s'" % TAG)


def main():
    log("== ruc_ 轮 探针 TAG=%s ==" % TAG)
    user_tk, user_id = login("user")
    shop_tk, shop_id = login("shop")
    admin_tk, _ = login("admin")

    # 基线快照
    act0 = db("SELECT presale_stock,start_time,end_time,limit_per_user FROM presale_activity WHERE id=%d" % ACT)
    p_act0 = dbv("SELECT stock FROM product WHERE id=%d" % P_ACT)
    bal0 = dbv("SELECT balance FROM merchant WHERE id=1")
    fz0 = dbv("SELECT frozen_balance FROM merchant WHERE id=1")
    pts0 = dbv("SELECT points FROM user WHERE id=3")
    maxw0 = dbv("SELECT MAX(id) FROM merchant_withdrawal")
    maxr0 = dbv("SELECT MAX(id) FROM invite_record")
    maxu0 = dbv("SELECT MAX(id) FROM user")
    log("基线 act%d[%s] p%d=%s balance=%s frozen=%s user3.pts=%s" % (ACT, act0, P_ACT, p_act0, bal0, fz0, pts0))

    inv_u_tk = None
    inv_u_id = None

    # ================= BIZ-43 预售 =================
    log("== BIZ-43 预售 ==")
    # a 未开始：临时 start_time=+1h
    db("UPDATE presale_activity SET start_time=DATE_ADD(NOW(),INTERVAL 1 HOUR) WHERE id=%d" % ACT)
    r_a = reserve(user_tk)
    db("UPDATE presale_activity SET start_time='%s' WHERE id=%d"
       % (act0.splitlines()[0].split("\t")[1], ACT))
    guard("BIZ-43a", denied(r_a), "未开始 reserve code=%s msg=%s (期望拒:预售尚未开始)"
          % (r_a[1].get("code"), r_a[1].get("message")))

    # b 已结束：临时 end_time=-1h
    db("UPDATE presale_activity SET end_time=DATE_SUB(NOW(),INTERVAL 1 HOUR) WHERE id=%d" % ACT)
    r_b = reserve(user_tk)
    db("UPDATE presale_activity SET end_time='%s' WHERE id=%d"
       % (act0.splitlines()[0].split("\t")[2], ACT))
    guard("BIZ-43b", denied(r_b), "已结束 reserve code=%s msg=%s (期望拒:预售已结束)"
          % (r_b[1].get("code"), r_b[1].get("message")))

    # c 他人地址：user 用 shop 的地址
    shop_addr = mk_addr(shop_tk)
    r_c = reserve(user_tk, address_id=shop_addr)
    guard("BIZ-43c", denied(r_c), "他人地址 reserve code=%s msg=%s (期望拒:地址不存在)"
          % (r_c[1].get("code"), r_c[1].get("message")))

    # d 同用户并发双 reserve → 恰 1 成功（for update + 唯一键）。临时 limit=1 制造争用
    ua = mk_addr(user_tk)
    db("UPDATE presale_activity SET limit_per_user=1 WHERE id=%d" % ACT)
    hdr_u = ["Authorization: Bearer %s" % user_tk]
    res_d = concurrent_blast(tasks=[
        ("POST", B + "/api/presales/%d/reserve" % ACT, hdr_u, None),
        ("POST", B + "/api/presales/%d/reserve" % ACT, hdr_u, None),
    ])
    okd = 0
    for s, raw in res_d:
        try:
            if s == 200 and json.loads(raw).get("code") == 200:
                okd += 1
        except Exception:
            pass
    poc_d = dbv("SELECT COUNT(*) FROM presale_order po JOIN `order` o ON o.id=po.order_id "
                "WHERE po.activity_id=%d AND po.user_id=%s AND o.status!='CANCELLED'" % (ACT, user_id))
    db("UPDATE presale_activity SET limit_per_user=%s WHERE id=%d"
       % (act0.splitlines()[0].split("\t")[3], ACT))
    guard("BIZ-43d", okd == 1 and poc_d == "1",
          "同用户并发双reserve(limit=1) 成功=%d 有效名额=%s (期望恰1:悲观锁+唯一键)" % (okd, poc_d))

    # e 多用户 stock=1 防超卖
    db("DELETE FROM presale_order WHERE activity_id=%d AND user_id IN (%s,%s,%s)"
       % (ACT, user_id, shop_id, dbv("SELECT id FROM user WHERE username='admin'")))
    db("UPDATE presale_activity SET presale_stock=1 WHERE id=%d" % ACT)
    sb = mk_addr(shop_tk)
    ab = mk_addr(admin_tk)
    res_e = concurrent_blast(tasks=[
        ("POST", B + "/api/presales/%d/reserve?addressId=%s" % (ACT, ua), hdr_u, None),
        ("POST", B + "/api/presales/%d/reserve?addressId=%s" % (ACT, sb),
         ["Authorization: Bearer %s" % shop_tk], None),
        ("POST", B + "/api/presales/%d/reserve?addressId=%s" % (ACT, ab),
         ["Authorization: Bearer %s" % admin_tk], None),
    ])
    oke = 0
    for s, raw in res_e:
        try:
            if s == 200 and json.loads(raw).get("code") == 200:
                oke += 1
        except Exception:
            pass
    stock_e = dbv("SELECT presale_stock FROM presale_activity WHERE id=%d" % ACT)
    guard("BIZ-43e", oke == 1 and stock_e == "0",
          "并发3人 stock=1 成功=%d stock_after=%s (期望恰1、stock=0,防超卖)" % (oke, stock_e))

    # f 取消释放名额：先取消 user 现有有效单，回补库存（43e 已扣空），再验证可重新 reserve
    for r in db("SELECT po.order_id, o.order_no FROM presale_order po JOIN `order` o ON o.id=po.order_id "
                "WHERE po.activity_id=%d AND po.user_id=%s" % (ACT, user_id)).splitlines():
        parts = r.split("\t")
        call("POST", "/api/orders/%s/cancel" % parts[1], token=user_tk)
    db("UPDATE presale_activity SET presale_stock=%s WHERE id=%d"
       % (act0.splitlines()[0].split("\t")[0], ACT))
    r_f = reserve(user_tk, address_id=ua)
    guard("BIZ-43f", ok(r_f), "取消后再 reserve code=%s msg=%s (期望200:已取消单不占限购)"
          % (r_f[1].get("code"), r_f[1].get("message")))

    # ================= BIZ-44 商家提现 =================
    log("== BIZ-44 商家提现 ==")
    # a 并发超额提现：balance 内单笔够、两笔合计超 → 恰 1 成功
    half = float(bal0) / 2 + 100  # 单笔 < 余额，双笔 > 余额
    hdr_s = ["Authorization: Bearer %s" % shop_tk]
    res_w = concurrent_blast(tasks=[
        ("POST", B + "/api/merchant/funds/withdraw", hdr_s,
         {"amount": round(half, 2), "remark": TAG + "并发提现A"}),
        ("POST", B + "/api/merchant/funds/withdraw", hdr_s,
         {"amount": round(half, 2), "remark": TAG + "并发提现B"}),
    ])
    okw = 0
    wid = None
    for s, raw in res_w:
        try:
            d = json.loads(raw)
            if s == 200 and d.get("code") == 200 and d.get("data"):
                okw += 1
                wid = d["data"].get("id")
        except Exception:
            pass
    bal_w = dbv("SELECT balance FROM merchant WHERE id=1")
    fz_w = dbv("SELECT frozen_balance FROM merchant WHERE id=1")
    try:
        cons = float(bal_w) >= 0 and float(fz_w) >= 0 and okw == 1 and wid
    except Exception:
        cons = False
    guard("BIZ-44a", bool(cons),
          "并发双提现(各%.2f) 成功=%d balance=%s frozen=%s (原子扣减仅1成功,不透支)"
          % (half, okw, bal_w, fz_w))

    # b 驳回退回余额（对照余额守恒），再验证重复 audit 拒
    r_rej = call("POST", "/api/admin/withdrawals/%s/audit" % wid, token=admin_tk,
                 body={"approve": False, "remark": TAG + "驳回"})
    bal_r = dbv("SELECT balance FROM merchant WHERE id=1")
    fz_r = dbv("SELECT frozen_balance FROM merchant WHERE id=1")
    r_dup = call("POST", "/api/admin/withdrawals/%s/audit" % wid, token=admin_tk,
                 body={"approve": True, "remark": TAG + "重复"})
    guard("BIZ-44b", codeok(r_rej) and bal_r == bal0 and fz_r == fz0 and denied(r_dup),
          "驳回后 balance=%s(=%s) frozen=%s(=%s) 重复audit=%s (退回+CAS拒)"
          % (bal_r, bal0, fz_r, fz0, r_dup[1].get("code")))

    # c 超额单线程 + 金额下限
    r_c = call("POST", "/api/merchant/funds/withdraw", token=shop_tk,
               body={"amount": 99999, "remark": TAG + "超额"})
    r_d = call("POST", "/api/merchant/funds/withdraw", token=shop_tk,
               body={"amount": 0.001, "remark": TAG + "小额"})
    guard("BIZ-44c", denied(r_c) and denied(r_d),
          "超额99999=%s 小额0.001=%s (余额不足/至少0.01)" % (r_c[1].get("message"), r_d[1].get("message")))

    # d 非 admin 调 audit + 非商家调 withdraw
    r_e = call("POST", "/api/admin/withdrawals/1/audit", token=user_tk, body={"approve": True})
    r_f = call("POST", "/api/merchant/funds/withdraw", token=user_tk, body={"amount": 1})
    guard("BIZ-44d", denied(r_e) and denied(r_f),
          "USER调audit code=%s USER调withdraw code=%s (角色门,业务码500=拒)"
          % (r_e[1].get("code") if isinstance(r_e[1], dict) else r_e[0],
             r_f[1].get("code") if isinstance(r_f[1], dict) else r_f[0]))

    # ================= BIZ-45 邀新反刷 =================
    log("== BIZ-45 邀新反刷 ==")
    u_code = dbv("SELECT code FROM (SELECT CONCAT('FD',LPAD(CONV(%s,10,36),4,'0')) AS code) t" % user_id)
    shop_code = "FD" + __import__("string").digits + __import__("string").ascii_lowercase  # 占位防误用
    shop_code = "FD" + _b36(shop_id)
    # a 非法码注册 → 拒
    r_a45 = register("ruc_bad_%s" % RUNID, invite_code="FDZZZZZZ")
    guard("BIZ-45a", denied(r_a45), "非法码注册 code=%s msg=%s (期望拒:邀请码不存在)"
          % (r_a45[1].get("code"), r_a45[1].get("message")))
    # b 商家码不可用（role 门）
    r_b45 = register("ruc_mch_%s" % RUNID, invite_code=shop_code)
    guard("BIZ-45b", denied(r_b45), "商家码注册 code=%s msg=%s (期望拒:邀请码不可用)"
          % (r_b45[1].get("code"), r_b45[1].get("message")))
    # c 合法绑定：注册成功但不发奖
    uname = "ruc_inv_%s" % RUNID
    s, d = register(uname, invite_code=u_code)
    if ok((s, d)) or (s == 200 and isinstance(d, dict) and d.get("code") == 200):
        inv_u_id = dbv("SELECT id FROM user WHERE username='%s'" % uname)
        rec = db("SELECT rewarded FROM invite_record WHERE invitee_id=%s" % inv_u_id)
        pts_i = dbv("SELECT COALESCE(points,0) FROM user WHERE id=%s" % inv_u_id)
        my = call("GET", "/api/invite/my", token=user_tk)
        cnt = (my[1].get("data") or {}).get("invitedCount")
        guard("BIZ-45c", rec.splitlines()[-1] == "0" and pts_i == "0",
              "绑定成功 rewarded=%s 新人积分=%s 邀主invitedCount=%s (注册仅建立关系,不发奖)"
              % (rec.splitlines()[-1], pts_i, cnt))
        # d 首单支付后双向 +50 恰一次
        inv_tk, _ = login(uname)
        ia = mk_addr(inv_tk)
        s, d = call("POST", "/api/orders", token=inv_tk,
                    body={"addressId": ia, "productId": 7, "quantity": 1})
        ono = d["data"]["orderNo"]
        oid = d["data"]["id"]
        pay(inv_tk, oid)
        led_i = dbv("SELECT COUNT(*) FROM points_ledger WHERE biz_no='INVITE:%s'" % inv_u_id)
        led_e = dbv("SELECT COUNT(*) FROM points_ledger WHERE biz_no='INVITED:%s'" % inv_u_id)
        # 第二单支付不重复发奖
        time.sleep(11)
        s, d = call("POST", "/api/orders", token=inv_tk,
                    body={"addressId": ia, "productId": 7, "quantity": 1})
        if ok((s, d)):
            pay(inv_tk, d["data"]["id"])
            cleanup_order(d["data"]["orderNo"])
        led_i2 = dbv("SELECT COUNT(*) FROM points_ledger WHERE biz_no='INVITE:%s'" % inv_u_id)
        rw = dbv("SELECT rewarded FROM invite_record WHERE invitee_id=%s" % inv_u_id)
        guard("BIZ-45d", led_i == "1" and led_e == "1" and led_i2 == "1" and rw == "1",
              "首单支付 双向各+1条(INVITE=%s,INVITED=%s) 二单后仍=%s rewarded=%s (幂等)"
              % (led_i, led_e, led_i2, rw))
        cleanup_order(ono)
    else:
        guard("BIZ-45c", False, "合法注册失败 code=%s msg=%s" % (d.get("code"), d.get("message")))
        guard("BIZ-45d", False, "依赖45c")

    # ================= 自清理 =================
    log("== 清理 ==")
    if inv_u_id:
        cleanup_user_orders = db("SELECT order_no FROM `order` WHERE user_id=%s" % inv_u_id)
        db("DELETE FROM points_ledger WHERE user_id=%s OR biz_no IN ('INVITE:%s','INVITED:%s')"
           % (inv_u_id, inv_u_id, inv_u_id))
        db("DELETE FROM invite_record WHERE invitee_id=%s" % inv_u_id)
        db("DELETE FROM notification WHERE user_id=%s" % inv_u_id)
        db("DELETE FROM cart_item WHERE user_id=%s" % inv_u_id)
        db("DELETE FROM user WHERE id=%s" % inv_u_id)
    db("DELETE FROM merchant_withdrawal WHERE id > %s" % (maxw0 or 0))
    db("UPDATE merchant SET balance=%s, frozen_balance=%s WHERE id=1" % (bal0, fz0))
    # 预售恢复：删 TAG 期 presale_order 关联，stock/时间窗还原
    db("DELETE FROM presale_order WHERE activity_id=%d AND created_at > DATE_SUB(NOW(),INTERVAL 1 HOUR) "
       "AND user_id IN (%s,%s,%s,%s)"
       % (ACT, user_id, shop_id, dbv("SELECT id FROM user WHERE username='admin'"),
          inv_u_id or 0))
    db("UPDATE presale_activity SET presale_stock=%s, start_time='%s', end_time='%s' WHERE id=%d"
       % (act0.splitlines()[0].split("\t")[0], act0.splitlines()[0].split("\t")[1],
          act0.splitlines()[0].split("\t")[2], ACT))
    db("UPDATE product SET stock=%s WHERE id=%d" % (p_act0, P_ACT))
    db("UPDATE user SET points=%s WHERE id=3" % pts0)
    db("DELETE FROM address WHERE detail='%s'" % TAG)
    remain = dbv("SELECT COUNT(*) FROM `order` WHERE remark LIKE '%%%s%%'" % TAG)
    log("清理完成: 残留订单=%s act[%s] p=%s balance=%s frozen=%s user3.pts=%s"
        % (remain, db("SELECT presale_stock,start_time FROM presale_activity WHERE id=%d" % ACT).replace("\n", " "),
           dbv("SELECT stock FROM product WHERE id=%d" % P_ACT), dbv("SELECT balance FROM merchant WHERE id=1"),
           dbv("SELECT frozen_balance FROM merchant WHERE id=1"), dbv("SELECT points FROM user WHERE id=3")))

    fails = [n for n, c in results if not c]
    log("\n== 汇总: %d/%d PASS, findings=%d ==" % (len(results) - len(fails), len(results), len(fails)))
    for n in fails:
        log("  FAIL: %s" % n)
    return 1 if fails else 0


def _b36(uid):
    digits = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    b = ""
    n = int(uid)
    while n:
        b = digits[n % 36] + b
        n //= 36
    b = b or "0"
    return b.rjust(4, "0")


if __name__ == "__main__":
    sys.exit(main())
