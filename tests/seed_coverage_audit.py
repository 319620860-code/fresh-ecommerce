#!/usr/bin/env python3
"""seed_coverage_audit.py — 演示种子数据覆盖度体检（只读）

按「功能 → 依赖表」列出每张表的最小演示行数，跑出 GAP 清单，
用于回答「后加的功能在演示库里有没有数据」。

用法：
  python tests/seed_coverage_audit.py                      # 默认主库
  MYSQL="mysql -uroot -p123456 fresh_ecommerce_iso" python tests/seed_coverage_audit.py
  python tests/seed_coverage_audit.py --json               # 另写 docs/test-report/seed-coverage.json
  python tests/seed_coverage_audit.py --sweep-orphans      # 先清掉测试残渣再体检（唯一会改库的开关）

退出码：0=全部功能有数据且引用完整性全部为 0；1=存在 GAP 或引用完整性不符（演示时该页面空态或自相矛盾）。
"""
import json
import os
import subprocess
import sys

# Windows 控制台默认 GBK，直接 print 中文表名会 UnicodeEncodeError
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce")

# 功能分组：表名 → 演示至少需要的行数（1 即「不能是空表」）
FEATURES = [
    ("账号与多角色", {"user": 3, "address": 1, "member_level": 1}),
    ("商品与首页", {"product": 1, "category": 1, "banner": 1}),
    ("购物车与下单", {"cart_item": 1, "order": 1, "order_item": 1, "payment": 1}),
    ("物流与履约", {"logistics_trace": 1, "delivery_zone": 1, "rider": 1}),
    ("优惠券", {"coupon_template": 1, "user_coupon": 1}),
    ("评价", {"review": 1}),
    ("发票", {"invoice": 1}),
    ("售后与退款", {"aftersale_ticket": 1, "order_refund": 1, "order_refund_item": 1}),
    ("平台介入工单", {"platform_ticket": 1}),
    ("批次库存 FEFO 与损耗", {"product_batch": 1, "order_item_batch": 1, "stock_log": 1, "stock_alert": 1}),
    ("供应商与采购（以销定采）", {"supplier": 1, "purchase_order": 1}),
    ("冷链温控与 SLA 告警", {"temperature_record": 1, "sla_alert": 1}),
    ("会员积分", {"points_ledger": 1}),
    ("店铺运营与资金", {"merchant": 1, "merchant_promo": 1, "merchant_settlement": 1, "merchant_withdrawal": 1}),
    ("预售", {"presale_activity": 1, "presale_order": 1}),
    ("秒杀", {"seckill_activity": 1, "seckill_order": 1}),
    ("临期折扣提醒", {"discount_reminder": 1}),
    ("行为推荐与报表", {"user_behavior": 1, "sales_daily": 1}),
    ("站内通知", {"notification": 1}),
    # 2026-10-29 之后新上的四个功能原先一条都不在这张清单里：体检跑出「GAP 0」是假绿，
    # 主库实际 blind_box / green_ledger / invite_record 全 0 行，页面整页空。
    # 新增功能表必须同时登记到这里，否则「补齐了」没人看得住。
    ("惜食盲盒", {"blind_box": 1, "blind_box_item": 1}),
    ("绿色账本", {"green_ledger": 1}),
    ("邀请有礼", {"invite_record": 1}),
    ("卡密核销", {"card_key_batch": 1, "card_key": 1}),
]

# 有表、有写入方，但没有任何读接口或页面：为了 GAP 数字去播数据就是造假数据。
# 这类表按 SKIP 单列报出（与 tests/seed_coverage_mirror.cjs 的 SKIP 口径一致），不计入 GAP。
NON_VISIBLE = {
    "冷链温控与 SLA 告警": {"alert_dispatch_log": "仅 AlertDispatcher 写入，无读接口与页面"},
    "支付回调留痕": {"payment_notify_event": "仅支付宝回调去重写入，无读接口与页面"},
}

