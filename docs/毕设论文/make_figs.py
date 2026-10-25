# -*- coding: utf-8 -*-
"""生成毕业论文核心示意图（10 张，黑白灰线稿，参照合规参考稿矢量图风格）

风格约定（对齐参考论文矢量图 / 学位论文行业规范）：
  - 描边与文字统一用 #323232（参考稿墨色），细线 width≈1
  - 填充仅用白 / 浅灰，不做彩色区分，保证黑白印刷清晰
  - 字体统一微软雅黑；外部实体用浅灰底，处理/组件/类用白底，数据存储浅灰底
  - 图名由 build_docx.py 统一以黑体 10.5pt 居中生成，本脚本不内嵌图名
"""
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.patches import FancyBboxPatch, FancyArrowPatch
import os

plt.rcParams["font.sans-serif"] = ["Microsoft YaHei", "SimHei", "SimSun"]
plt.rcParams["font.family"] = "Microsoft YaHei"
plt.rcParams["axes.unicode_minus"] = False

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "figs")
os.makedirs(OUT, exist_ok=True)

INK = "#323232"          # 描边 / 文字（参考稿墨色）
LIFELINE = "#9aa0a6"     # 时序图生命线（浅灰虚线）
ENT_FILL = "#e9e9e9"     # 外部实体 / 参与者
PROC_FILL = "#ffffff"    # 处理 / 子系统 / 组件 / 类
STORE_FILL = "#f2f2f2"   # 数据存储


def box(ax, x, y, w, h, text, fc=PROC_FILL, fs=10, bold=False, lw=1.0):
    p = FancyBboxPatch((x, y), w, h,
                       boxstyle="square,pad=0.01",
                       linewidth=lw, edgecolor=INK, facecolor=fc)
    ax.add_patch(p)
    if text:
        ax.text(x + w / 2, y + h / 2, text, ha="center", va="center",
                fontsize=fs, color=INK,
                fontweight="bold" if bold else "normal", linespacing=1.4)


def arrow(ax, x1, y1, x2, y2, text="", style="-|>", ls="-", off=0.02, fs=7.5):
    a = FancyArrowPatch((x1, y1), (x2, y2), arrowstyle=style,
                        mutation_scale=11, linewidth=1.0, color=INK,
                        linestyle=ls, shrinkA=2, shrinkB=2)
    ax.add_patch(a)
    if text:
        ax.text((x1 + x2) / 2, (y1 + y2) / 2 + off, text, ha="center",
                va="center", fontsize=fs, color=INK)


def canvas(w, h):
    fig, ax = plt.subplots(figsize=(w, h))
    ax.set_xlim(0, 1)
    ax.set_ylim(0, 1)
    ax.axis("off")
    return fig, ax


# ---------- 图 2-1 顶层数据流图 ----------
fig, ax = canvas(7.2, 3.4)
ents = [("顾客", 0.13, 0.62), ("商家", 0.13, 0.40), ("平台运营", 0.13, 0.18)]
ents2 = [("配送员", 0.87, 0.62), ("系统管理员", 0.87, 0.40)]
box(ax, 0.40, 0.30, 0.20, 0.40, "生鲜电商平台\n（Web 系统）",
    fc=PROC_FILL, fs=11, bold=True)
for name, x, y in ents:
    box(ax, x - 0.055, y - 0.075, 0.11, 0.15, name, fc=ENT_FILL, fs=10)
    arrow(ax, x + 0.055, y + 0.03, 0.40, 0.52, "操作请求")
    arrow(ax, 0.40, 0.46, x + 0.055, y - 0.03, "数据视图", ls="--")
for name, x, y in ents2:
    box(ax, x - 0.055, y - 0.075, 0.11, 0.15, name, fc=ENT_FILL, fs=10)
    arrow(ax, 0.60, 0.54, x - 0.055, y + 0.03, "操作请求")
    arrow(ax, x - 0.055, y - 0.03, 0.60, 0.46, "数据视图", ls="--")
fig.savefig(os.path.join(OUT, "fig2-1.png"), dpi=300, bbox_inches="tight")
plt.close(fig)

