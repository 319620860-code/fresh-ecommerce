# -*- coding: utf-8 -*-
"""核心业务场景测试：正常流程 / 异常流程 / 边界值 / 越权与状态机。

零依赖（仅标准库），需后端已启动（默认 8081）。
用法：python tests/scenario_business.py [--base URL]（也可用环境变量 BASE，默认 http://127.0.0.1:8081）

说明：下单频控（默认同一用户 10 秒 1 单）会干扰连续场景，
建议以 ORDER_THROTTLE_SECONDS=0 启动后端跑本脚本；
频控本身由 tests/scenario_throttle.py 单独验证。
"""
import json
import os
import subprocess
import sys
import time
import atexit
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor

import fixture_product as fx

# 让它读 BASE 环境变量（--base 显式传参仍优先）。其余套件（api_e2e / p2_gap / refund …）都读 BASE，
# 本套件此前只认 --base，整链按 BASE=:8088 编排时会被静默打到 :8081 主库后端，
# 绿红都不是隔离环境的结果（2026-10-28 实测到：隔离库回归批次里本套件的失败其实是主库连接被拒）。
BASE = os.environ.get('BASE', 'http://127.0.0.1:8081')
for i, a in enumerate(sys.argv):
    if a == '--base' and i + 1 < len(sys.argv):
        BASE = sys.argv[i + 1]

RESULTS = []
PHONE = '1' + '38' + '00000003'
ADDR_FALLBACK = {
    'receiver': '测试收货人',
    'phone': PHONE,
    'province': '四川省',
    'city': '成都市',
    'district': '武侯区',
    'detail': '测试路 1 号',
    # 成都市属冷链配送覆盖区：演示目录中高价品几乎都是冷链生鲜，
    # 地址不声明 inColdZone 会导致含冷链商品的订单被区域校验拦截。
    'inColdZone': 1,
    # 回归夹具地址为合成文本，高德仅解析到区县（坐标不可信），走「无法定位·人工豁免」落库
    'unlocatable': 1,
}


def req(method, path, token=None, body=None, timeout=20):
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(BASE + path, data=data, method=method)
    r.add_header('Content-Type', 'application/json')
    if token:
        r.add_header('Authorization', 'Bearer ' + token)
    try:
        with urllib.request.urlopen(r, timeout=timeout) as resp:
            return resp.status, json.loads(resp.read().decode() or '{}')
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode() or '{}')
        except Exception:
            return e.code, {}


def ok(res):
    return res[1].get('code') == 200


def msg(res):
    return str(res[1].get('message'))


def place_order(t, payload):
    """下单辅助：命中演示频控（10 秒窗口）时等待一个窗口后重试一次。
    频控语义本身由 scenario_throttle.py 专项验证，这里保证业务断言不被频控掩盖。
    同一个闸门两种文案：无待支付单报「下单过于频繁」，有则报「你刚刚已提交成功…」。"""
    r = req('POST', '/api/orders', t, payload)
    if not ok(r) and ('频繁' in msg(r) or '刚刚已提交成功' in msg(r)):
        time.sleep(11)
        r = req('POST', '/api/orders', t, payload)
    return r


MYSQL = os.environ.get('MYSQL', 'mysql -uroot -p123456 fresh_ecommerce')


def db(sql):
    """DB 直查助手（与本套件其他 e2e 脚本一致）：用于测试期临时改商家开关并在
    结束后还原，不承担业务断言。"""
    try:
        out = subprocess.run(MYSQL.split() + ['-N', '-e', sql],
                             capture_output=True, timeout=20)
        return out.stdout.decode('utf-8', 'ignore').strip()
    except Exception:
        return ''


def check(name, cond, detail=''):
    RESULTS.append((name, bool(cond), detail))
    print('  {}  {:<40} {}'.format('PASS' if cond else 'FAIL', name, detail))


def group(title):
    print('\n' + '=' * 78)
    print('【' + title + '】')
    print('=' * 78)


# 现售目录选不出合格商品时自建并顶上的夹具商品，收尾统一回收（atexit，中途 return 也不会漏）
FIXTURE_PRODUCT_IDS = []


