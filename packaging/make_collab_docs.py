# -*- coding: utf-8 -*-
"""生成用于资料库在线协作的 Markdown 说明文档（内嵌真实 SQL）。"""
import os

ROOT = r'D:\biyesheji\fresh-ecommerce'
TMP = r'D:\biyesheji\packaging_tmp'
os.makedirs(TMP, exist_ok=True)

schema = open(os.path.join(ROOT, 'sql', 'schema.sql'), encoding='utf-8').read()
seed = open(os.path.join(ROOT, 'sql', 'seed_demo_data.sql'), encoding='utf-8').read()

schema_md = """# 数据库结构说明（schema.sql）

> 数据库：`fresh_ecommerce` · MySQL 8.0 · 字符集 utf8mb4 · 24 张业务表
> 导入：`mysql -uroot -p --default-character-set=utf8mb4 < schema.sql`

## 表清单

| 分类 | 表名 | 说明 |
|---|---|---|
| 用户与权限 | `user` | 账号（USER / MERCHANT / ADMIN 三角色），BCrypt 加密密码 |
| | `merchant` | 商家档案：审核状态（APPROVED/PENDING/REJECTED）、冷链认证、配送半径 |
| | `address` | 收货地址，含冷链区域标记与经纬度 |
| | `delivery_zone` | 配送区（30 分钟达范围） |
| 商品 | `category` | 分类树（parent_id 自关联） |
| | `product` | 主图/图集、价格、保质期、产地、新鲜度分级、冷链温区、预警阈值 |
| 交易 | `cart_item` | 购物车（同商品合并数量、勾选状态） |
| | `order` | 订单状态机 + 冷链/骑手/时效字段 |
| | `order_item` | 订单明细（下单时快照商品信息，防历史单被商品变更影响） |
| | `payment` | 支付流水（mock 渠道、幂等、交易号） |
| 促销 | `seckill_activity` / `seckill_order` | 秒杀场次与下单记录（唯一索引防重复抢购、乐观扣减防超卖） |
| | `presale_activity` / `presale_order` | 预售场次与下单记录 |
| | `discount_reminder` | 折扣提醒（临期折扣 / 智能定价采纳结果，前台即时生效） |
| 供应链 | `supplier` / `purchase_order` | 供应商档案、采购单 |
| | `stock_log` | 库存流水（下单预占 / 取消释放 / 入库 / 到期报废，全链路可追溯） |
| | `stock_alert` | 库存预警（含「预计 N 天后缺货」智能判断） |
| | `temperature_record` | 冷链温度采样（IoT / MQTT 上报，支撑超温拦截与追溯） |
| | `logistics_trace` | 物流轨迹节点（含冷链温度、位置） |
| | `rider` | 骑手（经纬度、状态） |
| 运营 | `review` | 评价（唯一索引：一个订单明细一条评价，支持匿名与商家回复） |
| | `sales_daily` | 日销量与销售额快照（销量预测 / 预警 / 定价的数据底座） |
| | `banner` | 首页轮播 |

## 关键设计

1. **订单状态机**：`CREATED` 待支付 → `PAID` 已支付 → `SHIPPED` 已发货 → `DELIVERED` 已收货 → `COMPLETED` 已完成；非终态可 `CANCELLED` 已取消。
2. **库存三段式**：下单预占 `ORDER_RESERVE` → 取消释放 `ORDER_CANCEL` 或支付转实扣，全程写 `stock_log`。
3. **到期自动报废**：定时任务每 5 分钟扫描 `expiry_date`，过期库存按 `EXPIRE` 报废清零，杜绝售卖过期品。
4. **防超卖**：秒杀/预售采用乐观扣减 + 唯一索引双保险；普通下单在事务内加行锁校验库存。
5. **智能闭环**：`sales_daily` 沉淀日销量 → 销量预测算未来日均需求 → 库存预警判断断货 → 智能定价给折扣建议，数据自下而上贯通。

---

## 完整建表脚本

```sql
""" + schema + "\n```\n"

seed_md = """# 演示测试数据脚本（seed_demo_data.sql）

> 用途：答辩 / 演示前一键补齐数据，让各页面与业务场景处于饱满可用状态。
> 特性：**幂等**，可重复执行，不破坏已有业务数据。
> 执行：`mysql -uroot -p --default-character-set=utf8mb4 fresh_ecommerce < seed_demo_data.sql`
> 或双击项目根目录的 `seed.bat` / `demo.bat` 自动完成。

## 脚本做了什么

| # | 处理内容 | 对应演示场景 |
|---|---|---|
| 1 | 补货榴莲 / 草莓 / 蓝莓 / 菠菜，并刷新保质期到未来 | 系统有「到期商品自动报废」定时任务会清零过期库存，刷新日期避免演示中途缺货 |
| 2 | 重置秒杀活动：1 场进行中（剩余 2h）+ 1 场即将开始 | 促销聚合页展示双场次状态 |
| 3 | 重置预售活动：1 场进行中 + 1 场未开始 | 预售锁价、定金演示 |
| 4 | 新增 SHIPPED 配送中订单 + 4 节点冷链物流轨迹（含温度） | 物流轨迹时间线、冷链温控追溯 |
| 5 | 新增 CREATED 待支付订单 | 收银台、支付倒计时、超时自动取消 |
| 6 | 修复骑手姓名乱码 | 配送可视化展示 |
| 7 | 补充演示评价（5/4/3 星、带图、匿名） | 商家评价管理与回复 |

## 完整脚本内容

```sql
""" + seed + "\n```\n"

open(os.path.join(TMP, '数据库结构说明.md'), 'w', encoding='utf-8').write(schema_md)
open(os.path.join(TMP, '演示数据脚本说明.md'), 'w', encoding='utf-8').write(seed_md)
print('生成完成：数据库结构说明.md / 演示数据脚本说明.md')