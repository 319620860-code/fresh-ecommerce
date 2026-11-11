#!/usr/bin/env python3
"""限流 × 业务频控 叠加验证 + 多实例口径探针：
R1 枚举限流命中后，业务频控窗口不被误占（领券 800ms / 失败不占窗）
R2 两类限流互不串扰（scan 打满不影响 compare 配额、不影响领券）
R3 多实例口径：进程内计数不共享 → 两个镜像实例各自 60 次/分钟
注意：会打满限流配额，放在套件最后运行；R3 需要先启动 :3198 第二实例。

运行：BASE=http://127.0.0.1:3197 python tests/redteam_rate_limit_interaction.py
"""
import json
import os
import sys
import time
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081").rstrip("/")
BASE2 = os.environ.get("BASE2", "http://127.0.0.1:3198").rstrip("/")
API = BASE + "/api"
EVIDENCE = []


def call_at(base, method, path, body=None, token=None):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request(base + "/api" + path, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"code": e.code, "message": raw[:120]}
    except urllib.error.URLError as e:
        return 0, {"code": 0, "message": str(e.reason)[:80]}


def call(method, path, body=None, token=None):
    return call_at(BASE, method, path, body, token)


def login(username="user", password="123456"):
    st, d = call("POST", "/auth/login", {"username": username, "password": password})
    return (d.get("data") or {}).get("token")


def ev(tag, text):
    print(f"[EVIDENCE] {tag}: {text}")
    EVIDENCE.append(f"{tag}: {text}")


def main():
    print(f"== target {BASE}")
    # 可重复执行：领券用全新账号，避免历史已领；限流窗口若已被打满则等待恢复
    uname = f"rl{int(time.time()*1000)%100000000}"
    call("POST", "/auth/register", {"username": uname, "password": "test123456"})
    user = login(uname, "test123456")
    if not user:
        print("login failed")
        return

    # ---------- R1：打满枚举限流后，业务频控行为是否正常 ----------
    recovered = False
    for _ in range(35):
        st, d = call("GET", "/products/scan?code=69000000039")
        if st == 200:
            recovered = True
            break
        time.sleep(2)
    if not recovered:
        ev("R1", "60s 内无法等到配额窗口恢复，跳过 R1")
    else:
        st, cl = call("GET", "/coupons/claimable", None, user)
        pool = [c for c in (cl.get("data") or [])
                if not c.get("levelLocked") and int(c.get("perLimit") or 1) == 1]
        if len(pool) < 3:
            ev("R1", f"每人限领 1 张的可领券不足 3 张（{len(pool)}），跳过 R1")
        else:
            c1, c2, c3 = pool[0], pool[1], pool[2]
            hits = 0
            limited = 0
            for i in range(64):
                st, d = call("GET", "/products/scan?code=69000000039")
                if st == 429:
                    limited += 1
                else:
                    hits += 1
            ev("R1", f"扫码 65 次（含探测 1 次）：正常 {hits + 1}、429 {limited}（限流器已触发）")

            st, d1 = call("POST", "/coupons/claim", {"templateId": c1["id"]}, user)
            ev("R1", f"限流命中后首次领券：{d1.get('code')}/{d1.get('message')}（应成功）")
            st, d2 = call("POST", "/coupons/claim", {"templateId": c2["id"]}, user)
            ev("R1", f"800ms 内第二次领券：{d2.get('code')}/{d2.get('message')}（应为「操作过于频繁」）")
            time.sleep(0.9)
            st, d3 = call("POST", "/coupons/claim", {"templateId": c2["id"]}, user)
            ev("R1", f"等待 0.9s 后领券二：{d3.get('code')}/{d3.get('message')}（应成功）")
            time.sleep(0.9)
            st, dfail = call("POST", "/coupons/claim", {"templateId": c2["id"]}, user)
            ev("R1", f"再领已领券（失败）：{dfail.get('code')}/{dfail.get('message')}")
            st, dimm = call("POST", "/coupons/claim", {"templateId": c3["id"]}, user)
            ev("R1", f"失败后立即领第三张：{dimm.get('code')}/{dimm.get('message')}"
                     "（失败不占窗口则应成功）")

    # ---------- R2：两类限流互不串扰 ----------
    st, dcmp = call("GET", "/products/compare?ids=1,3")
    ev("R2", f"扫码配额打满后参数对比仍可用：{dcmp.get('code')}（独立 IP+路径计数）")

    # ---------- R3：多实例口径（进程内计数不共享） ----------
    st, up2 = call_at(BASE2, "GET", "/products?size=1")
    if up2.get("code") != 200:
        ev("R3", f"第二实例未启动（{BASE2}），跳过多实例验证")
    else:
        ok2 = 0
        lim2 = 0
        for i in range(65):
            st, d = call_at(BASE2, "GET", "/products/scan?code=69000000039")
            if st == 429:
                lim2 += 1
            else:
                ok2 += 1
        ev("R3", f"第一实例已 429，第二实例同 IP 首 65 次：正常 {ok2}、429 {lim2}"
                 "（进程内计数不共享 → 多实例部署有效额度≈N×60/分钟）")

    print("\n== EVIDENCE 汇总 ==")
    for e in EVIDENCE:
        print(e)


if __name__ == "__main__":
    main()