# 引用完整性：光「表里有行」不够，行还得挂得住。
# 早期 Java 初始化器把评价挂在自造的 order_id 900001~900004 上，那些订单行根本不存在，
# 于是商家评价管理页「订单号」整列空白、订单详情又查不到这条评价 —— 行数体检抓不到这种矛盾。
# 每条 SQL 返回一个计数，0 才算通过。
# 「挂 order_id 的子表」那一类不手写清单，见 order_child_tables()：本仓库对 `order` 没有外键，
# 手写漏一张就静默留孤儿。这里只留无法自动推导的三条。
CONSISTENCY = [
    ("无主评价明细（评价挂在不存在的明细行上）",
     "SELECT COUNT(*) FROM review r LEFT JOIN order_item oi ON oi.id=r.order_item_id WHERE oi.id IS NULL"),
    ("无主退款明细（明细挂在不存在的退款单上）",
     "SELECT COUNT(*) FROM order_refund_item i LEFT JOIN order_refund rf ON rf.id=i.refund_id WHERE rf.id IS NULL"),
    ("无主批次出库行（挂在已不存在的订单明细上）",
     "SELECT COUNT(*) FROM order_item_batch b LEFT JOIN order_item oi ON oi.id=b.order_item_id WHERE oi.id IS NULL"),
    ("演示评价时间早于所属订单的签收时间",
     "SELECT COUNT(*) FROM review r JOIN `order` o ON o.id=r.order_id "
     "WHERE o.order_no LIKE 'FDEMO%' AND o.receive_time IS NOT NULL AND r.created_at < o.receive_time"),
    ("演示订单金额不自洽（实付 ≠ 货款 + 运费）",
     "SELECT COUNT(*) FROM `order` WHERE order_no LIKE 'FDEMO%' "
     "AND ABS(COALESCE(pay_amount,0) - COALESCE(total_amount,0) - COALESCE(freight_amount,0)) > 0.01"),
    # 下面几条盯的都是「新功能的种子会不会自相矛盾」，与评价无主行同一类：行数够不代表页面成立。
    ("在售盲盒没有内含商品（买家看得见、点进去买不了）",
     "SELECT COUNT(*) FROM blind_box b WHERE b.status = 1 AND b.stock > 0 "
     "AND NOT EXISTS (SELECT 1 FROM blind_box_item x WHERE x.box_id = b.id)"),
    ("盲盒盒价不低于内含原价合计（省不出钱就不叫惜食）",
     "SELECT COUNT(*) FROM blind_box b "
     "JOIN (SELECT box_id, SUM(price * quantity) s FROM blind_box_item GROUP BY box_id) i ON i.box_id = b.id "
     "WHERE b.price >= i.s"),
    ("盲盒内含商品已下架或不属于本店（create() 拦的，种子不能自己违反）",
     "SELECT COUNT(*) FROM blind_box_item x JOIN blind_box b ON b.id = x.box_id "
     "LEFT JOIN product p ON p.id = x.product_id "
     "WHERE p.id IS NULL OR p.status <> 1 OR p.merchant_id <> b.merchant_id"),
    ("绿色账本有行但积分明细查无此事（只补账本不加流水）",
     "SELECT COUNT(*) FROM green_ledger g "
     "WHERE NOT EXISTS (SELECT 1 FROM points_ledger p WHERE p.biz_no = CONCAT('GREEN:', g.order_no))"),
    # 2026-11-01 补：损耗归因 / 供应商履约评分 / 超时必赔兑付三张新屏的「开屏即空」判据。
    # 行数够不代表页面成立——单测喂的是合成数据，净种子里五类报损原因一条没有、
    # 所有供应商都 100 分 A 级、超时单既没运费又没券模板时，这三屏全是空的。
    ("近 30 天带原因码的报损流水不足四类（损耗结构表开屏即空）",
     "SELECT GREATEST(0, 4 - (SELECT COUNT(DISTINCT reason_code) FROM stock_log "
     "WHERE biz_type IN ('DAMAGE','EXPIRE') AND reason_code IS NOT NULL AND reason_code <> '' "
     "AND created_at >= DATE_SUB(NOW(), INTERVAL 30 DAY)))"),
    ("已入库采购单从未记过退货（履约评分人人满分，差供应商降权无证据）",
     "SELECT IF(EXISTS(SELECT 1 FROM purchase_order WHERE status = 'STOCKED' AND returned_qty > 0), 0, 1)"),
    ("待处理超时告警既无配送费又无在架补偿券模板（超时必赔承诺落空）",
     "SELECT COUNT(*) FROM sla_alert a JOIN `order` o ON o.id = a.order_id "
     "WHERE a.status = 'PENDING' AND COALESCE(o.freight_amount, 0) <= 0 "
     "AND NOT EXISTS (SELECT 1 FROM coupon_template t "
     "WHERE t.template_code = 'SLA_TIMEOUT_COMP' AND t.status = 1)"),
    ("邀请标了已发奖但没有双向积分流水",
     "SELECT COUNT(*) FROM invite_record r WHERE r.rewarded = 1 "
     "AND NOT EXISTS (SELECT 1 FROM points_ledger p WHERE p.biz_no = CONCAT('INVITE:', r.invitee_id))"),
    ("邀请标了已发奖但被邀请人根本没有已支付订单（好友完成首单是假话）",
     "SELECT COUNT(*) FROM invite_record r WHERE r.rewarded = 1 "
     "AND NOT EXISTS (SELECT 1 FROM `order` o WHERE o.user_id = r.invitee_id "
     "AND o.status IN ('PAID','SHIPPED','COMPLETED'))"),
    ("邀请关系挂在不存在的账号上",
     "SELECT COUNT(*) FROM invite_record r LEFT JOIN user u ON u.id = r.invitee_id "
     "WHERE u.id IS NULL"),
    # 列级判据：这几列是「新功能的字段」而不是新表，行数体检看不见。镜像 2026-10 那批
    # D2/D3/D6 播过值、Java 侧一直没补，主库全 NULL → 缺重申诉/份量标签/质检报告三个入口
    # 在自己的主后端上是空的，绿色账本的减碳也只能按 500g/件兜底，两侧数字对不上。
    ("演示在售商品缺标重（缺重申诉/份量标签/减碳估算失去依据）",
     "SELECT COUNT(*) FROM product p WHERE p.status = 1 AND p.spec_weight IS NULL "
     "AND (p.name LIKE '%苹果%' OR p.name LIKE '%草莓%' OR p.name LIKE '%蓝莓%' "
     "OR p.name LIKE '%香梨%' OR p.name LIKE '%羔羊腿%' OR p.name LIKE '%土鸡蛋%' "
     "OR p.name LIKE '%清远鸡%' OR p.name LIKE '%白虾%' OR p.name LIKE '%虾饺%' "
     "OR p.name LIKE '%菠菜%' OR p.name LIKE '%西红柿%' OR p.name LIKE '%鲜牛奶%')"),
    ("演示商品缺质检报告（草莓/白虾/菠菜/鲜牛奶四件应有）",
     "SELECT COUNT(*) FROM product p WHERE p.status = 1 AND p.quality_report_name IS NULL "
     "AND (p.name LIKE '%草莓%' OR p.name LIKE '%白虾%' OR p.name LIKE '%菠菜%' OR p.name LIKE '%鲜牛奶%')"),
    # 骑手运力三件套（并单容量 / 服务半径 / 骑手端账号）的列级判据，2026-11-01 登记：
    # 这三列都只影响「页面与派单读数」，行数体检看不见——种子漏播时页面照旧有 5 行骑手，
    # 但上限全按默认 3 兜底、半径全按 3km 兜底，商家看到的运力与派单实际用的运力不是同一套数。
    ("骑手并单容量或服务半径未播种（只能按默认档兜底，两侧读数对不上）",
     "SELECT COUNT(*) FROM rider WHERE max_load IS NULL OR max_load < 1 "
     "OR service_radius_km IS NULL OR service_radius_km <= 0"),
    ("骑手没有归属商家（商家运力页与派单池都看不到他）",
     "SELECT COUNT(*) FROM rider r LEFT JOIN merchant m ON m.id = r.merchant_id WHERE m.id IS NULL"),
    ("骑手绑定的账号不存在或不是 RIDER 角色（登录后台进不去骑手端）",
     "SELECT COUNT(*) FROM rider r LEFT JOIN user u ON u.id = r.user_id "
     "WHERE r.user_id IS NOT NULL AND (u.id IS NULL OR u.role <> 'RIDER')"),
    ("库里已有 RIDER 账号却没有一名骑手绑上去（骑手端独立入口空转）",
     "SELECT COUNT(*) FROM rider r WHERE r.user_id IS NULL "
     "AND EXISTS (SELECT 1 FROM user u WHERE u.role = 'RIDER')"),
    # 2026-10-31「全面补齐」：下面五个接口都能打开，但数据是空的，页面等于白屏。
    ("演示冷链单没有订单级温度记录（订单温控追溯整页空）",
     "SELECT COUNT(*) FROM `order` o WHERE o.delivery_type = 'COLD_CHAIN' "
     "AND o.status IN ('SHIPPED','COMPLETED') AND o.order_no LIKE 'FDEMO%' "
     "AND NOT EXISTS (SELECT 1 FROM temperature_record t WHERE t.order_id = o.id)"),
    ("演示账号没有已核销卡密（我的卡密 / 兑换记录页空）",
     "SELECT COUNT(*) FROM user u WHERE u.username = 'user' AND u.role = 'USER' "
     "AND NOT EXISTS (SELECT 1 FROM card_key k WHERE k.user_id = u.id AND k.status = 'USED')"),
    ("已核销的积分卡没有对应积分流水（权益与核销对不上）",
     "SELECT COUNT(*) FROM card_key k JOIN card_key_batch b ON b.id = k.batch_id "
     "WHERE k.status = 'USED' AND b.benefit_type = 'POINTS' "
     "AND NOT EXISTS (SELECT 1 FROM points_ledger p WHERE p.biz_no = CONCAT('CARDKEY:', k.code))"),
    ("没有一件代发演示单（商家端「供应商直发」页空）",
     "SELECT CASE WHEN COUNT(*) >= 1 THEN 0 ELSE 1 END FROM `order` WHERE fulfillment_mode = 'DROPSHIP'"),
    ("一件代发单没有对应的直发采购单（页面关联不到已下发采购）",
     "SELECT COUNT(*) FROM `order` o WHERE o.fulfillment_mode = 'DROPSHIP' "
     "AND NOT EXISTS (SELECT 1 FROM purchase_order p WHERE p.remark LIKE CONCAT('%', o.order_no, '%'))"),
    # 2026-11-02 节气秒杀来源（d18 加列）：这列决定「我的活动」的节气角标与 SOLAR 筛选，
    # 前端按字面量比对，取值域只有 solar-term 与 NULL（自建）。列级判据，行数体检看不见；
    # 一旦出现第三种值，说明有写入路径绕过了两侧的边界校验。
    ("秒杀活动来源不在取值域内（只允许 solar-term 或 NULL）",
     "SELECT COUNT(*) FROM seckill_activity WHERE source IS NOT NULL AND source <> 'solar-term'"),
    ("预售活动来源不在取值域内（只允许 solar-term 或 NULL）",
     "SELECT COUNT(*) FROM presale_activity WHERE source IS NOT NULL AND source <> 'solar-term'"),
    # 2026-11-02 消费者端「节气秒杀专场」页开屏判据：接口能打开不等于页上有东西——
    # 净种子里若一条 source='solar-term' 的进行中场次都没有，专场页就只剩页头，卡片区空屏。
    ("节气专场没有进行中场次（消费者端专场页开屏即空）",
     "SELECT GREATEST(0, 1 - (SELECT COUNT(*) FROM seckill_activity "
     "WHERE source = 'solar-term' AND status = 1 AND start_time <= NOW() AND end_time > NOW()))"),
]