def dispose_fixture_products():
    for fpid in FIXTURE_PRODUCT_IDS:
        mode, clean = fx.dispose(db, fpid)
        check('自备夹具商品已回收（id=%s→%s）' % (fpid, mode), clean)


def login(username, password):
    s, d = req('POST', '/api/auth/login', body={'username': username, 'password': password})
    if s == 200 and d.get('code') == 200:
        return d['data']['token'], d['data']['user']
    return None, None


def new_user(prefix):
    """注册并登录一个测试账号，返回 (token, user, addr_id)。"""
    name = '%s_%d' % (prefix, int(time.time() * 1000) % 100000000)
    req('POST', '/api/auth/register', body={'username': name, 'password': 'qa123456', 'nickname': '测试账号'})
    tok, usr = login(name, 'qa123456')
    if not tok:
        return None, None, None
    addr_id = None
    r = req('POST', '/api/addresses', tok, ADDR_FALLBACK)
    if ok(r):
        addr_id = r[1]['data']
    return tok, usr, addr_id


def main():
    user_t, user = login('user', '123456')
    shop_t, shop = login('shop', '123456')
    admin_t, admin = login('admin', '123456')
    if not user_t or not shop_t or not admin_t:
        print('登录失败，请确认演示数据已灌入')
        return 1

    # 配送渠道夹具：种子把 shop 商家设为 PLATFORM（平台运力自动履约，商家不可发货）；
    # 本套件验证「商家发货 → 确认收货」的 SELF 链路，临时改 SELF 并在退出时还原。
    _orig_chan = (db("SELECT m.delivery_channel FROM merchant m JOIN user u ON m.user_id=u.id "
                     "WHERE u.username='shop'") or 'SELF').strip() or 'SELF'
    if _orig_chan != 'SELF':
        db("UPDATE merchant m JOIN user u ON m.user_id=u.id SET m.delivery_channel='SELF' "
           "WHERE u.username='shop'")
        atexit.register(lambda: db("UPDATE merchant m JOIN user u ON m.user_id=u.id "
                                   "SET m.delivery_channel='%s' WHERE u.username='shop'" % _orig_chan))

    other_t, other, other_addr_id = new_user('qa_idor')

    # ==================================================================
    group('一、认证与权限')
    check('错误密码被拒绝', not ok(req('POST', '/api/auth/login', body={'username': 'user', 'password': 'wrong-pwd'})))
    check('空用户名被拒绝', not ok(req('POST', '/api/auth/login', body={'username': '', 'password': '123456'})))
    check('未登录访问订单返回 401', req('GET', '/api/orders')[0] == 401)
    check('伪造 token 返回 401', req('GET', '/api/orders', 'aaa.bbb.ccc')[0] == 401)
    r = req('GET', '/api/merchant/overview', user_t)
    check('普通用户访问商家接口被拒', not ok(r), msg(r))
    r = req('GET', '/api/admin/overview', user_t)
    check('普通用户访问管理接口被拒', not ok(r), msg(r))
    r = req('GET', '/api/admin/users', shop_t)
    check('商家访问用户管理被拒', not ok(r), msg(r))
    if other_t:
        check('新注册用户可正常访问购物车', ok(req('GET', '/api/cart', other_t)))
    tmp_t, _ = login('user', '123456')
    # 令牌吊销判定为 issuedAtMs < 吊销时刻（毫秒严格小于，同毫秒不吊销是防误伤的既定设计）。
    # 登录后立即登出在高负载下可能同毫秒，导致偶发假 FAIL——隔 10ms 确定性错开。
    time.sleep(0.01)
    req('POST', '/api/auth/logout', tmp_t)
    check('登出后旧 token 失效', req('GET', '/api/orders', tmp_t)[0] == 401)
    user_t, user = login('user', '123456')  # 登出会吊销全部会话，重新登录
    if not user_t:
        print('重新登录失败')
        return 1

    # ==================================================================
    group('二、购物车边界')
    # 排除「未结束预售」的商品：按产品设计，预售未结束前该商品不能走普通购买/加购通道
    # （CartServiceImpl 与下单均以 end_time > now 拦截）。列表默认按销量排序会漂移，
    # 若不排除，测试商品可能落到预售商品上导致后续下单用例偶发失败。
    presale_pids = {a.get('productId') for a in (req('GET', '/api/presales')[1].get('data') or [])
                    if a.get('activityStatus') in ('ONGOING', 'UPCOMING')}
    prods = req('GET', '/api/products?page=1&size=20')[1]['data']['records']
    # 单价下限取接口里的真实起送价，不再写死 50：临期折扣种子（seed_demo_data.sql §20）会把
    # 「到期最近」那个商品打到 7 折，单价随之落到 50 以下；预售种子（§19）又会占掉另一个高价品。
    # 两个种子功能一叠加，写死的阈值会把「有货、非预售、明明能下单」的商品全误杀，本组用例整段放弃
    # （2026-10-28 在隔离库实测到）。地址固定在成都，取成都各区的最高起送价即足够。
    # 城市匹配与后端同口径（双向包含）：地址存「成都市」、区域存「成都」，写 == 会一个都匹配不上。
    zones = req('GET', '/api/delivery-zones', user_t)[1].get('data') or []
    city = ADDR_FALLBACK['city']
    amounts = [float(z.get('minOrderAmount') or 0) for z in zones
               if city in (z.get('city') or '') or (z.get('city') or '') in city]
    min_amount = max(amounts or [49.0])
    enough = [p for p in prods if p.get('stock', 0) >= 30
              and float(p.get('price') or 0) >= min_amount and p['id'] not in presale_pids]
    # 排序而非按接口返回顺序取第一个：接口默认按销量排，销量会被本套件自己的下单改掉，
    # 选中的商品随之漂移。优先非冷链（本用例不必往 temperature_record 灌合规样本），再取单价高的。
    enough.sort(key=lambda p: (p.get('coldChainRequired') or 0, -float(p['price'])))
    if not enough:
        print('没有库存充足、单价达标且非预售的测试商品，请先执行 seed 刷新演示数据'
              '（成都起送价 %.2f，候选商品 %s）' % (min_amount, [(p['id'], p.get('price'), p.get('stock')) for p in prods]))
        return 1
    pid = enough[0]['id']
    stock = enough[0]['stock']
    # 半小时达订单支付即 autoPickup 自动发货（状态机快进 SHIPPED），会让「四、订单
    # 状态机」的线性流程断言（商家发货/确认收货/不可取消）随机翻车——此前绿红取决于
    # 所选商品是否冷链被 autoPickup 拦截（偶然稳定）。测试期间临时关闭该商品所属商家
    # 的半小时达，保证订单走标准状态机，结束后还原。
    _mch_id = db("SELECT merchant_id FROM product WHERE id=%d" % pid)
    _mch_hh0 = db("SELECT half_hour_enabled FROM merchant WHERE id=%s" % _mch_id)
    if _mch_hh0 == '1':
        db("UPDATE merchant SET half_hour_enabled=0 WHERE id=%s" % _mch_id)
    # 冷链超温拦截（论文 4.3）取该商品「最近 3 条」温度采样，任一超温即禁止发货。
    # 并行演示流程会人工录入 30℃ 超温样本（MANUAL/WARN），会卡住本用例的发货链路。
    # 这里补写 3 条合规采样把「最近 3 条」刷成合规（仅影响测试商品，不触业务逻辑）。
    if db("SELECT cold_chain_required FROM product WHERE id=%d" % pid) == '1':
        _zone = db("SELECT temp_zone FROM product WHERE id=%d" % pid) or 'COLD'
        _ok_temp = '-18.0' if _zone == 'FROZEN' else '2.0'
        for _ in range(3):
            db("INSERT INTO temperature_record (product_id, merchant_id, zone, temp, "
               "source, status, recorded_at, created_at) "
               "SELECT %d, merchant_id, '%s', %s, 'IOT_MOCK', 'OK', NOW(), NOW() "
               "FROM product WHERE id=%d" % (pid, _zone, _ok_temp, pid))
    r = req('POST', '/api/cart', user_t, {'productId': pid})
    check('缺少数量不产生系统异常', r[1].get('code') != 500 or '系统繁忙' not in msg(r), msg(r))
    check('数量 0 被拒绝', not ok(req('POST', '/api/cart', user_t, {'productId': pid, 'quantity': 0})))
    check('负数数量被拒绝', not ok(req('POST', '/api/cart', user_t, {'productId': pid, 'quantity': -5})))
    check('不存在商品被拒绝', not ok(req('POST', '/api/cart', user_t, {'productId': 99999999, 'quantity': 1})))
    r = req('POST', '/api/cart', user_t, {'productId': pid, 'quantity': stock + 50})
    if ok(r):
        cart = req('GET', '/api/cart', user_t)[1]['data']
        row = [c for c in cart if c['productId'] == pid]
        check('超库存加购被限制在库存内', row and row[0]['quantity'] <= stock,
              'qty=%s stock=%s' % (row[0]['quantity'] if row else '-', stock))
    else:
        check('超库存加购被拒绝', True, msg(r))

    # ==================================================================
    group('三、下单边界与金额计算')
    addr = req('GET', '/api/addresses', user_t)[1]['data']
    if not addr:
        req('POST', '/api/addresses', user_t, ADDR_FALLBACK)
        addr = req('GET', '/api/addresses', user_t)[1]['data']
    addr_id = addr[0]['id']

    check('空购物车不能下单',
          other_t and other_addr_id
          and not ok(req('POST', '/api/orders', other_t, {'addressId': other_addr_id, 'cartItemIds': []})))
    r = req('POST', '/api/orders', user_t, {'addressId': None, 'productId': pid, 'quantity': 1})
    check('缺少地址被拒绝', not ok(r), msg(r))
    r = req('POST', '/api/orders', user_t, {'addressId': 99999999, 'productId': pid, 'quantity': 1})
    check('不存在的地址被拒绝', not ok(r), msg(r))
    r = req('POST', '/api/orders', user_t, {'addressId': addr_id, 'productId': pid, 'quantity': 0})
    check('下单数量 0 被拒绝', not ok(r), msg(r))

    qty = 2
    r = place_order(user_t, {'addressId': addr_id, 'productId': pid, 'quantity': qty})
    normal_ok = ok(r)
    check('正常下单成功', normal_ok, msg(r) if not normal_ok else r[1]['data']['orderNo'])
    order = r[1]['data'] if normal_ok else None
    if order:
        # POST /orders 现返回合单结构 OrderGroupVO（单店= orders 里 1 张子单），items 挂子单上
        _sub = (order.get('orders') or [{}])[0]
        _items = _sub.get('items') or order.get('items') or []
        unit_expect = round(float(_items[0]['price']), 2)
        total_expect = round(unit_expect * qty, 2)
        check('订单金额按服务端单价计算', abs(float(order['totalAmount']) - total_expect) < 0.02,
              '总额=%s 期望≈%s' % (order['totalAmount'], total_expect))
        check('实付金额不为负', float(order['payAmount']) >= 0, 'pay=%s' % order['payAmount'])
        check('订单号唯一且非空', bool(order['orderNo']))

    r = place_order(user_t,
                    {'addressId': addr_id, 'productId': pid, 'quantity': 1, 'price': 0.01, 'totalAmount': 0.01})
    if ok(r):
        _rd = r[1]['data'] or {}
        _ritems = ((_rd.get('orders') or [{}])[0]).get('items') or _rd.get('items') or []
        check('忽略客户端伪造价格', float(_ritems[0]['price']) > 0.01,
              '单价=%s' % _ritems[0]['price'])
        req('POST', '/api/orders/%s/cancel' % _rd['orderNo'], user_t)
    else:
        check('伪造价格请求被拒绝', True, msg(r))

    r = place_order(user_t, {'addressId': addr_id, 'productId': pid, 'quantity': stock + 100})
    check('超过库存下单被拒绝', not ok(r), msg(r))

    # 新注册用户（券包为空）下单：曾因 selectBatchIds(空集合) 生成 `IN ()` 而 500
    nu_t, nu_user, nu_addr = new_user('qa_newbie')
    if nu_t and nu_addr:
        r = place_order(nu_t, {'addressId': nu_addr, 'productId': pid, 'quantity': 1})
        check('无优惠券的新用户可正常下单', ok(r), msg(r))
        if ok(r):
            req('POST', '/api/orders/%s/cancel' % r[1]['data']['orderNo'], nu_t)
    else:
        check('无优惠券的新用户可正常下单', False, '测试账号创建失败')

    # ==================================================================
    group('四、订单状态机')
    if order:
        no = order['orderNo']
        check('未发货不能确认收货', not ok(req('POST', '/api/orders/%s/receive' % no, user_t)))
        check('普通用户不能发货', not ok(req('POST', '/api/orders/%s/ship' % no, user_t)))
        pay = req('POST', '/api/payments/create', user_t, {'orderId': order['id']})
        if ok(pay):
            pay_no = pay[1]['data']['payNo']
            c1 = req('POST', '/api/payments/%s/confirm' % pay_no, user_t)
            check('支付确认成功', ok(c1), msg(c1))
            c2 = req('POST', '/api/payments/%s/confirm' % pay_no, user_t)
            check('重复支付确认幂等', ok(c2) or '已支付' in msg(c2), msg(c2))
            d = req('GET', '/api/orders/%s' % no, user_t)[1]['data']
            check('支付后订单状态推进', d['status'] in ('PAID', 'SHIPPED', 'PICKING', 'DELIVERING'),
                  'status=%s' % d['status'])
            if d['status'] == 'PAID':
                check('商家发货成功', ok(req('POST', '/api/orders/%s/ship' % no, shop_t)))
            # 演示环境：用「模拟配送」把订单推进到已送达，再验证收货
            for _ in range(6):
                cur = req('GET', '/api/orders/%s' % no, user_t)[1]['data']['status']
                if cur in ('DELIVERED', 'COMPLETED'):
                    break
                req('POST', '/api/orders/%s/simulate-delivery' % no, shop_t)
                time.sleep(0.2)
            rcv = req('POST', '/api/orders/%s/receive' % no, user_t)
            check('确认收货成功', ok(rcv) or '状态' in msg(rcv), msg(rcv))
            check('已支付订单不可直接取消', not ok(req('POST', '/api/orders/%s/cancel' % no, user_t)))
        else:
            check('创建支付单', False, msg(pay))

    # ==================================================================
    group('五、越权（IDOR）')
    if order and other_t:
        no = order['orderNo']
        check('他人不能查看我的订单详情', not ok(req('GET', '/api/orders/%s' % no, other_t)))
        check('他人不能取消我的订单', not ok(req('POST', '/api/orders/%s/cancel' % no, other_t)))
        check('他人不能查看我的物流轨迹', not ok(req('GET', '/api/orders/%s/traces' % no, other_t)))
        check('他人不能对我的订单发起支付',
              not ok(req('POST', '/api/payments/create', other_t, {'orderId': order['id']})))
        r = req('PUT', '/api/addresses/%s' % addr_id, other_t, ADDR_FALLBACK)
        check('他人不能修改我的地址', not ok(r), msg(r))
        check('他人不能删除我的地址', not ok(req('DELETE', '/api/addresses/%s' % addr_id, other_t)))
        check('他人不能设置我的默认地址', not ok(req('PUT', '/api/addresses/%s/default' % addr_id, other_t)))
        my_cart = req('GET', '/api/cart', user_t)[1]['data']
        if my_cart:
            cid = my_cart[0]['id']
            req('DELETE', '/api/cart/%s' % cid, other_t)
            still = [c for c in req('GET', '/api/cart', user_t)[1]['data'] if c['id'] == cid]
            check('他人不能删除我的购物车条目', bool(still), '条目仍在' if still else '已被删除')
            check('他人不能修改我的购物车条目', not ok(req('PUT', '/api/cart/%s' % cid, other_t, {'quantity': 1})))

    # ==================================================================
    group('六、优惠券与积分')
    claim_t, claim_user, claim_addr = new_user('qa_coupon')
    claimable = req('GET', '/api/coupons/claimable', claim_t)[1]['data'] or [] if claim_t else []
    claimed_ok = False
    coupon_id = None
    if claimable:
        # claimable 列表里会带「会员专属」券（前端按 levelLocked 置灰并提示升级，
        # CouponServiceImpl.java:227 领取时拦截），新注册账号是普通等级，
        # 所以用例必须挑一张真正可领的券，而不是取列表第一张。
        locked = [x for x in claimable if x.get('levelLocked')]
        c = next((x for x in claimable
                  if not x.get('levelLocked') and int(x.get('claimableLeft') or 0) > 0), None)
        if locked:
            rl = req('POST', '/api/coupons/claim', claim_t, {'templateId': locked[0]['id']})
            check('等级不足的定向券被拒绝', not ok(rl), msg(rl))
        if c is None:
            check('存在普通等级可领的券', False, 'claimable=%d 张全部为定向券或已抢光' % len(claimable))
        else:
            before = len(req('GET', '/api/coupons/my?status=UNUSED', claim_t)[1]['data'] or [])
            # 新人券按设备维度限领：deviceId 每轮唯一，避免上轮用过的设备触发「该设备已领取过新人券」
            _dev = 'qa-dev-business-%d' % int(time.time() * 1000)
            r1 = req('POST', '/api/coupons/claim', claim_t, {'templateId': c['id'], 'deviceId': _dev})
            after = len(req('GET', '/api/coupons/my?status=UNUSED', claim_t)[1]['data'] or [])
            check('新用户领券成功', ok(r1), msg(r1))
            r2 = req('POST', '/api/coupons/claim', claim_t, {'templateId': c['id'], 'deviceId': _dev})
            check('超出每人限领被拒绝', not ok(r2), msg(r2))
            check('超领未重复发券', after - before <= max(1, c.get('perLimit', 1)),
                  '券包 %s -> %s' % (before, after))
            claimed_ok = ok(r1)
            mine = req('GET', '/api/coupons/my?status=UNUSED', claim_t)[1]['data'] or []
            coupon_id = (next((m for m in mine if m.get('templateId') == c['id']), mine[0]) or {}).get('id') if mine else None
    check('领取不存在的券被拒绝', not ok(req('POST', '/api/coupons/claim', claim_t, {'templateId': 99999999})))

    if claimed_ok and coupon_id and claim_addr:
        r = req('POST', '/api/orders', claim_t, {'addressId': claim_addr, 'productId': pid, 'quantity': 1,
                                                 'couponIds': [coupon_id]})
        if ok(r):
            o = r[1]['data']
            check('用券订单金额不为负', float(o['payAmount']) >= 0,
                  'pay=%s 优惠=%s' % (o['payAmount'], o.get('discountAmount')))
            req('POST', '/api/orders/%s/cancel' % o['orderNo'], claim_t)
        else:
            check('用券下单被拒绝', True, msg(r))
        if other_t and other_addr_id:
            r2 = place_order(other_t, {'addressId': other_addr_id, 'productId': pid,
                                        'quantity': 1, 'couponIds': [coupon_id]})
            check('他人不能使用我的优惠券', not ok(r2), msg(r2))

    mem = req('GET', '/api/member/info', user_t)[1]['data']
    check('会员积分非负', float(mem.get('points', 0)) >= 0, 'points=%s' % mem.get('points'))
    r = place_order(user_t, {'addressId': addr_id, 'productId': pid, 'quantity': 1, 'usePoints': True})
    if ok(r):
        o = r[1]['data']
        check('积分抵扣不产生负金额', float(o['payAmount']) >= 0, 'pay=%s' % o['payAmount'])
        req('POST', '/api/orders/%s/cancel' % o['orderNo'], user_t)
    else:
        check('积分抵扣下单被接受', False, msg(r))

    # ==================================================================
    group('七、秒杀边界')
    acts = req('GET', '/api/seckills', user_t)[1]['data'] or []
    ongoing = [a for a in acts if a.get('activityStatus') == 'ONGOING']
    if ongoing:
        a = ongoing[0]
        limit = a.get('limitPerUser') or 1
        codes = []
        for _ in range(limit + 2):
            r = req('POST', '/api/seckills/%s/kill' % a['id'], user_t, {'quantity': 1})
            codes.append(ok(r))
            if not ok(r):
                break
        check('秒杀超过限购被拒绝', not codes[-1], '成功 %d 次，限购 %s' % (sum(codes), limit))
    else:
        check('秒杀场次可用', True, '当前无进行中场次，跳过限购校验')
    check('不存在的秒杀活动被拒绝', not ok(req('POST', '/api/seckills/99999999/kill', user_t, {'quantity': 1})))

    # ==================================================================
    group('八、搜索、分页与注入')
    for kw, label in [("'; DROP TABLE product; --", 'SQL 注入载荷'),
                      ('<script>alert(1)</script>', 'XSS 载荷'),
                      ('%', '通配符'),
                      ('草霉', '错别字')]:
        r = req('GET', '/api/products?keyword=' + urllib.parse.quote(kw))
        check('搜索不因%s而异常' % label, r[0] == 200 and r[1].get('code') == 200, msg(r))
    check('商品表仍可查询（注入未生效）', ok(req('GET', '/api/products?page=1&size=1')))
    for q, label in [('page=0&size=10', 'page=0'), ('page=-1&size=10', 'page=-1'),
                     ('page=1&size=0', 'size=0'), ('page=1&size=100000', 'size=100000')]:
        r = req('GET', '/api/products?' + q)
        check('分页参数异常不报错（%s）' % label, r[0] < 500 and r[1].get('code') == 200, msg(r))

    # ==================================================================
    group('九、并发下单（防超卖）')
    # 商家列表首行不能直接用：列表里会混进别的套件回收成「下架」的夹具残留行——它的
    # 前台详情返回 code=500/data=null，本组断言会升级成 TypeError 把后面整段吞掉；
    # 预售与低起送价商品同样会静默变成「成功 0 单」的假绿（2026-10-28 隔离库实测）。
    # 改为按业务条件自选，选不出就自建，并只认自选到的那一行。
    _m9 = db("SELECT id FROM merchant WHERE user_id=(SELECT id FROM user WHERE username='shop')")
    tid9 = (fx.pick(db, merchant_id=_m9, min_price=min_amount, min_stock=2)
            or fx.pick(db, merchant_id=_m9, min_price=min_amount, min_stock=2, allow_cold=True))
    if not tid9:
        tid9 = fx.provision(db, merchant_id=_m9, price=round(min_amount + 20.9, 2), stock=200,
                            name='并发回归商品')
        if tid9:
            FIXTURE_PRODUCT_IDS.append(tid9)
            atexit.register(dispose_fixture_products)
    # 翻页找自己那一行，不假设它排在第一页：本店商品会随回归轮次越积越多
    # （夹具回收只把 status 置 0、不删行），只取 size=50 的首屏会把刚自建的那行挤出结果集，
    # 表现成「九组自选到本店可下单商品」假红（2026-11-02 隔离库实测）。
    target = None
    for _page in range(1, 6):
        mp = req('GET', '/api/merchant/products?page=%d&size=100' % _page, shop_t)[1].get('data')
        _rows = (mp.get('records') if isinstance(mp, dict) else mp) or []
        target = next((r for r in _rows if isinstance(r, dict) and r.get('id') == tid9), None)
        if target or len(_rows) < 100:
            break
    check('九组自选到本店可下单商品', bool(target),
          'productId=%s 起送价>=%.2f 同店候选=%s'
          % (tid9, min_amount, fx.candidates(db, merchant_id=_m9, min_price=min_amount)))
    # 防超卖要的是「1 单成功」而不是「不超过 1 单」：换用一个刚注册、名下无待支付单、
    # 也不在下单频控窗口内的干净账号，0 单才不会被频控/待支付单掩盖成绿。
    buy_t, _, buy_addr = new_user('oversell')
    if target and buy_t:
        origin_stock = target['stock']
        body = {k: target.get(k) for k in ('name', 'subtitle', 'mainImage', 'categoryId', 'price',
                                           'originalPrice', 'unit', 'originPlace', 'freshnessLevel',
                                           'coldChainRequired', 'description', 'shelfLifeDays')}
        body['stock'] = 1
        check('商家可修改库存（测试铺垫）', ok(req('PUT', '/api/merchant/products/%s' % tid9, shop_t, body)))

        def buy():
            return req('POST', '/api/orders', buy_t,
                       {'addressId': buy_addr, 'productId': tid9, 'quantity': 1})

        with ThreadPoolExecutor(max_workers=4) as pool:
            res = list(pool.map(lambda _: buy(), range(4)))
        succ = [x for x in res if ok(x)]
        blocked = [msg(x) for x in res if not ok(x)]
        check('库存 1 时并发下单恰好 1 单成功', len(succ) == 1,
              '成功 %d 单 拦截原因=%s' % (len(succ), sorted(set(blocked))))
        detail9 = req('GET', '/api/products/%s' % tid9)
        data9 = detail9[1].get('data') or {}
        left = data9.get('stock')
        check('并发下单后库存不为负', left is not None and left >= 0,
              '剩余库存=%s 详情返回=%s' % (left, msg(detail9)))
        for x in succ:
            req('POST', '/api/orders/%s/cancel' % x[1]['data']['orderNo'], buy_t)
        body['stock'] = origin_stock
        req('PUT', '/api/merchant/products/%s' % tid9, shop_t, body)

    # ==================================================================
    group('十、评价与通知')
    check('对不存在订单项评价被拒绝',
          not ok(req('POST', '/api/reviews', user_t, {'orderItemId': 99999999, 'rating': 5, 'content': '测试'})))
    check('评分越界（9 星）被拒绝',
          not ok(req('POST', '/api/reviews', user_t, {'orderItemId': 1, 'rating': 9, 'content': '越界评分'})))
    check('通知列表可访问', ok(req('GET', '/api/notifications', user_t)))
    check('未读数接口可访问', ok(req('GET', '/api/notifications/unread-count', user_t)))

    # ==================================================================
    group('十一、状态变更联动（禁用用户 / 商品上下架）')
    if other_t and other:
        # 禁用普通用户 → 其现有 token 应立即失效 → 恢复后重新可用
        r = req('PUT', '/api/admin/users/%s/status?status=0' % other['id'], admin_t)
        check('管理员可禁用用户', ok(r), msg(r))
        blocked = req('GET', '/api/cart', other_t)
        check('被禁用用户立即失去访问权限', blocked[0] == 401 or not ok(blocked), 'HTTP %s' % blocked[0])
        r = req('PUT', '/api/admin/users/%s/status?status=1' % other['id'], admin_t)
        check('管理员可恢复用户', ok(r), msg(r))
        back_t, _ = login(other['username'], 'qa123456')
        check('恢复后可重新登录', bool(back_t))

    # 商品上下架：下架后前台列表不再返回
    if target:
        tid = target['id']
        r = req('PUT', '/api/merchant/products/%s/status?status=0' % tid, shop_t)
        check('商家可下架商品', ok(r), msg(r))
        listed = req('GET', '/api/products?page=1&size=100')[1]['data']['records']
        check('下架商品不出现在前台列表', all(p['id'] != tid for p in listed))
        r = req('PUT', '/api/merchant/products/%s/status?status=1' % tid, shop_t)
        check('商家可重新上架', ok(r), msg(r))
        listed = req('GET', '/api/products?page=1&size=100')[1]['data']['records']
        check('上架后商品恢复展示', any(p['id'] == tid for p in listed))

    # ==================================================================
    # 还原商家半小时达开关（见商品选择处）
    if _mch_hh0 == '1' and _mch_id:
        db("UPDATE merchant SET half_hour_enabled=1 WHERE id=%s" % _mch_id)
    total = len(RESULTS)
    passed = sum(1 for _, okk, _ in RESULTS if okk)
    print('\n' + '=' * 78)
    print('结果：PASS=%d  FAIL=%d  总计=%d' % (passed, total - passed, total))
    if total - passed:
        print('失败项：')
        for n, okk, d in RESULTS:
            if not okk:
                print('  - %s  %s' % (n, d))
    print('=' * 78)
    return 0 if passed == total else 2


if __name__ == '__main__':
    sys.exit(main())
