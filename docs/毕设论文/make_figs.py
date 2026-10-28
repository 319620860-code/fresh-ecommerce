# -*- coding: utf-8 -*-
"""生成毕业论文示意图（DFD / UML / Chen E-R，全部黑白灰）。

约定：
  - 画布物理宽度 14.5 cm，与 docx 中插图宽度 1:1，字体磅值即最终印刷磅值；
  - 图内文字统一五号（10.5 pt），与正文和图题同一字号口径；
  - 线稿黑色细线，仅用白/浅灰填充，保证黑白打印与灰度打印一致可辨；
  - 图名由 docx_common.add_caption 生成，本脚本不内嵌图名。
"""
import io
import math
import os
import sys
import time

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.lines import Line2D
from matplotlib.patches import (Ellipse, FancyArrowPatch, FancyBboxPatch,
                                Polygon, Rectangle)
from matplotlib.text import Text

plt.rcParams.update({
    "font.family": "SimSun",
    "font.sans-serif": ["SimSun", "Microsoft YaHei", "SimHei"],
    "axes.unicode_minus": False,
})

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "figs")
os.makedirs(OUT, exist_ok=True)

W_CM = 14.5
FS = 10.5  # 五号
INK = "#1a1a1a"
GRAY = "#5f5f5f"
LIFELINE = "#8c8c8c"
ENT_FILL = "#f2f2f2"
PROC_FILL = "#ffffff"
STORE_ID_FILL = "#d9d9d9"
HDR_FILL = "#e8e8e8"
BAND_FILL = "#d9d9d9"

AUDIT = []


# --------------------------------------------------------------------------
# 基础绘图
# --------------------------------------------------------------------------
H_CM = W_CM


def canvas(h_cm, w_cm=W_CM, y0=0):
    global H_CM
    H_CM = h_cm
    LINKS[:] = []
    OBST[:] = []
    DIVS.clear()
    fig = plt.figure(figsize=(w_cm / 2.54, h_cm / 2.54), dpi=300)
    ax = fig.add_axes([0, 0, 1, 1])
    ax.set_xlim(0, 100)
    ax.set_ylim(y0, y0 + 100)
    ax.axis("off")
    return fig, ax


def audit(fig, name):
    """图内文字自检：任何两处文字压到一起、或压出画布，都记录下来。"""
    fig.canvas.draw()
    ren = fig.canvas.get_renderer()
    items = []
    for t in fig.findobj(Text):
        s = (t.get_text() or "").strip()
        if not s:
            continue
        try:
            bb = t.get_window_extent(renderer=ren)
        except Exception:
            continue
        items.append((s, bb))
    bad = []
    for i in range(len(items)):
        for j in range(i + 1, len(items)):
            s1, b1 = items[i]
            s2, b2 = items[j]
            ox = min(b1.x1, b2.x1) - max(b1.x0, b2.x0)
            oy = min(b1.y1, b2.y1) - max(b1.y0, b2.y0)
            if ox > 4 and oy > 3:
                bad.append("%s × %s (%.0fx%.0fpx)" % (s1, s2, ox, oy))
    w_px, h_px = fig.canvas.get_width_height()
    out = [s for s, b in items
           if b.x0 < -2 or b.y0 < -2 or b.x1 > w_px + 2 or b.y1 > h_px + 2]
    AUDIT.append((name, len(items), bad, out))
    edge_margin(fig, name)


def edge_margin(fig, name, lim=0.6):
    """左右留白自检：任何图元贴到画布左右边缘（<0.6 单位）都记为问题。"""
    ax = fig.axes[0]
    ren = fig.canvas.get_renderer()
    for art in list(ax.patches) + list(ax.lines) + list(ax.texts):
        try:
            bb = art.get_window_extent(renderer=ren)
        except (AttributeError, TypeError):
            continue
        x0 = ax.transData.inverted().transform((bb.x0, bb.y0))[0]
        x1 = ax.transData.inverted().transform((bb.x1, bb.y1))[0]
        if x0 < lim or x1 > 100 - lim:
            BOX_PROBLEMS.append("%s 贴左右边缘：x %.1f..%.1f"
                                % (name, x0, x1))


def trim(fig, pad=2.0):
    """裁掉画布底部空白：等比缩短图片高度，单位与字号口径不变。"""
    ax = fig.axes[0]
    ren = fig.canvas.get_renderer()
    ymin = 100.0
    for art in list(ax.patches) + list(ax.lines) + list(ax.texts):
        try:
            bb = art.get_window_extent(renderer=ren)
        except (AttributeError, TypeError):
            continue
        y = ax.transData.inverted().transform((bb.x0, bb.y0))[1]
        if y < ymin:
            ymin = y
    crop = max(0.0, ymin - pad)
    if crop < 3.0:
        return
    ax.set_ylim(crop, 100)
    w_in, h_in = fig.get_size_inches()
    fig.set_size_inches(w_in, h_in * (100 - crop) / 100, forward=True)
    fig.canvas.draw()


def save(fig, name):
    line_audit(name)
    audit(fig, name)
    trim(fig)
    path = os.path.join(OUT, name)
    buf = io.BytesIO()
    fig.savefig(buf, format="png", dpi=300, facecolor="white")
    plt.close(fig)
    data = buf.getvalue()
    # Windows 下偶发 EINVAL（杀软/索引器瞬时占句柄），退避重试而不是整批中断
    for attempt in range(6):
        try:
            with open(path, "wb") as fh:
                fh.write(data)
            return
        except OSError as exc:
            if attempt == 5:
                raise
            time.sleep(0.4 * (attempt + 1))
            print("  重试写入 %s（%s）" % (name, exc))


def txt(ax, x, y, s, fs=FS, ha="center", va="center", bold=False,
        color=INK, white=False, rot=0, z=7, style="normal"):
    kw = {}
    if white:
        kw["bbox"] = dict(facecolor="white", edgecolor="none", pad=1.1)
    ax.text(x, y, s, ha=ha, va=va, fontsize=fs, color=color,
            fontweight="bold" if bold else "normal", rotation=rot,
            linespacing=1.3, zorder=z, style=style, **kw)


def rect(ax, x, y, w, h, fc=PROC_FILL, ec=INK, lw=0.8, z=3, ls="-"):
    ax.add_patch(Rectangle((x, y), w, h, facecolor=fc, edgecolor=ec,
                           linewidth=lw, zorder=z, linestyle=ls))


def rbox(ax, x, y, w, h, fc=PROC_FILL, ec=INK, lw=0.8, z=3, r=1.4):
    ax.add_patch(FancyBboxPatch((x, y), w, h,
                                boxstyle=f"round,pad=0,rounding_size={r}",
                                facecolor=fc, edgecolor=ec, linewidth=lw,
                                zorder=z))


def box(ax, x, y, w, h, label, fs=FS, fc=PROC_FILL, ec=INK, lw=0.8,
        bold=False, z=3, pad=0.4):
    rect(ax, x, y, w, h, fc=fc, ec=ec, lw=lw, z=z)
    if label:
        obstacle(x, y, w, h, "框 " + label.replace("\n", " "))
        box_fit(label.replace("\n", " "), w, fs, label.split("\n"),
                inset=1.0, pad=0.5)
        txt(ax, x + w / 2, y + h / 2, label, fs=fs, bold=bold, z=z + 3)


def line(ax, pts, lw=0.8, ls="-", color=INK, z=5):
    xs = [p[0] for p in pts]
    ys = [p[1] for p in pts]
    ax.add_line(Line2D(xs, ys, linewidth=lw, color=color, linestyle=ls,
                       solid_capstyle="butt", zorder=z))


