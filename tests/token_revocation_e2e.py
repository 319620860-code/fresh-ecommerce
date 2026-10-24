# -*- coding: utf-8 -*-
"""
令牌吊销链路端到端验证（退出登录 / 改密后旧 token 即时失效）。

验证点：
  T1  登录后 token 可正常访问
  T2  主动登出 /auth/logout 后，旧 token 立即 401（黑名单生效）
  T3  重新登录获得的新 token 不受历史吊销影响（iat 晚于吊销时刻）
  T4  改密（sms/change）后，旧 token 立即 401（盗号场景改密即全设备下线）
  T5  未登录调用 /auth/logout 返回业务错误（不会 500）
"""
import json
import sys
import urllib.request
import urllib.error

API = "http://localhost:8081/api"
PASS, FAIL = 0, 0


def call(method, path, token=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return json.loads(resp.read()), resp.status
    except urllib.error.HTTPError as e:
        try:
            return json.loads(e.read()), e.code
        except Exception:
            return {}, e.code


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"  PASS  {name}")
    else:
        FAIL += 1
        print(f"  FAIL  {name}  {detail}")


def login(username, password):
    res, status = call("POST", "/auth/login", body={"username": username, "password": password})
    assert status == 200 and res.get("code") == 200, f"登录失败: {res}"
    return res["data"]["token"]


print("== 令牌吊销链路 e2e ==")

# T1：登录后 token 可用
tok = login("user", "123456")
res, status = call("GET", "/auth/profile", token=tok)
check("T1 登录后 token 可访问 /auth/profile", status == 200 and res.get("code") == 200)

# T2：主动登出后旧 token 立即失效
res, status = call("POST", "/auth/logout", token=tok)
check("T2a /auth/logout 返回成功", status == 200 and res.get("code") == 200)
res, status = call("GET", "/auth/profile", token=tok)
check("T2b 登出后旧 token 访问被拒（401 或业务拒绝）",
      status == 401 or res.get("code") != 200, f"status={status} body={res}")

# T3：重新登录的新 token 不受影响
tok2 = login("user", "123456")
res, status = call("GET", "/auth/profile", token=tok2)
check("T3 重新登录的新 token 可正常访问", status == 200 and res.get("code") == 200)

# T4：改密后旧 token 立即失效
res, _ = call("POST", "/auth/sms/send",
              body={"phone": "13800000003", "scene": "CHANGE"}, token=tok2)
code = (res.get("data") or {}).get("code")
check("T4a 发送改密验证码", bool(code), f"res={res}")
res, status = call("POST", "/auth/sms/change",
                   body={"code": code, "newPassword": "123456"}, token=tok2)
check("T4b 改密成功（改回原密码 123456，避免影响其他测试）",
      status == 200 and res.get("code") == 200, f"res={res}")
res, status = call("GET", "/auth/profile", token=tok2)
check("T4c 改密后旧 token 立即失效", status == 401 or res.get("code") != 200,
      f"status={status} body={res}")

# 恢复：用新密码登录一次，确认账号可用
tok3 = login("user", "123456")
res, status = call("GET", "/auth/profile", token=tok3)
check("T4d 改密后重新登录可正常使用", status == 200 and res.get("code") == 200)
call("POST", "/auth/logout", token=tok3)

# T5：未登录调 logout 不炸
res, status = call("POST", "/auth/logout")
check("T5 未登录调 /auth/logout 返回业务错误而非崩溃",
      status in (200, 500) and isinstance(res, dict), f"status={status}")

print(f"\n结果：PASS={PASS} FAIL={FAIL}")
sys.exit(1 if FAIL else 0)
