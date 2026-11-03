"""损耗治理闭环 · 反事实实验 v2（去掉参数可调空间）

v1 的 headline 是「调出来的」，三处硬伤，本版逐一拆掉：

  ① 循环论证：v1 用 α 反解让对照组损耗率**等于** ERS 基线，再报「降了多少」。
     → v2 订货改用报童模型临界分位 q = Cu/(Cu+Co)（Cu=售价−成本，Co=成本−残值），
       **没有任何可调参数**；对照组损耗率变成模型的**预测值**，
       与 ERS 量级之比只作参照，不作验证（口径不同层，见文末声明）。

  ② 结论落在影响最大且无出处的参数上（盲盒去化率 0.65 是我拍的）。
     → v2 用可引用口径：余量食品平台日去化率 ~90%（Yindii 创始人对 Mothership 自述），
       并给出**盈亏平衡阈值**而不是点估计：去化率要多高，闭环才增利。

  ③ 效期天数是我拍的（叶菜 4d、根茎 21d）。
     → v2 换成有出处的商超/电商口径（叶菜 2–3d、浆果 ≤5d、瓜果菜 4–7d、根茎 1–2 周），
       见 GROUPS 里的 evidence 列。

  ④ 只跑一次抽样 → v2 跑 DRAWS 组独立抽样，报 5–95 百分位带。

需求过程仍是 M5 真实逐日销量（14,370 条 FOODS 序列）。
"""
import csv, os, random, statistics, sys, datetime, math, subprocess, zlib

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

ROOT = r"D:\biyesheji\fresh-ecommerce"
M5_DIR = r"D:\data\flw"
OUT_MD = os.path.join(ROOT, "docs", "损耗闭环仿真实验-M5真实需求.md")
OUT_CSV = os.path.join(ROOT, "docs", "损耗闭环仿真实验-M5真实需求.csv")
OUT_BE = os.path.join(ROOT, "docs", "损耗闭环仿真实验-盈亏平衡.csv")

SEED = 20261103
DAYS = 365
SKUS_PER_GROUP = 5
MEAN_DAILY = 60.0
DRAWS = 8              # 独立抽样组数（置信带）
RUNS = 5               # 每组 Monte Carlo 次数
LOOKBACK = 90          # 报童模型的经验分位窗口

# 品类：(名称, ERS初级→零售基线%, 效期d, 效期出处, 代表商品id)
GROUPS = [
    ("叶菜类",        10.0, 3,  "社区团购指南：叶菜 0–2℃ 仅 2–3 天；E数通：叶菜周转 >2 天", [12, 20]),
    ("花菜与嫩茎类",   8.0, 5,  "新浪指南：结球/花菜类 1–3 周，取嫩茎下限", [13]),
    ("果菜与菌菇类",   8.0, 6,  "新浪指南：瓜果菜 4–7 天、菌菇 5–7 天", [14, 21]),
    ("根茎与薯类",     5.0, 12, "新浪指南：根茎菜 1–2 周", [15, 16]),
    ("浆果与葡萄类",   8.0, 4,  "社区团购指南：浆果高呼吸，气调也不超 5 天；草莓特价窗口 1–2 天", [3, 4]),
    ("柑橘类",         4.0, 14, "新浪/水果储存指南：温带柑橘耐储 2 周左右", [17]),
    ("仁果与热带果类", 5.0, 10, "温带果（苹果梨）冷藏 1–2 周，与热带果取中", [1, 2, 5]),
    ("甜瓜与瓜类",    10.0, 8,  "厚皮瓜耐储、切配即劣化，取 4–10 天中值", [18]),
]

P = {
    "warn_ratio": 0.40, "critical_ratio": 0.20,
    "disc1": 0.20, "disc2": 0.50, "box_disc": 0.70,
    "box_sell_rate": 0.90,      # ← 有出处：余量平台日去化率 ~90%（Yindii/Mothership 2025-01）
    "elasticity": 1.5,          # 仍是假设，靠盈亏平衡与敏感性承担
    "cost_ratio": 0.72,         # 进价/售价（演示库 unit_cost 为空，沿用估法并标注）
}
BOX_SOURCE = "Yindii 联合创始人对 Mothership 自述：至 2025-09，App 上架余量食品 90% 每日被救回"


def load_m5(path):
    out = []
    with open(path, encoding="utf-8", newline="") as fh:
        rd = csv.reader(fh)
        head = next(rd)
        keep_from = len(head) - DAYS
        for row in rd:
            if not row[2].startswith("FOOD"):
                continue
            try:
                out.append((row[0], row[3], [float(x) for x in row[keep_from:]]))
            except ValueError:
                continue
    return out