def arrow(ax, p1, p2, style="-|>", ls="-", lw=0.8, color=INK, mut=9,
          z=5):
    ax.add_patch(FancyArrowPatch(p1, p2, arrowstyle=style,
                                 mutation_scale=mut, linewidth=lw,
                                 color=color, linestyle=ls, shrinkA=0,
                                 shrinkB=0, zorder=z,
                                 joinstyle="miter", capstyle="butt"))


def flow(ax, pts, label=None, at=None, ha="center", style="-|>", ls="-",
         fs=FS, lw=0.8, white=True, rot=0, label_dy=3.2, z=5, tag=""):
    """折线数据流；最后一段带箭头，label 放在 at 或最长段中点。"""
    line(ax, pts[:-1], lw=lw, ls=ls, z=z)
    arrow(ax, pts[-2], pts[-1], style=style, ls=ls, lw=lw, z=z)
    reg(pts, tag)
    if label:
        if at is None:
            segs = list(zip(pts[:-1], pts[1:]))
            p1, p2 = max(segs, key=lambda s: abs(s[0][0] - s[1][0]) +
                         abs(s[0][1] - s[1][1]))
            at = ((p1[0] + p2[0]) / 2, (p1[1] + p2[1]) / 2 + label_dy)
        txt(ax, at[0], at[1], label, fs=fs, ha=ha, va="center", white=white,
            rot=rot, z=z + 2)


def store(ax, x, y, w, h, sid, name, fs=FS):
    """Yourdon-DeMarco 数据存储：左端标识格 + 右端开口双线。"""
    idw = 5.2
    obstacle(x, y, w, h, "存储 " + sid)
    line(ax, [(x, y), (x + w, y)], lw=0.8, z=3)
    line(ax, [(x, y + h), (x + w, y + h)], lw=0.8, z=3)
    line(ax, [(x, y), (x, y + h)], lw=0.8, z=3)
    rect(ax, x, y, idw, h, fc=STORE_ID_FILL, lw=0.8, z=4)
    line(ax, [(x + idw, y), (x + idw, y + h)], lw=0.8, z=4)
    txt(ax, x + idw / 2, y + h / 2, sid, fs=fs, bold=True, z=5)
    box_fit("存储 " + sid, w - idw, fs, [name])
    txt(ax, x + idw + (w - idw) / 2, y + h / 2, name, fs=fs, z=5)


def diamond(ax, cx, cy, w, h, label, fs=FS):
    pts = [(cx, cy + h / 2), (cx + w / 2, cy), (cx, cy - h / 2),
           (cx - w / 2, cy)]
    ax.add_patch(Polygon(pts, closed=True, facecolor=PROC_FILL,
                         edgecolor=INK, linewidth=0.8, zorder=4))
    txt(ax, cx, cy, label, fs=fs, z=8)


def cardinal(ax, x, y, s, fs=FS):
    txt(ax, x, y, s, fs=fs, white=True, z=9)


# --------------------------------------------------------------------------
# 走线审计：正交性 / 被实体遮挡 / 连线互交
# --------------------------------------------------------------------------
LINKS = []
OBST = []
EPS = 0.35
MIN_OVERLAP = 0.8
LINE_PROBLEMS = []
BOX_PROBLEMS = []
DIVS = {}


def obstacle(x, y, w, h, name):
    OBST.append((name, x, y, w, h))


def reg(pts, tag=""):
    LINKS.append((tag, [tuple(p[:2]) for p in pts]))


def segs(pts):
    return list(zip(pts[:-1], pts[1:]))


def _vseg(p1, p2):
    return abs(p1[0] - p2[0]) <= EPS


def _fix(p1, p2):
    return p1[0] if _vseg(p1, p2) else p1[1]


def check_diagonal(out):
    for tag, pts in LINKS:
        for p1, p2 in segs(pts):
            if abs(p1[0] - p2[0]) > EPS and abs(p1[1] - p2[1]) > EPS:
                out.append("%s 非正交段 (%.1f,%.1f)-(%0.1f,%.1f)"
                           % (tag, p1[0], p1[1], p2[0], p2[1]))


def check_occlusion(out):
    """连线穿入第三个图元的内部（端点贴边不算）。"""
    for tag, pts in LINKS:
        for p1, p2 in segs(pts):
            for nm, ox, oy, ow, oh in OBST:
                if _vseg(p1, p2):
                    x = p1[0]
                    lo, hi = sorted((p1[1], p2[1]))
                    inside = ox + EPS < x < ox + ow - EPS
                    span = min(hi, oy + oh - EPS) - max(lo, oy + EPS)
                    axis = "竖线 x=%.1f" % x
                else:
                    y = p1[1]
                    lo, hi = sorted((p1[0], p2[0]))
                    inside = oy + EPS < y < oy + oh - EPS
                    span = min(hi, ox + ow - EPS) - max(lo, ox + EPS)
                    axis = "横线 y=%.1f" % y
                if inside and span > MIN_OVERLAP:
                    out.append("%s 穿过 %s（%s，深入 %.1f）"
                               % (tag, nm, axis, span))


def _cross_point(a1, a2, b1, b2):
    """两正交段的内部相交点；共线重叠或端点相碰返回 None。"""
    av = _vseg(a1, a2)
    bv = _vseg(b1, b2)
    if av == bv:
        if _fix(a1, a2) != _fix(b1, b2):
            return None
        if av:
            a = sorted((a1[1], a2[1]))
            b = sorted((b1[1], b2[1]))
        else:
            a = sorted((a1[0], a2[0]))
            b = sorted((b1[0], b2[0]))
        ov = min(a[1], b[1]) - max(a[0], b[0])
        if ov > MIN_OVERLAP:
            return ("overlap", ov)
        return None
    if av:
        x, y = a1[0], b1[1]
        ok = (min(a1[1], a2[1]) + EPS < y < max(a1[1], a2[1]) - EPS
              and min(b1[0], b2[0]) + EPS < x < max(b1[0], b2[0]) - EPS)
    else:
        x, y = b1[0], a1[1]
        ok = (min(a1[0], a2[0]) + EPS < x < max(a1[0], a2[0]) - EPS
              and min(b1[1], b2[1]) + EPS < y < max(b1[1], b2[1]) - EPS)
    return ("cross", x, y) if ok else None


def check_crossing(out):
    for i in range(len(LINKS)):
        for j in range(i + 1, len(LINKS)):
            t1, p1s = LINKS[i]
            t2, p2s = LINKS[j]
            for a1, a2 in segs(p1s):
                for b1, b2 in segs(p2s):
                    r = _cross_point(a1, a2, b1, b2)
                    if not r:
                        continue
                    if r[0] == "cross":
                        out.append("%s × %s 交叉于 (%.1f,%.1f)"
                                   % (t1, t2, r[1], r[2]))
                    else:
                        out.append("%s × %s 共线重叠 %.1f" % (t1, t2, r[1]))


def line_audit(name):
    out = []
    check_diagonal(out)
    check_occlusion(out)
    check_crossing(out)
    LINE_PROBLEMS.append((name, len(LINKS), len(OBST), out))


_MF = None


def text_w(s, fs=FS):
    """字符串宽度换算到画布单位（1 单位 = W_CM/100 ≈ 1.45 mm）。"""
    global _MF
    if _MF is None:
        _MF = plt.figure(figsize=(W_CM / 2.54, 2.0), dpi=300)
        _MF.canvas.draw()
    t = _MF.text(0, 1, s, fontsize=fs)
    bb = t.get_window_extent(renderer=_MF.canvas.get_renderer())
    px_per_unit = _MF.get_size_inches()[0] * 300 / 100.0
    t.remove()
    return bb.width / px_per_unit


