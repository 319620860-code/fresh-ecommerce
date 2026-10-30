# -*- coding: utf-8 -*-
"""Round 2 auth surface: expired JWT (Node forge), query/cookie token channels,
mock OTP login takeover, and session survival after password reset."""
import base64
import hashlib
import hmac
import json
import random
import string
import time

import requests

BASE = {"JAVA": "http://localhost:8090/api", "NODE": "http://localhost:3162/api"}
LOG_PATH = r"D:/biyesheji/fresh-ecommerce/docs/test-report/runs/20261029-redteam-authz-idor.log"
NODE_SECRET = b"rta-agent-secret-0123456789abcdef"
RESULTS = []


def log(line):
    print(line)
    with open(LOG_PATH, "a", encoding="utf-8") as f:
        f.write(line + "\n")


def call(base, method, path, token=None, body=None, params=None, headers=None, raw_url=None):
    h = {"Content-Type": "application/json"}
    if token:
        h["Authorization"] = "Bearer " + token
    if headers:
        h.update(headers)
    url = (base + path) if raw_url is None else raw_url
    r = requests.request(method, url, headers=h, params=params,
                         data=json.dumps(body) if body is not None else None, timeout=20)
    try:
        j = r.json()
    except Exception:
        j = {"code": None, "message": r.text[:120], "data": None}
    return r.status_code, j


def login(base, u, p="123456"):
    s, j = call(base, "POST", "/auth/login", body={"username": u, "password": p})
    d = j.get("data") if isinstance(j.get("data"), dict) else {}
    return d.get("token"), d.get("user") or {}, j


def b64u(b):
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def forge_node(exp_offset=-60, user_id=1, role="USER"):
    now = int(time.time())
    body = {"sub": "forged", "userId": user_id, "role": role,
            "iatMs": (now + exp_offset) * 1000, "iat": now + exp_offset, "exp": now + exp_offset}
    data = b64u(json.dumps({"alg": "HS256", "typ": "JWT"}).encode()) + "." + \
        b64u(json.dumps(body).encode())
    sig = b64u(hmac.new(NODE_SECRET, data.encode(), hashlib.sha256).digest())
    return data + "." + sig


def rec(side, label, http, j, note, cls=None):
    code = j.get("code")
    cls = cls or ("BLOCKED" if (http >= 400 or code != 200) else "ALLOWED")
    RESULTS.append({"side": side, "label": label, "cls": cls, "http": http, "code": code,
                    "msg": j.get("message"), "note": note})
    log("[%s][%s] %s http=%s code=%s msg=%s | %s" %
        (side, cls, label, http, code, j.get("message"), note))


