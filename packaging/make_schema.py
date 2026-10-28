"""从演示库导出完整 DDL，重建 sql/schema.sql（含全部迁移后的新表 / 新列 / 索引）。

背景：schema.sql 长期停留在"基础版"，后续迭代通过 sql/migration_*.sql 增量加表加列。
新机器按 seed.bat 建库时只执行 schema.sql，导致 member_level / coupon_template /
user_coupon / points_ledger / notification / user_behavior 等表缺失，
且 user.points、order.coupon_id 等列缺失 —— 登录、个人中心、下单会直接报错。

本脚本以运行库为唯一事实来源，重新生成 schema.sql：
  - 保留原文件的分节注释（按表名匹配）；
  - 新增表追加分节标题；
  - 保持 DROP TABLE IF EXISTS + CREATE TABLE 的既有风格；
  - 去除 AUTO_INCREMENT=N，保证输出稳定可复现。

用法：python packaging/make_schema.py [--dry-run]
"""
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCHEMA = os.path.join(ROOT, 'sql', 'schema.sql')

MYSQL_ARGS = ['mysql', '-uroot', '-p123456', '--default-character-set=utf8mb4',
              '--batch', '--raw', '-N', 'fresh_ecommerce']

# 迁移新增表的分节标题（编号接在基础表之后）
EXTRA_TITLES = {
    'member_level':       '21. 会员等级表（折扣率 + 积分倍率）',
    'coupon_template':    '22. 优惠券模板表（满减 / 折扣）',
    'user_coupon':        '23. 用户券包表（领取 / 核销 / 过期）',
    'points_ledger':      '24. 积分流水表（每次积分变动均记账）',
    'user_behavior':      '25. 用户行为埋点表（个性化推荐数据底座）',
    'notification':       '26. 站内信通知表（SLA 告警 / 系统消息）',
    'sla_alert':          '27. SLA 超时告警表（在途超时订单自动生成）',
    'alert_dispatch_log': '28. 告警派发流水（幂等去重 + 失败重试依据）',
    'product_batch':      '29. 商品批次库存表（FEFO / 批次追溯）',
    'order_item_batch':   '30. 订单行批次分配台账',
}

# 基础表的书写顺序（与旧文件保持一致，便于 review diff）
BASE_ORDER = [
    'user', 'merchant', 'category', 'product', 'address', 'delivery_zone',
    'cart_item', 'order', 'order_item', 'payment', 'seckill_activity',
    'seckill_order', 'presale_activity', 'presale_order', 'supplier',
    'purchase_order', 'review', 'logistics_trace', 'stock_alert', 'stock_log',
    'discount_reminder', 'banner', 'sales_daily', 'temperature_record', 'rider',
]


def mysql(sql):
    proc = subprocess.run(MYSQL_ARGS + ['-e', sql], capture_output=True)
    if proc.returncode != 0:
        raise SystemExit('mysql 执行失败: ' + proc.stderr.decode('utf-8', 'replace'))
    return proc.stdout.decode('utf-8')


def table_names():
    out = mysql("SELECT table_name FROM information_schema.tables "
                "WHERE table_schema='fresh_ecommerce' ORDER BY table_name;")
    return [line.strip() for line in out.splitlines() if line.strip()]


def show_create(table):
    out = mysql(f"SHOW CREATE TABLE `{table}`;")
    # 第二列即 DDL，可能跨行；去掉首行表名
    first_nl = out.find('\t')
    if first_nl >= 0:
        out = out[first_nl + 1:]
    return out.strip().rstrip(';')


def old_titles():
    """从旧 schema.sql 提取 表名 -> 分节标题。"""
    try:
        with open(SCHEMA, encoding='utf-8') as f:
            text = f.read()
    except FileNotFoundError:
        return {}
    titles = {}
    cur = None
    for line in text.splitlines():
        m = re.match(r'^-- -+ (\d+(?:\.\d+)?\.?\s+.*?) -+$', line.strip())
        if m:
            cur = m.group(1).strip()
            continue
        m = re.match(r'^CREATE TABLE `?(\w+)`?', line.strip())
        if m and cur:
            titles[m.group(1)] = cur
            cur = None
    return titles


def normalize(ddl):
    ddl = re.sub(r'\s+AUTO_INCREMENT=\d+', '', ddl)
    ddl = ddl.replace('CREATE TABLE `', 'CREATE TABLE `')
    return ddl.strip()


def main():
    dry = '--dry-run' in sys.argv
    titles = old_titles()
    tables = table_names()

    ordered = [t for t in BASE_ORDER if t in tables]
    rest = [t for t in tables if t not in ordered]
    # 新增表按分节编号排序（21..28），保证阅读顺序连贯
    rest.sort(key=lambda t: EXTRA_TITLES.get(t, '99'))
    ordered += rest

    parts = ["""-- ============================================================
-- B2C 生鲜电商平台 - 数据库设计（fresh_ecommerce）
-- 覆盖：用户端 / 商家管理端 / 平台管理端 三大模块
-- 特点：新鲜度分级、临期折扣、冷链温区、库存预警、销量预测、会员积分、优惠券、行为推荐、SLA 告警
--
-- 说明：本文件为「完整版建表脚本」，已合并全部 sql/migration_*.sql 的增量变更
--       （新表、新列、新索引），全新机器执行本文件即可得到与演示库一致的结构。
--       由 packaging/make_schema.py 从运行库导出，请勿手工增删列后忘记同步。
-- 引擎统一 InnoDB，字符集 utf8mb4
-- ============================================================
--
-- ⚠ 危险：本文件含 USE fresh_ecommerce，导入时会忽略命令行指定的库名！
--    `mysql ... < sql/schema.sql` 会直接对 fresh_ecommerce 执行全部表的
--    DROP TABLE + CREATE TABLE（清空业务数据），即使命令行写的是别的库。
--    要在其它库（隔离库/测试库）建结构，必须先把库名改写成目标库再导入：
--      sed 's/fresh_ecommerce/<目标库>/g' sql/schema.sql > /tmp/schema_target.sql
--      grep -nE '^(CREATE DATABASE|USE )' /tmp/schema_target.sql   # 确认已替换
--    2026-10-28 曾因直接导入本文件把演示主库清空，只能靠备份恢复。

CREATE DATABASE IF NOT EXISTS fresh_ecommerce
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE fresh_ecommerce;
"""]

    for table in ordered:
        title = titles.get(table) or EXTRA_TITLES.get(table) or table
        parts.append(f"\n-- ---------- {title} ----------\n"
                     f"DROP TABLE IF EXISTS `{table}`;\n"
                     f"{normalize(show_create(table))};\n")

    text = ''.join(parts)
    if dry:
        print(text[:2000])
        print(f'... 共 {len(ordered)} 张表, {len(text)} 字符')
        return
    with open(SCHEMA, 'w', encoding='utf-8', newline='\n') as f:
        f.write(text)
    print(f'[OK] 已生成 {SCHEMA}（{len(ordered)} 张表, {len(text)} 字符）')


if __name__ == '__main__':
    main()
