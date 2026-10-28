#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 授权红队自检第六轮：领券超发干净复现（含顺序对照组）。

第五轮的 E3 数字混入了前几轮同模板的残留券行，不足以作为证据。本脚本：
  1) 先把模板 2 清到「total_count=3 / claimed_count=0 / 无历史券行 / 无等级门槛 / 在领取时间内」；
  2) 顺序对照组：4 个用户依次领 → 应 3 成功 1 被「已被抢光」拦下，证明上限本身有效；
  3) 重置后并发组：10 个不同用户 Barrier 同时领 → 若成功数 > 3 即为并发超发。
对照组是关键：只有顺序挡住、并发漏过，才能定性成竞态而不是配置错误。
"""
import io
import json
import os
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
TPL = int(os.environ.get("TEMPLATE_ID", "2"))
CAP = 3
LOCK = threading.Lock()


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=30) as x:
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
    out = subprocess.run(["mysql", "-uroot", "-p123456", "-N", "-e", sql, DB],
                         capture_output=True, text=True, timeout=30)
    if out.returncode != 0:
        return "ERR:%s" % (out.stderr or "")[:200]
    return (out.stdout or "").strip()


def reset_template():
    db("DELETE FROM user_coupon WHERE template_id=%s" % TPL)
    db("UPDATE coupon_template SET total_count=%d, claimed_count=0, per_limit=1, member_level_id=0, "
       "status=1, start_time=NOW()-INTERVAL 1 DAY, end_time=NOW()+INTERVAL 1 DAY WHERE id=%s" % (CAP, TPL))
    return db("SELECT CONCAT('total=',total_count,'#claimed=',claimed_count,"
              "'#perlimit=',per_limit,'#level=',member_level_id) FROM coupon_template WHERE id=%s" % TPL)


BASE_TS = int(time.time()) % 100000000


def make_user(i, tag):
    u = "rt6_%s%d_%d" % (tag, i, BASE_TS)
    phone = "13" + "%09d" % ((BASE_TS + i * 104729) % 10 ** 9)
    req("POST", "/auth/register", body={"username": u, "password": "rt123456", "nickname": "红队六轮",
                                        "phone": phone, "role": "USER"})
    b, _ = req("POST", "/auth/login", body={"username": u, "password": "rt123456"})
    d = b.get("data") or {}
    return u, (d.get("token") if isinstance(d, dict) else None)


def cleanup():
    db("DELETE FROM user_coupon WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rt6\\_%')")
    db("DELETE FROM user WHERE username LIKE 'rt6\\_%'")


print("=== 模板 %s 重置 ===" % TPL)
state = reset_template()
print("  重置后 %s" % state)
tpl_name = db("SELECT name FROM coupon_template WHERE id=%s" % TPL)
print("  券名=%s 总量上限=%d" % (tpl_name, CAP))

# ---------------------------------------------------------------------------
print("\n=== 对照组 A · 顺序领取：4 个用户依次领（上限 %d）===" % CAP)
seq_users = [make_user(i, "sq_") for i in range(4)]
seq_users = [(u, t) for u, t in seq_users if t]
seq_res = []
for i, (u, t) in enumerate(seq_users):
    b, st = req("POST", "/coupons/claim", t, body={"templateId": TPL})
    seq_res.append((u[:12], b.get("code"), str(b.get("message") or "")[:24]))
    print("      #%d code=%s msg=%s claimed_count=%s" % (
        i + 1, b.get("code"), str(b.get("message") or "")[:24],
        db("SELECT claimed_count FROM coupon_template WHERE id=%s" % TPL)))
    time.sleep(1.0)  # 越过 800ms 领券频控窗口，保证打的是业务校验
seq_ok = sum(1 for _, c, _ in seq_res if c == 200)
seq_blocked = [m for _, c, m in seq_res if c != 200]
seq_rows = db("SELECT COUNT(*) FROM user_coupon WHERE template_id=%s" % TPL)
print("      顺序组：成功=%d 拦截=%s 落库=%s 张" % (seq_ok, seq_blocked, seq_rows))
assert seq_ok == CAP and seq_rows == str(CAP), "对照组未复现上限语义（顺序组应恰好成 %d 单），本轮结论不可用" % CAP
print("      对照组成立：顺序下 total_count 上限有效")

# ---------------------------------------------------------------------------
print("\n=== 实验组 B · 并发领取：重置后 8 个不同用户同时领（上限 %d）===" % CAP)
state = reset_template()
print("  重置后 %s" % state)
conc_users = [make_user(i, "cc_") for i in range(8)]
conc_users = [(u, t) for u, t in conc_users if t]
bar = threading.Barrier(len(conc_users))
res = []


def fire(i):
    u, t = conc_users[i]
    bar.wait()
    b, st = req("POST", "/coupons/claim", t, body={"templateId": TPL})
    with LOCK:
        res.append((u[:12], b.get("code"), str(b.get("message") or "")[:24]))


ts = [threading.Thread(target=fire, args=(i,)) for i in range(len(conc_users))]
[t.start() for t in ts]
[t.join(timeout=40) for t in ts]
time.sleep(0.8)
ok_n = sum(1 for _, c, _ in res if c == 200)
rows_n = db("SELECT COUNT(*) FROM user_coupon WHERE template_id=%s" % TPL)
counter = db("SELECT claimed_count FROM coupon_template WHERE id=%s" % TPL)
used_by = db("SELECT COUNT(DISTINCT user_id) FROM user_coupon WHERE template_id=%s" % TPL)
overspent = db("SELECT COUNT(*) FROM user_coupon uc JOIN `order` o ON o.order_no=uc.order_no "
               "WHERE uc.template_id=%s" % TPL)
print("      并发组：成功=%d / 上限=%d；落库=%s 张；claimed_count=%s；去重用户=%s"
      % (ok_n, CAP, rows_n, counter, used_by))
for u, c, m in res:
    print("        %s code=%s %s" % (u, c, m))

print("\n=== 判定 ===")
PASS = FAIL = 0


def check(name, ok, detail="", severity=None, finding=""):
    global PASS, FAIL
    print("  [%s] %s %s" % ("PASS" if ok else "FAIL", name, detail))
    if ok:
        PASS += 1
    else:
        FAIL += 1
        if severity:
            print("      └─ 根因：%s" % finding)
    return ok


check("并发领取不超过 total_count（超发即资损）", ok_n <= CAP,
      "成功 %d > 上限 %d，超发 %d 张" % (ok_n, CAP, max(0, ok_n - CAP)) if ok_n > CAP else "未超发",
      severity="P1-严重",
      finding="CouponServiceImpl.claim:252-256 的条件更新写成 "
              "total_count > <Java 侧读到的 claimedCount 字面量>，不是列对列比较；"
              "并发线程各自读到 claimed_count=0，谓词 total_count(3) > 0 对全部线程同时成立，"
              "条件更新全部命中，上限被整体绕过。修法：比较列与列（.apply(\"claimed_count < total_count\") "
              "或 .ltSql），并把自增放在插券之前、以自增结果决定是否发券。")
check("落库券张数与成功数一致", str(ok_n) == rows_n, "成功=%d 落库=%s" % (ok_n, rows_n),
      severity="P1-严重", finding="发券与计数不同步：HTTP 成功 %d 次但 user_coupon 落库 %s 行" % (ok_n, rows_n))
check("claimed_count 与实际发券数一致（无计数器漂移）", str(rows_n) == counter,
      "落库=%s claimed_count=%s" % (rows_n, counter),
      severity="P2-高危", finding="计数器 %s 与实际发券 %s 不符，后续校验基于错误基数" % (counter, rows_n))
check("并发后库存未被扣成负/未越界", int(counter or 0) >= int(rows_n or 0),
      "claimed_count=%s 落库=%s" % (counter, rows_n))

print("\n=== 收尾：复原模板并清理 ===")
db("DELETE FROM user_coupon WHERE template_id=%s" % TPL)
db("UPDATE coupon_template SET claimed_count=0 WHERE id=%s" % TPL)
cleanup()
left = db("SELECT COUNT(*) FROM user WHERE username LIKE 'rt6\\_%'")
left_c = db("SELECT COUNT(*) FROM user_coupon WHERE template_id=%s" % TPL)
check("清理完成", left == "0" and left_c == "0", "users=%s coupons=%s claimed_count=%s"
      % (left, left_c, db("SELECT claimed_count FROM coupon_template WHERE id=%s" % TPL)))

print("\n=== 汇总 ===")
print("PASS %d / FAIL %d" % (PASS, FAIL))
sys.exit(1 if FAIL else 0)
