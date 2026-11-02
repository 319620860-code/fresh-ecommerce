#!/usr/bin/env python3
"""鲜达生鲜 · 商家端「重新派单」端到端冒烟。

验证链
------
1. 造一笔 PAID 且未挂骑手的自有单（UPDATE 快照，测后恢复原值）；
2. POST /merchant/orders/{no}/redispatch → 200 + 骑手回写（调度引擎四硬门槛命中）；
3. 重复重派 → 拒绝「已挂上骑手」；
4. 渠道快照改为 PLATFORM 后重派 → 拒绝「平台运力单由平台派送」；
5. 状态改为 SHIPPED 后重派 → 拒绝「当前状态不支持」；
6. 恢复订单原始快照（rider_id / delivery_channel / 状态）。

运行
----
    python tests/redispatch_smoke.py
"""
import json
import os
import subprocess
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")

PASS = FAIL = 0


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=20) as x:
            return json.loads(x.read().decode("utf-8")), x.status
    except urllib.error.HTTPError as e:
        try:
            return json.loads(e.read().decode("utf-8", "ignore")), e.code
        except Exception:
            return {}, e.code


def db(sql):
    out = subprocess.run(MYSQL.split() + ["--default-character-set=utf8mb4", "-N", "-e", sql],
                         capture_output=True, timeout=20)
    return out.stdout.decode("utf-8", "ignore").strip()


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-44s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-44s %s" % (name, detail))


def login(username, password, role=None):
    body = {"username": username, "password": password}
    if role:
        body["role"] = role
    r, _ = req("POST", "/auth/login", body=body)
    return (r.get("data") or {}).get("token")


print("=" * 88)
print("【重新派单冒烟：造未挂骑手单 → 重派命中 → 重复/平台单/状态拒绝 → 恢复快照】")
merchant = login("shop", "123456", role="MERCHANT")
check("商家登录", bool(merchant))

# 1) 造数：取空闲骑手坐标，挑一笔地址离它最近且在服务半径内的近态订单（PAID/SHIPPED）
rider = db("SELECT id, latitude, longitude, IFNULL(service_radius_km,3) FROM rider "
           "WHERE status='IDLE' AND latitude IS NOT NULL ORDER BY id LIMIT 1;")
check("取空闲骑手", bool(rider), rider)
rows = db("SELECT o.order_no, o.rider_id, IFNULL(o.delivery_channel,'NULL'), o.status, "
          "a.id, a.latitude, a.longitude FROM `order` o JOIN address a ON a.id=o.address_id "
          "WHERE o.status IN ('PAID','SHIPPED') AND o.rider_id IS NOT NULL "
          "AND a.latitude IS NOT NULL ORDER BY o.id DESC LIMIT 20;").splitlines()
check("取近态订单候选", bool(rows), "%d 笔" % len(rows))
if not rider or not rows:
    raise SystemExit("无可造数数据")
rid, rlat, rlng, radius = rider.split("\t")
rid, radius = int(rid), float(radius)

def hav(lat1, lng1, lat2, lng2):
    from math import asin, cos, radians, sin, sqrt
    lat1, lng1, lat2, lng2 = map(radians, (float(lat1), float(lng1), float(lat2), float(lng2)))
    h = sin((lat2 - lat1) / 2) ** 2 + cos(lat1) * cos(lat2) * sin((lng2 - lng1) / 2) ** 2
    return 2 * 6371 * asin(sqrt(h))

