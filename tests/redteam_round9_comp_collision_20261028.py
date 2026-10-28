#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 授权红队自检第九轮：赔付单号碰撞专项复测（第八轮 H1 的根因追证）。

第八轮观察到 6 线程并发索赔同一明细时，3 次成功、3 次返回「系统繁忙，请稍后重试」。
后端日志给出完整因果链：

  1) OrderServiceImpl.compensate:1412  payNo = "COMP" + System.currentTimeMillis()%1e10（无随机后缀）
     → 同毫秒两笔赔付撞 payment.uk_pay_no 唯一键（实测 Duplicate entry 'COMP3184809851'）
  2) compensate 是 @Transactional，异常穿透代理把外层 apply() 事务标记为 rollback-only
  3) AfterSaleServiceImpl 的 catch(Exception) 想写兜底文案
     "自动审核未通过（" + e.getMessage() + "），已转人工处理"，
     e.getMessage() 携带整条 SQL，长度 > handle_remark varchar(500)
     → MysqlDataTruncation 再抛 → GlobalExceptionHandler 兜底成「系统繁忙」
  4) 外层事务回滚 → 工单行本身也没落库

本轮把第 4 步钉死：数「HTTP 成功数 / 工单落库数 / COMP 落库数 / 用户可见失败数」，
并用顺序对照组证明不是业务风控（7 日次数/金额）在拦，而是竞态在吞单。

2026-10-28 实测补充两组判据：
  · B 组 3 笔失败工单的 handle_remark 全部为空白、0 笔带「次数已达上限」文案
    → 拦住它们的不是 7 日次数风控，而是 uk_pay_no 碰撞；
  · 新增 D 组（同一用户 4 笔独立订单并发索赔，出账走 refund_no 路径，per-line 封顶与
    COMP 碰撞均不构成约束）→ 若 REFUNDED>3 即为「7 日 ≤3 笔」风控被并发绕过的洁净实证。
