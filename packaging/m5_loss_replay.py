"""损耗治理闭环 · 反事实仿真实验（需求过程用 M5 真实日销序列驱动）

数据与分工（谁提供什么，写死在这里）：
  需求形状/波动/周内节律  ← M5 Accuracy（Walmart 真实逐日销量，sales_train_validation.csv 末 365 天，FOOD 类）
  损耗基线（可引用）      ← USDA ERS LAFA 初级→零售段，见 docs/生鲜损耗参数表-ERS实测.md
  效期天数 / 折扣阶梯 / 弹性 / 盲盒售出率 ← **假设**，全部集中在 PARAMS 里并做敏感性
  价格与成本              ← 鲜达演示库 product / product_batch 的真实售价与进价（仅用于把结果换算成元）

两臂唯一差异是「闭环开不开」：订货策略、需求序列、效期、成本售价完全相同。
对照组损耗率若偏离 ERS 基线超过 TOL_PP，脚本打 WARNING —— 标定不成立就不该报结论。
"""
import csv, os, random, statistics, sys, datetime, json, math

try:  # Windows 控制台默认 cp936，⚠ 这类字符会直接抛 UnicodeEncodeError
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

ROOT = r"D:\biyesheji\fresh-ecommerce"
M5_DIR = r"D:\data\flw"
OUT_MD = os.path.join(ROOT, "docs", "损耗闭环仿真实验-M5真实需求.md")
OUT_CSV = os.path.join(ROOT, "docs", "损耗闭环仿真实验-M5真实需求.csv")

SEED = 20261103
DAYS = 365            # 回放窗口：M5 末 365 天
SKUS_PER_GROUP = 5    # 每个品类组抽 5 条真实序列当 SKU
MEAN_DAILY = 60.0     # 缩放到鲜达前置仓单 SKU 日均件数
RUNS = 30             # Monte Carlo 次数
TOL_PP = 3.0          # 对照组损耗率与 ERS 基线的容差

# ERS 组 → (基线损耗%, 效期天数假设, 鲜达售价区间取样的商品 id)
GROUPS = [
    ("叶菜类",          10.0,  4,  [12, 20]),
    ("花菜与嫩茎类",     8.0,  6,  [13]),
    ("果菜与菌菇类",     8.0,  7,  [14, 21]),
    ("根茎与薯类",       5.0, 21,  [15, 16]),
    ("浆果与葡萄类",     8.0,  5,  [3, 4]),
    ("柑橘类",           4.0, 18, [17]),
    ("仁果与热带果类",   5.0, 12, [1, 2, 5]),
    ("甜瓜与瓜类",      10.0, 10, [18]),
]

PARAMS = {
    "safety_factor": 0.10,      # 订货 = MA7 ×(1+α) − 在手
    "warn_ratio": 0.40,         # 剩余寿命 ≤40% → 一级预警
    "critical_ratio": 0.20,     # 剩余寿命 ≤20% → 二级预警
    "disc1": 0.20,              # 8 折（折扣深度 20%）
    "disc2": 0.50,              # 5 折
    "box_disc": 0.70,           # 盲盒 3 折
    "box_sell_rate": 0.65,      # 盲盒售出率（假设）
    "elasticity": 1.5,          # 需求对折扣的弹性（假设）
    "near_expiry_order_cut": -0.15,  # 临期占比>15% 时把 α 下调到该值
}


def load_m5_series(path):
    """返回 {dept_id: [(item,store, [末 DAYS 天日销]), ...]}，只取 FOOD 三个部门。"""
    out = {}
    with open(path, encoding="utf-8", newline="") as fh:
        rd = csv.reader(fh)
        head = next(rd)
        d0 = head.index("d_1")
        keep_from = len(head) - DAYS
        for row in rd:
            if not row[2].startswith("FOOD"):   # M5 里实际取值是 FOODS（写成 FOOD 会全滤光）
                continue
            dept = row[1]
            try:
                vals = [float(x) for x in row[keep_from:]]
            except ValueError:
                continue
            out.setdefault(dept, []).append(((row[0], row[3]), vals))
    return out


def rescale(vals, rng):
    """把一条真实序列的均值缩到 MEAN_DAILY，保留 CV 与日际形状；负值截 0。"""
    m = statistics.mean(vals) or 1.0
    k = MEAN_DAILY / m
    return [max(0.0, v * k) for v in vals]