def exec_sql(sql):
    """非 shell 执行，返回 stdout 行列表；失败返回 None。
    SQL 里有反引号（`order` 是保留字必须加），走 shell 会被当成命令替换执行。"""
    r = subprocess.run(MYSQL.split() + ["-N", "-B", "-e", sql],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    if r.returncode != 0:
        return None
    return [l.strip() for l in r.stdout.splitlines() if l.strip()]


def order_child_tables():
    """库里所有用 order_id 挂在订单下的表（`order` 自身除外）。
    从 information_schema 现取，测试加表或改表不用回来补清单。"""
    got = exec_sql("SELECT TABLE_NAME FROM information_schema.COLUMNS "
                   "WHERE COLUMN_NAME='order_id' AND TABLE_SCHEMA=DATABASE()")
    if got is None:
        return []
    return [t for t in got if t.lower() != "order"]


def product_child_tables():
    """库里所有用 product_id 挂在商品下的表（`product` 自身除外）。
    与 order_child_tables() 同一套自动推导：2026-11-02 手工清残留夹具商品时，
    按「order_item 无引用」判安全就删了行，结果 stock_log / product_batch /
    sales_daily / stock_alert 里留下 200 多行无主子行，损耗结构表的 Top 商品
    直接读出一行 productName=null 把断言判红 —— 删商品行的引用面远不止订单。"""
    got = exec_sql("SELECT TABLE_NAME FROM information_schema.COLUMNS "
                   "WHERE COLUMN_NAME='product_id' AND TABLE_SCHEMA=DATABASE()")
    if got is None:
        return []
    return [t for t in got if t.lower() != "product"]


def orphan_checks():
    # 必须带 `order_id IS NOT NULL`：这一列可空的三张表里，NULL 是正常业务态而不是孤儿 ——
    # temperature_record 有 85 行「未绑定订单的巡检采样」、seckill_order 靠 order_id IS NULL
    # 记「已抢但没成单」（§2.5 种子就按这个口径计数）。少了这个条件，体检会把这些活数据报成
    # 无主行，--sweep-orphans 更会把它们直接删掉。
    return [("无主订单子行：%s" % t,
             "SELECT COUNT(*) FROM `%s` c LEFT JOIN `order` o ON o.id=c.order_id "
             "WHERE c.order_id IS NOT NULL AND o.id IS NULL" % t)
            for t in order_child_tables()] + [
           ("无主商品子行：%s" % t,
            "SELECT COUNT(*) FROM `%s` c LEFT JOIN product p ON p.id=c.product_id "
            "WHERE c.product_id IS NOT NULL AND p.id IS NULL" % t)
            for t in product_child_tables()]


def sweep_orphans():
    """删掉这些无主子行（--sweep-orphans 显式开启，默认只读）。
    来源不是种子：种子只插父行齐全的完整单。是各测试套件「删自己造的测试单」时
    各删各的子表留下的残渣 —— 2026-10-28 隔离库实测积下 3 条无主 order_item、
    21 条无主 logistics_trace、4 条无主 order_refund。"""
    print("----- 清扫无主订单子行（改库操作）-----")
    # 1) 先顺着 order_id 清子表。order_item / order_refund 也在这一步里删，它们是下一步孙表的父表。
    for t in order_child_tables():
        res = exec_sql("DELETE c FROM `%s` c LEFT JOIN `order` o ON o.id=c.order_id "
                       "WHERE c.order_id IS NOT NULL AND o.id IS NULL" % t)
        print("  %s：%s" % (t, "已清" if res is not None else "清扫失败（保留 GAP，请手工核对）"))
    # 2) 再清孙表（没有 order_id，只能按父键删）。必须在第 1 步之后：先删孙再删子，
    #    第 1 步删掉的父行会立刻造出新一批无主孙行 —— 2026-10-28 实测那样跑完仍剩 4 条无主退款明细。
    for sql in ["DELETE i FROM order_refund_item i "
                "LEFT JOIN order_refund rf ON rf.id=i.refund_id WHERE rf.id IS NULL",
                "DELETE b FROM order_item_batch b "
                "LEFT JOIN order_item oi ON oi.id=b.order_item_id WHERE oi.id IS NULL",
                "DELETE r FROM review r "
                "LEFT JOIN order_item oi ON oi.id=r.order_item_id WHERE oi.id IS NULL"]:
        table = sql.split(" FROM ")[1].split(" ")[0]
        print("  %s：%s" % (table, "已清" if exec_sql(sql) is not None else "清扫失败（保留 GAP，请手工核对）"))



def count_of(sql):
    out = exec_sql(sql)
    if not out:
        return None
    return int(out[0]) if out[0].isdigit() else None


def scalar(sql):
    r = subprocess.run("%s -N -B -e \"%s\"" % (MYSQL, sql), shell=True,
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    if r.returncode != 0:
        return None
    out = r.stdout.strip().splitlines()
    return out[0].strip() if out else None


def rows_of(sql):
    r = subprocess.run("%s -N -B -e \"%s\"" % (MYSQL, sql), shell=True,
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    if r.returncode != 0:
        return None
    return [l.strip() for l in r.stdout.splitlines() if l.strip()]


def existing_tables():
    got = rows_of("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE()")
    if got is None:
        print("连不上库，检查 MYSQL 环境变量：%s" % MYSQL)
        sys.exit(2)
    return set(got)


def main():
    want_json = "--json" in sys.argv
    if "--sweep-orphans" in sys.argv:
        sweep_orphans()
    have = existing_tables()
    rows = {}
    gaps = []
    for feature, tables in FEATURES:
        miss = []
        for t, need in tables.items():
            if t not in have:
                miss.append("%s(缺表)" % t)
                continue
            if t not in rows:
                c = scalar("SELECT COUNT(*) FROM `%s`" % t)
                rows[t] = int(c) if c and c.isdigit() else 0
            if rows[t] < need:
                miss.append("%s=%d" % (t, rows[t]))
        status = "GAP " if miss else "OK  "
        print("%s %-24s %s" % (status, feature, "、".join(miss) if miss else "、".join("%s=%d" % (t, rows[t]) for t in tables)))
        if miss:
            gaps.append({"feature": feature, "missing": miss})

    skip = []
    for feature, tables in NON_VISIBLE.items():
        for t, why in tables.items():
            if t not in have:
                continue
            c = scalar("SELECT COUNT(*) FROM `%s`" % t)
            rows[t] = int(c) if c and c.isdigit() else 0
            print("SKIP %-24s %s=%d（%s）" % (feature, t, rows[t], why))
            skip.append({"feature": feature, "table": t, "reason": why})

    print("\n===== 引用完整性（计数须为 0）=====")
    integrity = []
    for name, sql in CONSISTENCY + orphan_checks():
        n = count_of(sql)
        if n is None:
            print("GAP  %-38s 查询失败" % name)
            integrity.append({"check": name, "count": None})
            continue
        print("%s %-38s %d" % ("OK  " if n == 0 else "GAP ", name, n))
        if n:
            integrity.append({"check": name, "count": n})

    print("\n===== 种子覆盖度：%d 个功能，OK %d，GAP %d，SKIP %d；引用完整性不符 %d ====="
          % (len(FEATURES), len(FEATURES) - len(gaps), len(gaps), len(skip), len(integrity)))
    if want_json:
        out = {"db": scalar("SELECT DATABASE()"), "features": len(FEATURES),
               "gaps": gaps, "skip": skip, "rows": rows, "integrity": integrity}
        path = os.path.join("docs", "test-report", "seed-coverage.json")
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8") as f:
            json.dump(out, f, ensure_ascii=False, indent=2)
        print("已写入 %s" % path)
    sys.exit(1 if (gaps or integrity) else 0)


if __name__ == "__main__":
    main()
