# -*- coding: utf-8 -*-
"""cloud-service 短信通道后端真端到端：
1) 密码登录拿 JWT；2) BIND 场景发码（真实 OTP 短信经 cloud-service 下发）；
3) 用错误验证码确认 → 走真实上游验码，应被拒绝（证明验码链路真实可达）。
"""
import json
import os
import time
import urllib.request

os.environ.pop("HTTP_PROXY", None)
os.environ.pop("HTTPS_PROXY", None)
os.environ.pop("http_proxy", None)
os.environ.pop("https_proxy", None)
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
BASE = "http://127.0.0.1:8081"
PHONE = "13800000003"  # 演示消费者账号（user）的手机号


def call(method, path, body=None, token=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with opener.open(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read().decode("utf-8", "replace"))


# 1) 密码登录
st, resp = call("POST", "/api/auth/login", {"username": "user", "password": "123456", "role": "USER"})
print("登录:", st, json.dumps(resp, ensure_ascii=False)[:200])
token = (resp.get("data") or {}).get("token")
assert token, "登录失败，拿不到 JWT"

# 2) BIND 场景发码（真实通道：应 mock=false）
st, resp = call("POST", "/api/auth/sms/send", {"phone": PHONE, "scene": "BIND"}, token=token)
print("发码:", st, json.dumps(resp, ensure_ascii=False)[:300])
assert st == 200 and resp.get("code") == 200, "发码失败"
assert (resp.get("data") or {}).get("mock") is False, "未走真实短信通道"

# 3) 错误验证码确认（走真实上游验码）
st, resp = call("POST", "/api/auth/phone/bind", {"phone": PHONE, "code": "000000"}, token=token)
print("错误码确认:", st, json.dumps(resp, ensure_ascii=False)[:300])
msg = resp.get("message") or ""
assert "\u9a8c\u8bc1\u7801\u9519\u8bef" in msg, "未被识别为验证码错误：" + msg
print("\nE2E PASS：发码经 cloud-service 真实下发；错误码经真实上游验码被拒")