def box_fit(name, w, fs, lines, inset=1.5, pad=1.0):
    """图元内文字不得越出左右边框：越界就记进自检，避免靠肉眼发现。"""
    for s in lines:
        need = inset + text_w(s, fs)
        if need > w - pad:
            BOX_PROBLEMS.append(
                "%s 文字超出边框 %.1f 单位：%s" % (name, need - w + pad, s))


# --------------------------------------------------------------------------
# 图 2-1 顶层数据流图
# --------------------------------------------------------------------------
def fig_context():
    fig, ax = canvas(9.0)

    rbox(ax, 38, 20, 24, 60, fc="white", lw=1.0, r=1.8, z=3)
    obstacle(38, 20, 24, 60, "系统边界")
    txt(ax, 50, 50, "生鲜电商平台\n（Web 系统）", bold=True)

    for name, x, yc in [("顾客", 1, 74), ("商家", 1, 50),
                        ("平台运营", 1, 26), ("配送员", 82, 68),
                        ("系统管理员", 82, 32)]:
        box(ax, x, yc - 5, 17, 10, name, fc="white")

    def pair(cy, left, req, resp):
        x0, x1 = (18, 38) if left else (82, 62)
        flow(ax, [(x0, cy + 4), (x1, cy + 4)], None)
        txt(ax, (x0 + x1) / 2, cy + 9.4, req)
        flow(ax, [(x1, cy - 4), (x0, cy - 4)], None)
        txt(ax, (x0 + x1) / 2, cy - 9.4, resp)

    pair(74, True, "浏览/下单", "订单/物流")
    pair(50, True, "商品/库存", "经营数据")
    pair(26, True, "审核/配置", "审核队列")
    pair(68, False, "任务查询", "派单信息")
    pair(32, False, "用户/参数", "安全告警")

    save(fig, "fig2-1.png")


# --------------------------------------------------------------------------
# 图 2-2 零层数据流图
# --------------------------------------------------------------------------
def hop(ax, x, y, r=1.2):
    """两线正交交叉处的跳线：先盖白圆，再把被穿越的横线补回。"""
    ax.add_patch(Ellipse((x, y), 2 * r, 2 * r, facecolor="white",
                         edgecolor="none", zorder=6))
    line(ax, [(x - r, y), (x + r, y)], lw=0.8, z=6.5)


def proc(ax, x, y, label, w=24):
    rbox(ax, x, y, w, 7, fc="white", lw=0.8, r=1.6, z=3)
    obstacle(x, y, w, 7, "加工 " + label)
    box_fit("加工 " + label, w, FS, label.split("\n"), inset=2.2)
    txt(ax, x + w / 2, y + 3.5, label, z=6)


def fig_level1():
    fig, ax = canvas(14.5)

    rect(ax, 8, 20, 89, 68, fc="none", ec=INK, lw=0.8)
    txt(ax, 52, 16.8, "生鲜电商平台（第 1 层）", bold=True)

    for name, x, y, w in [("顾客", 13, 91, 17), ("平台运营", 71, 91, 17),
                          ("商家", 2, 55, 8), ("配送员", 2, 7, 9.5),
                          ("系统管理员", 13, 7, 17)]:
        box(ax, x, y, w, 7, name, fc="white")

    proc(ax, 13, 78, "1.1 商品管理", w=22)
    proc(ax, 13, 55, "1.2 批次与采购", w=22)
    proc(ax, 13, 32, "1.4 冷链履约", w=22)
    proc(ax, 41, 78, "1.3 订单交易")
    proc(ax, 41, 55, "2.2 会员积分")
    proc(ax, 41, 32, "3.1 系统管理")
    proc(ax, 71, 78, "2.1 营销管理")
    proc(ax, 71, 55, "2.3 售后处理")
    proc(ax, 71, 32, "2.4 经营分析")

    for sid, name, x, y, w in [("D1", "商品/分类", 13, 69, 22),
                               ("D2", "批次/库存", 13, 46, 22),
                               ("D6", "温控/运单", 13, 23, 22),
                               ("D3", "订单/售后", 41, 69, 24),
                               ("D5", "用户/积分", 41, 46, 24),
                               ("D4", "营销/券", 71, 69, 24)]:
        store(ax, x, y, w, 5, sid, name)

    for x, py, sx, lx in [(31, 78, 74, 32.6), (31, 55, 51, 32.6),
                          (31, 32, 28, 32.6), (60, 78, 74, 61.6),
                          (60, 55, 51, 61.6), (89, 78, 74, 90.6)]:
        flow(ax, [(x, py), (x, sx)], "读写", at=(lx, (py + sx) / 2 - 0.6),
             ha="left")

    flow(ax, [(21, 91), (21, 85)], "浏览检索", at=(19.4, 88), ha="right")
    flow(ax, [(27, 91), (27, 89.5), (50, 89.5), (50, 85)], "下单支付",
         at=(41.5, 90.9))
    flow(ax, [(44, 85), (44, 87), (24, 87), (24, 91)], "订单状态",
         at=(37.5, 86.4))
    flow(ax, [(77, 91), (77, 85)], "活动配置", at=(78.6, 88), ha="left")

    flow(ax, [(4, 62), (4, 81.5), (13, 81.5)], "上架商品", at=(5.6, 72),
         rot=90)
    flow(ax, [(13, 58), (10, 58)], "缺货预警", at=(11.6, 66), rot=90)
    flow(ax, [(4, 55), (4, 37), (13, 37)], "发货指令", at=(2.4, 46),
         rot=90)
    flow(ax, [(6, 14), (6, 34), (13, 34)], "取货送达", at=(7.8, 24), rot=90)
    flow(ax, [(21.5, 14), (21.5, 18.5), (99, 18.5), (99, 33.5), (95, 33.5)],
         "用户参数", at=(97.4, 26), rot=90)
    flow(ax, [(95, 37), (98, 37), (98, 94.5), (88, 94.5)], "经营报表",
         at=(96.4, 66), rot=90)

    flow(ax, [(41, 80), (38, 80), (38, 58.5), (35, 58.5)], "扣减库存",
         at=(36.4, 65.5), rot=90)
    flow(ax, [(35, 57), (37, 57), (37, 34), (35, 34)], "批次温区",
         at=(38.6, 45.5), rot=90)
    flow(ax, [(65, 81), (67, 81), (67, 58.5), (65, 58.5)], "累加积分",
         at=(68.6, 70), rot=90)
    flow(ax, [(71, 58.5), (69, 58.5), (69, 82.5), (65, 82.5)], "售后退款",
         at=(70.6, 48), rot=90)

    save(fig, "fig2-2.png")


