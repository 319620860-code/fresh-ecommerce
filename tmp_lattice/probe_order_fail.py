# -*- coding: utf-8 -*-
import json, subprocess
BASE = 'http://127.0.0.1:4599'

def curl(m, p, t=None, d=None):
    cmd = ['curl', '-s', '--noproxy', '*', '-X', m, BASE + p]
    if t: cmd += ['-H', 'Authorization: Bearer ' + t]
    if d is not None:
        cmd += ['-H', 'Content-Type: application/json', '-d', json.dumps(d)]
    out = subprocess.run(cmd, capture_output=True, text=True, encoding='utf-8', errors='replace').stdout
    try:
        return json.loads(out)
    except Exception:
        return {'raw': out[:200]}

def login(u, p='123456'):
    return curl('POST', '/api/auth/login', d={'username': u, 'password': p})['data']['token']

U = login('13800000003')
M2 = login('shop2')
j = curl('GET', '/api/merchant/products', M2)
recs = j['data']['records']
p0 = recs[0]
print('product:', p0['id'], p0['name'], 'status=', p0.get('status'), 'stock=', p0.get('stock'), 'merchantId=', p0.get('merchantId'), 'channel=', p0.get('fulfillmentMode'))
addr = curl('GET', '/api/addresses', U)['data'][0]['id']
j = curl('POST', '/api/orders', U, {'productId': p0['id'], 'quantity': 1, 'addressId': addr})
print('order create:', json.dumps(j, ensure_ascii=False)[:300])
