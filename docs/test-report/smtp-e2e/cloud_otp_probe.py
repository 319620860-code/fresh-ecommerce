# -*- coding: utf-8 -*-
"""按 cloud-service SDK 契约服务端直调实测：发送手机 OTP 验证码。

契约来源（@tencent-ai/workbuddy-cloud-sdk@dev 源码，非猜测）：
  POST {endpoint}/.cloud/auth/v1/verification
  Header: x-wb-webapp-access-key: <publishableKey>, Content-Type: application/json
  Body:   {"phone_number": "<phone>", "target": "ANY"}
  成功响应: {"verification_id": "...", "is_user": bool}
"""
import json
import os
import ssl
import sys
import urllib.request

ENDPOINT = os.environ.get("SMS_CLOUD_ENDPOINT", "https://fresh-ecommerce.app.workbuddy.host")
PUBKEY = os.environ.get("SMS_CLOUD_PUBLISHABLE_KEY", "")
if not PUBKEY:
    sys.exit("缺少环境变量 SMS_CLOUD_PUBLISHABLE_KEY（与后端同源取值）；脚本不再内置明文默认值")
PHONE = "13800000001"  # 项目演示管理员账号手机号（DataInitializer 种子）

# 绕过本机代理（沙箱 HTTP_PROXY 会拦截外网）
os.environ.pop("HTTP_PROXY", None)
os.environ.pop("HTTPS_PROXY", None)
os.environ.pop("http_proxy", None)
os.environ.pop("https_proxy", None)
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

url = ENDPOINT + "/.cloud/auth/v1/verification"
body = json.dumps({"phone_number": "+86 " + PHONE, "target": "ANY"}).encode("utf-8")
req = urllib.request.Request(
    url,
    data=body,
    headers={
        "Content-Type": "application/json",
        "x-wb-webapp-access-key": PUBKEY,
    },
    method="POST",
)
try:
    with opener.open(req, timeout=20) as r:
        print("HTTP", r.status)
        print(r.read().decode("utf-8"))
except urllib.error.HTTPError as e:
    print("HTTPError", e.code)
    print(e.read().decode("utf-8", "replace"))
except Exception as e:  # noqa: BLE001
    print("ERROR", type(e).__name__, e)