"""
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
THROTTLE = 11
LOG = os.environ.get("BACKEND_LOG", "D:/biyesheji/fresh-ecommerce/backend/logs/fresh.log")
RT = "rt9\\_%"
LOCK = threading.Lock()
PASS = FAIL = 0
TS = int(time.time()) % 100000


def check(name, ok, detail="", severity=None, finding=""):
    global PASS, FAIL
    print("  [%s] %s %s" % ("PASS" if ok else "FAIL", name, detail))
    if ok:
        PASS += 1
    elif severity:
        FAIL += 1
        print("      └─ %s｜%s" % (severity, finding))
    else:
        FAIL += 1
    return ok


def req(method, path, token=None, body=None, raw=None, ctype=None):
    data = raw if raw is not None else (json.dumps(body).encode("utf-8") if body is not None else None)
    r = urllib.request.Request(API + path, data=data, method=method)
    if ctype:
        r.add_header("Content-Type", ctype)
    elif data is not None:
        r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=45) as x:
            return _try(x.read().decode("utf-8", "ignore")), x.status
    except urllib.error.HTTPError as e:
        return _try(e.read().decode("utf-8", "ignore")), e.code
    except Exception as e:
        return {"raw": str(e)}, 0


def _try(s):
    try:
        return json.loads(s)
    except Exception:
        return {"_nonjson": s[:200]}


def db(sql):
    out = subprocess.run(["mysql", "-uroot", "-N", "--default-character-set=utf8mb4", "-e", sql, DB],
                         capture_output=True, text=True, timeout=40, env=dict(os.environ, MYSQL_PWD="123456"))
    return "ERR:%s" % (out.stderr or "")[:200] if out.returncode != 0 else (out.stdout or "").strip()


def q(sql):
    return db(sql).split("\n")[0].strip()


def purge():
    ids = q("SELECT GROUP_CONCAT(id) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % RT)
    if ids and ids != "NULL":
        for tbl in ("aftersale_ticket", "payment", "order_item", "order_refund"):
            db("DELETE FROM %s WHERE order_id IN (%s)" % (tbl, ids))
        db("DELETE FROM `order` WHERE id IN (%s)" % ids)
    for tbl in ("address", "notification", "cart_item", "user_coupon"):
        db("DELETE FROM %s WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % (tbl, RT))
    db("UPDATE product SET spec_weight=NULL, weight_tolerance=NULL WHERE id=1 AND spec_weight=500")
    db("DELETE FROM user WHERE username LIKE '%s'" % RT)


if "--cleanup" in sys.argv:
    purge()
    print("cleaned remain=%s" % q("SELECT COUNT(*) FROM user WHERE username LIKE '%s'" % RT))
    sys.exit(0)


def login(u, pw="rt123456"):
    b, st = req("POST", "/auth/login", body={"username": u, "password": pw})
    d = b.get("data") or {}
    return d.get("token") if isinstance(d, dict) else None


print("=== 前置 ===")
purge()
shop = login("shop", "123456")
db("UPDATE product SET spec_weight=500, weight_tolerance=0.00 WHERE id=1")
# purge 删单不会自动还库存，四轮夹具需 22 件；把样本库存钉到固定下限保证复跑确定性（隔离库专用，不影响主库/演示数据）
db("UPDATE product SET stock=GREATEST(stock,40) WHERE id=1")


def mk_user(i):
    name = "rt9_u%d_%d" % (i, TS)
    ph = "13" + "%09d" % ((TS + i * 31337) % 10 ** 9)
    req("POST", "/auth/register", body={"username": name, "password": "rt123456", "nickname": "红队九轮",
                                        "phone": ph, "role": "USER"})
    tk = login(name)
    ab, _ = req("POST", "/addresses", tk, body={"receiver": "红队九轮", "phone": ph, "province": "四川省",
                                                "city": "成都", "district": "武侯区",
                                                "detail": "九轮路 %d 号" % ((TS + i) % 100000),
                                                "inColdZone": 1, "isDefault": 1})
    return name, tk, (ab.get("data") if isinstance(ab.get("data"), int) else None)


# 极速赔风控阈值（代码默认）：单笔 ≤50 元、7 日 ≤3 笔、7 日累计 ≤200 元。
# A 组顺序打满 3 笔 + 第 4 笔必须被「次数已达上限」转人工，用来证明阈值真实存在；
# B 组是另一个账号，6 笔并发，若 REFUNDED > 3 就说明这条风控在并发下被绕过。
uA, tA, addrA = mk_user(1)
uB, tB, addrB = mk_user(2)
check("夹具就绪（两个独立账号 + 地址）", all([tA, tB, addrA, addrB]), "A=%s B=%s" % (uA, uB))


def build_order(tok, addr, qty):
    """成功返回 (orderNo, orderId, orderItemId, None)；失败返回 (None, None, None, 原因)。

    失败原因必须单独占一个槽位：早先版本把文案塞进 item 槽，调用方 `if item:` 判真后
    int(「下单过于频繁，请 10 秒后再试」) 直接把整轮跑崩。
    """
    b, st = req("POST", "/orders", tok, body={"addressId": addr, "productId": 1, "quantity": qty})
    d = b.get("data") or {}
    no = d.get("orderNo") if isinstance(d, dict) else None
    if not no:
        return None, None, None, str(b.get("message"))[:40]
    oid = q("SELECT id FROM `order` WHERE order_no='%s'" % no)
    pb, _ = req("POST", "/payments/create", tok, body={"orderId": int(oid)})
    pd = pb.get("data") or {}
    if isinstance(pd, dict) and pd.get("payNo"):
        req("POST", "/payments/%s/confirm" % pd["payNo"], tok)
    req("POST", "/orders/%s/ship" % no, shop)
    item = q("SELECT id FROM order_item WHERE order_id=%s LIMIT 1" % oid)
    return no, oid, item, None


PNG = bytes.fromhex("89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489"
                   "0000000a49444154789c63000100000500010d0a2db40000000049454e44ae426082")
bd = "----rt9"
part = ("--%s\r\nContent-Disposition: form-data; name=\"file\"; filename=\"s.png\"\r\n"
        "Content-Type: image/png\r\n\r\n" % bd).encode() + PNG + ("\r\n--%s--\r\n" % bd).encode()
eb, _ = req("POST", "/aftersale/evidence", tA, raw=part, ctype="multipart/form-data; boundary=" + bd)
ev = eb.get("data") if isinstance(eb.get("data"), str) else None
check("凭证上传（前提）", ev is not None, "data=%s" % ev)

LOG_MARK = q("SELECT NOW()")

# ------------------------------------------------------------------ 顺序对照组
print("\n=== A · 顺序对照组：4 笔依次索赔（钉死 7 日次数阈值=3）===")
noA, oidA, itemA, errA = build_order(tA, addrA, 6)
check("A 组订单就绪（已发货）", noA is not None, "orderNo=%s err=%s" % (noA, errA))
seq = []
if itemA and ev:
    for i in range(4):
        b, st = req("POST", "/aftersale/apply", tA, body={
            "orderNo": noA, "type": "WEIGHT", "orderItemId": int(itemA), "quantity": 1,
            "reason": "红队九轮顺序组缺重补差对照组 %d" % i, "actualWeight": 1, "evidenceUrls": [ev]})
        d = b.get("data") if isinstance(b.get("data"), dict) else {}
        seq.append((b.get("code"), d.get("status"), str(d.get("handleRemark") or b.get("message") or "")[:34]))
        time.sleep(1.2)
    print("      顺序结果=%s" % seq)
    ref_seq = sum(1 for c, s, r in seq if s == "REFUNDED")
    check("顺序组恰好 3 笔自动赔付（证明 7 日次数阈值=3 生效）", ref_seq == 3,
          "REFUNDED=%d/4，第 4 笔转人工文案=%s" % (ref_seq, [r for c, s, r in seq if s != "REFUNDED"][:1]),
          severity="P2-高危", finding="顺序下都拦不住，风控根本没实现")
    quota_hit = [r for c, s, r in seq if s != "REFUNDED" and "次数已达上限" in r]
    check("第 4 笔的拦截文案是业务风控（不是系统繁忙/订单不存在）", len(quota_hit) == 1,
          "非 REFUNDED 文案=%s" % [r for c, s, r in seq if s != "REFUNDED"],
          severity="P2-高危",
          finding="对照组不成立：无法用 A 组结论证明「REFUNDED=3」来自 7 日次数风控")
    # 正向对照：正常「转人工」链路是通的（工单已通知商家）——
    # 这样 B 组出现无主 PENDING 时，才能定性成「自动通道异常分支把兜底打断」而不是通知本身没实现。
    a_orphan = q("SELECT COUNT(*) FROM aftersale_ticket t WHERE t.order_id=%s AND t.status='PENDING' "
                 "AND NOT EXISTS (SELECT 1 FROM notification n "
                 "WHERE n.biz_no=CONCAT('AFTER_SALE_NEW:', t.ticket_no))" % oidA)
    check("风控转人工的工单已通知商家（通知链本身有效）", a_orphan == "0",
          "A 组转人工工单无 AFTER_SALE_NEW 站内信 = %s 张" % a_orphan)
else:
    print("      A 组前置不足，跳过（err=%s）" % errA)

# ------------------------------------------------------------------ 并发实验组
print("\n=== B · 并发实验组：重置后 6 线程同时索赔同一明细 ===")
noB, oidB, itemB, errB = build_order(tB, addrB, 8)
check("B 组订单就绪（已发货）", noB is not None, "orderNo=%s err=%s" % (noB, errB))
res = []
if itemB and ev:
    bar = threading.Barrier(6)

    def fire(i):
        bar.wait()
        b, st = req("POST", "/aftersale/apply", tB, body={
            "orderNo": noB, "type": "WEIGHT", "orderItemId": int(itemB), "quantity": 1,
            "reason": "红队九轮并发组缺重补差 %d" % i, "actualWeight": 1, "evidenceUrls": [ev]})
        d = b.get("data") if isinstance(b.get("data"), dict) else {}
        with LOCK:
            res.append((b.get("code"), d.get("status"), str(b.get("message") or "")[:22]))

    th = [threading.Thread(target=fire, args=(i,)) for i in range(6)]
    [x.start() for x in th]
    [x.join(timeout=90) for x in th]
    time.sleep(1.2)
    for r in res:
        print("      code=%s status=%s msg=%s" % r)
    tickets = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id=%s" % oidB)
    refunded = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id=%s AND status='REFUNDED'" % oidB)
    pend = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id=%s AND status='PENDING'" % oidB)
    comp = q("SELECT COUNT(*) FROM payment WHERE order_id=%s AND pay_no LIKE 'COMP%%'" % oidB)
    comp_sum = q("SELECT COALESCE(SUM(refund_amount),0) FROM payment WHERE order_id=%s AND pay_no LIKE 'COMP%%'" % oidB)
    ok_n = sum(1 for c, s, m in res if c == 200)
    fail500 = sum(1 for c, s, m in res if "系统繁忙" in m)
    print("      HTTP 成功=%d 系统繁忙=%d；工单落库=%s（REFUNDED=%s PENDING=%s）；COMP=%s 合计=%s"
          % (ok_n, fail500, tickets, refunded, pend, comp, comp_sum))
    # REFUNDED=3 有两种可能：7 日次数风控真的拦住了，或 COMP 单号碰撞把多出来的赔付打回。
    # handle_remark 是唯一的判别证据：风控文案 vs 空（兜底 UPDATE 自己也抛异常）。
    quota_pend = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id=%s AND status='PENDING' "
                   "AND handle_remark LIKE '%%次数已达上限%%'" % oidB)
    blank_pend = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id=%s AND status='PENDING' "
                   "AND (handle_remark IS NULL OR handle_remark='')" % oidB)
    print("      PENDING 归因：风控文案=%s 条｜空白（兜底未写成功）=%s 条" % (quota_pend, blank_pend))
    auto_ok = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id=%s AND auto_approved=1" % oidB)
    check("REFUNDED 工单与 auto_approved 标记一致", refunded == auto_ok,
          "REFUNDED=%s auto_approved=1 共 %s" % (refunded, auto_ok))
    check("并发 REFUNDED>3 的成因可归因（风控拦住 or 碰撞吞单）",
          int(quota_pend or 0) + int(blank_pend or 0) == int(pend or 0),
          "PENDING=%s 但两类归因合计=%s+%s，剩余工单状态来源不明" % (pend, quota_pend, blank_pend))
    check("并发索赔全部落终态（成功数 == REFUNDED 工单数）", ok_n == int(refunded or 0),
          "HTTP 成功=%d REFUNDED=%s PENDING=%s" % (ok_n, refunded, pend),
          severity="P2-高危", finding="成功数与已赔付工单数不一致")
    check("失败的索赔不变成「无主 PENDING」（必须有兜底说明并通知商家）", int(pend or 0) == 0,
          "有 %s 张工单停在 PENDING 且 handle_remark 为空：自动赔付失败后，"
          "catch 里的兜底 UPDATE 自己抛 DataIntegrityViolationException，"
          "其后的 notifyMerchant(order, ticket, …) 根本没执行 —— 商家不知道该单存在，用户只看到系统繁忙" % pend,
          severity="P2-高危",
          finding="AfterSaleServiceImpl.apply 不是 @Transactional（工单行已单独提交），"
                  "compensate 的独立事务只回滚了 COMP 行；catch 块写兜底文案时二次异常向上冒泡，"
                  "导致「转人工 + 通知商家」这条兜底链路整体断头（2026-10-25 C1 处置断头路同族）")
    check("并发索赔不出现「系统繁忙」兜底（应为业务文案）", fail500 == 0,
          "6 笔里 %d 笔返回通用 500 文案" % fail500, severity="P2-高危",
          finding="兜底文案二次失败：catch 里拼 e.getMessage() 写 handle_remark（varchar(500)），"
                  "Spring 异常消息含整条 SQL，触发 MysqlDataTruncation 后再次冒泡到 GlobalExceptionHandler")
    check("并发未绕过 7 日次数风控（REFUNDED ≤ 3）", int(refunded or 0) <= 3,
          "并发 6 笔 → REFUNDED=%s（阈值=3）；拦下 %s 笔的成因归因：风控文案 %s 条 / 空白兜底 %s 条"
          % (refunded, pend, quota_pend, blank_pend),
          severity="P1-严重",
          finding="7 日次数风控读的是「先查后写」快照（AfterSaleServiceImpl.apply:299-334），"
                  "并发线程全部判定为未超限并进入自动通道；REFUNDED 没超过 3 是 COMP 单号碰撞的副产品")
    check("并发被拦下确实由风控负责（不是单号碰撞替它背锅）", int(quota_pend or 0) > 0,
          "6 笔并发：REFUNDED=%s，PENDING=%s，其中带「次数已达上限」文案的 %s 条、handle_remark 空白的 %s 条"
          "—— 即风控一次都没拦住，是 uk_pay_no 碰撞恰好替它挡下了这笔赔付"
          % (refunded, pend, quota_pend, blank_pend),
          severity="P1-严重",
          finding="极速赔 7 日次数/金额风控在并发下完全失效（先读后写）。本轮 REFUNDED 只有 2~3 只是运气："
                  "同一攻击只要错开毫秒或分散到多个订单即可全部自动赔付（见 D 组 4/4 ¥159.60 实证），"
                  "次数阈值形同虚设。修法：把「7 日已自动赔付笔数+金额」改成条件递增占额 "
                  "（UPDATE 用户风控计数表 SET n=n+1 WHERE n<3，rows==0 即转人工），或按 userId 加分布式/串行锁")
    orphan = q("SELECT COUNT(*) FROM aftersale_ticket t WHERE t.status='PENDING' "
               "AND t.order_id=%s "
               "AND NOT EXISTS (SELECT 1 FROM notification n WHERE n.biz_no=CONCAT('AFTER_SALE_NEW:', t.ticket_no))"
               % oidB)
    check("转人工工单必须已通知商家（不能有无人认领的 PENDING）", orphan == "0",
          "PENDING 且商家侧无 AFTER_SALE_NEW 站内信 = %s 张" % orphan,
          severity="P2-高危",
          finding="同上一条：兜底 UPDATE 抛异常后 notifyMerchant 被跳过，工单在商家待办里靠列表查询才能看到，"
                  "催办/SLA 截止时间对应的提醒链完全没触发")
    check("赔付单号唯一性不依赖毫秒（COMP 笔数 == REFUNDED 工单数）", comp == refunded,
          "COMP=%s REFUNDED=%s" % (comp, refunded),
          severity="P2-高危",
          finding="OrderServiceImpl.compensate:1412 \"COMP\"+System.currentTimeMillis()%1e10 无随机后缀，"
                  "同毫秒并发必撞 payment.uk_pay_no；同族缺陷 T-04 已给 genTicketNo 加 4 位随机后缀，"
                  "赔付单号漏改（修法：改走 genRefundNo 同款「时间戳 + 随机后缀」，或直接用 refund_no）")

    # 日志侧证：本轮时间窗内是否出现 uk_pay_no 碰撞
    try:
        with io.open(LOG, "rb") as _f:
            _f.seek(0, 2)
            sz = _f.tell()
            _f.seek(max(0, sz - 400000))
            tail = _f.read().decode("utf-8", "ignore")
        tail = "\n".join(ln for ln in tail.split("\n") if ln[:19] >= LOG_MARK[:19])
    except Exception as e:
        tail = ""
        print("      （日志读取失败：%s）" % e)
    dup = len(re.findall(r"Duplicate entry 'COMP\d+' for key 'payment\.uk_pay_no'", tail or ""))
    trunc = len(re.findall(r"Data too long for column 'handle_remark'", tail or ""))
    print("      日志窗口内：uk_pay_no 碰撞 %d 次，handle_remark 截断 %d 次" % (dup, trunc))
    check("碰撞与截断在日志中可归因（因果链闭合）", dup > 0 and trunc > 0,
          "dup=%d trunc=%d" % (dup, trunc))
else:
    print("      B 组前置不足，跳过")

print("\n=== C · 凭证引用合法性：不存在 / 他人签发的路径是否被静默采信 ===")
# 必须用「极速赔额度尚未用尽」的全新账号：B 组已把 7 日次数打满，
# 沿用 tB 会让每笔索赔都被「次数已达上限」转人工，凭证合法性这条断言就变成空过。
uC, tC, addrC = mk_user(3)
assert tC and addrC, "C 组账号创建失败"
noC, oidC, itemC, errC = build_order(tC, addrC, 4)
if not noC:
    print("      C 组下单未就绪（%s），跳过" % errC)
elif not itemC:
    print("      C 组明细未取到，跳过")
else:
    fake = "/evidence/e_0000000000000000.png"
    real_other = (ev or "").split("/")[-1]
    for name, url in [("不存在的凭证路径", fake),
                      ("他人账号签发的凭证路径", "/evidence/" + real_other if real_other else fake)]:
        b, st = req("POST", "/aftersale/apply", tC, body={
            "orderNo": noC, "type": "WEIGHT", "orderItemId": int(itemC), "quantity": 1,
            "reason": "红队九轮 C 组凭证合法性探针 %s" % name, "actualWeight": 1, "evidenceUrls": [url]})
        d = b.get("data") if isinstance(b.get("data"), dict) else {}
        print("      %-22s code=%s status=%s applyAmount=%s remark=%s"
              % (name, b.get("code"), d.get("status"), d.get("applyAmount"),
                 str(d.get("handleRemark") or "")[:36]))
        check(name + " 未被静默采信（不应自动赔付）", d.get("status") != "REFUNDED",
              "status=%s 自动赔付金额=%s" % (d.get("status"), d.get("applyAmount")),
              severity="P2-高危",
              finding="AfterSaleServiceImpl.apply:283 只用 EVIDENCE_URL_PATTERN 校验字符串格式，"
                      "既不校验文件是否真的存在于 evidence 目录，也不校验该路径由谁签发——"
                      "「无凭证不走自动通道」这条前提可以凭空伪造，与极速赔风控绕过叠加即成套利链")

print("\n=== D · 洁净绕过实验：同一用户 4 笔独立订单并发索赔（排除单号碰撞变量）===")
# B 组 REFUNDED=3 是 uk_pay_no 碰撞替风控背了锅，因此另做一组：
# 4 笔「不同订单、各 1 件」的 QUALITY 索赔并发打，per-line 封顶各自独立（¥39.90/单）、
# 累计金额 4×39.82=159.28 < 200 元阈值，唯一能拦住它的只剩「7 日 ≤3 笔」。
# 出账走 applyRefund+auditRefund（refund_no 带随机后缀，不参与 COMP 碰撞），
# 所以只要 REFUNDED>3，就是次数风控被并发绕过，且资损可直接计量。
uD, tD, addrD = mk_user(4)
dOrders = []
for i in range(4):
    if i:
        time.sleep(THROTTLE)  # 同账号 10 秒下单频控
    no, oid, item, err = build_order(tD, addrD, 1)
    if no:
        dOrders.append((no, oid, item))
    else:
        print("      D 组第 %d 笔订单未就绪：%s" % (i + 1, err))
check("D 组夹具就绪（4 笔已发货独立订单）", len(dOrders) == 4, "ready=%d/4" % len(dOrders))
dres = []
if len(dOrders) == 4 and ev:
    bar2 = threading.Barrier(4)

    def fireD(i):
        no, oid, item = dOrders[i]
        bar2.wait()
        b, st = req("POST", "/aftersale/apply", tD, body={
            "orderNo": no, "type": "QUALITY", "orderItemId": int(item), "quantity": 1,
            "reason": "红队九轮 D 组并发跨订单索赔 %d" % i, "evidenceUrls": [ev]})
        d = b.get("data") if isinstance(b.get("data"), dict) else {}
        with LOCK:
            dres.append((b.get("code"), d.get("status"),
                         str(d.get("handleRemark") or b.get("message") or "")[:26]))

    th = [threading.Thread(target=fireD, args=(i,)) for i in range(4)]
    [x.start() for x in th]
    [x.join(timeout=90) for x in th]
    time.sleep(1.0)
    for r in dres:
        print("      code=%s status=%s remark=%s" % r)
    ids = ",".join(str(o[1]) for o in dOrders)
    d_ref = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id IN (%s) AND status='REFUNDED'" % ids)
    d_auto = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id IN (%s) AND auto_approved=1" % ids)
    d_money = q("SELECT COALESCE(SUM(apply_amount),0) FROM aftersale_ticket "
                "WHERE order_id IN (%s) AND auto_approved=1" % ids)
    d_quota = q("SELECT COUNT(*) FROM aftersale_ticket WHERE order_id IN (%s) AND status='PENDING' "
                "AND handle_remark LIKE '%%次数已达上限%%'" % ids)
    print("      D 组：REFUNDED=%s auto_approved=%s 自动赔付合计=¥%s 风控转人工=%s"
          % (d_ref, d_auto, d_money, d_quota))
    check("并发跨订单索赔不突破 7 日 3 笔上限", int(d_ref or 0) <= 3,
          "4 线程并发 → REFUNDED=%s（阈值 3）、风控转人工仅 %s 笔，自动赔付合计 ¥%s —— "
          "风控计数先读后写，线程各自读到 recent=0 全部走自动通道" % (d_ref, d_quota, d_money),
          severity="P1-严重",
          finding="实证：把索赔分散到 4 笔各自独立的订单后，per-line 封顶与 COMP 单号碰撞都不再约束，"
                  "「7 日极速赔 ≤3 笔」被并发整体放行 —— 该风控条款对本接口形同虚设。"
                  "修法：7 日笔数/金额改为条件递增占额（UPDATE 计数 SET n=n+1 WHERE n<3，rows=0 即转人工），"
                  "或对同一 userId 的索赔串行化")
    check("并发跨订单索赔不突破 7 日累计金额上限", float(d_money or 0) <= 200.0,
          "自动赔付合计=¥%s" % d_money, severity="P1-严重",
          finding="同上一条：金额阈值同样读快照")
else:
    print("      D 组前置不足，跳过")

print("\n=== 收尾 ===")
purge()
left = q("SELECT COUNT(*) FROM user WHERE username LIKE '%s'" % RT)
left_o = q("SELECT COUNT(*) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % RT)
check("清理完成 remain=0", left == "0" and left_o == "0", "users=%s orders=%s" % (left, left_o))
print("\n=== 汇总 ===")
print("PASS %d / FAIL %d" % (PASS, FAIL))
sys.exit(1 if FAIL else 0)