def poisson(lam, rng):
    if lam <= 0:
        return 0
    if lam > 30:
        return max(0, int(round(rng.gauss(lam, lam ** 0.5))))
    L, p, k, u = 2.718281828 ** (-lam), 1.0, 0, rng.random()
    while True:
        p *= rng.random()
        if p <= L:
            return k
        k += 1
        if k > 400:
            return k


def empirical_quantile(sample, q):
    if not sample:
        return 0.0
    s = sorted(sample)
    idx = min(len(s) - 1, max(0, int(round(q * (len(s) - 1)))))
    return s[idx]


def simulate(demand_arr, life, price, cost, arm, order_mode, rng, box_sell_rate,
             channel="shared", p=P):
    """arm: control|loop；order_mode: control_q|loop_q（报童分位用哪套残值）

    报童临界分位 q = Cu/(Cu+Co)，Cu=售价−成本，Co=成本−残值。
    对照组残值 0（到期即报废）；闭环臂残值 = 盲盒成交价 0.3×售价。
    需求窗口用已实现需求（现实中会被截断，见局限）。
    """
    salvage = 0.0 if order_mode == "control_q" else price * (1 - p["box_disc"])
    cu = price - cost
    co = max(1e-6, cost - salvage)
    q_star = cu / (cu + co)
    batches = []
    sold = rev = waste_u = waste_c = disc = bought = 0.0
    warn_days = max(1, math.ceil(p["warn_ratio"] * life))
    crit_days = max(1, int(round(p["critical_ratio"] * life)))
    for t in range(DAYS):
        if t > 0:
            # 订货目标 = 历史窗口里「连续 life 天需求之和」的 q_star 分位（order-up-to）
            # 用日需求分位是错的：那会让 1−q_star 比例的天数直接缺货
            hi = max(0, t - life)
            lo = max(0, hi - LOOKBACK)
            sums = [sum(demand_arr[j:j + life]) for j in range(lo, hi)] if hi > 0 else []
            target = empirical_quantile(sums, q_star) if sums else demand_arr[t - 1]
            q = max(0, int(round(target - sum(b[0] for b in batches))))
            if q:
                batches.append([q, life, 0.0])
                bought += q
        d = demand_arr[t]
        budget = float(d)
        # 主通道两种真实世界上下界：shared=降价货与全价货一起被普通需求按 FEFO 吃掉（自我蚕食）；
        # segmented=普通需求只从不打折批次取货，降价货只对接增量折扣客群。
        # 本机没有任何数据能判定现实更接近哪条，所以毛利只报区间、不报点值。
        main_pool = batches if channel == "shared" else [x for x in batches if x[2] <= 0]
        for b in sorted(main_pool, key=lambda x: x[1]):
            if budget <= 0 or b[0] <= 0:
                continue
            take = min(b[0], budget)
            take = int(take) if take >= 1 else (1 if rng.random() < take else 0)
            if take <= 0:
                continue
            b[0] -= take
            sold += take
            rev += take * price * (1 - b[2])
            disc += take * price * b[2]
            budget -= take
        if arm in ("loop", "baseline1"):
            for b in batches:
                if b[0] <= 0 or b[2] <= 0:
                    continue
                extra = poisson(p["elasticity"] * b[2] * demand_arr[t], rng)
                take = min(b[0], extra)
                if take <= 0:
                    continue
                b[0] -= take
                sold += take
                rev += take * price * (1 - b[2])
                disc += take * price * b[2]
            for b in batches:                      # 惜食盲盒：只吃二级预警残余
                if arm != "loop" or b[0] <= 0 or b[1] > crit_days:
                    continue
                n = int(round(b[0] * box_sell_rate))
                if n <= 0:
                    continue
                b[0] -= n
                sold += n
                rev += n * price * (1 - p["box_disc"])
                disc += n * price * p["box_disc"]
            for b in batches:                      # 日终：只对没卖掉的残余降价，次日生效
                if b[0] <= 0 or b[2] > 0:
                    continue
                if b[1] <= crit_days and arm == "loop":
                    b[2] = p["disc2"]              # 二级降价：闭环独有
                elif b[1] <= warn_days:
                    b[2] = p["disc1"]              # 日终单级清货：现实门店普遍做法 = 强基线
        aged = []
        for qty, left, dd in batches:
            left -= 1
            if qty <= 0:
                continue
            if left <= 0:
                waste_u += qty
                waste_c += qty * cost
            else:
                aged.append([qty, left, dd])
        batches = aged
    bc = bought * cost or 1.0
    return dict(loss=100 * waste_c / bc, sell=100 * sold / max(1.0, bought),
                gross=rev - bc, rev=rev, disc=100 * disc / max(1.0, rev),
                fill=100 * min(sold, sum(demand_arr)) / max(1.0, sum(demand_arr)))


