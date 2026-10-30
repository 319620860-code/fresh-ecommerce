#!/usr/bin/env python3
"""真实短信通道 e2e（cloud-service OTP，配合 tests/cloud_otp_stub.js 使用，不发真实短信）。

覆盖：
- /auth/sms/config 公开可读且不泄露凭证
- 真实模式 LOGIN 必须图形码；无图形码被拒
- 图形码正确 → 云端发码成功（mock=false，响应不含验证码）
- 同号 30 秒频控
- 错码被拒 / 正确码登录成功（未注册手机号自动注册）
运行：
    node tests/cloud_otp_stub.js &
    PORT=3196 PERSIST=0 SMS_PROVIDER=cloud SMS_CLOUD_ENDPOINT=http://127.0.0.1:9099 node web-preview/server.js &
    BASE=http://127.0.0.1:3196 python tests/p12_sms_cloud_e2e.py
"""
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("BASE", "http://127.0.0.1:3196").rstrip("/")
API = BASE + "/api"
PHONE = os.environ.get("SMS_TEST_PHONE", "13900007231")
PASS = FAIL = 0
FAILURES = []


def call(method, path, body=None, token=None):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.status, json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"code": e.code, "message": raw[:160]}


def ok(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"PASS {name}")
    else:
        FAIL += 1
        FAILURES.append(name)
        print(f"FAIL {name} — {detail}")


def captcha():
    _, d = call("GET", "/auth/captcha")
    data = d.get("data") or {}
    uri = data.get("image") or ""
    svg = urllib.parse.unquote(uri.split(",", 1)[-1])
    chars = re.findall(r">([A-Z0-9])</text>", svg)
    return data.get("key"), "".join(chars)


def send(scene, with_captcha=True):
    key, code = captcha() if with_captcha else (None, None)
    body = {"phone": PHONE, "scene": scene}
    if with_captcha:
        body["captchaKey"] = key
        body["captchaCode"] = code
    return call("POST", "/auth/sms/send", body)


def main():
    print(f"== target {BASE} phone={PHONE[:3]}****{PHONE[-4:]}")
    st, d = call("GET", "/auth/sms/config")
    data = d.get("data") or {}
    ok("短信配置匿名可读", d.get("code") == 200, str(d)[:100])
    ok("配置声明真实通道", data.get("provider") == "cloud" and data.get("mock") is False,
       str(data))
    ok("真实模式要求图形码", data.get("captchaRequired") is True, str(data))
    ok("配置不含任何凭证字段", "key" not in data and "secret" not in json.dumps(data).lower(), str(data)[:120])

    st, d = send("LOGIN", with_captcha=False)
    ok("真实模式无图形码发码被拒", d.get("code") != 200 and "图形验证码" in (d.get("message") or ""),
       str(d)[:120])

    st, d = send("LOGIN", with_captcha=True)
    data = d.get("data") or {}
    ok("图形码正确时云端发码成功", d.get("code") == 200, str(d)[:140])
    ok("真实通道不回显验证码", "code" not in data or data.get("code") in (None, ""), str(data)[:120])
    ok("响应标识 mock=false", data.get("mock") is False, str(data)[:120])

    st, d = send("LOGIN", with_captcha=True)
    ok("同号 30 秒内再次发送被频控", d.get("code") != 200 and "频繁" in (d.get("message") or ""),
       str(d)[:140])

    st, d = call("POST", "/auth/sms/login", {"phone": PHONE, "code": "000000"})
    ok("错误验证码登录被拒", d.get("code") != 200, str(d)[:120])

    st, d = call("POST", "/auth/sms/login", {"phone": PHONE, "code": "123456"})
    data = d.get("data") or {}
    ok("正确验证码登录成功（自动注册）", d.get("code") == 200 and bool(data.get("token")), str(d)[:140])
    ok("自动注册标记/生成的用户名", data.get("registered") is True
       and str(data.get("generatedUsername", "")).startswith("sms_"), str(data)[:140])

    st, d = call("POST", "/auth/sms/login", {"phone": PHONE, "code": "123456"})
    ok("验证码一次性消费（不可重复使用）", d.get("code") != 200, str(d)[:120])


if __name__ == "__main__":
    main()
    print(f"\nSUMMARY: {PASS} PASS / {FAIL} FAIL")
    if FAILURES:
        print("failed:", ", ".join(FAILURES))
    sys.exit(1 if FAIL else 0)
