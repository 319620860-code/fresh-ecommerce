#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 论文四大深化方向 端到端回归脚本（stdlib only）。
覆盖：T150 预测因子融合 / T151 补货ABC+ROP / T152 冷链多温区+IoT / T153 地理围栏+骑手调度。
依赖环境变量：NORMAL_PID / COLD_PID / ADDR_ID / FAR_ADDR_ID（由外层 bash 从本地 MySQL 注入）。
"""
import urllib.request, urllib.error, urllib.parse, json, sys, os

BASE = os.environ.get("BASE_URL", "http://127.0.0.1:8081")
PW = "123456"

results = []

def req(method, path, body=None, token=None, params=None):
    url = BASE + path
    if params:
        url += "?" + urllib.parse.urlencode(params)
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
            b = {"raw": e.read().decode()}
        return e.code, b

def get_token(username):
    st, d = req("POST", "/api/auth/login", {"username": username, "password": PW})
    if st != 200:
        raise RuntimeError("login %s failed: %s %s" % (username, st, d))
    data = d.get("data") or {}
    tok = data.get("token") or d.get("token")
    if not tok:
        raise RuntimeError("no token in login resp: %s" % d)
    return tok

def check(name, cond, detail=""):
    results.append((name, cond, detail))
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", name, (" :: " + str(detail)) if detail else ""))

def main():
    user_tok = get_token("user")
    shop_tok = get_token("shop")
    admin_tok = get_token("admin")
    check("login 3 accounts (user/shop/admin)", bool(user_tok and shop_tok and admin_tok))

    # ---------- T150 预测因子融合 ----------
    st, d = req("GET", "/api/merchant/sales-forecast", token=shop_tok,
                params={"days": 7, "historyDays": 60})
    fc = (d.get("data") or {}) if st == 200 else {}
    af = fc.get("adjustFactors") or []
    an = fc.get("adjustNotes") or []
    check("T150 预测返回 adjustFactors", st == 200 and len(af) > 0, "len=%d sample=%s" % (len(af), af[:3]))
    check("T150 预测返回 adjustNotes", len(an) > 0, "sample=%s" % an[:3])
    check("T150 weatherEnabled 字段存在", fc.get("weatherEnabled") is not None,
          "weatherEnabled=%s" % fc.get("weatherEnabled"))

    # ---------- T151 补货 ABC + ROP ----------
    normal_pid = os.environ.get("NORMAL_PID")
    cold_pid = os.environ.get("COLD_PID")
    pid = normal_pid or cold_pid
    if pid:
        st, d = req("GET", "/api/stock-alerts/restock-advice", token=shop_tok,
                    params={"productId": pid})
        adv = (d.get("data") or {}) if st == 200 else {}
        check("T151 补货建议 abcLevel ∈ {A,B,C}", st == 200 and adv.get("abcLevel") in ("A", "B", "C"),
              "abc=%s" % adv.get("abcLevel"))
        check("T151 补货建议 safetyStock 非空", adv.get("safetyStock") is not None,
              "safetyStock=%s" % adv.get("safetyStock"))
        check("T151 补货建议 rop 非空", adv.get("rop") is not None, "rop=%s" % adv.get("rop"))
        check("T151 补货建议 leadTimeDays 非空", adv.get("leadTimeDays") is not None,
              "leadTimeDays=%s" % adv.get("leadTimeDays"))
    else:
        check("T151 补货建议 (需 productId)", False, "未注入 NORMAL_PID/COLD_PID")

    # ---------- T152 冷链多温区 + IoT ----------
    st, d = req("GET", "/api/cold-chain/zones", token=shop_tok)
    zones = (d.get("data") or []) if st == 200 else []
    zone_names = [z.get("zone") if isinstance(z, dict) else z for z in (zones or [])]
    check("T152 温区枚举返回", st == 200 and len(zones) > 0,
          "zones=%s" % zone_names[:6])
    if cold_pid:
        st, d = req("GET", "/api/cold-chain/temperature", token=shop_tok,
                    params={"productId": cold_pid})
        temps = (d.get("data") or []) if st == 200 else []
        check("T152 温度记录可追溯", st == 200 and len(temps) >= 0, "records=%d" % len(temps))
        st, d = req("POST", "/api/cold-chain/simulate-breach", token=shop_tok,
                    params={"productId": cold_pid})
        check("T152 注入超温成功", st == 200, "msg=%s" % (d.get("message") if isinstance(d, dict) else d))
        # 验证最新温度记录状态变为 WARN
        st, d = req("GET", "/api/cold-chain/temperature", token=shop_tok,
                    params={"productId": cold_pid})
        temps = (d.get("data") or []) if st == 200 else []
        has_warn = any((t.get("status") == "WARN") for t in temps)
        check("T152 超温后存在 WARN 记录", has_warn, "warn_count=%d" % sum(1 for t in temps if t.get("status") == "WARN"))
    else:
        check("T152 温度 (需 COLD_PID)", False, "未注入 COLD_PID")

    # ---------- T153 地理围栏 + 骑手调度 ----------
    addr_id = os.environ.get("ADDR_ID")
    far_addr_id = os.environ.get("FAR_ADDR_ID")
    if addr_id and normal_pid:
        # 数量 2：越过起送价（¥49），确保走到地理围栏/骑手调度逻辑
        st, d = req("POST", "/api/orders", token=user_tok,
                    body={"addressId": int(addr_id), "productId": int(normal_pid), "quantity": 2})
        ov = (d.get("data") or {}) if st == 200 else {}
        check("T153 围栏内下单成功", st == 200 and bool(ov.get("orderNo")), "orderNo=%s" % ov.get("orderNo"))
        check("T153 配送距离 deliveryDistanceKm 已算", ov.get("deliveryDistanceKm") is not None,
              "dist=%s km" % ov.get("deliveryDistanceKm"))
        check("T153 预计时长 etaMinutes 已算", ov.get("etaMinutes") is not None,
              "eta=%s min" % ov.get("etaMinutes"))
        check("T153 就近骑手 riderName 已派", bool(ov.get("riderName")),
              "rider=%s" % ov.get("riderName"))
    else:
        check("T153 围栏内下单 (需 ids)", False, "缺少 ADDR_ID/NORMAL_PID")

    if far_addr_id and normal_pid:
        # 用普通商品 + 数量 2 使金额越过北京区起送价(¥49)，确保先过金额门槛、再触发地理围栏拦截
        # 注意：本后端业务错误也返回 HTTP 200，错误信号在响应体的 code(500)+message 中
        st, d = req("POST", "/api/orders", token=user_tok,
                    body={"addressId": int(far_addr_id), "productId": int(normal_pid), "quantity": 2})
        code = d.get("code") if isinstance(d, dict) else None
        msg = str(d.get("message") if isinstance(d, dict) else d)
        blocked = (code != 200)
        geofence = ("地理围栏" in msg) or ("配送范围" in msg)
        check("T153 超距地址被地理围栏拦截", blocked and geofence, "code=%s msg=%s" % (code, msg[:90]))
    else:
        check("T153 围栏拦截 (需 FAR_ADDR_ID)", False, "缺少 FAR_ADDR_ID")

    passed = sum(1 for _, c, _ in results if c)
    total = len(results)
    print("\n=== SUMMARY: %d/%d passed ===" % (passed, total))
    sys.exit(0 if passed == total else 1)

if __name__ == "__main__":
    main()
