#!/usr/bin/env python3
# 定向探针：检验镜像(3164)优惠券抵扣行为，判定 P9 "未抵扣" 是 artifact 还是真 bug，并为 scope 对齐提供基线。
import json, urllib.request, urllib.error, time, random, string

BASE = "http://127.0.0.1:3164"
PROD = 7          # 散养土鸡蛋 35.80/件
QTY = 3           # 35.80*3 = 107.40 -> 满99减15 应抵 15 -> 92.40
MER_LAT, MER_LNG = 30.5789, 103.9476

def req(method, path, token=None, body=None):
    url = BASE + path
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(url, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token: r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=10) as resp:
            raw = resp.read().decode("utf-8", "replace")
            return resp.status, json.loads(raw)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try: return e.code, json.loads(raw)
        except: return e.code, {"raw": raw}

def ok(r):
    return r[1].get("code") == 200 and r[1].get("data") is not None

suffix = "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
user = f"rtc_probe_{suffix}"
print(f"[setup] user={user}")
# 注册
s, d = req("POST", "/api/auth/register", body={"username": user, "password": "123456", "nickName": user, "phone": f"138{random.randint(10000000,99999999)}"})
print("[register]", s, ok((s,d)))
# 注册只回 userId，需再 login 拿 token
s, d = req("POST", "/api/auth/login", body={"username": user, "password": "123456"})
print("[login]", s, ok((s,d)))
tk = d["data"]["token"]
# 地址
s, d = req("POST", "/api/addresses", token=tk, body={
    "receiver": "测", "phone": "13800000000", "province": "四川省", "city": "成都市",
    "district": "武侯区", "detail": "科华北路66号", "latitude": MER_LAT, "longitude": MER_LNG, "inColdZone": 1})
print("[addr]", s, ok((s,d)))
aid = d["data"]
# 领券前：查可用券模板，找 FULL99_15
s, d = req("GET", "/api/coupons/claimable", token=tk)
tid = None
for t in (d.get("data") or []):
    if t.get("templateCode") == "FULL99_15":
        tid = t["id"]; break
print(f"[claimable] FULL99_15 templateId={tid}")
assert tid, "FULL99_15 模板未找到"
s, d = req("POST", "/api/coupons/claim", token=tk, body={"templateId": tid})
print("[claim]", s, ok((s,d)))
# 取我领到的券 id
s, d = req("GET", "/api/coupons/my", token=tk)
cid = None
for c in (d.get("data") or []):
    if c.get("templateId") == tid and c.get("status") == "UNUSED":
        cid = c["id"]; break
print(f"[my-coupons] claimed userCouponId={cid}")
# 下单（带券）
s, d = req("POST", "/api/orders", token=tk, body={
    "productId": PROD, "quantity": QTY, "addressId": aid, "couponId": cid,
    "deliveryDate": "2026-10-30", "deliverySlot": "09:00-12:00"})
print("[order]", s, ok((s,d)))
if ok((s,d)):
    o = d["data"]
    print(f"[order] payAmount={o.get('payAmount')} couponDiscount={o.get('couponDiscount')} couponId={o.get('couponId')} status={o.get('status')}")
# 下单后券状态
s, d = req("GET", "/api/coupons/my", token=tk)
for c in (d.get("data") or []):
    if c.get("id") == cid:
        print(f"[after-order] coupon id={cid} status={c.get('status')} orderNo={c.get('orderNo')}")
# 试算接口对照
s, d = req("POST", "/api/orders/preview" , token=tk, body={"lines":[{"productId":PROD,"quantity":QTY}], "couponId": cid, "usePoints": False}) if False else (0,{})
print("[done]")
