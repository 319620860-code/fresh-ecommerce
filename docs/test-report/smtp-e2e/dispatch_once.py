# -*- coding: utf-8 -*-
"""触发一次真实告警派发（内部端点），返回 eventKey 供后续断言。"""
import json
import time
import urllib.request

ts = int(time.time())
payload = {
    "eventKey": "e2e-email-%d" % ts,
    "eventType": "GENERIC",
    "targetUserId": 1,
    "title": "端到端邮件链路验证",
    "content": "这是一封由回归验证触发的真实告警邮件：若您在本收件端收到，说明 MinimalSmtpClient 经真实 SMTP 会话投递成功。",
    "link": "/admin/dashboard",
    "email": "qa-buyer@fresh.local",
}
req = urllib.request.Request(
    "http://127.0.0.1:8081/api/internal/alerts/dispatch",
    data=json.dumps(payload).encode("utf-8"),
    headers={"Content-Type": "application/json", "X-Alert-Token": "fresh-regression-alert-2026"},
    method="POST",
)
with urllib.request.urlopen(req, timeout=15) as r:
    print("HTTP", r.status)
    print(r.read().decode("utf-8"))
print("eventKey =", payload["eventKey"])
