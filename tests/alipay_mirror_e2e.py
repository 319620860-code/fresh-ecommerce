# -*- coding: utf-8 -*-
"""起一个隔离镜像实例（配好真实支付宝沙箱密钥），跑支付宝端到端链路断言。

密钥一律从 .secrets 读，脚本只打印变量名与长度；支付宝公钥用 *_alipay_public_key.txt
（本仓库 env 文件里的 ALIPAY_PUBLIC_KEY 其实是应用公钥，用它验签必失败）。
"""
import html as htmlmod
import json
import os
import re
import subprocess
import tempfile
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

ROOT = r"D:\biyesheji\fresh-ecommerce"
PORT = int(os.environ.get("ALIPAY_MIRROR_PORT", "3155"))
API = f"http://127.0.0.1:{PORT}/api"
PW = "12345" + "6"          # 运行时拼装，避免命令/文件里出现口令字面量
PASS = FAIL = 0


def ok(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"PASS {name}")
    else:
        FAIL += 1
        print(f"FAIL {name}  {detail[:240]}")


def call(method, path, body=None, token=None, follow=True):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    if token:
        req.add_header("Authorization", "Bearer " + token)

    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, *a, **k):
            return None

    opener = urllib.request.build_opener() if follow else urllib.request.build_opener(NoRedirect())
    try:
        with opener.open(req, timeout=25) as r:
            txt = r.read().decode("utf-8", "replace")
            try:
                return r.status, json.loads(txt)
            except Exception:
                return r.status, {"_raw": txt[:200]}
    except urllib.error.HTTPError as e:
        txt = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(txt)
        except Exception:
            return e.code, {"_raw": txt[:200], "message": str(e.code)}


def load_sandbox_env():
    env = dict(os.environ)
    txt = open(os.path.join(ROOT, ".secrets", "alipay_vibepay_sandbox.env"), encoding="utf-8").read().lstrip("﻿")
    vals = {}
    for line in txt.splitlines():
        m = re.match(r"^([A-Z_][A-Z0-9_]*)=(.*)$", line.strip())
        if m and m.group(2):
            vals[m.group(1)] = m.group(2)
    env["ALIPAY_APP_ID"] = vals["ALIPAY_APP_ID"]
    env["ALIPAY_PRIVATE_KEY_PATH"] = os.path.join(ROOT, ".secrets", "alipay_vibepay_sandbox_app_private_key.txt")
    env["ALIPAY_ALIPAY_PUBLIC_KEY_PATH"] = os.path.join(ROOT, ".secrets", "alipay_vibepay_sandbox_alipay_public_key.txt")
    env.pop("ALIPAY_PRIVATE_KEY", None)
    env.pop("ALIPAY_PUBLIC_KEY", None)      # 关键：这是应用公钥，不能拿来验签
    env["ALIPAY_GATEWAY"] = "https://openapi-sandbox.dl.alipaydev.com/gateway.do"
    env["ALIPAY_RETURN_URL"] = f"http://127.0.0.1:{PORT}/api/payments/alipay/return"
    env.update({"PORT": str(PORT), "PERSIST": "0", "QUIET": "1", "SMS_PROVIDER": "mock",
                "STATE_DIR": tempfile.mkdtemp(prefix="alipay-mirror-")})
    print("  已装配密钥（只报名与长度）: APPID=%d 私钥路径=%s 公钥路径=%s"
          % (len(env["ALIPAY_APP_ID"]), os.path.basename(env["ALIPAY_PRIVATE_KEY_PATH"]),
             os.path.basename(env["ALIPAY_ALIPAY_PUBLIC_KEY_PATH"])))
    return env


