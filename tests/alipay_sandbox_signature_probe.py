#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
支付宝沙箱「签名真被网关接受」探针（不付款）。

为什么需要：/api/payments/channels 的 enabled=true 只证明 APPID/私钥/公钥三件配齐，
不证明签名验得过。这里真的把 page-pay 表单提交到沙箱网关，看网关回的是收银台
还是签名/APPID 类错误，并把结果分类打印；随后取消测试单，不留演示残留。

运行：BASE=http://localhost:8087 python tests/alipay_sandbox_signature_probe.py
"""
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8087").rstrip("/")
API = BASE + "/api"
PASS = FAIL = 0
NOTES = []


def ok(name, cond, detail=''):
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f'PASS {name}')
    else:
        FAIL += 1
        print(f'FAIL {name}  {detail[:220]}')


def call(method, path, body=None, token=None, raw=False):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(API + path, data=data, method=method)
    req.add_header('Content-Type', 'application/json; charset=utf-8')
    if token:
        req.add_header('Authorization', 'Bearer ' + token)
    try:
        with urllib.request.urlopen(req, timeout=25) as r:
            txt = r.read().decode('utf-8', 'replace')
            return (r.status, txt) if raw else (r.status, json.loads(txt))
    except urllib.error.HTTPError as e:
        txt = e.read().decode('utf-8', 'replace')
        try:
            return e.code, json.loads(txt)
        except Exception:
            return e.code, {'message': txt[:200]}


def main():
    st, r = call('POST', '/auth/login', {'username': 'user', 'password': '123456'})
    token = (r.get('data') or {}).get('token')
    ok('登录 user', bool(token), json.dumps(r, ensure_ascii=False)[:160])
    if not token:
        return 1

    st, r = call('GET', '/addresses', None, token)
    addrs = r.get('data') or []
    addr = next((a for a in addrs if a.get('isDefault')), addrs[0] if addrs else None)
    ok('有可用收货地址', bool(addr), json.dumps(r, ensure_ascii=False)[:160])

    st, r = call('GET', '/products?size=5', None, token)
    prods = (r.get('data') or {}).get('records') or []
    prod = prods[0] if prods else None
    ok('有可下商品', bool(prod), json.dumps(r, ensure_ascii=False)[:160])

    st, r = call('POST', '/orders', {
        'addressId': addr['id'], 'productId': prod['id'], 'quantity': 1,
        'remark': '支付宝签名探针（自动取消）'
    }, token)
    order = r.get('data') or {}
    ok('创建订单', bool(order.get('id')), json.dumps(r, ensure_ascii=False)[:200])
    if not order.get('id'):
        return 1

    st, r = call('POST', '/payments/create', {'orderId': order['id'], 'channel': 'ALIPAY'}, token)
    pay = r.get('data') or {}
    ok('建支付宝支付单', r.get('code') == 200 and bool(pay.get('payNo')), json.dumps(r, ensure_ascii=False)[:220])
    html = pay.get('paymentHtml') or ''
    ok('返回自提交表单', 'form' in html.lower() and 'sign' in html, html[:180])

    # 把表单里的字段抽出来，真的 POST 给沙箱网关，看网关怎么说
    action = re.search(r'action="([^"]+)"', html)
    fields = dict(re.findall(r'name="([^"]+)"\s+value="([^"]*)"', html))
    if not action or not fields:
        alt = re.search(r"action=['\"]([^'\"]+)['\"]", html)
        fields = dict(re.findall(r"['\"]?([a-z_]+)['\"]?\s*=\s*['\"]([^'\"]*)['\"]", html))
        action = alt
    ok('能解析出网关地址与字段', bool(action and fields), f'action={bool(action)} fields={len(fields)}')

    gateway_ok = gateway_err = False
    body_text = ''
    if action and fields:
        data = urllib.parse.urlencode(fields).encode()
        try:
            with urllib.request.urlopen(urllib.request.Request(action.group(1), data=data, method='POST'), timeout=25) as resp:
                body_text = resp.read().decode('utf-8', 'replace')
        except urllib.error.HTTPError as e:
            body_text = e.read().decode('utf-8', 'replace')
        except Exception as e:
            body_text = f'__ERR__ {e}'

    low = body_text.lower()
    err_marks = ['invalid signature', 'isv.invalid-signature-type', 'error-code', '验签', '无效', 'illegal']
    has_cashier = ('收银' in body_text) or ('alipay' in low and 'qrcode' in low) or ('login' in low and 'alipay' in low)
    NOTES.append({'gateway_bytes': len(body_text), 'head': body_text[:300].replace('\n', ' ')})
    ok('网关未报签名/APPID 错误', bool(body_text) and not any(m in low for m in err_marks), body_text[:200])
    ok('网关返回支付宝页面（收银台/登录态）', has_cashier, body_text[:200])

    # 清理：取消探针订单（未支付，走关单）
    st, r = call('POST', f"/orders/{order.get('orderNo') or order.get('id')}/cancel", {'reason': '签名探针自动取消'}, token)
    print(f'清理取消订单：code={r.get("code")} msg={r.get("message")}')

    print('\n---- 探针记录 ----')
    print(json.dumps(NOTES, ensure_ascii=False)[:700])
    print(f'\n结果：PASS={PASS} FAIL={FAIL}')
    return 1 if FAIL else 0


if __name__ == '__main__':
    sys.exit(main())
