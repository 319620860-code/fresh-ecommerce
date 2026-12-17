# -*- coding: utf-8 -*-
"""下单频控专项验证（需后端以默认配置启动，即 order.throttle.seconds=10）。

验证两点：
1. 连续两次正常下单，第二次被频控拦截（防脚本刷单生效）；
2. 下单「校验失败」不占用频控窗口（修复前 put 在创建之前，失败也会锁 10 秒）。
"""
import json
import os
import sys
import time
import urllib.error
import urllib.request

# 与其余套件一致读 BASE 环境变量：整链跑隔离后端（:8088）时，写死 :8081 会打到主库后端
BASE = os.environ.get('BASE', 'http://127.0.0.1:8081')
RESULTS = []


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


def check(name, cond, detail=''):
    RESULTS.append((name, bool(cond)))
    print('  {}  {:<36} {}'.format('PASS' if cond else 'FAIL', name, detail))


def main():
    name = 'qa_thr_%d' % (int(time.time()) % 100000000)
    req('POST', '/api/auth/register', body={'username': name, 'password': 'qa123456', 'nickname': '频控测试'})
    r = req('POST', '/api/auth/login', body={'username': name, 'password': 'qa123456'})
    if not ok(r):
        print('测试账号登录失败')
        return 1
    tok = r[1]['data']['token']
    req('POST', '/api/addresses', tok, {'receiver': '频控测试', 'phone': '1' + '38' + '00000003',
                                        'province': '四川省', 'city': '成都市', 'district': '武侯区',
                                        'detail': '测试路 2 号', 'inColdZone': 1, 'unlocatable': 1})
    addr = req('GET', '/api/addresses', tok)[1]['data'][0]['id']
    p = req('GET', '/api/products?page=1&size=20')[1]['data']['records']
    presales = req('GET', '/api/presales')[1].get('data') or []
    ongoing = {a.get('productId') for a in presales if a.get('activityStatus') == 'ONGOING'}
    # 单价下限取接口里的真实起送价，不再写死 50（同 scenario_business：临期折扣种子 seed_demo_data.sql §20
    # 会把「到期最近」那个商品打到 7 折、预售种子 §19 又占掉高价品，写死阈值会把有货又能下单的商品全误杀）。
    # 城市匹配与后端同口径（双向包含）：地址存「成都市」、区域存「成都」，写 == 一个都匹配不上。
    zones = req('GET', '/api/delivery-zones', tok)[1].get('data') or []
    amounts = [float(z.get('minOrderAmount') or 0) for z in zones
               if '成都' in (z.get('city') or '') or (z.get('city') or '') in '成都']
    min_amount = max(amounts or [49.0])
    orderable = [x for x in p if x.get('stock', 0) >= 10
                 and float(x.get('price') or 0) >= min_amount and x['id'] not in ongoing]
    # 不取接口首条：默认按销量排序，销量会被本套件自己的下单改掉。优先非冷链、再取单价高的。
    orderable.sort(key=lambda x: (x.get('coldChainRequired') or 0, -float(x['price'])))
    if not orderable:
        print('无可用商品（库存/单价不达标或均在预售中）：成都起送价 %.2f，候选 %s'
              % (min_amount, [(x['id'], x.get('price'), x.get('stock')) for x in p]))
        return 1
    pid = orderable[0]['id']

    # 1) 校验失败不应占用频控窗口
    bad = req('POST', '/api/orders', tok, {'addressId': 99999999, 'productId': pid, 'quantity': 1})
    good = req('POST', '/api/orders', tok, {'addressId': addr, 'productId': pid, 'quantity': 1})
    check('校验失败不占用频控窗口', (not ok(bad)) and ok(good),
          '失败提示=%s / 随后下单=%s' % (bad[1].get('message'), 'success' if ok(good) else good[1].get('message')))
    if ok(good):
        req('POST', '/api/orders/%s/cancel' % good[1]['data']['orderNo'], tok)

    # 2) 连续下单第二次被拦截
    second = req('POST', '/api/orders', tok, {'addressId': addr, 'productId': pid, 'quantity': 1})
    blocked = (not ok(second)) and '频繁' in str(second[1].get('message'))
    check('连续下单第二次被频控拦截', blocked, second[1].get('message'))
    if ok(second):
        req('POST', '/api/orders/%s/cancel' % second[1]['data']['orderNo'], tok)

    passed = sum(1 for _, c in RESULTS if c)
    print('\n结果：PASS=%d  FAIL=%d  总计=%d' % (passed, len(RESULTS) - passed, len(RESULTS)))
    return 0 if passed == len(RESULTS) else 2


if __name__ == '__main__':
    sys.exit(main())
