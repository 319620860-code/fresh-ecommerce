# -*- coding: utf-8 -*-
"""取消订单后的资源回滚探针：积分余额与优惠券可用数量是否恢复。

末行输出「结果：PASS n / FAIL m」，供 run_all.py 的 RE_PY_SUMMARY 解析；
任一回滚校验失败则以退出码 1 告终，避免被频控/退出码 0 掩盖。
"""
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request

# run_all.py 只通过环境变量 BASE 传目标后端，不传 --base；这里此前写死 :8081，
# 等于 --base 指向隔离实例时本探针仍在打主库后端。
BASE = os.environ.get('BASE', 'http://127.0.0.1:8081')
PHONE = '1' + '38' + '00000003'
ADDR = {
    'receiver': '回滚测试',
    'phone': PHONE,
    'province': '四川省',
    'city': '成都市',
    'district': '武侯区',
    'detail': '测试路 3 号',
    # 成都市属冷链配送覆盖区：演示目录里唯一库存充足的非预售商品（草莓）是冷链品，
    # 地址不声明 inColdZone 会被区域校验整段拦掉，两个候选全失败 → 回滚校验根本没跑。
    'inColdZone': 1,
    # 合成地址高德只解析到区县，坐标不可信；走「无法定位·人工豁免」
    'unlocatable': 1,
}


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, method=method)
    r.add_header('Content-Type', 'application/json')
    if token:
        r.add_header('Authorization', 'Bearer ' + token)
    try:
        with urllib.request.urlopen(r, timeout=20) as resp:
            return resp.status, json.loads(resp.read().decode() or '{}')
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode() or '{}')
        except Exception:
            return e.code, {}


def ok(r):
    return r[1].get('code') == 200


def mask(x):
    return re.sub(r'\d+', '#', str(x))


def place(tok, payload, wait_on_throttle=11):
    """下单；命中演示频控（10 秒窗口）时等待一个窗口后重试一次。

    L1 以默认 ORDER_THROTTLE_SECONDS=10 跑批（scenario_throttle 需要该窗口），
    本探针连续下单会被频控拦截而整段跳过回滚校验、却仍以 exit 0 告终（假 PASS）。
    这里对频控做一次退避重试，确保回滚断言真正执行。"""
    r = req('POST', '/api/orders', tok, payload)
    hit = str(r[1].get('message', ''))
    # 同一个频控闸门两种文案：无待支付单报「下单过于频繁」，有则报「你刚刚已提交成功…」（OrderServiceImpl.java:238/241）
    if not ok(r) and ('频繁' in hit or '刚刚已提交成功' in hit):
        time.sleep(wait_on_throttle)
        r = req('POST', '/api/orders', tok, payload)
    return r


def main():
    passes, fails = 0, 0
    name = 'qa_roll_%d' % (int(time.time() * 1000) % 100000000)
    reg = req('POST', '/api/auth/register', body={'username': name, 'password': 'qa123456', 'nickname': '回滚测试'})
    lg = req('POST', '/api/auth/login', body={'username': name, 'password': 'qa123456'})
    if not ok(lg):
        print('LOGIN FAIL ' + mask(lg[1].get('message')))
        return 1
    tok = lg[1]['data']['token']

    ar = req('POST', '/api/addresses', tok, ADDR)
    alist = req('GET', '/api/addresses', tok)[1]['data'] or []
    if not alist:
        print('ADDRESS FAIL ' + mask(ar[1].get('message')))
        return 1
    addr = alist[0]['id']

    prods = req('GET', '/api/products?page=1&size=20')[1]['data']['records']
    cand = [p for p in prods if p.get('stock', 0) >= 20]
    if not cand:
        print('PRODUCT NONE')
        return 1
    # 预售场次中的商品禁止普通下单（正确业务规则，OrderServiceImpl 显式拦截）。
    # 旧版直接取 cand[0]，一旦首个商品处于预售窗（场次对齐整点）就整段跳过回滚校验。
    # 这里按候选顺序回退，直到某个当前可下单的商品成功。
    pid, o, trial = None, None, None
    for p in cand[:5]:
        trial = place(tok, {'addressId': addr, 'productId': p['id'], 'quantity': 4})
        if ok(trial):
            pid, o = p['id'], trial
            break
    if o is None:
        print('CREATE FAIL ' + mask(trial[1].get('message') if trial else '无候选商品'))
        return 1
    pay = req('POST', '/api/payments/create', tok, {'orderId': o[1]['data']['id']})
    if ok(pay):
        req('POST', '/api/payments/%s/confirm' % pay[1]['data']['payNo'], tok)
    p0 = req('GET', '/api/member/info', tok)[1]['data']['points']
    print('PAID')

    o2 = place(tok, {'addressId': addr, 'productId': pid, 'quantity': 4, 'usePoints': True})
    if ok(o2):
        used = o2[1]['data'].get('pointsUsed') or 0
        req('POST', '/api/orders/%s/cancel' % o2[1]['data']['orderNo'], tok)
        p2 = req('GET', '/api/member/info', tok)[1]['data']['points']
        if used == 0 or p2 >= p0:
            passes += 1
            print('POINTS_ROLLBACK PASS')
        else:
            fails += 1
            print('POINTS_ROLLBACK FAIL p0=%s p2=%s used=%s' % (p0, p2, used))
    else:
        fails += 1
        print('POINTS ORDER FAIL ' + mask(o2[1].get('message')))

    cl = req('GET', '/api/coupons/claimable', tok)[1]['data'] or []
    tgt = [c for c in cl if float(c['threshold']) <= 120]
    if tgt:
        req('POST', '/api/coupons/claim', tok, {'templateId': tgt[0]['id']})
        mine = req('GET', '/api/coupons/my?status=UNUSED', tok)[1]['data'] or []
        if mine:
            o3 = place(tok, {'addressId': addr, 'productId': pid, 'quantity': 4,
                             'couponIds': [mine[0]['id']]})
            if ok(o3):
                n1 = len(req('GET', '/api/coupons/my?status=UNUSED', tok)[1]['data'] or [])
                req('POST', '/api/orders/%s/cancel' % o3[1]['data']['orderNo'], tok)
                n2 = len(req('GET', '/api/coupons/my?status=UNUSED', tok)[1]['data'] or [])
                if n2 > n1:
                    passes += 1
                    print('COUPON_ROLLBACK PASS')
                else:
                    fails += 1
                    print('COUPON_ROLLBACK FAIL n1=%s n2=%s' % (n1, n2))
            else:
                fails += 1
                print('COUPON ORDER FAIL ' + mask(o3[1].get('message')))
    print('结果：PASS %d / FAIL %d' % (passes, fails))
    return 1 if fails else 0


if __name__ == '__main__':
    sys.exit(main())