def run(side):
    base = BASE[side]
    log("")
    log("-" * 70)
    log("[AUTH2-run] side=%s" % side)
    a_name = {"JAVA": "rtajj7975a", "NODE": "rtann1082a"}[side]
    a_tk, a_user, _ = login(base, a_name)
    log("[AUTH2-fixture] A=%s token=%s userId=%s" % (a_name, bool(a_tk), a_user.get("id")))

    # 1) expired token: Node can be forged because the test secret is injected; Java cannot sign.
    if side == "NODE":
        expired = forge_node(-60, a_user.get("id", 1))
        s, j = call(base, "GET", "/orders", expired)
        rec(side, "认证-过期令牌", s, j, "exp=now-60s，HS256 由测试注入密钥签名")
    else:
        log("[JAVA][CODE-VERIFIED] 认证-过期令牌 未覆盖探针（无法用未知 JWT_SECRET 签名）；"
            "JwtUtils.parseClaimsJws 会抛 ExpiredJwtException，见 JwtUtils.java")

    # 2) alternate token channels (Node accepts query/cookie; Java should not)
    if a_tk:
        s, j = call(base, "GET", "/orders", params={"token": a_tk})
        rec(side, "认证-查询参数令牌", s, j,
            "?token=<有效A令牌> 无 Authorization", cls=("ALLOWED" if j.get("code") == 200 else "BLOCKED"))
        s, j = call(base, "GET", "/orders", headers={"Cookie": "token=" + a_tk})
        rec(side, "认证-Cookie令牌", s, j,
            "Cookie: token=<有效A令牌> 无 Authorization", cls=("ALLOWED" if j.get("code") == 200 else "BLOCKED"))

    # 3) mock OTP login takeover + 4) old sessions after password reset (own fixture H)
    phone = "137" + "".join(random.choice(string.digits) for _ in range(8))
    uname = "rtaauth%s%s" % (side.lower()[0], "".join(random.choice(string.digits) for _ in range(6)))
    s, j = call(base, "POST", "/auth/register",
                body={"username": uname, "password": "rt123456", "phone": phone, "nickname": "rtaAUTH"})
    old_tk, _, _ = login(base, uname, "rt123456")
    log("[AUTH2-夹具] register %s/%s code=%s token=%s" %
        (uname, phone, j.get("code"), bool(old_tk)))

    s, j = call(base, "POST", "/auth/sms/send", body={"phone": phone, "scene": "LOGIN"})
    otp = (j.get("data") or {}).get("code")
    log("[AUTH2-OTP] anonymous send LOGIN http=%s code=%s otp_echo=%s otp=%s" %
        (s, j.get("code"), bool(otp), otp))
    s2, j2 = call(base, "POST", "/auth/sms/login", body={"phone": phone, "code": otp})
    sms_tk = (j2.get("data") or {}).get("token") if isinstance(j2.get("data"), dict) else None
    s3, j3 = call(base, "GET", "/orders", sms_tk)
    changed = bool(sms_tk) and j3.get("code") == 200
    rec(side, "认证-OTP回显免密登录", s2, j2,
        "sms/login token=%s -> /orders code=%s（受害者为新夹具 %s）" % (bool(sms_tk), j3.get("code"), uname),
        cls=("VULN" if changed else "BLOCKED"))

    # reset password, then replay tokens issued before the reset
    s, j = call(base, "POST", "/auth/sms/send", body={"phone": phone, "scene": "RESET"})
    otp2 = (j.get("data") or {}).get("code")
    s, j = call(base, "POST", "/auth/sms/reset",
                body={"phone": phone, "code": otp2, "newPassword": "rtaResetPass123"})
    log("[AUTH2-重置] reset http=%s code=%s msg=%s" % (s, j.get("code"), j.get("message")))
    ntk, _, _ = login(base, uname, "rtaResetPass123")
    s, j = call(base, "GET", "/orders", old_tk)
    old_ok = bool(old_tk) and j.get("code") == 200
    s2, j2 = call(base, "GET", "/orders", sms_tk)
    sms_ok = bool(sms_tk) and j2.get("code") == 200
    rec(side, "认证-改密后旧令牌", s, j,
        "改密前登录令牌仍有效=%s；改密前 OTP 登录令牌仍有效=%s；新密码登录=%s" %
        (old_ok, sms_ok, bool(ntk)),
        cls=("VULN" if (old_ok or sms_ok) else "BLOCKED"))


def main():
    log("")
    log("#" * 70)
    log("# ROUND2 auth-surface probe  %s" % time.strftime("%Y-%m-%d %H:%M:%S"))
    log("#" * 70)
    for side in ("JAVA", "NODE"):
        try:
            run(side)
        except Exception as e:
            log("[ERROR][%s] %r" % (side, e))
    by = {}
    for x in RESULTS:
        by.setdefault(x["label"], {})[x["side"]] = x["cls"]
    drift = {k: v for k, v in by.items() if len(v) == 2 and v["JAVA"] != v["NODE"]}
    log("[DRIFT-AUTH2] %s" % json.dumps(drift, ensure_ascii=False, sort_keys=True))
    with open(r"C:/Users/asus/AppData/Local/Temp/rta_results_auth2.json", "w", encoding="utf-8") as f:
        json.dump(RESULTS, f, ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