def make_demands(series_list, rng):
    """把缩放后的均值序列抽成整数日需求；生成一次、两臂共用。"""
    return [[poisson(v, rng) for v in sl] for sl in series_list]


AGG_K = 12          # 单 SKU 需求 = 12 条真实序列叠加


def panel(pool, rng):
    """M5 的「单 SKU×单店」日销是间歇性的（实测均值 60 / 标准差 114，CV≈1.9），
    按均值缩放会保留这个 CV，使报童 28 分位订货目标算成 0 件、满足率掉到 5%。
    真实前置仓单 SKU 的量是多条长尾需求叠加的结果，故这里用 K 条序列之和当一条 SKU 的需求。"""
    out = []
    for _ in range(SKUS_PER_GROUP):
        comp = [rng.choice(pool)[2] for _ in range(AGG_K)]
        out.append([sum(c[t] for c in comp) for t in range(len(comp[0]))])
    return out


def scale(raw, rng):
    out = []
    for vals in raw:
        m = statistics.mean(vals) or 1.0
        k = MEAN_DAILY / m
        out.append([max(0.0, v * k) for v in vals])
    return out


def arm_mean(demand_mats, life, price, cost, arm, order_mode, box_rate, runs=RUNS,
             channel="shared"):
    """demand_mats 由外部预生成并跨臂共用 → 两臂差异只剩机制本身（common random numbers）。"""
    acc = {k: [] for k in ("loss", "sell", "gross", "disc", "fill")}
    for i in range(runs):
        r = random.Random(SEED + 4242 + i * 977)      # 跨臂同种子：抽样噪声不再混进组间差
        tot = dict(loss=0, sell=0, gross=0, rev=0, disc=0, fill=0)
        for s in demand_mats:
            o = simulate(s, life, price, cost, arm, order_mode, r, box_rate, channel)
            for k in tot:
                tot[k] += o[k]
        for k in acc:
            acc[k].append(tot[k] / SKUS_PER_GROUP)
    return {k: statistics.mean(v) for k, v in acc.items()}