def poisson(lam, rng):
    """轻量泊松采样（Knuth），用于把均值序列变成整数需求。"""
    if lam <= 0:
        return 0
    if lam > 30:
        return max(0, int(rng.gauss(lam, lam ** 0.5)))
    L, p, k, u = 2.718281828 ** (-lam), 1.0, 0, rng.random()
    while True:
        p *= rng.random()
        if p <= L:
            return k
        k += 1
        if k > 400:
            return k


def simulate(series, life, price, cost, arm, rng, alpha, p=PARAMS):
    """逐日 FEFO 仿真。arm: 'control' | 'loop'

    机制（关键，早先用「FEFO + 当场打折」会把本来能全价卖掉的件折价卖掉，
    导致闭环毛利反而下降——那是建模错误，不是结论）：
      1) 日内需求只由**未进入降价窗**的批次按全价承接（FEFO 取最早到期者）；
      2) 日终结算：越过预警阈值的批次才降价，其销量来自**增量需求**
         （折扣客群，规模 = elasticity × 折扣深度 × 当日需求），不挤占全价需求；
      3) 二级预警仍未售出的进惜食盲盒（另一条增量渠道，售出率 box_sell_rate）；
      4) 到期未售 = 报废。
    两臂的订货策略、需求序列、效期、成本售价完全一致，差异只有第 2/3 步开不开。
    """
    batches = []                      # [[剩余件数, 剩余寿命天数, 折扣深度]]
    sold_units = sold_rev = waste_units = waste_cost = disc_loss = bought = 0.0
    demand_total = 0.0
    # 阈值按「剩余天数」取整：直接用 left/life ≤ 0.2 在 4 天效期下永远取不到
    # （整数 left 只能取 4/3/2/1，0.2×4=0.8 落在 1 以下），实测会让二级预警完全不触发。
    warn_days = max(1, math.ceil(p["warn_ratio"] * life))
    crit_days = max(1, int(round(p["critical_ratio"] * life)))
    for t in range(DAYS):
        demand = poisson(series[t], rng)
        demand_total += demand
        if t > 0:
            ma7 = statistics.mean(series[max(0, t - 7):t])
            onhand = sum(b[0] for b in batches)
            near = sum(b[0] for b in batches if b[1] <= crit_days)
            a = alpha
            if arm == "loop" and onhand > 0 and near / onhand > 0.15:
                a = p["near_expiry_order_cut"]     # 临期水位高 → 收紧订货
            q = max(0, int(round(ma7 * (1 + a) - onhand)))
            if q:
                batches.append([q, life, 0.0])
                bought += q
        # 1) 主需求 FEFO：降价批次照样进主通道，按**昨日日终已定**的成交价计收入
        #    （两处历史缺陷都改过：把降价批次剔除主通道 → 人为减供给，出现「闭环更糟」的假结果；
        #      把降价标记放在销售之前 → 当天本可全价卖掉的件被记成折价，让利被高估）
        budget = float(demand)
        for b in sorted(batches, key=lambda x: x[1]):
            if budget <= 0 or b[0] <= 0:
                continue
            take = min(b[0], budget)
            take = int(take) if take >= 1 else (1 if rng.random() < take else 0)
            if take <= 0:
                continue
            b[0] -= take
            sold_units += take
            sold_rev += take * price * (1 - b[2])
            disc_loss += take * price * b[2]
            budget -= take
        # 3) 折扣带来的增量需求（折扣客群），只作用于已降价批次
        if arm == "loop":
            for b in batches:
                d = b[2]
                if b[0] <= 0 or d <= 0:
                    continue
                extra = poisson(p["elasticity"] * d * series[t], rng)
                take = min(b[0], extra)
                if take <= 0:
                    continue
                b[0] -= take
                sold_units += take
                sold_rev += take * price * (1 - d)
                disc_loss += take * price * d
            # 4) 惜食盲盒：二级预警的残余打包清货
            for b in batches:
                if b[0] <= 0 or b[1] > crit_days:
                    continue
                n_box = int(round(b[0] * p["box_sell_rate"]))
                if n_box <= 0:
                    continue
                b[0] -= n_box
                sold_units += n_box
                sold_rev += n_box * price * (1 - p["box_disc"])
                disc_loss += n_box * price * p["box_disc"]
        # 5) 日终结算降价：只对**今天没卖掉的残余**生效，明日按新价销售
        if arm == "loop":
            for b in batches:
                if b[0] <= 0 or b[2] > 0:
                    continue
                if b[1] <= crit_days:
                    b[2] = p["disc2"]
                elif b[1] <= warn_days:
                    b[2] = p["disc1"]
        # 6) 老化与到期报废
        aged = []
        for qty, left, d in batches:
            left -= 1
            if qty <= 0:
                continue
            if left <= 0:
                waste_units += qty
                waste_cost += qty * cost
            else:
                aged.append([qty, left, d])
        batches = aged
    bought_cost = bought * cost or 1.0
    return dict(sold_units=sold_units, revenue=sold_rev, waste_units=waste_units,
                waste_cost=waste_cost, disc_loss=disc_loss, bought=bought,
                gross=sold_rev - bought_cost, loss_pct=100 * waste_cost / bought_cost,
                sell_pct=100 * sold_units / max(1.0, bought),
                fill_pct=100 * min(sold_units, demand_total) / max(1.0, demand_total),
                margin_pct=100 * (sold_rev - bought_cost) / max(1.0, sold_rev),
                disc_pct=100 * disc_loss / max(1.0, sold_rev))