# --------------------------------------------------------------------------
# 图 3-1 技术架构图
# --------------------------------------------------------------------------
def fig_arch():
    fig, ax = canvas(9.4)

    bands = [
        ("客户端层", ["浏览器", "移动端", "大字版"]),
        ("表现层", ["Vue 3", "Router", "Pinia", "ECharts"]),
        ("接入层", ["Axios", "JWT 令牌", "角色鉴权", "HTTPS"]),
        ("应用层", ["Controller", "Service", "Mapper", "定时任务"]),
        ("组件层", ["SimpleCache", "Redis 可选", "MQTT 预留", "日志监控"]),
        ("数据层", ["MySQL 8.0", "文件存储", "迁移脚本"]),
    ]
    n = len(bands)
    gap = 2.4
    bh = (100 - gap * (n + 1)) / n
    for i, (label, items) in enumerate(bands):
        y = 100 - gap - (i + 1) * (bh + gap)
        rect(ax, 3, y, 16, bh, fc=BAND_FILL, ec=INK, lw=0.8)
        txt(ax, 11, y + bh / 2, label, bold=True, z=6)
        rect(ax, 19, y, 78, bh, fc="white", ec=INK, lw=0.8)
        m = len(items)
        ig = 1.8
        bw = (78 - ig * (m + 1)) / m
        for k, it in enumerate(items):
            bx = 19 + ig + k * (bw + ig)
            rect(ax, bx, y + bh * 0.16, bw, bh * 0.68, fc="white",
                 ec=INK, lw=0.7, z=4)
            txt(ax, bx + bw / 2, y + bh / 2, it, z=6)
        if i < n - 1:
            line(ax, [(3, y - gap / 2), (97, y - gap / 2)], lw=0.5,
                 ls=(0, (3, 3)), color=GRAY, z=2)

    save(fig, "fig3-1.png")


