# -*- coding: utf-8 -*-
"""真实后端(8081) 闭环验证: 手机号登录 + 平台单守卫"""
import json, subprocess
BASE = 'http://127.0.0.1:8081'

def curl(m, p, t=None, d=None):
    cmd = ['curl', '-s', '--noproxy', '*', '-X', m, BASE + p]
    if t: cmd += ['-H', 'Authorization: Bearer ' + t]
    if d is not None:
        cmd += ['-H', 'Content-Type: application/json', '-d', json.dumps(d)]
    out = subprocess.run(cmd, capture_output=True, text=True, encoding='utf-8', errors='replace').stdout
    try:
        return json.loads(out)
    except Exception:
        return {'raw': out[:150]}

ok = True
def step(name, cond, detail=''):
    global ok
    print('  [%s] %s %s' % ('PASS' if cond else 'FAIL', name, detail))
    if not cond: ok = False

# 1) 手机号登录（此前 NPE 500）
j = curl('POST', '/api/auth/login', d={'username': '13800000003', 'password': '123456'})
step('手机号登录', j.get('code') == 200 and (j.get('data') or {}).get('token'), str(j)[:90])
U = (j.get('data') or {}).get('token')
# 用户名登录不受影响
j = curl('POST', '/api/auth/login', d={'username': 'user', 'password': '123456'})
step('用户名登录', j.get('code') == 200, (j.get('message') or '')[:40])
j = curl('POST', '/api/auth/login', d={'username': 'shop', 'password': '123456'})
M = j['data']['token']
step('商家登录', j.get('code') == 200)

# 2) 平台单守卫
addr = curl('GET', '/api/addresses', U)['data'][0]['id']
j = curl('GET', '/api/merchant/products', M)
recs = j['data']['records'] if isinstance(j['data'], dict) else j['data']
cands = sorted([x for x in recs if x.get('status') == 1 and (x.get('stock') or 0) > 5],
               key=lambda x: x.get('price') or 0, reverse=True)
j = None
for p in cands:
    j = curl('POST', '/api/orders', U, {'productId': p['id'], 'quantity': 1, 'addressId': addr})
    if j.get('code') == 200:
        break
    print('    skip:', (j.get('message') or '')[:50])
if not j or j.get('code') != 200:
    step('平台单创建', False, (j.get('message') or '')[:70]); print('==== 中断 ===='); exit(1)
ono, oid = j['data']['orderNo'], j['data']['id']
step('平台单创建', j['data'].get('deliveryChannel') == 'PLATFORM', 'orderNo=%s' % ono)
pn = curl('POST', '/api/payments/create', U, {'orderId': oid, 'channel': 'WECHAT'})['data']['payNo']
curl('POST', '/api/payments/%s/confirm' % pn, U)
j = curl('POST', '/api/orders/%s/ship' % ono, M)
step('平台单 ship 被拒', j.get('code') != 200, (j.get('message') or '')[:45])
j = curl('POST', '/api/orders/%s/simulate-delivery' % ono, M)
step('平台单 simulate 被拒', j.get('code') != 200, (j.get('message') or '')[:45])
o = curl('GET', '/api/orders/%s' % ono, U)['data']
step('状态仍 PAID 未被抢跑', o.get('status') == 'PAID', o.get('status'))

# 3) 错误口令仍返回业务错误而非 500
j = curl('POST', '/api/auth/login', d={'username': 'user', 'password': 'wrongpass'})
step('错误口令→业务错误', j.get('code') == 500 and '用户名或密码' in (j.get('message') or '') or j.get('code') in (400, 401), str(j)[:80])

print()
print('==== 真实后端闭环验证: %s ====' % ('全部通过' if ok else '存在失败'))
exit(0 if ok else 1)