# ---------- 图 2-2 零层数据流图 ----------
fig, ax = canvas(7.2, 4.6)
box(ax, 0.05, 0.90, 0.14, 0.07, "顾客", fc=ENT_FILL, fs=9)
box(ax, 0.21, 0.90, 0.14, 0.07, "商家", fc=ENT_FILL, fs=9)
box(ax, 0.37, 0.90, 0.14, 0.07, "运营/配送/管理员", fc=ENT_FILL, fs=9)
subs = [("商品子系统", 0.06, 0.68), ("批次库存子系统", 0.30, 0.68),
        ("冷链子系统", 0.54, 0.68), ("订单子系统", 0.78, 0.68),
        ("营销子系统", 0.06, 0.46), ("会员积分子系统", 0.30, 0.46),
        ("售后子系统", 0.54, 0.46), ("报表子系统", 0.78, 0.46),
        ("系统管理子系统", 0.42, 0.24)]
for name, x, y in subs:
    box(ax, x, y, 0.16, 0.10, name, fc=PROC_FILL, fs=8.5)
stores = [("商品数据", 0.06, 0.06), ("库存数据", 0.28, 0.06),
          ("订单数据", 0.50, 0.06), ("用户数据", 0.72, 0.06)]
for name, x, y in stores:
    box(ax, x, y, 0.16, 0.09, name, fc=STORE_FILL, fs=8.5)
for name, x, y in subs:
    arrow(ax, x + 0.08, y, x + 0.08, 0.15, "")
for _, x, y in [(0, 0.12, 0.90), (0, 0.28, 0.90), (0, 0.44, 0.90)]:
    arrow(ax, x, 0.90, 0.5, 0.80, "")
fig.savefig(os.path.join(OUT, "fig2-2.png"), dpi=300, bbox_inches="tight")
plt.close(fig)

# ---------- 图 3-1 技术架构图 ----------
fig, ax = canvas(7.2, 5.0)
layers = [
    ("表现层", 0.84, ["Vue 3 单页应用（Vue Router + Pinia）", "Element Plus 组件库 / ECharts", "Vite 构建 / Nginx 静态托管"], ENT_FILL),
    ("接入层", 0.64, ["HTTPS 传输加密", "JWT 拦截器（签名·有效期·状态·角色）", "角色注解鉴权 / 公开白名单"], ENT_FILL),
    ("应用层", 0.40, ["Controller（参数校验·请求分发）", "Service（业务规则·事务协调·状态机 CAS）", "Mapper（MyBatis-Plus + XML 自定义 SQL）"], ENT_FILL),
    ("组件层", 0.22, ["Redis 缓存 / 令牌黑名单 / 分布式锁", "MQTT 物联接入（演示为 mock 采样）", "AOP 审计日志 / 定时任务"], ENT_FILL),
    ("数据层", 0.04, ["MySQL 8.0（38 张业务表 / InnoDB）", "mysqldump 全量 + binlog 增量备份"], ENT_FILL),
]
for name, y, items, c in layers:
    box(ax, 0.05, y, 0.13, 0.14, name, fc=c, fs=10, bold=True)
    box(ax, 0.20, y, 0.75, 0.14, "\n".join(items), fc=PROC_FILL, fs=8.5)
    if y > 0.1:
        arrow(ax, 0.575, y, 0.575, y - 0.04, "")
fig.savefig(os.path.join(OUT, "fig3-1.png"), dpi=300, bbox_inches="tight")
plt.close(fig)

# ---------- 图 3-3 全局 E-R 图 ----------
fig, ax = canvas(7.2, 4.8)
ents = [
    ("用户", 0.08, 0.78), ("角色", 0.30, 0.86), ("权限", 0.52, 0.86),
    ("商品", 0.74, 0.78),
    ("商品分类", 0.08, 0.52), ("商品批次", 0.30, 0.58), ("仓库", 0.08, 0.26),
    ("库存流水", 0.30, 0.34),
    ("销售订单", 0.52, 0.58), ("订单明细", 0.74, 0.52),
    ("售后工单", 0.52, 0.30), ("优惠券模板", 0.74, 0.30),
    ("用户优惠券", 0.74, 0.08), ("积分账本", 0.52, 0.08),
    ("温控采样", 0.30, 0.08), ("运单轨迹", 0.08, 0.08),
]
for name, x, y in ents:
    box(ax, x - 0.06, y - 0.045, 0.12, 0.09, name, fc=PROC_FILL, fs=9)