# --------------------------------------------------------------------------
# 图 3-2 系统实体及属性图（Chen 属性气泡，径向布局，同参考文献版式：
# 实体矩形居中，属性椭圆围绕四周，直线连接）
# --------------------------------------------------------------------------
def fig_entities():
    fig, ax = canvas(19.0)

    cols = [16.65, 50.0, 83.35]
    rows = [87.5, 62.5, 37.5, 12.5]
    bw, bh = 12.4, 4.8          # 实体矩形
    ew, eh = 15.2, 3.6          # 属性椭圆
    # 各属性数对应的椭圆槽位（相对实体中心），自上顺时针铺开
    SLOTS = {
        4: [(-8.4, 5.4), (8.4, 5.4), (-8.4, -5.4), (8.4, -5.4)],
        5: [(0, 9.6), (-8.4, 5.4), (8.4, 5.4), (-8.4, -5.4), (8.4, -5.4)],
        6: [(0, 9.6), (-8.4, 5.4), (8.4, 5.4), (0, -9.6),
            (-8.4, -5.4), (8.4, -5.4)],
    }
    data = [
        ("用户", ["用户ID", "手机号", "昵称", "角色", "账号状态", "会员等级"]),
        ("商家", ["商家ID", "用户ID", "店铺名称", "联系电话", "审核状态",
                  "账户余额"]),
        ("销售订单", ["订单ID", "订单号", "用户ID", "商家ID", "订单状态",
                      "支付金额"]),
        ("商品", ["商品ID", "商品名称", "售价", "库存量", "温区", "保质期"]),
        ("商品批次", ["批次ID", "批次号", "商品ID", "可用数量", "到期时间"]),
        ("采购单", ["采购单ID", "采购单号", "供应商ID", "商品ID", "采购数量",
                    "单据状态"]),
        ("订单明细", ["明细ID", "订单ID", "商品ID", "成交单价", "数量"]),
        ("支付单", ["支付单ID", "订单ID", "支付渠道", "支付金额", "支付状态"]),
        ("售后工单", ["工单ID", "订单ID", "售后类型", "申请金额", "处理状态",
                      "SLA时限"]),
        ("商品分类", ["分类ID", "分类名称", "父分类ID", "排序"]),
        ("库存流水", ["流水ID", "商品ID", "批次ID", "变动数量", "业务类型"]),
        ("供应商", ["供应商ID", "名称", "信用代码", "许可证号", "资质有效期",
                    "资质状态"]),
    ]
    for i, (name, attrs) in enumerate(data):
        cx, cy = cols[i % 3], rows[i // 3]
        slots = SLOTS[len(attrs)]

        obstacle(cx - bw / 2, cy - bh / 2, bw, bh, "实体 " + name)
        box_fit("实体 " + name, bw, FS, [name], inset=0.8)
        rect(ax, cx - bw / 2, cy - bh / 2, bw, bh, fc="white", lw=0.9, z=4)
        txt(ax, cx, cy, name, bold=True, z=6)

        for attr, (sx, sy) in zip(attrs, slots):
            ex, ey = cx + sx, cy + sy
            # 实体边框出发点到椭圆边框接入点，两点间 straight 连线
            L = math.hypot(sx, sy)
            ux, uy = sx / L, sy / L
            sr = min(bw / 2 / abs(ux) if ux else 1e9,
                     bh / 2 / abs(uy) if uy else 1e9)
            se = 1.0 / math.sqrt((ux / (ew / 2)) ** 2 + (uy / (eh / 2)) ** 2)
            p1 = (cx + ux * sr, cy + uy * sr)
            p2 = (ex - ux * se, ey - uy * se)
            line(ax, [p1, p2], lw=0.6, z=1)
            obstacle(ex - ew / 2, ey - eh / 2, ew, eh, "属性 " + attr)
            box_fit("属性 " + attr, ew, FS, [attr], inset=1.2)
            ax.add_patch(Ellipse((ex, ey), ew, eh, facecolor="white",
                                 edgecolor=INK, linewidth=0.6, zorder=3))
            txt(ax, ex, ey, attr, z=5)

    save(fig, "fig3-2.png")


# --------------------------------------------------------------------------
# 图 3-3 系统全局 E-R 图（Chen 矩形-菱形-椭圆）
# --------------------------------------------------------------------------
def fig_er():
    fig, ax = canvas(13.2)
    W, H = 15.0, 8.0
    DW, DH = 10.0, 7.0

    ents = {
        "用户": (1.5, 82), "销售订单": (28, 82), "支付单": (54.5, 82),
        "商家": (1.5, 33), "订单明细": (28, 57.5), "商品": (28, 33),
        "采购单": (54.5, 8.5), "商品批次": (54.5, 57.5),
        "库存流水": (80, 33), "商品分类": (28, 8.5),
        "售后工单": (80, 57.5), "供应商": (80, 8.5),
    }
    for name, (x, y) in ents.items():
        rect(ax, x, y, W, H, fc="white", lw=0.9, z=2)
        txt(ax, x + W / 2, y + H / 2, name, bold=True, z=6)
        obstacle(x, y, W, H, "实体 " + name)

    def rhom_point(c, toward, a=DW / 2, b=DH / 2):
        dx, dy = toward[0] - c[0], toward[1] - c[1]
        if abs(dx) <= EPS or abs(dy) <= EPS:
            if abs(dx) > abs(dy):
                return (c[0] + math.copysign(a, dx), c[1])
            return (c[0], c[1] + math.copysign(b, dy))
        d = math.hypot(dx, dy)
        s = 1.0 / (abs(dx / d) / a + abs(dy / d) / b)
        return (c[0] + dx / d * s, c[1] + dy / d * s)

    def card(p, nxt, s):
        """基数贴实体端：横线放线上方，竖线放线右侧，均避开菱形。"""
        dx, dy = nxt[0] - p[0], nxt[1] - p[1]
        if abs(dx) >= abs(dy):
            txt(ax, p[0] + math.copysign(2.2, dx), p[1] + 3.0, s,
                white=True, z=8)
        else:
            txt(ax, p[0] + 3.0, p[1] + math.copysign(2.2, dy), s,
                white=True, z=8)

    def rel_link(pts, dpos, rel, ca, cb, tag):
        """pts 为正交折线，dpos 是落在折线上的菱形中心。"""
        i = pts.index(dpos)
        chline(ax, pts[:i] + [rhom_point(dpos, pts[i - 1])],
               tag="%s·%s" % (tag, ca))
        card(pts[0], pts[1], ca)
        diamond(ax, dpos[0], dpos[1], DW, DH, rel)
        obstacle(dpos[0] - DW / 2, dpos[1] - DH / 2, DW, DH, "关系 " + rel)
        chline(ax, [rhom_point(dpos, pts[i + 1])] + pts[i + 1:],
               tag="%s·%s" % (tag, cb))
        card(pts[-1], pts[-2], cb)

    rel_link([(16.5, 86), (22.25, 86), (28, 86)], (22.25, 86),
             "下单", "1", "n", "用户-销售订单")
    rel_link([(43, 86), (48.75, 86), (54.5, 86)], (48.75, 86),
             "支付", "1", "1", "销售订单-支付单")
    rel_link([(35.5, 82), (35.5, 73.75), (35.5, 65.5)], (35.5, 73.75),
             "包含", "1", "n", "销售订单-订单明细")
    rel_link([(35.5, 57.5), (35.5, 49.25), (35.5, 41)], (35.5, 49.25),
             "对应", "n", "1", "订单明细-商品")
    rel_link([(43, 61.5), (48.75, 61.5), (54.5, 61.5)], (48.75, 61.5),
             "关联", "m", "n", "订单明细-商品批次")
    rel_link([(43, 37), (50, 37), (50, 44), (50, 49.25), (50, 54),
              (56, 54), (56, 57.5)], (50, 49.25),
             "拥有", "1", "n", "商品-商品批次")
    rel_link([(35.5, 33), (35.5, 24.5), (35.5, 16.5)], (35.5, 24.5),
             "属于", "n", "1", "商品-商品分类")
    rel_link([(16.5, 37), (22.25, 37), (28, 37)], (22.25, 37),
             "销售", "1", "n", "商家-商品")
    rel_link([(62, 57.5), (62, 37), (62, 16.5)], (62, 37),
             "入库", "n", "1", "商品批次-采购单")
    rel_link([(67, 57.5), (67, 49), (77.25, 49), (87.5, 49), (87.5, 41)],
             (77.25, 49), "记账", "1", "n", "商品批次-库存流水")
    rel_link([(69.5, 12.5), (74.75, 12.5), (80, 12.5)], (74.75, 12.5),
             "供货", "n", "1", "采购单-供应商")
    rel_link([(9, 82), (9, 59.5), (9, 41)], (9, 59.5),
             "隶属", "1", "1", "用户-商家")
    rel_link([(42, 82), (42, 71), (59, 71), (77, 71), (77, 61.5),
              (80, 61.5)], (59, 71),
             "发起", "1", "n", "销售订单-售后工单")
    rel_link([(9, 33), (9, 3.6), (33.5, 3.6), (58, 3.6), (58, 8.5)],
             (33.5, 3.6), "采购", "1", "n", "商家-采购单")

    save(fig, "fig3-3.png")


# --------------------------------------------------------------------------
# UML 类图基础
# --------------------------------------------------------------------------
def uml_class(ax, x, y_top, w, name, attrs=(), methods=(), kind="class",
              fs=FS, name_fs=FS, lh=3.4):
    lines = name.count("\n") + 1
    hdr = lh * lines + 3.0
    h_attr = lh * len(attrs) + 2.8 if attrs else 1.8
    if kind == "interface":
        h_attr += lh + 1.2
    h_meth = lh * len(methods) + 2.8 if methods else 1.8
    total = hdr + h_attr + h_meth
    y = y_top - total

    box_fit(name.replace("\n", " "), w, fs,
            ["+ " + a for a in attrs] + ["+ " + m for m in methods])
    box_fit(name.replace("\n", " "), w, name_fs, name.split("\n"),
            inset=1.0)
    rect(ax, x, y, w, total, fc="white", lw=0.8, z=7)
    rect(ax, x, y_top - hdr, w, hdr, fc=HDR_FILL, lw=0.8, z=7)
    obstacle(x, y, w, total, "类 " + name.replace("\n", " "))
    DIVS[(x, y, w, total)] = [y_top - hdr, y_top - hdr - h_attr]
    line(ax, [(x, y_top - hdr), (x + w, y_top - hdr)], lw=0.8, z=8)
    line(ax, [(x, y_top - hdr - h_attr),
              (x + w, y_top - hdr - h_attr)], lw=0.8, z=8)
    txt(ax, x + w / 2, y_top - hdr / 2, name, fs=name_fs, bold=True, z=9)

    cy = y_top - hdr - 2.0
    if kind == "interface":
        txt(ax, x + w / 2, cy, "«interface»", style="italic", z=9)
        cy -= lh + 1.2
    for a in attrs:
        txt(ax, x + 1.5, cy, "+ " + a, fs=fs, ha="left", z=9)
        cy -= lh
    cy = y_top - hdr - h_attr - 2.0
    for m in methods:
        txt(ax, x + 1.5, cy, "+ " + m, fs=fs, ha="left", z=9)
        cy -= lh
    return (x, y, w, total)


def uml_link_pts(ax, p1, p2, kind="assoc"):
    if kind == "real":
        d = math.hypot(p2[0] - p1[0], p2[1] - p1[1])
        ux, uy = (p2[0] - p1[0]) / d, (p2[1] - p1[1]) / d
        base = (p2[0] - ux * 3.2, p2[1] - uy * 3.2)
        line(ax, [p1, base], lw=0.8, ls=(0, (4, 3)), z=5)
        tri = [(p2[0], p2[1]), (base[0] - uy * 1.5, base[1] + ux * 1.5),
               (base[0] + uy * 1.5, base[1] - ux * 1.5)]
        ax.add_patch(Polygon(tri, closed=True, facecolor="white",
                             edgecolor=INK, linewidth=0.8, zorder=6))
    else:
        dashed = kind == "dep"
        arrow(ax, p1, p2, style="->", ls=(0, (4, 3)) if dashed else "-",
              lw=0.8, mut=8, z=5)


def vlink(ax, pts, kind="assoc", lw=0.8, z=5, tag=""):
    """正交折线 + 末端 UML 终止符（assoc 实线开箭头 / dep 虚线 / real 虚线空心三角）。"""
    line(ax, pts[:-1], lw=lw, ls=(0, (4, 3)) if kind in ("dep", "real") else "-",
         z=z)
    uml_link_pts(ax, pts[-2], pts[-1], kind)
    reg(pts, tag)


def edge(r, side, v):
    """类框某条边上的取点：L/R 传 y，T/B 传 x。"""
    x, y, w, h = r
    return {"L": (x, v), "R": (x + w, v), "T": (v, y + h), "B": (v, y)}[side]


def bandy(ra, rb, step=3.2, clear=2.2):
    """同行水平连线的 y：在重叠带内找一条不压属性/操作分隔线的走线。"""
    lo = max(ra[1], rb[1]) + clear
    hi = min(ra[1] + ra[3], rb[1] + rb[3]) - clear
    ds = DIVS.get(tuple(ra), []) + DIVS.get(tuple(rb), [])
    mid = (lo + hi) / 2.0
    k = 0
    while lo + step * k <= hi or hi - step * k >= lo:
        for y in ([mid] if k == 0 else [mid + step * k, mid - step * k]):
            if lo <= y <= hi and all(abs(y - d) > clear for d in ds):
                return y
        k += 1
    return mid


def xover(ra, rb):
    """两个类框水平重叠带的中线，用于同列之间的竖直接线。"""
    return (max(ra[0], rb[0]) + min(ra[0] + ra[2], rb[0] + rb[2])) / 2.0


def chline(ax, pts, lw=0.6, z=1, tag=""):
    """E-R / 属性无向连线，走直角。"""
    line(ax, pts, lw=lw, z=z)
    reg(pts, tag)


# --------------------------------------------------------------------------
# 图 4-1 商品新增功能类关系图
# --------------------------------------------------------------------------
def fig41():
    """商品新增：正文点名的 9 个类全部上图，行数按 createProduct 真实调用铺开。"""
    fig, ax = canvas(17.0)
    B = {}
    CW = 30.0
    X = [1.5, 34.5, 67.5]
    LH = 3.0
    T1, T2, T3 = 99, 63.7, 22.6

    B["Controller"] = uml_class(
        ax, X[0], T1, CW, "Merchant\nConsoleController", (),
        ["create(form)", "update(id, form)", "setStatus(id)"], lh=LH)
    B["Service"] = uml_class(
        ax, X[1], T1, CW, "Merchant\nConsoleService", (),
        ["createProduct(f)", "updateProduct(i, f)", "setStatus(i, s)"],
        kind="interface", lh=LH)
    B["Form"] = uml_class(
        ax, X[2], T1, CW, "Merchant\nProductForm",
        ["name: String", "categoryId: Long", "price: BigDecimal",
         "tempZone: String"], (), lh=LH)
    B["Impl"] = uml_class(
        ax, X[0], T2, CW, "Merchant\nConsoleServiceImpl",
        ["productMapper", "categoryMapper", "batchStockService",
         "stockLogService"], ["createProduct(f)"], lh=LH)
    B["Mapper"] = uml_class(
        ax, X[1], T2, CW, "ProductMapper", (),
        ["insert(p): int", "selectById(id)", "updateById(p): int"],
        kind="interface", lh=LH)
    B["Product"] = uml_class(
        ax, X[2], T2, CW, "Product",
        ["id: Long", "merchantId: Long", "price: BigDecimal",
         "tempZone: String"], (), lh=LH)
    B["StockLog"] = uml_class(
        ax, X[0], T3, CW, "StockLogService", (), ["record(...)"],
        kind="interface", lh=LH)
    B["BatchStock"] = uml_class(
        ax, X[1], T3, 33.5, "BatchStockService", (),
        ["syncManualStock(...)"], kind="interface", lh=LH)
    B["Category"] = uml_class(
        ax, 70.0, T3, 27.5, "Category",
        ["id: Long", "name: String", "parentId: Long"], (), lh=LH)

    C, S, F = B["Controller"], B["Service"], B["Form"]
    I, M, P = B["Impl"], B["Mapper"], B["Product"]
    L, K, G = B["StockLog"], B["BatchStock"], B["Category"]
    lane = (I[1] + I[3] + S[1]) / 2.0

    vlink(ax, [edge(C, "R", bandy(C, S)), edge(S, "L", bandy(C, S))],
          tag="Controller→Service")
    vlink(ax, [edge(S, "R", bandy(S, F)), edge(F, "L", bandy(S, F))],
          kind="dep", tag="Service⇢Form")
    vlink(ax, [edge(I, "T", 25.0), (25.0, lane), (49.5, lane),
               edge(S, "B", 49.5)], kind="real", tag="Impl realize Service")
    vlink(ax, [edge(I, "R", bandy(I, M)), edge(M, "L", bandy(I, M))],
          tag="Impl→Mapper")
    vlink(ax, [edge(M, "R", bandy(M, P)), edge(P, "L", bandy(M, P))],
          tag="Mapper→Product")
    vlink(ax, [edge(C, "B", xover(C, I)), edge(I, "T", xover(C, I))],
          tag="Controller→Impl")
    vlink(ax, [edge(I, "B", 16.5), edge(L, "T", 16.5)],
          tag="Impl→StockLog")
    vlink(ax, [edge(I, "B", 27.0), (27.0, 26.5), (49.5, 26.5),
               edge(K, "T", 49.5)], tag="Impl→BatchStock")
    vlink(ax, [edge(P, "B", 82.5), edge(G, "T", 82.5)],
          tag="Product→Category")

    save(fig, "fig4-1.png")


# --------------------------------------------------------------------------
# 图 4-2 完成入库功能类关系图
# --------------------------------------------------------------------------
def fig42():
    """完成入库：Impl 居中，向下扇出三个真实协作类，资质准入的 SupplierMapper 上图。"""
    fig, ax = canvas(17.0)
    B = {}
    CW = 30.0
    X = [1.5, 34.5, 67.5]
    LH = 3.0
    T1, T2, T3 = 99, 66.8, 25.8

    B["Controller"] = uml_class(
        ax, X[0], T1, CW, "Purchase\nController", (),
        ["create(form)", "receive(u, id)", "cancel(u, id)"], lh=LH)
    B["Service"] = uml_class(
        ax, X[1], T1, CW, "PurchaseService", (),
        ["create(u, f)", "receive(u, id)", "cancel(u, id)"],
        kind="interface", lh=LH)
    B["StockLog"] = uml_class(
        ax, X[2], T1, CW, "StockLogService", (), ["record(...)"],
        kind="interface", lh=LH)
    B["PO"] = uml_class(
        ax, X[0], T2, CW, "PurchaseOrder",
        ["id: Long", "purchaseNo: String", "supplierId: Long",
         "status: String"], (), lh=LH)
    B["Impl"] = uml_class(
        ax, X[1], T2, CW, "Purchase\nServiceImpl",
        ["purchaseOrderMapper", "supplierMapper", "productMapper",
         "batchStockService"], ["receive(u, id)", "create(u, f)"], lh=LH)
    B["POMapper"] = uml_class(
        ax, X[0], T3, CW, "PurchaseOrderMapper", (),
        ["insert(po): int", "selectById(id)", "updateCas(id)"],
        kind="interface", lh=LH)
    B["Batch"] = uml_class(
        ax, X[1], T3, 33.5, "BatchStockService", (),
        ["createFromPurchase(po)"], kind="interface", lh=LH)
    B["SupplierMapper"] = uml_class(
        ax, 70.0, T3, 27.5, "SupplierMapper", (), ["selectById(id)"],
        kind="interface", lh=LH)

    C, S, L = B["Controller"], B["Service"], B["StockLog"]
    O, I = B["PO"], B["Impl"]
    M, K, Q = B["POMapper"], B["Batch"], B["SupplierMapper"]

    vlink(ax, [edge(C, "R", bandy(C, S)), edge(S, "L", bandy(C, S))],
          tag="Controller→Service")
    vlink(ax, [edge(I, "T", 49.5), edge(S, "B", 49.5)], kind="real",
          tag="Impl realize Service")
    vlink(ax, [edge(I, "T", 56.0), (56.0, 71.0), (82.5, 71.0),
               edge(L, "B", 82.5)], tag="Impl→StockLog")
    vlink(ax, [edge(I, "B", 44.0), (44.0, 30.0), (20.0, 30.0),
               edge(M, "T", 20.0)], tag="Impl→POMapper")
    vlink(ax, [edge(I, "B", 49.5), edge(K, "T", 49.5)], tag="Impl→Batch")
    vlink(ax, [edge(I, "B", 56.0), (56.0, 30.0), (82.5, 30.0),
               edge(Q, "T", 82.5)], tag="Impl→SupplierMapper")
    vlink(ax, [edge(M, "T", 8.0), edge(O, "B", 8.0)],
          tag="POMapper→PurchaseOrder")

    save(fig, "fig4-2.png")


# --------------------------------------------------------------------------
# 图 4-4 订单支付类关系图
# --------------------------------------------------------------------------
def fig44():
    """订单支付：Impl 依赖的三类协作对象（两张 Mapper + 事件发布口）与确认落账处理器全部上图。"""
    fig, ax = canvas(17.0)
    B = {}
    CW = 30.0
    X = [1.5, 34.5, 67.5]
    LH = 3.0
    T1, T2, T3 = 99, 63.8, 25.8

    B["Controller"] = uml_class(
        ax, X[0], T1, CW, "Payment\nController", (),
        ["create(form)", "confirm(payNo)", "get(payNo)"], lh=LH)
    B["Service"] = uml_class(
        ax, X[1], T1, CW, "PaymentService", (),
        ["create(u, oid)", "confirmMock(u, no)", "getByPayNo(u, no)"],
        kind="interface", lh=LH)
    B["Form"] = uml_class(
        ax, X[2], T1, CW, "CreatePayForm", ["orderId: Long"], (), lh=LH)
    B["Payment"] = uml_class(
        ax, X[0], T2, CW, "Payment",
        ["id: Long", "payNo: String", "orderId: Long", "status: String"], (),
        lh=LH)
    B["Impl"] = uml_class(
        ax, X[1], T2, CW, "Payment\nServiceImpl",
        ["paymentMapper", "orderMapper", "eventPublisher"],
        ["confirmMock(u, no)"], lh=LH)
    B["Processor"] = uml_class(
        ax, X[2], T2, CW, "PaymentConfirm\nProcessor",
        ["paymentMapper", "orderMapper", "salesDailyMapper"],
        ["process(u, no)"], lh=LH)
    B["PayMapper"] = uml_class(
        ax, X[0], T3, CW, "PaymentMapper", (),
        ["selectOne(w)", "update(null, w)", "insert(p): int"],
        kind="interface", lh=LH)
    B["OrderMapper"] = uml_class(
        ax, X[1], T3, CW, "OrderMapper", (),
        ["selectById(id)", "updateById(o): int"], kind="interface", lh=LH)
    B["Publisher"] = uml_class(
        ax, X[2], T3, CW, "PaymentEvent\nPublisher", (),
        ["publishConfirmed(p)"], lh=LH)

    C, S, F = B["Controller"], B["Service"], B["Form"]
    Y, I, K = B["Payment"], B["Impl"], B["Processor"]
    M, O, E = B["PayMapper"], B["OrderMapper"], B["Publisher"]

    vlink(ax, [edge(C, "R", bandy(C, S)), edge(S, "L", bandy(C, S))],
          tag="Controller→Service")
    vlink(ax, [edge(S, "R", bandy(S, F)), edge(F, "L", bandy(S, F))],
          kind="dep", tag="Service⇢Form")
    vlink(ax, [edge(I, "T", 49.5), edge(S, "B", 49.5)], kind="real",
          tag="Impl realize Service")
    vlink(ax, [edge(I, "L", bandy(I, Y)), edge(Y, "R", bandy(I, Y))],
          tag="Impl→Payment")
    vlink(ax, [edge(I, "R", bandy(I, K)), edge(K, "L", bandy(I, K))],
          kind="dep", tag="Impl⇢Processor")
    vlink(ax, [edge(I, "B", 44.0), (44.0, 31.5), (16.5, 31.5),
               edge(M, "T", 16.5)], tag="Impl→PaymentMapper")
    vlink(ax, [edge(I, "B", 49.5), edge(O, "T", 49.5)], tag="Impl→OrderMapper")
    vlink(ax, [edge(I, "B", 56.0), (56.0, 31.5), (82.5, 31.5),
               edge(E, "T", 82.5)], kind="dep", tag="Impl⇢Publisher")
    vlink(ax, [edge(M, "T", 8.0), edge(Y, "B", 8.0)],
          tag="PaymentMapper→Payment")

    save(fig, "fig4-4.png")


# --------------------------------------------------------------------------
# 时序图底层
# --------------------------------------------------------------------------
def seq_header(ax, x, y_top, name, w=13.0, h=8.5, fs=FS, bottom=2.0):
    rect(ax, x - w / 2, y_top - h, w, h, fc="white", lw=0.8, z=6)
    obstacle(x - w / 2, y_top - h, w, h, "生命线 " + name.replace("\n", " "))
    box_fit(name.replace("\n", " "), w, fs, name.split("\n"), inset=1.0,
            pad=0.5)
    txt(ax, x, y_top - h / 2, name, fs=fs, z=9)
    line(ax, [(x, y_top - h), (x, bottom)], lw=0.55,
         ls=(0, (1.6, 2.0)), color=LIFELINE, z=1)


def seq_actor(ax, x, y_head, label, bottom=2.0):
    ax.add_patch(Ellipse((x, y_head), 2.8, 2.8 * W_CM / H_CM,
                         facecolor="white", edgecolor=INK, linewidth=0.8,
                         zorder=6))
    obstacle(x - 2.1, y_head - 8.4, 4.2, 9.8, "参与者 " + label)
    line(ax, [(x, y_head - 1.4), (x, y_head - 5.8)], lw=0.8, z=6)
    line(ax, [(x - 2.1, y_head - 3.5), (x + 2.1, y_head - 3.5)], lw=0.8, z=6)
    line(ax, [(x, y_head - 5.8), (x - 1.9, y_head - 8.4)], lw=0.8, z=6)
    line(ax, [(x, y_head - 5.8), (x + 1.9, y_head - 8.4)], lw=0.8, z=6)
    txt(ax, x, y_head - 10.8, label, white=True, z=9)
    line(ax, [(x, y_head - 8.4), (x, bottom)], lw=0.55,
         ls=(0, (1.6, 2.0)), color=LIFELINE, z=1)


def seq_msg(ax, x1, x2, y, label="", ret=False, fs=FS, dy=2.1, lx=None,
            tag=""):
    arrow(ax, (x1, y), (x2, y), style="->" if ret else "-|>",
          ls=(0, (3.2, 2.4)) if ret else "-", lw=0.7, mut=8, z=5)
    reg([(x1, y), (x2, y)], tag or ("消息 " + label if label else "消息"))
    if label:
        txt(ax, (x1 + x2) / 2 if lx is None else lx, y + dy, label,
            fs=fs, white=True, z=8)


def seq_self(ax, x, y, label, fs=FS, w=9.0, h=3.6, tag=""):
    pts = [(x + 0.5, y), (x + w, y), (x + w, y - h), (x + 0.5, y - h)]
    line(ax, pts[:-1], lw=0.7, z=5)
    arrow(ax, pts[-2], pts[-1], style="-|>", lw=0.7, mut=7, z=5)
    reg(pts, tag or ("自消息 " + label))
    txt(ax, x + w / 2 + 1.0, y + 1.7, label, fs=fs, white=True, z=8)


def seq_bar(ax, x, y_top, y_bot, w=1.4):
    rect(ax, x - w / 2, y_bot, w, y_top - y_bot, fc="white", lw=0.6, z=6)


def seq_frame(ax, x0, x1, y_top, y_bot, kind="opt", guards=(), dividers=(),
              tw=11.5, th=5.6):
    rect(ax, x0, y_bot, x1 - x0, y_top - y_bot, fc="none", lw=0.7, z=5.5)
    tab = [(x0, y_top), (x0 + tw, y_top), (x0 + tw, y_top - th + 1.0),
           (x0 + tw - 1.0, y_top - th), (x0, y_top - th)]
    ax.add_patch(Polygon(tab, closed=True, facecolor="white",
                         edgecolor=INK, linewidth=0.7, zorder=5.6))
    txt(ax, x0 + tw / 2, y_top - th / 2 - 0.4, kind, z=9)
    for y in dividers:
        line(ax, [(x0, y), (x1, y)], lw=0.6, ls=(0, (3, 2.5)), z=5.5)
        reg([(x0, y), (x1, y)], "框分隔线")
    for a, b in [((x0, y_bot), (x1, y_bot)), ((x0, y_top), (x1, y_top)),
                 ((x0, y_bot), (x0, y_top)), ((x1, y_bot), (x1, y_top))]:
        reg([a, b], "框边框")
    for gx, gy, g in guards:
        txt(ax, gx, gy, g, white=True, z=9)


# --------------------------------------------------------------------------
# 图 4-3 采购入库时序图
# --------------------------------------------------------------------------
def fig43():
    fig, ax = canvas(16.0)
    actor, ctrl, svc, po, prod, batch, log = (
        6.0, 20.0, 34.0, 48.0, 62.0, 76.0, 90.0)

    seq_actor(ax, actor, 96.5, "商家")
    for x, name in [(ctrl, "控制层"), (svc, "服务层"),
                    (po, "采购\nMapper"), (prod, "商品\nMapper"),
                    (batch, "批次服务"), (log, "流水服务")]:
        seq_header(ax, x, 99, name)

    seq_bar(ax, ctrl, 84.0, 6.0)
    seq_bar(ax, svc, 80.0, 10.0)
    seq_bar(ax, po, 76.0, 72.0)
    seq_bar(ax, po, 50.6, 46.6)
    seq_bar(ax, prod, 66.0, 62.0)
    seq_bar(ax, prod, 38.5, 34.5)
    seq_bar(ax, batch, 30.0, 26.0)
    seq_bar(ax, log, 20.0, 16.5)

    seq_msg(ax, actor, ctrl, 84.0, "入库", lx=15.0)
    seq_msg(ax, ctrl, svc, 80.0, "receive(id)")
    seq_msg(ax, svc, po, 76.0, "查采购单")
    seq_msg(ax, po, svc, 72.0, "采购单", ret=True)
    seq_msg(ax, svc, prod, 66.0, "查商品")
    seq_msg(ax, prod, svc, 62.0, "商品快照", ret=True)
    seq_self(ax, svc, 58.0, "校验资质", h=1.8)

    seq_frame(ax, 25, 56, 55.0, 42.5, "opt", tw=6.0,
              guards=[(52.5, 53.0, "[CAS]")])
    seq_msg(ax, svc, po, 50.6, "改状态")
    seq_msg(ax, po, svc, 46.6, "影响 1 行", ret=True)

    seq_msg(ax, svc, prod, 38.5, "增库存")
    seq_msg(ax, prod, svc, 34.5, "更新完成", ret=True)
    seq_msg(ax, svc, batch, 30.0, "创建批次")
    seq_msg(ax, batch, svc, 26.0, "批次号", ret=True)
    seq_msg(ax, svc, log, 20.0, "记流水")
    seq_msg(ax, svc, ctrl, 12.0, "PurchaseVO", ret=True)
    seq_msg(ax, ctrl, actor, 7.0, "入库成功", ret=True)

    save(fig, "fig4-3.png")


# --------------------------------------------------------------------------
# 图 4-5 订单支付时序图
# --------------------------------------------------------------------------
def fig45():
    fig, ax = canvas(15.4)
    actor, ctrl, svc, proc, pay, order = (6.5, 22.0, 38.0, 55.0, 72.0, 89.0)

    seq_actor(ax, actor, 96.5, "顾客")
    for x, name in [(ctrl, "控制层"), (svc, "服务层"), (proc, "处理器"),
                    (pay, "支付\nMapper"), (order, "订单\nMapper")]:
        seq_header(ax, x, 99, name)

    seq_bar(ax, ctrl, 84.0, 7.0)
    seq_bar(ax, svc, 80.0, 11.0)
    seq_bar(ax, proc, 76.0, 15.0)
    seq_bar(ax, pay, 72.0, 68.0)
    seq_bar(ax, pay, 45.5, 41.5)
    seq_bar(ax, order, 62.0, 58.0)

    seq_msg(ax, actor, ctrl, 84.0, "支付确认", lx=15.5)
    seq_msg(ax, ctrl, svc, 80.0, "confirmMock()")
    seq_msg(ax, svc, proc, 76.0, "处理确认")
    seq_msg(ax, proc, pay, 72.0, "查支付单")
    seq_msg(ax, pay, proc, 68.0, "Payment", ret=True)
    seq_msg(ax, proc, order, 62.0, "查订单")
    seq_msg(ax, order, proc, 58.0, "Order", ret=True)
    seq_self(ax, proc, 54.0, "校验状态", w=11.0, h=1.8)

    seq_frame(ax, 30, 95, 50.0, 15.0, "alt", tw=6.0,
              guards=[(46.5, 47.5, "[CAS 成功]"), (46.5, 23.6, "[已处理]")],
              dividers=[26.0])

    seq_msg(ax, proc, pay, 45.5, "改 SUCCESS")
    seq_msg(ax, pay, proc, 41.5, "影响 1 行", ret=True)
    seq_self(ax, proc, 36.5, "累加销量、转已支付", w=15.0)
    seq_msg(ax, proc, svc, 28.5, "PaymentVO", ret=True)

    seq_msg(ax, proc, svc, 18.0, "幂等返回", ret=True)
    seq_msg(ax, svc, ctrl, 11.0, "PaymentVO", ret=True)
    seq_msg(ax, ctrl, actor, 7.0, "支付成功", ret=True)

    save(fig, "fig4-5.png")


if __name__ == "__main__":
    fig_context()
    fig_level1()
    fig_arch()
    fig_entities()
    fig_er()
    fig41()
    fig42()
    fig43()
    fig44()
    fig45()
    total = 0
    print("图内文字自检（统一 %.1f pt）：" % FS)
    for name, n, bad, out in AUDIT:
        total += len(bad) + len(out)
        print("  %-12s 文字 %2d 处，重叠 %d，越界 %d"
              % (name, n, len(bad), len(out)))
    for name, n, bad, out in AUDIT:
        for m in bad[:20]:
            print("  ! %-12s %s" % (name, m))
        for m in out[:6]:
            print("  ! %-12s 越界 %s" % (name, m))
    print("合计 %d 处需修正" % total)
    lines = 0
    print("走线自检（正交 / 遮挡 / 交叉）：")
    for name, n, o, probs in LINE_PROBLEMS:
        lines += len(probs)
        print("  %-12s 连线 %2d 条，障碍 %2d 个，问题 %d"
              % (name, n, o, len(probs)))
    for name, n, o, probs in LINE_PROBLEMS:
        for m in probs[:20]:
            print("  ! %-12s %s" % (name, m))
    print("走线合计 %d 处需修正" % lines)
    print("文字越框 / 贴边自检：")
    for m in BOX_PROBLEMS:
        print("  ! " + m)
    print("越框贴边合计 %d 处需修正" % len(BOX_PROBLEMS))
    bad = total + lines + len(BOX_PROBLEMS)
    print("三项自检合计 %d 处需修正" % bad)
    sys.exit(1 if bad else 0)
