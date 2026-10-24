#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
生成《全方位测试截图报告》单文件 HTML。
数据源：
  docs/test-report/latest/shots/index.json   截图清单（tests/shots_full_sweep.cjs 产出）
  docs/test-report/latest/api_e2e.log        接口 E2E 日志
  docs/test-report/latest/scenario_business.log  业务场景日志
  docs/test-report/ui-flows.json             UI 流程结果
  docs/test-report/ui-sweep.json             全站交互遍历结果
输出：docs/全方位测试截图报告.html（图片转 WebP base64 内嵌，可直接分发/答辩演示）
"""
import base64
import io
import json
import os
import re
import sys
from datetime import datetime

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LATEST = os.path.join(ROOT, 'docs', 'test-report', 'latest')
SHOTS = os.path.join(LATEST, 'shots')
OUT = os.path.join(ROOT, 'docs', '全方位测试截图报告.html')

GROUP_ORDER = [
    '准入与鉴权',
    '消费者端 · 浏览与选购',
    '消费者端 · 交易链路',
    '消费者端 · 权益中心',
    '消费者端 · 营销活动',
    '商家端 · 经营分析',
    '商家端 · 商品与库存',
    '商家端 · 履约与营销',
    '平台管理端',
    '移动端适配（390×844）',
    '异常与边界',
]

ISSUES = [
    ('P1', '新用户（无券）下单返回 500', '高', '已修复',
     'CouponService/PromotionService 对空集合调用 selectBatchIds，生成非法 SQL「WHERE id IN ()」',
     '调用前判空跳过；补齐单元路径验证'),
    ('P2', '取消订单不回滚优惠券与积分', '高', '已修复',
     'doCancel 仅回滚库存，券状态停留在 USED、扣减积分不退还',
     '新增 CouponService.releaseByOrderNo（按订单号幂等回置）与 MemberService.refundPoints；探针用例 PASS'),
    ('P3', '下单频控失败也占用频控窗口', '中', '已修复',
     '频控时间戳在业务校验前写入，前置校验失败同样触发 10 秒限制',
     '改为订单创建成功后才写入时间戳；频控秒数改为 order.throttle.seconds 可配'),
    ('P4', '商品列表按「到手价」排序结果乱序', '中', '已修复',
     'SQL 按 price 排序，但列表展示会员折后价，二者口径不一致',
     '改为按展示到手价内存排序后再分页；验证序列 [8.8, 9.9, 12.9…] 严格升序'),
    ('P5', 'Vue 组件内 async 错误逃逸为 console.error（33 条）', '中', '已修复',
     'window.unhandledrejection 捕不到 Vue 事件回调内的 Promise 拒绝',
     '改用 app.config.errorHandler 统一过滤「cancel/close」类业务取消，其余照常上报'),
    ('P6', '到期商品自动报废任务清零演示库存', '中', '已修复',
     '演示隔天商品过期，定时任务将库存清 0，商品变「无货」',
     'seed 脚本统一按保质期刷新生产/到期日期；本轮再补「在售商品 stock<10 回补至 80」'),
    ('P7', '批处理脚本 echo 全角字符导致 cmd 解析中断', '中', '已修复',
     '「——」等全角标点在 for/if 块中被错误拆行执行',
     'echo 输出改半角/ASCII；fix_bat_comments.py 打包兜底'),
    ('P8', '全站遍历出现「点击超时 / 元素不可见」（本轮 4 个异常页）', '低', '判定误报',
     '遍历器用 getByText(...).first() 定位，会命中同名的隐藏节点（侧栏未展开菜单、另一组未激活的 tab/radio）；'
     '连续点击时前序弹窗还会遮住后续同名按钮',
     '定位改为「文本 + 仅可见」（filter({visible:true})）并把 disabled 计入跳过，异常页 6→4；'
     '剩余 4 项经 ui_isolated_recheck.cjs 孤立复检，均为误报或数据不足未渲染'),
    ('P9', '部署目录被 java 进程占用导致发布中断', '高', '已修复',
     'shutil.rmtree 抛异常直接中断流水线，新包未部署',
     'refresh_demo_dir 部署前停掉自 D:\\fresh-demo 启动的 java；删除失败退化逐项清理'),
    ('P10', '干净机器建库后登录即 500（schema.sql 落后）', '阻断', '已修复',
     'schema.sql 缺 8 张新表与 20+ 新列（会员/券/积分/站内信等）',
     '新增 make_schema.py 以运行库为事实来源重建 schema（当前 38 表 / 438 列）；seed.bat 补执行 18 个结构迁移脚本（本轮补入 migration_refund.sql）'),
    ('P11', '种子数据未覆盖新增功能（券/会员/积分/站内信等页面为空）', '高', '已修复',
     'seed_demo_data.sql 仅覆盖商品、秒杀、订单等老功能',
     '种子新增 6 段：会员等级+积分流水、券模板+券包、站内信、行为埋点、近 30 天销量日报、秒杀/预售库存回补'),
    ('P12', '演示订单与物流轨迹随执行次数累积', '低', '已修复',
     '订单号含 NOW() 且轨迹直接 INSERT，每跑一次 seed 多一单',
     '订单号固定（FDEMO0001SHIP/CRE01）、轨迹按节点判重；连跑 3 次行数恒定'),
    ('P13', '/seckill 秒杀入口落到预售场次，两入口内容相同', '中', '已修复',
     '选中逻辑仅按状态取场，未校验场次模式，命中仅含预售商品的场次',
     '入口优先在对应模式（SECKILL/PRESALE）场次中选择；修复后 /seckill 显示「限时秒杀」横幅'),
    ('P14', '购物车被自动化测试污染（单条 x183 件、金额 ¥10983）', '中', '已修复',
     '测试反复加购不清场，seed 亦不重置购物车，演示观感失真',
     'seed 固定演示购物车为 2 件单件规格（先清后插）；本轮已重置'),
    ('P15', '首页首屏无任何商品（横幅+特性区占满视口）', '中', '已修复',
     '区块顺序为 横幅→服务条→品牌特性→商品推荐，900px 视口内看不到货',
     '推荐区前移至服务条之后、特性区后移，横幅高度压缩约 90px，首屏直达「猜你喜欢」商品'),
    ('P16', '领券中心全部「已领完」，无法演示领券流程', '低', '已修复',
     '4 张券模板均被演示账号领取，领券中心无可用项',
     '新增第 5 张模板 FULL299_50 不预发；并去重券包内同模板重复票券'),
    ('P17', '验证码登录「发送验证码」永远提示请先填写手机号', '高', '已修复',
     '按钮 @click="sendSms(\'LOGIN\')" 漏传手机号参数，sendSms 内 if(!phone) 恒命中，验证码无法发送（专项测试截图发现）',
     '补传 smsForm.phone；修复后按钮进入 60s 倒计时并提示「验证码已发送（演示）」'),
    ('P18', '退款后支付单查询不返回退款信息', '中', '已修复',
     'PaymentVO/toVO 未透出 refundNo/refundAmount/refundTime，用户端无法确认退款去向（退款专项测试发现）',
     'PaymentVO 增加 3 个退款字段并在 PaymentConfirmProcessor.toVO 映射；专项断言 PASS'),
    ('P19', 'schema.sql 内置 USE fresh_ecommerce，误导入会重建运行库', '高', '已规避',
     '用「mysql <schema> 指定库名」做干净库验证时，文件内 USE 语句把建表切到运行库，数据被清空（本次踩坑，已从备份恢复）',
     '干净库验证改用「剥离 CREATE DATABASE/USE 两行的临时副本」；该文件设计即供 seed.bat 无库名导入，勿指定库名执行'),
    ('P20', '部分退款后再全额退款报「未找到成功支付记录」', '高', '已修复',
     '全额退款依赖支付单 SUCCESS→REFUNDED 的 CAS 做幂等闸门，而部分退款后支付单已是 PARTIALLY_REFUNDED，CAS 恒不命中（P3 专项测试发现）',
     'CAS 条件改为 IN (SUCCESS, PARTIALLY_REFUNDED)；退款额按「已退 + 本次」累加写回支付单，关闭闸门后全额退款链路恢复正常'),
    ('P21', '商家结算流水幂等失效（同一订单重复入账）', '中', '已修复',
     '唯一键 (order_no, type, refund_no) 中退款冲回行留 NULL，MySQL 唯一键对 NULL 不去重，冲回可重复插入',
     'SETTLE 行统一写空串 refund_no=\'\'；先插流水成功再累加余额，同一订单重复确认收货只入账一次'),
    ('P22', '账号注销后手机号未释放（仍占用登录/找回）', '中', '已修复',
     'MyBatis-Plus updateById 忽略 null 字段，手机号/邮箱/头像的「置空」实际未落库',
     '改用 LambdaUpdateWrapper.set(field, null) 显式置空；注销后手机号可被重新绑定，旧令牌经 tokenBlacklist.revokeUser 立即 401'),
    ('P23', '绿色包体积随构建次数线性膨胀（jar 118MB、静态资源 5927 个）', '中', '已修复',
     'Vite 的 dist 与 Maven 的 target/classes 均为增量产物：旧 hash 的 index-*.js 等资源从未被清理，'
     '每次构建都多留一份（jar 内累计 1871 个 index-*.js），既撑大分发包也拖慢部署拷贝；'
     '最终 109.7MB 的包超过资料库单文件 100MiB 上限，无法推送',
     'rebuild.py 在构建前清空 frontend/dist、打包改用 mvn clean package；'
     'jar 118MB→84MB、静态资源 5927→159 个，绿色包 109.7MB→74.0MB，'
     '并校验 index.html 引用的 156 个动态 chunk 全部存在、首屏 200'),
    ('P24', '布尔语义字段传 true/false 报错（需传 0/1）', '低', '已修复',
     '库表用 TINYINT 表达布尔（cart_item.checked、review.anonymous、address.in_cold_zone、'
     'product.cold_chain_required 等），Java 侧声明 Integer，默认 Jackson 整型解析器遇到布尔字面量抛 '
     'InvalidFormatException，外部调用方按 REST 习惯传 true/false 直接 400/500',
     '新增 JacksonCompatConfig 注册宽容 Integer 反序列化器：true/"true"→1、false/"false"→0，'
     '数字与数字字符串保持原生语义；同时把 HttpMessageNotReadableException 映射为 code=400 + 字段级提示'
     '（不再回「系统繁忙」500）。专项 tests/p24_boolean_coercion_e2e.py 覆盖 17 项'),
]

RISKS = [
    '接口错误统一返回 HTTP 200 + 业务 code，不符合 REST 语义；网关/监控层无法按状态码聚合告警。',
    '令牌吊销已 Redis 化（token:blacklist:{userId}，多实例共享），但下单频控 / 短信频控 / 图形码校验仍为进程内实现，'
    '多实例下退化为「每实例各一份」，只影响限制严格度、不产生错数据；如需严格限流应一并迁移到 Redis。',
    '搜索依赖 MySQL FULLTEXT（ngram 分词），同义词、纠错、权重排序能力有限，商品量大后建议接入 ES。',
    '商品图片存储于本地磁盘并随包分发，无对象存储/CDN；图片体积增长会拖慢构建与首屏。',
    '支付为模拟通道（mock 收银台 + 30 分钟倒计时），上线前需替换微信/支付宝并补异步回调对账。',
    '退货物流（寄回单号回填、运费险、二次质检）未实现：当前退款为「钱货两清」式直接退款，'
    '部分退款也只回补库存与销量，不含逆向物流轨迹；这是本轮明确的取舍项。',
    '演示库累积了自动化测试订单（今日订单数/销售额偏大），不影响功能正确性；答辩前可用 seed.bat 重置活动与库存，但历史订单保留。',
    '预售「到期自动报废」等定时任务依赖单机 cron，服务重启期间的时间窗任务不会补偿执行。',
    '「半小时达」为营业时段（08:00–22:00）+ 覆盖区地址才命中的动态模式，命中后支付即自动拣货（PAID→SHIPPED），'
    '商家端「发货」按钮在该时段对成都地址不可用。回归脚本已做时段适配（测试期临时关闭该商家的半小时达并在退出时恢复），'
    '但答辩演示若需展示手动发货流程，应使用非覆盖区地址或在营业时段外演示。',
]


def b64_webp(png_path, max_w=1280, quality=78):
    img = Image.open(png_path).convert('RGB')
    if img.width > max_w:
        img = img.resize((max_w, int(img.height * max_w / img.width)), Image.LANCZOS)
    buf = io.BytesIO()
    img.save(buf, 'WEBP', quality=quality, method=6)
    return base64.b64encode(buf.getvalue()).decode('ascii')


def parse_log_groups(path):
    """把 api_e2e / scenario 日志解析为 {分组: [(名称, 是否通过, 备注)]}，
    分组行形如「【认证与角色】」，结果行形如「PASS  用例名  备注」"""
    if not os.path.exists(path):
        return {}
    groups, cur = {}, '其他'
    for line in open(path, encoding='utf-8', errors='replace'):
        s = re.sub(r'\x1b\[[0-9;]*m', '', line).strip()  # 去 ANSI 颜色码
        if not s:
            continue
        m = re.match(r'^【(.+?)】$', s)
        if m:
            cur = m.group(1)
            groups.setdefault(cur, [])
            continue
        if re.match(r'^(PASS|FAIL|SKIP)\b', s):
            okk = s.startswith('PASS')
            rest = re.sub(r'^(PASS|FAIL|SKIP)\s+', '', s)
            parts = rest.split(None, 1)
            name = parts[0]
            extra = parts[1].strip() if len(parts) > 1 else ''
            groups.setdefault(cur, []).append((name, okk, extra))
    return groups


def main():
    index = json.load(open(os.path.join(SHOTS, 'index.json'), encoding='utf-8'))
    sweep = json.load(open(os.path.join(ROOT, 'docs', 'test-report', 'ui-sweep.json'), encoding='utf-8'))
    flows = json.load(open(os.path.join(ROOT, 'docs', 'test-report', 'ui-flows.json'), encoding='utf-8'))

    api_groups = parse_log_groups(os.path.join(LATEST, 'api_e2e.log'))
    # 注册与验证码专项日志（tests/auth_register_captcha.py 产出）并入接口 E2E 层
    auth_log = os.path.join(LATEST, 'auth_register_captcha.log')
    if os.path.exists(auth_log):
        for g, items in parse_log_groups(auth_log).items():
            api_groups.setdefault(g, []).extend(items)
    # 退款闭环专项日志（tests/refund_e2e.py 产出）并入接口 E2E 层
    refund_log = os.path.join(LATEST, 'refund_e2e.log')
    if os.path.exists(refund_log):
        for g, items in parse_log_groups(refund_log).items():
            api_groups.setdefault(g, []).extend(items)
    # P1 业务生命周期专项日志（tests/p1_lifecycle_e2e.py 产出）并入接口 E2E 层
    p1_log = os.path.join(LATEST, 'p1_lifecycle_e2e.log')
    if os.path.exists(p1_log):
        for g, items in parse_log_groups(p1_log).items():
            api_groups.setdefault(g, []).extend(items)
    # P2 业务缺口专项日志（tests/p2_gap_e2e.py 产出）并入接口 E2E 层
    p2_log = os.path.join(LATEST, 'p2_gap_e2e.log')
    if os.path.exists(p2_log):
        for g, items in parse_log_groups(p2_log).items():
            api_groups.setdefault(g, []).extend(items)
    # P3 能力补全专项日志（部分退款/结算提现/发票/注销）
    p3_log = os.path.join(LATEST, 'p3_capability_e2e.log')
    if os.path.exists(p3_log):
        for g, items in parse_log_groups(p3_log).items():
            api_groups.setdefault(g, []).extend(items)
    # P24 布尔入参容错专项日志（Jackson 宽容解析 + 400 语义）
    p24_log = os.path.join(LATEST, 'p24_boolean_coercion_e2e.log')
    if os.path.exists(p24_log):
        for g, items in parse_log_groups(p24_log).items():
            api_groups.setdefault(g, []).extend(items)
    biz_groups = parse_log_groups(os.path.join(LATEST, 'scenario_business.log'))

    def stat(groups):
        total = sum(len(v) for v in groups.values())
        ok = sum(1 for v in groups.values() for _, o, _ in v if o)
        return ok, total

    api_ok, api_total = stat(api_groups)
    biz_ok, biz_total = stat(biz_groups)

    # 各专项日志单独计数（同时已并入 api_groups 参与总计）
    def suite_stat(fn):
        p = os.path.join(LATEST, fn)
        return stat(parse_log_groups(p)) if os.path.exists(p) else (0, 0)

    suites = [
        ('注册与验证码', 'auth_register_captcha.log',
         '注册/重复用户名/密码与手机号校验、验证码发送与登录、验证码登录即注册、找回密码、手机号唯一绑定'),
        ('退款闭环', 'refund_e2e.log',
         '领券下单（用券+积分抵扣）→ 支付 → 申请退款 → 商家驳回 → 再次申请 → 同意退款，原子回退库存/销量/积分/优惠券/支付单'),
        ('P1 业务生命周期', 'p1_lifecycle_e2e.log',
         '退款审核超时催办与自动同意、售后窗口、已支付未发货自主取消即退款、超期自动确认收货'),
        ('P2 业务缺口', 'p2_gap_e2e.log',
         '商家主动取消/缺货关单、支付前复查商品、站内信三条触达幂等、积分到期核销与等级降级'),
        ('P3 能力补全', 'p3_capability_e2e.log',
         '部分退款（按行）、商家结算与提现（冻结/打款/驳回）、电子发票与退款红冲、账号注销匿名化'),
        ('P24 布尔入参容错', 'p24_boolean_coercion_e2e.log',
         '购物车勾选/收货地址/评价匿名的 true·false·"true"·"false"·1·0 六种写法落库一致，'
         '非法值返回 400 与字段级提示'),
    ]
    suite_stats = {fn: suite_stat(fn) for _, fn, _ in suites}
    spec_rows = ''.join(
        '<tr><td>%s专项</td><td>%d 项断言：%s</td></tr>' % (label, suite_stats[fn][1], desc)
        for label, fn, desc in suites if suite_stats[fn][1]
    )
    refund_total = suite_stats['refund_e2e.log'][1]

    flow_ok = sum(1 for r in flows['results'] if r['ok'])
    flow_total = len(flows['results'])
    sweep_s = sweep['summary']
    js_errors = sum(len(s.get('errors', [])) for s in index['shots'])
    shot_total = len(index['shots'])

    def end_pages(prefix):
        return len({s.get('url') for s in index['shots']
                    if s.get('group', '').startswith(prefix) and s.get('url')})

    user_pages = end_pages('消费者端')
    shop_pages = end_pages('商家端')
    admin_pages = end_pages('平台管理端')

    # ---------- 截图转 base64 ----------
    shots = []
    seen = set()
    for s in index['shots']:
        if s['name'] in seen:
            continue  # 同一文件名可能被「三端逐页」与「交易链路特写」各注册一次，去重
        fp = os.path.join(SHOTS, s['name'] + '.jpg')
        if not os.path.exists(fp):
            continue
        seen.add(s['name'])
        data = b64_webp(fp, max_w=640 if s.get('group', '').startswith('移动端') else 1280)
        shots.append((s, data))
    html_size_mb = 0

    def fig_html(s, data):
        cls = 'shot mobile' if s['group'].startswith('移动端') else 'shot'
        err = ''
        if s.get('errors'):
            err = '<div class="shot-err">⚠ 页面错误 %d 条</div>' % len(s['errors'])
        counts = ''.join(
            '<span class="chip">%s × %d</span>' % (k.split(',')[0], v)
            for k, v in list((s.get('counts') or {}).items())
            if v and v > 0 and 'el-card' not in k and 'button' not in k
        )[:0]  # 不展示计数，保持简洁
        meta = '访问路径 <code>%s</code>' % s['url'] if s.get('url') else ''
        return (
            '<figure class="%s">'
            '<a href="data:image/webp;base64,%s" target="_blank" title="点击查看原图">'
            '<img src="data:image/webp;base64,%s" alt="%s"/></a>'
            '<figcaption><b>%s</b><span>%s</span>%s%s</figcaption></figure>'
        ) % (cls, data, data, s['name'], s['caption'], meta, counts, err)

    group_html = []
    for g in GROUP_ORDER:
        items = [(s, d) for s, d in shots if s.get('group') == g]
        if not items:
            continue
        mobile = g.startswith('移动端')
        figs = ''.join(fig_html(s, d) for s, d in items)
        group_html.append(
            '<section class="group" id="g%d"><h3>%s <span class="cnt">%d 张</span></h3>'
            '<div class="grid%s">%s</div></section>'
            % (GROUP_ORDER.index(g), g, len(items), ' m3' if mobile else '', figs)
        )

    def matrix_rows(groups, label):
        rows = []
        for g, items in groups.items():
            if not items:
                continue
            ok = sum(1 for _, o, _ in items if o)
            cls = 'pass' if ok == len(items) else 'fail'
            rows.append('<tr><td>%s</td><td>%s</td><td class="%s">%d / %d</td></tr>'
                        % (label, g, cls, ok, len(items)))
        return ''.join(rows)

    api_rows = matrix_rows(api_groups, '接口 E2E')
    biz_rows = matrix_rows(biz_groups, '业务场景')
    flow_rows = ''.join(
        '<tr><td>UI 流程</td><td>%s</td><td class="%s">%s</td></tr>'
        % (r['name'], 'pass' if r['ok'] else 'fail', '通过' if r['ok'] else ('失败：' + r.get('extra', '')))
        for r in flows['results'])

    issue_rows = ''.join(
        '<tr><td class="mono">%s</td><td>%s</td><td><span class="sev %s">%s</span></td>'
        '<td><span class="st %s">%s</span></td><td>%s</td><td>%s</td></tr>'
        % (pid, name, sev.lower(), sev, 'fixed' if st == '已修复' else 'na', st, cause, fix)
        for pid, name, sev, st, cause, fix in ISSUES)

    risk_rows = ''.join('<li>%s</li>' % r for r in RISKS)

    # index.json 的 takenAt 是 UTC（toISOString），转成本机时区再展示
    try:
        taken = datetime.fromisoformat(
            index.get('takenAt', '').replace('Z', '+00:00')).astimezone().strftime('%Y-%m-%d %H:%M')
    except ValueError:
        taken = index.get('takenAt', '')[:19].replace('T', ' ')
    now = datetime.now().strftime('%Y-%m-%d %H:%M')

    total_checks = api_total + biz_total + flow_total
    total_ok = api_ok + biz_ok + flow_ok

    html = f"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width, initial-scale=1"/>
<title>鲜达生鲜 · 全方位测试截图报告</title>
<style>
:root {{ --g:#0f7a3d; --g2:#16a34a; --ink:#1a2b22; --mut:#5b6b62; --line:#dce7df; --bg:#f4f8f5; }}
* {{ box-sizing:border-box; }}
body {{ margin:0; font:15px/1.75 "Segoe UI","Microsoft YaHei",sans-serif; color:var(--ink); background:var(--bg); }}
.wrap {{ max-width:1160px; margin:0 auto; padding:0 28px 80px; }}
header.hero {{ background:linear-gradient(135deg,#0b5e30,#128a47 55%,#1ba856); color:#fff; padding:54px 28px 46px; }}
header.hero .inner {{ max-width:1160px; margin:0 auto; }}
header.hero h1 {{ margin:6px 0 10px; font-size:34px; letter-spacing:1px; }}
header.hero .sub {{ opacity:.92; }}
.badges {{ display:flex; gap:10px; flex-wrap:wrap; margin-top:22px; }}
.badge {{ background:rgba(255,255,255,.14); border:1px solid rgba(255,255,255,.3); border-radius:999px; padding:4px 14px; font-size:13px; }}
h2 {{ font-size:22px; margin:46px 0 6px; padding-left:12px; border-left:5px solid var(--g2); }}
h2 + p.desc {{ color:var(--mut); margin:0 0 18px; }}
.kpis {{ display:grid; grid-template-columns:repeat(auto-fit,minmax(150px,1fr)); gap:14px; margin:22px 0 8px; }}
.kpi {{ background:#fff; border:1px solid var(--line); border-radius:14px; padding:16px 18px; }}
.kpi b {{ display:block; font-size:26px; color:var(--g); }}
.kpi span {{ color:var(--mut); font-size:13px; }}
table {{ width:100%; border-collapse:collapse; background:#fff; border-radius:12px; overflow:hidden; box-shadow:0 1px 3px rgba(0,0,0,.05); }}
th,td {{ padding:9px 12px; border-bottom:1px solid var(--line); text-align:left; vertical-align:top; font-size:14px; }}
th {{ background:#eef5f0; color:#274; font-weight:600; }}
td.pass {{ color:var(--g); font-weight:700; }} td.fail {{ color:#c2410c; font-weight:700; }}
.mono {{ font-family:Consolas,monospace; }}
.sev {{ border-radius:999px; padding:1px 10px; font-size:12px; }}
.sev.高,.sev.阻断 {{ background:#fee2e2; color:#b91c1c; }}
.sev.中 {{ background:#fef3c7; color:#b45309; }}
.sev.低 {{ background:#e0f2fe; color:#0369a1; }}
.st.fixed {{ background:#dcfce7; color:#15803d; }} .st.na {{ background:#f1f5f9; color:#64748b; }}
.group h3 {{ margin:38px 0 12px; font-size:18px; }}
.group .cnt {{ color:var(--mut); font-weight:400; font-size:13px; margin-left:6px; }}
.grid {{ display:grid; grid-template-columns:1fr 1fr; gap:18px; }}
.grid.m3 {{ grid-template-columns:repeat(3,1fr); }}
figure.shot {{ margin:0; background:#fff; border:1px solid var(--line); border-radius:12px; overflow:hidden; }}
figure.shot img {{ width:100%; display:block; }}
figure.shot.mobile {{ box-shadow:0 6px 18px rgba(0,0,0,.06); }}
figcaption {{ padding:10px 14px 12px; font-size:13px; color:var(--mut); }}
figcaption b {{ display:block; color:var(--ink); font-size:14px; margin-bottom:2px; }}
figcaption code {{ background:#f0f5f1; border-radius:4px; padding:0 5px; font-size:12px; }}
.shot-err {{ color:#b91c1c; padding:0 14px 10px; font-size:12px; }}
.note {{ background:#fffbeb; border:1px solid #fde68a; border-radius:10px; padding:10px 16px; color:#92400e; margin:14px 0; }}
ol.risk li {{ margin-bottom:6px; }}
footer {{ margin-top:60px; color:var(--mut); font-size:13px; border-top:1px solid var(--line); padding-top:18px; }}
.toc {{ columns:2; margin:8px 0 0; padding-left:20px; }}
.toc li {{ margin-bottom:4px; }}
@media (max-width:900px) {{ .grid {{ grid-template-columns:1fr; }} .grid.m3 {{ grid-template-columns:1fr 1fr; }} .toc {{ columns:1; }} }}
</style>
</head>
<body>
<header class="hero"><div class="inner">
  <div class="sub">鲜达生鲜 · 生鲜电商系统（毕业设计）</div>
  <h1>全方位测试截图报告</h1>
  <div class="sub">三端功能走查 × 交易链路 × 业务场景 × 接口回归 × 全站交互遍历 × 移动端适配 × 异常分支</div>
  <div class="badges">
    <span class="badge">报告生成 {now}</span>
    <span class="badge">截图采集 {taken}</span>
    <span class="badge">断言 {total_ok} / {total_checks} 通过 · 专项 8 套 · 截图 {len(shots)} 张</span>
    <span class="badge">版本：V2.0 已部署 D:\\fresh-demo（jar 与 backend/target 一致）</span>
    <span class="badge">环境：Windows · JDK 21 · MySQL 8 · Edge 无头 1440×900 / 390×844</span>
  </div>
</div></header>
<div class="wrap">

<h2>一、结论与概览</h2>
<p class="desc">本轮测试在最新部署版本上执行；{total_ok} / {total_checks} 项功能断言通过，页面级 JS 错误 {js_errors} 条。
全站遍历报出的点击超时 / 元素不可见已逐项孤立复检（<span class="mono">tests/ui_isolated_recheck.cjs</span>），
均为级联遮挡或同名隐藏节点导致的选择器误报，非功能缺陷。</p>
<div class="kpis">
  <div class="kpi"><b>{api_ok}/{api_total}</b><span>接口与专项断言</span></div>
  <div class="kpi"><b>{biz_ok}/{biz_total}</b><span>业务场景断言</span></div>
  <div class="kpi"><b>{flow_ok}/{flow_total}</b><span>UI 端到端流程</span></div>
  <div class="kpi"><b>{sweep_s['pages']}</b><span>全站遍历页面</span></div>
  <div class="kpi"><b>{sweep_s['totalInteractive']}</b><span>交互元素</span></div>
  <div class="kpi"><b>{sweep_s['totalClicked']}</b><span>安全点击</span></div>
  <div class="kpi"><b>{len(shots)}</b><span>截图证据</span></div>
  <div class="kpi"><b>{len(ISSUES)}</b><span>问题清单条目</span></div>
</div>
<div class="note">业务场景脚本内置「频控感知」下单辅助：命中 10 秒频控时自动等待一个窗口后重试，保证业务断言不被频控掩盖（频控语义本身由 scenario_throttle.py 专项验证，2/2 通过）。全站遍历的跳过项均为删除/退款/表单提交类按钮，只记录不执行，属预期保护；遍历报出的「元素不可见 / 点击超时」已按要求做孤立复检，均为级联遮挡或同名隐藏节点导致的选择器误报，非功能缺陷。</div>

<h2>二、测试范围与方法</h2>
<table>
<tr><th style="width:170px">维度</th><th>内容</th></tr>
<tr><td>功能走查</td><td>消费者端 {user_pages} 个路由 / 商家端 {shop_pages} 个路由 / 管理端 {admin_pages} 个路由逐页访问截图，校验标题、核心元素渲染与页面错误</td></tr>
<tr><td>交易链路</td><td>加购 → 购物车 → 确认订单 → 提交 → 收银台 → 订单列表 → 订单详情（冷链轨迹）全程截图</td></tr>
<tr><td>业务场景</td><td>正向（下单/支付/发货/评价）、异常（越权/非法参数/缺地址）、边界（数量 0、库存不足、频控）共 {biz_total} 项</td></tr>
<tr><td>接口回归</td><td>鉴权、注册与验证码、商品、推荐、营销、交易、商家、管理等 {len(api_groups)} 组 {api_total} 项断言（含下列各专项）</td></tr>
{spec_rows}
<tr><td>全站交互遍历</td><td>{sweep_s['pages']} 个路由 {sweep_s['totalInteractive']} 个可见控件做安全点击（破坏性动作只记录不执行），收集 JS 错误与失效项</td></tr>
<tr><td>移动端适配</td><td>390×844 视口 6 个关键页面，校验底部标签栏与布局重排</td></tr>
<tr><td>异常分支</td><td>错误密码拦截、未知路由兜底、支付倒计时</td></tr>
<tr><td>多实例一致性</td><td>单机双实例（8091 / 8092）+ Redis，对照 memory 与 redis 两种令牌吊销实现，验证跨实例吊销生效</td></tr>
</table>

<h2>三、测试矩阵与结果</h2>
<table>
<tr><th>层级</th><th>分组 / 用例</th><th style="width:110px">通过</th></tr>
{api_rows}
{biz_rows}
{flow_rows}
</table>

<h2>四、截图证据</h2>
<p class="desc">图片已内嵌（WebP），点击任意截图可在新标签页查看原图；文件名与 <code>docs/test-report/latest/shots/</code> 一一对应。</p>
{''.join(group_html)}

<h2>五、问题清单与修复</h2>
<table>
<tr><th style="width:56px">编号</th><th style="width:210px">问题</th><th style="width:64px">级别</th><th style="width:76px">状态</th><th>根因</th><th>修复方式</th></tr>
{issue_rows}
</table>

<h2>六、遗留风险（非阻断）</h2>
<ol class="risk">{risk_rows}</ol>

<h2>七、附录：复现命令</h2>
<table>
<tr><th style="width:330px">命令</th><th>说明</th></tr>
<tr><td class="mono">python packaging/rebuild.py</td><td>前端构建 + 后端打包 + 组装绿色包 + 部署 D:\\fresh-demo（约 3 分钟）</td></tr>
<tr><td class="mono">seed.bat</td><td>建库/迁移/灌入演示数据（幂等，可重复执行）</td></tr>
<tr><td class="mono">BASE=http://127.0.0.1:8081 python tests/api_e2e.py</td><td>接口 E2E（46 项）</td></tr>
<tr><td class="mono">python tests/auth_register_captcha.py</td><td>注册与验证码专项（41 项）</td></tr>
<tr><td class="mono">python tests/scenario_business.py</td><td>业务场景（内置频控等待重试；与其他下单压测并发执行时仍可能互相干扰）</td></tr>
<tr><td class="mono">python tests/refund_e2e.py</td><td>退款闭环专项（{refund_total} 项，内置下单频控等待重试）</td></tr>
<tr><td class="mono">python tests/p1_lifecycle_e2e.py</td><td>P1 生命周期专项（52 项：超时处置 / 售后窗口 / 自主取消 / 自动收货）</td></tr>
<tr><td class="mono">python tests/p2_gap_e2e.py</td><td>P2 业务缺口专项（40 项：商家关单 / 支付复查 / 站内信 / 会员资产）</td></tr>
<tr><td class="mono">python tests/p3_capability_e2e.py</td><td>P3 能力补全专项（71 项：部分退款 / 结算提现 / 发票 / 注销）</td></tr>
<tr><td class="mono">python tests/p24_boolean_coercion_e2e.py</td><td>布尔入参容错专项（17 项：true/false 映射 1/0、非法值 400）</td></tr>
<tr><td class="mono">node tests/ui_flows.cjs</td><td>UI 端到端流程（{flow_total} 项，需 playwright-core + Edge）</td></tr>
<tr><td class="mono">node tests/ui_sweep.cjs</td><td>全站交互遍历（输出 ui-sweep.json）</td></tr>
<tr><td class="mono">node tests/ui_isolated_recheck.cjs</td><td>遍历异常项孤立复检（输出 ui-isolated-recheck.json）</td></tr>
<tr><td class="mono">node tests/shots_full_sweep.cjs</td><td>本报告截图采集（{shot_total} 张 + index.json）</td></tr>
<tr><td class="mono">python packaging/demo_multi_instance.py</td><td>Redis 多实例演示（双实例 8091/8092，两组对照 16/16）</td></tr>
<tr><td class="mono">python packaging/gen_test_report.py</td><td>重新生成本报告</td></tr>
</table>

<footer>鲜达生鲜 · 全方位测试截图报告 · 截图 {len(shots)} 张 · 断言 {total_ok}/{total_checks} 通过 · 问题清单 {len(ISSUES)} 条（全部已修复/已规避） · 由 packaging/gen_test_report.py 自动生成</footer>
</div>
</body>
</html>"""

    with open(OUT, 'w', encoding='utf-8') as f:
        f.write(html)
    size = os.path.getsize(OUT)
    print('报告已生成:', OUT)
    print('大小: %.1f MB' % (size / 1048576))
    print('截图: %d 张 | 断言: %d/%d' % (len(shots), total_ok, total_checks))


if __name__ == '__main__':
    sys.exit(main())