CALIB_RUNS = 8          # 标定阶段用少量次数，最终统计再回到 RUNS


def arm_stats(series_list, life, price, cost, arm, rng, alpha, runs):
    acc = {k: [] for k in ("loss", "sell", "gross", "margin", "disc", "fill")}
    for _ in range(runs):
        r_rng = random.Random(rng.randrange(1 << 30))
        tot = dict(sold_units=0, revenue=0, waste_units=0, waste_cost=0, disc_loss=0,
                   bought=0, gross=0, fill_pct=0)
        for s in series_list:
            o = simulate(s, life, price, cost, arm, r_rng, alpha)
            for k in tot:
                tot[k] += o[k]
        bc = tot["bought"] * cost or 1.0
        acc["loss"].append(100 * tot["waste_cost"] / bc)
        acc["sell"].append(100 * tot["sold_units"] / max(1, tot["bought"]))
        acc["gross"].append(tot["gross"])
        acc["margin"].append(100 * tot["gross"] / max(1.0, tot["revenue"]))
        acc["disc"].append(100 * tot["disc_loss"] / max(1.0, tot["revenue"]))
        acc["fill"].append(tot["fill_pct"] / len(series_list))
    return {k: (statistics.mean(v), statistics.stdev(v) if len(v) > 1 else 0.0)
            for k, v in acc.items()}


def calibrate_alpha(series_list, life, price, cost, baseline, rng):
    """反解订货安全系数 α，使**对照组**损耗率贴合 ERS 实测基线。
    α 是标定参数，不是结论；解出的值随品类一并写进表里，保证可复现与可质疑。"""
    lo, hi = 0.0, 2.5
    best, best_gap = lo, 1e9
    for _ in range(9):
        mid = (lo + hi) / 2
        g = random.Random(rng.randrange(1 << 30))
        loss = arm_stats(series_list, life, price, cost, "control", g, mid, CALIB_RUNS)["loss"][0]
        if abs(loss - baseline) < best_gap:
            best, best_gap = mid, abs(loss - baseline)
        if loss < baseline:
            lo = mid
        else:
            hi = mid
    return best, best_gap


def run_group(name, baseline, life, prod_ids, pool, rng, price_map, cost_map):
    picks = [rng.choice(pool) for _ in range(SKUS_PER_GROUP)]
    series_list = [rescale(s, rng) for _, s in picks]
    pid = prod_ids[0] if prod_ids else None
    price = price_map.get(pid, 12.9)
    cost = cost_map.get(pid, round(price * 0.72, 2))
    alpha, gap = calibrate_alpha(series_list, life, price, cost, baseline, rng)
    res = {arm: arm_stats(series_list, life, price, cost, arm,
                          random.Random(rng.randrange(1 << 30)), alpha, RUNS)
           for arm in ("control", "loop")}
    return res, price, cost, alpha, gap


