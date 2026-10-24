# -*- coding: utf-8 -*-
"""解码并断言 SMTP 接收端收到的告警邮件内容。"""
import base64
import re

EML = "D:/biyesheji/fresh-ecommerce/docs/test-report/smtp-e2e/received/mail-001.eml"

raw = open(EML, encoding="utf-8").read()
m = re.search(r"Subject: =\?UTF-8\?B\?([A-Za-z0-9+/=]+)\?=", raw)
assert m, "未找到 RFC2047 编码的 Subject"
subject = base64.b64decode(m.group(1)).decode("utf-8")

body_part = raw.split("\n\n", 1)[1].strip()
body = base64.b64decode(body_part).decode("utf-8")

print("Subject 解码:", subject)
print("Body 解码:")
print(body)
print("--- 断言 ---")
checks = {
    "From 为 alerts@fresh.local": "From: \u9c9c\u8fbe\u751f\u9c9c <alerts@fresh.local>" in raw,
    "To 为 qa-buyer@fresh.local": "To: <qa-buyer@fresh.local>" in raw,
    "Subject 带品牌前缀+标题": subject == "\u3010\u9c9c\u8fbe\u751f\u9c9c\u3011\u7aef\u5230\u7aef\u90ae\u4ef6\u94fe\u8def\u9a8c\u8bc1",
    "Body 含正文": "MinimalSmtpClient" in body,
    "Body 含跳转链接": "/admin/dashboard" in body,
    "Body 含落款": "\u81ea\u52a8\u53d1\u9001" in body,
    "Content-Transfer-Encoding base64": "Content-Transfer-Encoding: base64" in raw,
}
ok = True
for k, v in checks.items():
    print(("PASS  " if v else "FAIL  ") + k)
    ok = ok and v
print("---")
print("ALL PASS" if ok else "HAS FAILURES")