pairs = [(0, 1, "N:M"), (1, 2, "N:M"), (3, 4, "N:1"), (3, 5, "1:N"),
         (5, 7, "1:N"), (3, 8, "1:N"), (8, 9, "1:N"), (8, 10, "1:N"),
         (8, 11, "N:1"), (11, 12, "1:N"), (3, 13, "1:N"), (8, 14, "1:N"),
         (8, 15, "1:N"), (9, 5, "N:1")]
for i, j, rel in pairs:
    x1, y1 = ents[i][1], ents[i][2]
    x2, y2 = ents[j][1], ents[j][2]
    arrow(ax, x1, y1, x2, y2, rel, off=0.03)
fig.savefig(os.path.join(OUT, "fig3-3.png"), dpi=300, bbox_inches="tight")
plt.close(fig)

# ---------- 图 4-1 类关系图 ----------
fig, ax = canvas(7.2, 3.8)
box(ax, 0.06, 0.70, 0.16, 0.16, "ProductForm\n（表单封装）", fc=ENT_FILL, fs=8.5)
box(ax, 0.30, 0.70, 0.16, 0.16, "Product\n（实体）", fc=PROC_FILL, fs=8.5)
box(ax, 0.54, 0.70, 0.16, 0.16, "Category\n（实体）", fc=PROC_FILL, fs=8.5)
box(ax, 0.30, 0.38, 0.16, 0.16, "ProductService\n（业务接口）", fc=PROC_FILL, fs=8.5)
box(ax, 0.30, 0.08, 0.20, 0.16, "ProductServiceImpl", fc=PROC_FILL, fs=8.5)
box(ax, 0.06, 0.38, 0.16, 0.16, "ProductMapper\n（持久层）", fc=PROC_FILL, fs=8.5)
box(ax, 0.06, 0.08, 0.16, 0.16, "CategoryService", fc=PROC_FILL, fs=8.5)
box(ax, 0.78, 0.38, 0.16, 0.16, "ProductController", fc=PROC_FILL, fs=8.5)
arrow(ax, 0.14, 0.70, 0.30, 0.78, "")
arrow(ax, 0.46, 0.70, 0.54, 0.78, "")
arrow(ax, 0.38, 0.38, 0.38, 0.24, "实现")
arrow(ax, 0.30, 0.46, 0.22, 0.46, "依赖")
arrow(ax, 0.38, 0.24, 0.20, 0.38, "调用")
arrow(ax, 0.86, 0.38, 0.44, 0.24, "调用")
fig.savefig(os.path.join(OUT, "fig4-1.png"), dpi=300, bbox_inches="tight")
plt.close(fig)

# ---------- 图 4-3 采购入库时序图 ----------
fig, ax = canvas(7.2, 4.4)
actors = [("商家", 0.08), ("Controller", 0.30), ("BatchStock\nServiceImpl", 0.52),
          ("SupplierMapper", 0.74), ("ProductBatch\nMapper", 0.92)]
for name, x in actors:
    box(ax, x - 0.075, 0.88, 0.15, 0.10, name,
        fc=ENT_FILL if x == 0.08 else PROC_FILL, fs=8.5)
    ax.plot([x, x], [0.06, 0.88], color=LIFELINE, linewidth=0.8, linestyle=":")
msgs = [
    (0, 1, 0.80, "提交入库单"),
    (1, 2, 0.73, "createBatch()"),
    (2, 3, 0.66, "查询供应商资质"),
    (3, 2, 0.59, "返回资质状态"),
    (2, 2, 0.52, "生成批次号/计算到期日"),
    (2, 4, 0.45, "insert(批次)"),
    (2, 4, 0.38, "insert(入库流水)"),
    (2, 1, 0.31, "返回批次信息"),
    (1, 0, 0.24, "入库成功"),
]
for a, b, y, t in msgs:
    x1, x2 = actors[a][1], actors[b][1]
    if a == b:
        ax.add_patch(FancyArrowPatch((x1 - 0.05, y), (x1 + 0.05, y),
                                     arrowstyle="-|>", mutation_scale=10,
                                     linewidth=1.0, color=INK,
                                     connectionstyle="arc3,rad=-0.6"))
        ax.text(x1 + 0.02, y + 0.025, t, ha="left", fontsize=8, color=INK)
    else:
        arrow(ax, x1, y, x2, y, t, off=0.022)