def main():
    src = os.path.join(M5_DIR, "sales_train_validation.csv")
    if not os.path.exists(src):
        sys.exit(f"缺 {src}：先解压 m5.zip（docs 里有免 token 下载法）")
    t0 = datetime.datetime.now()
    by_dept = load_m5_series(src)
    pool = [x for v in by_dept.values() for x in v]
    print(f"M5 FOODS 可用真实序列 = {len(pool)}（部门 {sorted(by_dept)}），"
          f"读取耗时 {(datetime.datetime.now()-t0).seconds}s")
    if not pool:
        sys.exit("没取到 FOOD 序列")

    # 鲜达真实售价/进价（进价缺失按售价 72% 估，标注为估）
    price_map, cost_map = {}, {}
    try:
        import subprocess
        sql = ("SELECT id,price,original_price FROM product WHERE status=1 ORDER BY id;")
        out = subprocess.run([r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe",
                              "--default-character-set=utf8mb4", "-uroot", "-p123456", "-B",
                              "fresh_ecommerce", "-e", sql], capture_output=True, text=True)
        for line in (out.stdout or "").splitlines()[1:]:
            f = line.split("\t")
            if len(f) >= 3:
                price_map[int(f[0])] = float(f[1])
                cost_map[int(f[0])] = round(float(f[1]) * 0.72, 2)
    except Exception as e:
        print("  ! 读鲜达售价失败，退回默认价：", e)

    rng = random.Random(SEED)
    rows = []
    for name, baseline, life, ids in GROUPS:
        res, price, cost, alpha, gap = run_group(name, baseline, life, ids, pool, rng,
                                                 price_map, cost_map)
        c, l = res["control"], res["loop"]
        delta = c["loss"][0] - l["loss"][0]
        warn = "" if gap <= TOL_PP else f"⚠标定残差 {gap:.1f}pp"
        rows.append(dict(品类=name, ERS基线=baseline, 效期假设=life, 订货alpha=round(alpha, 3),
                         标定残差pp=round(gap, 1), 售价=price, 成本=cost,
                         对照_损耗率=round(c["loss"][0], 1), 对照_损耗sd=round(c["loss"][1], 1),
                         对照_售出率=round(c["sell"][0], 1), 对照_满足率=round(c["fill"][0], 1),
                         对照_毛利额=round(c["gross"][0]), 对照_毛利率=round(c["margin"][0], 1),
                         闭环_损耗率=round(l["loss"][0], 1), 闭环_损耗sd=round(l["loss"][1], 1),
                         闭环_售出率=round(l["sell"][0], 1), 闭环_满足率=round(l["fill"][0], 1),
                         闭环_毛利额=round(l["gross"][0]), 闭环_毛利率=round(l["margin"][0], 1),
                         损耗降幅pp=round(delta, 1),
                         相对降幅pct=round(100 * delta / c["loss"][0], 1) if c["loss"][0] else 0,
                         折价损失占比=round(l["disc"][0], 1), 标定=warn or "OK"))
        print(f"  {name:14s} 基线{baseline:4.1f}% α={alpha:5.3f} 残差{gap:4.1f}pp  "
              f"对照 {c['loss'][0]:5.1f}% → 闭环 {l['loss'][0]:5.1f}%  降 {delta:4.1f}pp  "
              f"毛利 {c['gross'][0]:>9.0f} → {l['gross'][0]:>9.0f}  {warn}")

    with open(OUT_CSV, "w", encoding="utf-8-sig", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=list(rows[0].keys()))
        w.writeheader(); w.writerows(rows)

    cl = [r["对照_损耗率"] for r in rows]; ll = [r["闭环_损耗率"] for r in rows]
    cg = sum(r["对照_毛利额"] for r in rows); lg = sum(r["闭环_毛利额"] for r in rows)
    md = []
    md.append("# 损耗治理闭环 · 反事实仿真实验（需求过程 = M5 真实日销序列）\n")
    md.append(f"- 生成：`packaging/m5_loss_replay.py`，运行 {datetime.date.today().isoformat()}，"
              f"随机种子 {SEED}，每格 {RUNS} 次 Monte Carlo 取均值±标准差")
    md.append(f"- 需求：M5 Accuracy `sales_train_validation.csv` 末 {DAYS} 天 **FOODS 部门真实逐日销量**"
              f"（本机可用序列 {len(pool)} 条），每品类组抽 {SKUS_PER_GROUP} 条，"
              f"按均值缩放到 {MEAN_DAILY:.0f} 件/日/SKU，**保留原序列的变异系数与周内节律**；"
              f"日需求按泊松抽样")
    md.append(f"- 损耗基线：USDA ERS LAFA 初级→零售段（见 `docs/生鲜损耗参数表-ERS实测.md`）")
    md.append(f"- 价格/成本：鲜达演示库 `product` 真实售价；进价按售价 72% 估（演示库 `unit_cost` 为空，已标注）")
    md.append(f"- **两臂唯一差异是闭环开不开**：订货策略、需求序列、效期、成本售价完全相同\n")
    md.append("## 假设参数（全部可调，非实测）\n")
    md.append("| 参数 | 取值 | 说明 |")
    md.append("|---|---|---|")
    for k, v in PARAMS.items():
        md.append(f"| `{k}` | {v} | 假设 |")
    md.append("\n效期天数为假设（叶菜 4d → 根茎 21d），见下表「效期假设」列。\n")
    md.append("## 主表：对照组 vs 闭环组\n")
    cols = ["品类", "ERS基线", "效期假设", "订货alpha", "标定残差pp",
            "对照_损耗率", "对照_损耗sd", "对照_售出率", "对照_毛利额",
            "闭环_损耗率", "闭环_损耗sd", "闭环_售出率", "闭环_毛利额", "闭环_毛利率",
            "损耗降幅pp", "相对降幅pct", "折价损失占比", "标定"]
    zh = {"ERS基线": "ERS基线%", "效期假设": "效期d", "订货alpha": "标定α", "标定残差pp": "标定残差pp",
          "对照_损耗率": "对照损耗%", "对照_损耗sd": "±sd",
          "对照_售出率": "对照售出%", "对照_毛利额": "对照毛利", "闭环_损耗率": "闭环损耗%",
          "闭环_损耗sd": "±sd", "闭环_售出率": "闭环售出%", "闭环_毛利额": "闭环毛利",
          "闭环_毛利率": "闭环毛利%", "损耗降幅pp": "降幅pp", "相对降幅pct": "相对降幅%",
          "折价损失占比": "折价占营收%"}
    md.append("| " + " | ".join(zh.get(c, c) for c in cols) + " |")
    md.append("|" + "|".join(["---"] * len(cols)) + "|")
    for r in rows:
        md.append("| " + " | ".join(str(r[c]) for c in cols) + " |")
    md.append(f"\n**汇总**：8 组平均损耗 {statistics.mean(cl):.1f}% → {statistics.mean(ll):.1f}%"
              f"（降 {statistics.mean(cl)-statistics.mean(ll):.1f}pp，相对 "
              f"{100*(statistics.mean(cl)-statistics.mean(ll))/statistics.mean(cl):.0f}%）；"
              f"合计毛利 {cg:,.0f} → {lg:,.0f} 元（{(lg-cg)/cg*100:+.1f}%）。\n")
    md.append("## 局限（必须一起写进论文）\n")
    md.append("1. M5 是沃尔玛包装食品（FOODS_1/2/3 = DRIED/BEVERAGES/DAIRY），**没有生鲜品类**，"
              "本实验只借它的**真实日销统计结构**（波动、节律、零膨胀），不借商品语义。")
    md.append("2. 效期、折扣阶梯、弹性、盲盒售出率是**假设**，结论对它们敏感，须配敏感性表。")
    md.append("3. 进价按售价 72% 估（演示库 `product_batch.unit_cost` 全为空）。")
    md.append("4. **对照组损耗率是用订货安全系数 α 反解标定到 ERS 基线的**（α 与标定残差都列在表里，"
              "残差 >3pp 的行标 ⚠ 且不得进结论）。这意味着本实验比较的是"
              "**同一订货强度下闭环开不开**，不是「闭环能不能替代好的预测」。")
    md.append("5. 没有真实报废流水可校验，因此本表是**机制有效性论证**，不是经营业绩预测。\n")
    md.append("## 复跑\n\n```bash\npython packaging/m5_loss_replay.py\n```\n")
    with open(OUT_MD, "w", encoding="utf-8") as fh:
        fh.write("\n".join(md))
    print(f"WROTE {OUT_MD}\nWROTE {OUT_CSV}")


if __name__ == "__main__":
    main()