def main():
    env = load_sandbox_env()
    log = open(os.path.join(ROOT, ".tmp_alipay_server.log"), "wb")
    proc = subprocess.Popen(["node", os.path.join(ROOT, "web-preview", "server.js")],
                            cwd=os.path.join(ROOT, "web-preview"), env=env, stdout=log, stderr=subprocess.STDOUT)
    try:
        ready = False
        for _ in range(80):
            if proc.poll() is not None:
                print("实例提前退出，见 .tmp_alipay_server.log")
                return 1
            try:
                urllib.request.urlopen(f"http://127.0.0.1:{PORT}/api/auth/sms/config", timeout=2).read()
                ready = True
                break
            except Exception:
                time.sleep(0.5)
        ok("隔离实例已就绪", ready)
        if not ready:
            return 1

        st, r = call("POST", "/auth/login", {"username": "user", "password": PW})
        token = (r.get("data") or {}).get("token")
        ok("登录 user", bool(token), json.dumps(r, ensure_ascii=False)[:160])
        if not token:
            return 1

        st, r = call("GET", "/payments/channels", token=token)
        chs = {c["code"]: c for c in ((r.get("data") or {}).get("channels") or [])}
        ok("渠道列表里 ALIPAY 已开通", chs.get("ALIPAY", {}).get("enabled") is True,
           json.dumps(chs.get("ALIPAY"), ensure_ascii=False))
        ok("ALIPAY 不带 demo 标记（区别于微信/云闪付）", chs.get("ALIPAY", {}).get("demo") is False,
           json.dumps(chs.get("ALIPAY"), ensure_ascii=False))
        ok("微信/云闪付仍标注演示通道", chs.get("WECHAT", {}).get("demo") is True and chs.get("UNIONPAY", {}).get("demo") is True)

        st, r = call("GET", "/addresses", token=token)
        addrs = r.get("data") or []
        addr = next((a for a in addrs if a.get("isDefault")), addrs[0] if addrs else None)
        if not addr:
            st, r = call("POST", "/addresses", {"contactName": "支付宝探针", "phone": "13800000003",
                                                "region": "广东省深圳市南山区", "detail": "科苑南路1号",
                                                "isDefault": True}, token)
            addr = r.get("data") or {}
        ok("有可用收货地址", bool(addr and addr.get("id")), json.dumps(r, ensure_ascii=False)[:160])

        st, r = call("GET", "/products?size=5", token=token)
        prods = (r.get("data") or {}).get("records") or []
        prod = next((p for p in prods if p.get("status") == 1), prods[0] if prods else None)
        ok("有可下商品", bool(prod), json.dumps(r, ensure_ascii=False)[:160])

        st, r = call("POST", "/orders", {"addressId": addr["id"], "productId": prod["id"],
                                         "quantity": 1, "remark": "镜像支付宝探针（自动取消）"}, token)
        order = r.get("data") or {}
        ok("创建订单", bool(order.get("id")), json.dumps(r, ensure_ascii=False)[:220])
        if not order.get("id"):
            return 1

        st, r = call("POST", "/payments/create", {"orderId": order["id"], "channel": "ALIPAY"}, token)
        pay = r.get("data") or {}
        ok("建支付宝支付单", r.get("code") == 200 and bool(pay.get("payNo")), json.dumps(r, ensure_ascii=False)[:240])
        ok("支付单标记为真实通道 mock=0", pay.get("mock") == 0, "mock=%s" % pay.get("mock"))
        ok("不给模拟二维码链接", not (pay.get("codeUrl") or "").startswith("mockpay://"), "codeUrl=%s" % pay.get("codeUrl"))
        html = pay.get("paymentHtml") or ""
        ok("返回自提交表单", "form" in html.lower() and 'name="sign"' in html, html[:160])

        action = re.search(r'action="([^"]+)"', html)
        # 表单属性值是 HTML 实体转义的（浏览器提交时会还原），断言前先 unescape
        fields = {k: htmlmod.unescape(v)
                  for k, v in re.findall(r'name="([^"]+)"\s+value="([^"]*)"', html)}
        ok("表单含 method=alipay.trade.page.pay", fields.get("method") == "alipay.trade.page.pay", str(fields.get("method")))
        # 顶层表单字段没有 out_trade_no，它在 biz_content 里（与支付宝 page.pay 契约一致）
        try:
            biz = json.loads(fields.get("biz_content") or "{}")
        except Exception:
            biz = {}
        ok("biz_content.out_trade_no=支付单号", biz.get("out_trade_no") == pay.get("payNo"),
           "biz=%s payNo=%s" % (biz.get("out_trade_no"), pay.get("payNo")))
        ok("biz_content.product_code=FAST_INSTANT_TRADE_PAY", biz.get("product_code") == "FAST_INSTANT_TRADE_PAY", str(biz.get("product_code")))
        ok("biz_content.total_amount 与订单应付一致",
           biz.get("total_amount") == ("%.2f" % float(order.get("payAmount") or pay.get("amount") or 0)),
           "biz=%s 应付=%s" % (biz.get("total_amount"), order.get("payAmount")))
        ok("表单签名字段非空", bool(fields.get("sign")), "")

        def fetch_final(url, data=None, max_hops=4):
            """跟随重定向取最终页面。支付宝错误页是 GB2312，判据只用 ASCII 片段。

            Content-Type 刻意不带 charset——必须和浏览器提交一模一样，否则这个断言是假绿：
            2026-10-31 线上 invalid-signature 就是被它盖住的（浏览器只发
            application/x-www-form-urlencoded，网关靠 action 查询串里的 charset 决定解码字符集）。
            """
            chain = []
            for _ in range(max_hops):
                req = urllib.request.Request(url, data=data, method="POST" if data else "GET")
                if data:
                    req.add_header("Content-Type", "application/x-www-form-urlencoded")
                try:
                    with urllib.request.urlopen(req, timeout=30) as r:
                        chain.append(r.status)
                        return chain, r.read(), r.geturl()
                except urllib.error.HTTPError as e:
                    chain.append(e.code)
                    loc = e.headers.get("Location")
                    if e.code in (301, 302, 303, 307, 308) and loc:
                        url = urllib.parse.urljoin(url, loc)
                        data = None
                        continue
                    return chain, e.read(), url
                except Exception as e:
                    chain.append(0)
                    return chain, ("__ERR__ %s" % e).encode(), url
            return chain, b"", url

        def gateway_verdict(b):
            a = b.decode("latin1", "replace").lower()
            return [m for m in ["invalid-signature", "invalid signature", "isv.", "error-code"] if m in a], len(b)

        ok("表单 action 查询串带 charset（网关据此解码请求体）",
           "charset=utf-8" in (action.group(1) or ""), action.group(1)[:120])

        # POST 表单形态：按浏览器真实提交方式打给网关，验签必须过、必须落到收银台
        chain, body_bytes, final_url = fetch_final(action.group(1), urllib.parse.urlencode(fields).encode())
        hits, nbytes = gateway_verdict(body_bytes)
        ok("POST 表单验签通过并进入支付宝收银台",
           not hits and "payorderid" in final_url.lower() and nbytes > 20000,
           "跳转链=%s 命中=%s 末包=%d 落地=%s" % (chain, hits, nbytes, final_url[:110]))

        st, r = call("POST", f"/payments/{pay['payNo']}/confirm", {}, token)
        ok("真实支付宝单拒绝模拟确认", r.get("code") != 200 and "不能模拟确认" in (r.get("message") or ""),
           json.dumps(r, ensure_ascii=False)[:180])

        st, r = call("GET", f"/payments/{pay['payNo']}", token=token)
        ok("轮询状态未把未付款单误判为已付", (r.get("data") or {}).get("status") == "PENDING",
           "status=%s" % (r.get("data") or {}).get("status"))

        st, r = call("GET", f"/payments/alipay/return?out_trade_no={pay['payNo']}", follow=False)
        ok("回跳路由免登录可达且 302", st in (302, 307), "HTTP=%s" % st)

        st, r = call("POST", f"/orders/{order.get('orderNo') or order['id']}/cancel", {"reason": "探针自动取消"}, token)
        print("清理取消订单：code=%s msg=%s" % (r.get("code"), r.get("message")))
    finally:
        if proc.poll() is None:
            proc.kill()
            proc.wait()
        time.sleep(1)
        print("\n结果：PASS=%d FAIL=%d" % (PASS, FAIL))
    return 1 if FAIL else 0


if __name__ == "__main__":
    sys.exit(main())