fig.savefig(os.path.join(OUT, "fig4-3.png"), dpi=300, bbox_inches="tight")
plt.close(fig)

# ---------- 图 4-5 订单支付时序图 ----------
fig, ax = canvas(7.2, 4.8)
actors = [("顾客", 0.06), ("Order\nController", 0.24), ("Order\nServiceImpl", 0.42),
          ("Inventory\nService", 0.60), ("PointsLedger\nService", 0.78), ("Coupon\nService", 0.95)]
for name, x in actors:
    box(ax, x - 0.07, 0.90, 0.14, 0.09, name,
        fc=ENT_FILL if x == 0.06 else PROC_FILL, fs=8)
    ax.plot([x, x], [0.05, 0.90], color=LIFELINE, linewidth=0.8, linestyle=":")
msgs = [
    (0, 1, 0.83, "确认支付"),
    (1, 2, 0.77, "payOrder()"),
    (2, 2, 0.71, "校验 CREATED+UNPAID"),
    (2, 2, 0.65, "CAS 抢占状态"),
    (2, 3, 0.59, "confirmDeduct()"),
    (3, 3, 0.53, "预占转实扣（FEFO）"),
    (2, 4, 0.47, "settleByOrder()"),
    (2, 5, 0.41, "markUsedByOrder()"),
    (2, 1, 0.35, "返回订单"),
    (1, 0, 0.29, "支付成功"),
]
for a, b, y, t in msgs:
    x1, x2 = actors[a][1], actors[b][1]
    if a == b:
        ax.add_patch(FancyArrowPatch((x1 - 0.05, y), (x1 + 0.05, y),
                                     arrowstyle="-|>", mutation_scale=10,
                                     linewidth=1.0, color=INK,
                                     connectionstyle="arc3,rad=-0.6"))
        ax.text(x1 + 0.02, y + 0.025, t, ha="left", fontsize=7.5, color=INK)
    else:
        arrow(ax, x1, y, x2, y, t, off=0.022)
fig.savefig(os.path.join(OUT, "fig4-5.png"), dpi=300, bbox_inches="tight")
plt.close(fig)

# ---------- 图 3-2 系统实体及属性图 ----------
fig, ax = canvas(8.0, 7.6)
ents3 = [
    ("用户", 0.13, 0.90, ["id/username", "password(BCrypt)", "phone/role", "status"]),
    ("商品", 0.40, 0.90, ["id/merchant_id", "barcode(唯一)", "price DECIMAL", "温区/效期"]),
    ("商品批次", 0.67, 0.90, ["batch_id", "supplier_id", "到期日", "剩余量"]),
    ("销售订单", 0.13, 0.64, ["order_no(唯一)", "user_id", "status(5)", "pay_status(4)"]),
    ("订单明细", 0.40, 0.64, ["item_id", "order_id", "quantity", "关联批次"]),
    ("库存流水", 0.67, 0.64, ["log_id", "类型", "变动前后", "关联单号"]),
    ("售后工单", 0.13, 0.38, ["ticket_id", "order_id", "type/status", "退款额"]),
    ("积分账本", 0.40, 0.38, ["ledger_id", "user_id", "delta/balance", "biz_no(幂等)"]),
    ("温控采样", 0.67, 0.38, ["sample_id", "温度", "采集时间", "是否越温"]),
    ("优惠券模板", 0.13, 0.12, ["tpl_id", "门槛/面额", "有效期"]),
    ("用户优惠券", 0.40, 0.12, ["uc_id", "user_id", "used", "order_id"]),
    ("商家结算", 0.67, 0.12, ["settle_id", "order_id", "type", "refund_no('')"]),
]
for name, x, y, attrs in ents3:
    bx, by, bw, bh = x - 0.11, y - 0.035, 0.22, 0.07
    box(ax, bx, by, bw, bh, name, fc=PROC_FILL, fs=8.5, bold=True)
    ax.text(x, y - 0.075, "\n".join(attrs), ha="center", va="top",
            fontsize=5.4, color="#333333", linespacing=1.25)
fig.savefig(os.path.join(OUT, "fig3-2.png"), dpi=300, bbox_inches="tight")
plt.close(fig)