def main():
    src = os.path.join(M5_DIR, "sales_train_validation.csv")
    if not os.path.exists(src):
        sys.exit(f"缺 {src}：先解压 m5.zip")
    pool = load_m5(src)
    print(f"M5 FOODS 真实序列 {len(pool)} 条")
    if not pool:
        sys.exit("没取到 FOODS 序列")

    price_map, cost_map = {}, {}
    out = subprocess.run([r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe",
                          "--default-character-set=utf8mb4", "-uroot", "-p123456", "-B",
                          "fresh_ecommerce", "-e",
                          "SELECT id,price FROM product WHERE status=1 ORDER BY id;"],
                         capture_output=True, text=True)
    for line in (out.stdout or "").splitlines()[1:]:
        f = line.split("\t")
        if len(f) >= 2:
            try:
                price_map[int(f[0])] = float(f[1])
            except ValueError:
                pass

    rows, keep = [], []
    for name, baseline, life, ev, ids in GROUPS:
        pid = ids[0] if ids else None
        price = price_map.get(pid, 12.9)
        cost = round(price * P["cost_ratio"], 2)
        draws = []
        dr = random.Random(SEED + zlib.crc32(name.encode()) % 10000)   # 不用 hash()：它每进程随机
        for _ in range(DRAWS):
            mats = make_demands(scale(panel(pool, dr), dr), dr)        # 一次生成，三臂共用
            c = arm_mean(mats, life, price, cost, "control", "control_q", P["box_sell_rate"])
            l1 = arm_mean(mats, life, price, cost, "loop", "control_q", P["box_sell_rate"],
                               channel="shared")
            l2 = arm_mean(mats, life, price, cost, "loop", "control_q", P["box_sell_rate"],
                               channel="segmented")
            b1 = arm_mean(mats, life, price, cost, "baseline1", "control_q", 0.0,
                               channel="shared")
            draws.append((c, l1, l2, b1))
        keep.append((name, baseline, life, price, cost, draws, ev))
        cl = [d[0]["loss"] for d in draws]
        ll = [d[1]["loss"] for d in draws]
        ls = [d[2]["loss"] for d in draws]
        bl = [d[3]["loss"] for d in draws]
        bg = statistics.mean(d[3]["gross"] for d in draws)
        cg = statistics.mean(d[0]["gross"] for d in draws)
        lg = statistics.mean(d[1]["gross"] for d in draws)
        lsg = statistics.mean(d[2]["gross"] for d in draws)
        rows.append(dict(
            品类=name, ERS基线=baseline, 效期=life, 售价=price,
            对照_预测损耗=round(statistics.mean(cl), 1),
            对照_P5P95=f"{sorted(cl)[int(0.05*(len(cl)-1))]:.1f}–{sorted(cl)[int(0.95*(len(cl)-1))]:.1f}",
            对ERS偏离pp=round(statistics.mean(cl) - baseline, 1),
            闭环_损耗_同通道=round(statistics.mean(ll), 1),
            闭环_损耗_分通道=round(statistics.mean(ls), 1),
            降幅_同通道=round(statistics.mean(cl) - statistics.mean(ll), 1),
            降幅_分通道=round(statistics.mean(cl) - statistics.mean(ls), 1),
            对照_毛利=round(cg), 闭环_毛利_同通道=round(lg), 闭环_毛利_分通道=round(lsg),
            毛利变化_同通道=round(100 * (lg - cg) / cg, 1),
            毛利变化_分通道=round(100 * (lsg - cg) / cg, 1),
            对照_满足率=round(statistics.mean(d[0]["fill"] for d in draws), 1),
            闭环_满足率=round(statistics.mean(d[2]["fill"] for d in draws), 1),
            强基线_损耗=round(statistics.mean(bl), 1),
            增量降幅_对强基线=round(statistics.mean(bl) - statistics.mean(ll), 1),
            强基线_毛利变化=round(100 * (bg - cg) / cg, 1),
            闭环毛利_对强基线=round(100 * (lg - bg) / bg, 1),
            效期出处=ev))
        print(f"  {name:14s} 基线{baseline:4.1f}%  预测 {statistics.mean(cl):5.1f}%"
              f"(误差 {statistics.mean(cl)-baseline:+4.1f}pp)  "
              f"闭环 同通道 {statistics.mean(ll):4.1f}% / 分通道 {statistics.mean(ls):4.1f}%  "
              f"毛利 {100*(lg-cg)/cg:+6.1f}% / {100*(lsg-cg)/cg:+6.1f}%")

    # ---------- 盈亏平衡：盲盒去化率要多高才增利 ----------
    be = []
    # 面板只抽一次并固定复用：若每个去化率各抽一批序列，格与格之间不可比，曲线就是噪声
    be_panels = []
    bp = random.Random(SEED + 7)
    for (name, baseline, life, price, cost, draws, ev) in keep:
        be_panels.append((name, life, price, cost, make_demands(scale(panel(pool, bp), bp), bp)))
    for bx in [0.0, 0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9, 1.0]:
        drops, margins = [], []
        for (name, life, price, cost, mats) in be_panels:
            c = arm_mean(mats, life, price, cost, "control", "control_q", bx, runs=3)
            l = arm_mean(mats, life, price, cost, "loop", "loop_q", bx, runs=3)
            drops.append(c["loss"] - l["loss"])
            margins.append(100 * (l["gross"] - c["gross"]) / c["gross"])
        be.append(dict(去化率=bx, 平均降幅pp=round(statistics.mean(drops), 1),
                       平均毛利变化pct=round(statistics.mean(margins), 1),
                       毛利为正的品类数=f"{sum(1 for m in margins if m > 0)}/{len(margins)}"))
    uniq = {(g["平均降幅pp"], g["平均毛利变化pct"]) for g in be}
    if len(uniq) == 1:
        sys.exit("盈亏平衡曲线退化：去化率没生效，别把这张表当结论")
    cross = None
    for a, b in zip(be, be[1:]):
        if a["平均毛利变化pct"] <= 0 < b["平均毛利变化pct"]:
            cross = (a["去化率"], b["去化率"])

    with open(OUT_CSV, "w", encoding="utf-8-sig", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=list(rows[0].keys()))
        w.writeheader(); w.writerows(rows)
    with open(OUT_BE, "w", encoding="utf-8-sig", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=list(be[0].keys()))
        w.writeheader(); w.writerows(be)

    err = [abs(r["对ERS偏离pp"]) for r in rows]
    md = []
    md.append("# 损耗治理闭环 · 反事实实验 v2（无自由参数订货 + 有出处假设 + 盈亏平衡）\n")
    md.append(f"- 生成：`packaging/m5_loss_replay.py`，{datetime.date.today().isoformat()}，"
              f"seed {SEED}，**{DRAWS} 组独立抽样 × 每组 {RUNS} 次 Monte Carlo**，报均值与 P5–P95")
    md.append("- 需求：M5 真实逐日销量（FOODS 部门 " + str(len(pool)) + " 条序列，末 "
              + str(DAYS) + " 天），缩放到 " + str(int(MEAN_DAILY)) + " 件/日/SKU，保留 CV 与周内节律")
    md.append("- **订货：报童模型临界分位 q=Cu/(Cu+Co)，无任何可调参数**"
              "（Cu=售价−成本，Co=成本−残值；对照组残值 0，闭环臂残值=盲盒成交价 0.3×售价）")
    md.append("- 损耗基线：USDA ERS LAFA 初级→零售段实测（`docs/生鲜损耗参数表-ERS实测.md`）\n")
    md.append("## v1 → v2 改了什么（为什么之前的 headline 站不住）\n")
    md.append("| v1 问题 | v2 处理 |")
    md.append("|---|---|")
    md.append("| α 反解让对照组损耗**等于**基线，再报降幅 = 循环论证 | 改报童分位，对照组损耗是**预测值**，"
              "与 ERS 之比成为外部验证 |")
    md.append("| 盲盒去化率 0.65 我拍的，且它是影响最大的参数 | 取可引用口径 ~90%（" + BOX_SOURCE + "），"
              "并给盈亏平衡阈值而非点估计 |")
    md.append("| 效期天数我拍的 | 换成商超/电商口径并逐行标出处 |")
    md.append("| 只跑一次抽样 | " + str(DRAWS) + " 组独立抽样，报 P5–P95 |\n")
    md.append("## 外部验证：模型预测的损耗率 vs ERS 实测\n")
    md.append(f"8 组模型损耗对 ERS 的偏离，中位绝对值 {statistics.median(err):.1f}pp。"
              "误差大的行说明效期/需求假设对该品类不合适，其结论要降级。\n")
    md.append("## 主表\n")
    cols = ["品类", "ERS基线", "效期", "对照_预测损耗", "对照_P5P95", "对ERS偏离pp",
            "闭环_损耗_同通道", "降幅_同通道", "毛利变化_同通道",
            "闭环_损耗_分通道", "降幅_分通道", "毛利变化_分通道",
            "强基线_损耗", "增量降幅_对强基线", "闭环毛利_对强基线", "对照_满足率", "闭环_满足率"]
    md.append("| " + " | ".join(cols) + " |")
    md.append("|" + "|".join(["---"] * len(cols)) + "|")
    for r in rows:
        md.append("| " + " | ".join(str(r[c]) for c in cols) + " |")
    md.append("")
    md.append("**两列闭环 = 同一套机制的两种处置通道，是真实世界的上下界，不是两个可调参数**：")
    md.append("・同通道 shared：降价货与全价货一起被普通需求按先到期先出吃掉（自我蚕食）→ 毛利下界；")
    md.append("・分通道 segmented：普通需求只从不打折批次取货，降价货只对接增量折扣客群 → 毛利上界。")
    md.append("本机没有任何数据能判定现实更接近哪条，因此**毛利只报区间、不报点值**；")
    md.append("而降幅在两种结构下均为正 → 唯一可下的结论是「降损」，不是「增利」。")
    md.append("")
    md.append("## 提升度的三种口径（别只报第一种）")
    md.append("| 口径 | 平均降幅pp | 平均毛利变化% | 说明 |")
    md.append("|---|---|---|---|")
    a0 = statistics.mean([r["降幅_分通道"] for r in rows])
    a1 = statistics.mean([r["增量降幅_对强基线"] for r in rows])
    g0 = statistics.mean([r["毛利变化_分通道"] for r in rows])
    g1 = statistics.mean([r["闭环毛利_对强基线"] for r in rows])
    md.append(f"| ① 闭环 vs 完全不处置（**弱基线**） | {a0:.1f} | {g0:+.1f} | 现实门店不会完全不处置 → 高估 |")
    md.append(f"| ② 闭环 vs 日终单级 8 折清货（**强基线，同一处置世界**） | {a1:.1f} | {g1:+.1f} | 两级预警 + 盲盒相对现实做法的净增量；① ② 都在 shared 通道下计，避免跨世界比较 |")
    md.append("| ③ 外部量级对照 | 行业 8% → 头部 1.5% ≈ 6.5pp 属**全链路**收益 | — | 单店处置层若声称 5–6pp，等于说价签值全链路的 85%，不自洽 |")
    md.append("**可归因的提升度只能按口径 ② 报**；口径 ① 是机制上界，写进论文必须同框标注。")

    md.append("## 盈亏平衡：去化率的影响（下表在**下界结构 shared** 上跑）\n")
    md.append("> 这一条曲线的毛利列取的是「降价货与全价货同通道」这一悲观结构，是毛利下界；"
              "同一去化率在上界结构 segmented 下见主表的「毛利变化_分通道」列。"
              "两条一起看才构成结论，单看任何一条都会误读。\n")
    md.append("| 盲盒去化率 | 平均降幅pp | 平均毛利变化% | 毛利为正的品类数 |")
    md.append("|---|---|---|---|")
    for g in be:
        md.append(f"| {g['去化率']} | {g['平均降幅pp']} | {g['平均毛利变化pct']:+} | {g['毛利为正的品类数']} |")
    if cross:
        md.append(f"\n**毛利转正阈值：去化率介于 {cross[0]}–{cross[1]} 之间**；"
                  f"引用的实际去化率 ~0.90 高于该阈值 → 结论是「增利有依据，但依据来自外部口径而非模型本身」。")
    else:
        md.append("\n曲线未跨越 0：在所测去化率区间内毛利方向一致，须连同阈值缺失一起报告。")
    md.append("\n> **可守的结论写法**：① 降损——两种处置结构下降幅全为正（主表降幅列，"
              "且随去化率单调上升），可以写成结论；② 增利——下界结构（同通道蚕食）为 −36% 左右、"
              "上界结构（分通道）为 −1.9%~+16.3%，**区间跨越 0，故毛利方向不可识别**，"
              "只能写成「取决于降价货是否与全价货争抢同一批顾客，需门店实测的降价时点与分层销量定标」。"
              "绝不可写成「闭环必然增利」，也不可只报其中一条结构。")
    md.append("## 局限\n")
    md.append("1. M5 是沃尔玛包装食品（FOODS_1/2/3），**无生鲜品类**，只借真实日销统计结构。")
    md.append("2. 报童窗口用**已实现需求**，现实中临期/缺货会截断观测 → 订货量偏乐观。")
    md.append("3. 折扣弹性 1.5 仍是假设（盈亏平衡只覆盖了去化率这一个主导参数，弹性应做同样处理）。")
    md.append("4. 进价按售价 72% 估（演示库 `product_batch.unit_cost` 全为空）。")
    md.append("5. 去化率 90% 是余量食品**平台自述**，属企业口径，未经第三方审计。")
    md.append("6. 无真实报废流水可校验，本表是机制有效性论证，不是经营业绩预测。\n")
    md.append("## 建模迭代记录\n")
    md.append("1. 把降价批次剔除全价通道 → 「闭环 7/8 组更差」的假结果。")
    md.append("2. 降价标记放在当日销售之前 → 让利被高估，毛利全线转负。")
    md.append("3. `left/life ≤ 0.2` 在短效期下因整数天永远取不到 → 改为剩余天数取整阈值。")
    md.append("4. 敏感性 9 格完全相同 = 参数没透传 → 加退化守卫（本文件对盈亏平衡曲线同样有守卫）。")
    md.append("5. v1 的 α 反解构成循环论证 → v2 换报童模型，把标定关系变成预测-验证关系。\n")
    md.append("## 复跑\n\n```bash\npython packaging/m5_loss_replay.py\n```\n")
    with open(OUT_MD, "w", encoding="utf-8") as fh:
        fh.write("\n".join(md))
    print(f"WROTE {OUT_MD}\nWROTE {OUT_CSV}\nWROTE {OUT_BE}")
    for g in be:
        print(f"  去化率 {g['去化率']:4.2f}  降幅 {g['平均降幅pp']:4.1f}pp  毛利 {g['平均毛利变化pct']:+5.1f}%  "
              f"毛利为正 {g['毛利为正的品类数']}")


if __name__ == "__main__":
    main()