best = min(rows, key=lambda r: hav(rlat, rlng, *r.split("\t")[5:7]))
order_no, orig_rider, orig_channel, orig_status, addr_id = best.split("\t")[:5]
orig_channel = None if orig_channel == "NULL" else orig_channel
# 演示库订单地址普遍超出骑手服务半径 → 造数时把地址临时挪到骑手旁（~1.1km），测后恢复
addr_orig = db("SELECT latitude, longitude FROM address WHERE id=%s;" % addr_id).split("\t")
fake_lat, fake_lng = float(rlat) + 0.01, float(rlng)
db("UPDATE address SET latitude=%s, longitude=%s WHERE id=%s;" % (fake_lat, fake_lng, addr_id))
db("UPDATE `order` SET rider_id=NULL, rider_name=NULL, delivery_channel='SELF', status='PAID' WHERE order_no='%s';" % order_no)
print("  · 造数 %s：地址临时挪至骑手 %s 旁（原 %s,%s），rider 置空（原 %s），渠道置 SELF，状态置 PAID（原 %s）"
      % (order_no, rid, addr_orig[0], addr_orig[1], orig_rider, orig_status))

try:
    # 2) 重派命中
    r, _ = req("POST", "/merchant/orders/%s/redispatch" % order_no, token=merchant)
    data = r.get("data") or {}
    check("重派成功 code=200", r.get("code") == 200, r.get("message") or "")
    check("骑手回写", bool(data.get("riderName")), "rider=%s" % data.get("riderName"))
    check("渠道保持 SELF", data.get("deliveryChannel") == "SELF", "channel=%s" % data.get("deliveryChannel"))
    new_rider = db("SELECT rider_id FROM `order` WHERE order_no='%s';" % order_no)
    check("库表骑手落位", bool(new_rider), "rider_id=%s" % new_rider)

    # 3) 重复重派 → 拒绝
    r, _ = req("POST", "/merchant/orders/%s/redispatch" % order_no, token=merchant)
    check("重复重派被拒", r.get("code") != 200, "msg=%s" % r.get("message"))
    check("拒绝话术=已挂上骑手", "已挂上骑手" in (r.get("message") or ""), "")

    # 4) 平台单重派 → 拒绝
    db("UPDATE `order` SET delivery_channel='PLATFORM' WHERE order_no='%s';" % order_no)
    r, _ = req("POST", "/merchant/orders/%s/redispatch" % order_no, token=merchant)
    check("平台运力单被拒", r.get("code") != 200, "msg=%s" % r.get("message"))
    check("拒绝话术=平台派送", "平台运力单" in (r.get("message") or ""), "")

    # 5) 已发货重派 → 拒绝（清掉骑手，让状态校验先于骑手校验暴露）
    db("UPDATE `order` SET delivery_channel='SELF', status='SHIPPED', rider_id=NULL, rider_name=NULL WHERE order_no='%s';" % order_no)
    r, _ = req("POST", "/merchant/orders/%s/redispatch" % order_no, token=merchant)
    check("已发货单被拒", r.get("code") != 200, "msg=%s" % r.get("message"))
finally:
    # 6) 恢复快照：地址坐标、骑手归属、渠道、状态
    db("UPDATE address SET latitude=%s, longitude=%s WHERE id=%s;" % (addr_orig[0], addr_orig[1], addr_id))
    if orig_channel is None:
        db("UPDATE `order` SET delivery_channel=NULL WHERE order_no='%s';" % order_no)
    else:
        db("UPDATE `order` SET delivery_channel='%s' WHERE order_no='%s';" % (orig_channel, order_no))
    db("UPDATE `order` SET rider_id=%s, status='%s' WHERE order_no='%s';" % (orig_rider, orig_status, order_no))
    after = db("SELECT rider_id, IFNULL(delivery_channel,'NULL'), status FROM `order` WHERE order_no='%s';" % order_no)
    addr_after = db("SELECT latitude, longitude FROM address WHERE id=%s;" % addr_id)
    check("订单快照已恢复", after.split("\t")[0] == str(orig_rider) and orig_status in after, after)
    check("地址坐标已恢复", addr_after.split("\t") == addr_orig, addr_after)

print("=" * 88)
print("结果：%d PASS / %d FAIL" % (PASS, FAIL))
raise SystemExit(1 if FAIL else 0)