# ---------- 图 4-2 完成入库功能类关系图 ----------
fig, ax = canvas(8.0, 4.0)
box(ax, 0.04, 0.70, 0.15, 0.16, "StockInForm", fc=ENT_FILL, fs=8)
box(ax, 0.26, 0.70, 0.15, 0.16, "ProductBatch", fc=PROC_FILL, fs=8)
box(ax, 0.48, 0.70, 0.15, 0.16, "StockLog", fc=PROC_FILL, fs=8)
box(ax, 0.26, 0.40, 0.18, 0.16, "BatchStockSvc", fc=PROC_FILL, fs=7.5)
box(ax, 0.26, 0.10, 0.22, 0.16, "BatchStockImpl", fc=PROC_FILL, fs=7.5)
box(ax, 0.04, 0.40, 0.15, 0.16, "ProdBatchMapper", fc=PROC_FILL, fs=7)
box(ax, 0.48, 0.40, 0.15, 0.16, "StockLogMapper", fc=PROC_FILL, fs=7)
box(ax, 0.74, 0.40, 0.15, 0.16, "InventorySvc", fc=PROC_FILL, fs=7.5)
box(ax, 0.74, 0.10, 0.19, 0.16, "StockInController", fc=PROC_FILL, fs=7)
arrow(ax, 0.11, 0.70, 0.26, 0.78, "")
arrow(ax, 0.41, 0.70, 0.48, 0.78, "")
arrow(ax, 0.34, 0.40, 0.34, 0.26, "实现", off=0.03)
arrow(ax, 0.26, 0.48, 0.18, 0.40, "依赖", off=0.03)
arrow(ax, 0.34, 0.26, 0.48, 0.40, "调用", off=0.03)
arrow(ax, 0.34, 0.26, 0.74, 0.52, "调用", off=0.03)
arrow(ax, 0.13, 0.40, 0.26, 0.26, "调用", off=0.03)
fig.savefig(os.path.join(OUT, "fig4-2.png"), dpi=300, bbox_inches="tight")
plt.close(fig)

# ---------- 图 4-4 订单支付功能类关系图 ----------
fig, ax = canvas(8.0, 4.2)
box(ax, 0.04, 0.70, 0.15, 0.16, "OrderPayForm", fc=ENT_FILL, fs=8)
box(ax, 0.26, 0.70, 0.15, 0.16, "Order", fc=PROC_FILL, fs=8)
box(ax, 0.48, 0.70, 0.15, 0.16, "OrderItem", fc=PROC_FILL, fs=8)
box(ax, 0.26, 0.40, 0.17, 0.16, "OrderService", fc=PROC_FILL, fs=8)
box(ax, 0.26, 0.10, 0.21, 0.16, "OrderServiceImpl", fc=PROC_FILL, fs=8)
box(ax, 0.04, 0.40, 0.15, 0.16, "OrderMapper", fc=PROC_FILL, fs=8)
box(ax, 0.48, 0.40, 0.17, 0.16, "OrderItemSvc", fc=PROC_FILL, fs=7.5)
box(ax, 0.74, 0.66, 0.20, 0.15, "InventorySvc", fc=PROC_FILL, fs=7.5)
box(ax, 0.74, 0.42, 0.20, 0.15, "PointsLedgerSvc", fc=PROC_FILL, fs=7)
box(ax, 0.74, 0.18, 0.20, 0.15, "CouponSvc", fc=PROC_FILL, fs=7.5)
box(ax, 0.04, 0.10, 0.17, 0.16, "OrderController", fc=PROC_FILL, fs=8)
arrow(ax, 0.11, 0.70, 0.26, 0.78, "")
arrow(ax, 0.41, 0.70, 0.48, 0.78, "")
arrow(ax, 0.34, 0.40, 0.34, 0.26, "实现", off=0.03)
arrow(ax, 0.26, 0.48, 0.18, 0.40, "依赖", off=0.03)
arrow(ax, 0.34, 0.26, 0.48, 0.40, "依赖", off=0.03)
arrow(ax, 0.34, 0.26, 0.74, 0.52, "调用", off=0.03)
arrow(ax, 0.12, 0.40, 0.26, 0.26, "调用", off=0.03)
arrow(ax, 0.13, 0.10, 0.26, 0.18, "调用", off=0.03)
fig.savefig(os.path.join(OUT, "fig4-4.png"), dpi=300, bbox_inches="tight")
plt.close(fig)

print("生成完成：", sorted(os.listdir(OUT)))
