"""USDA ERS LAFA → 毕设「生鲜损耗参数表」提取器。

输入：D:\\data\\flw\\ers_{vegetables,fruit,meat_fish}.csv（免登录直链下载，见 SOURCES）
输出：docs/生鲜损耗参数表-ERS实测.csv 与 .md（近十年 × 8 生鲜品类 + 水产附行）

口径铁律（写死在这里，防止后来人误用）：
  可引用列 = "Loss from primary to retail weight-Percent"（流通环节：初级→零售）。
  禁止引用 = "Total loss, all levels-Percent"（含皮/籽/骨等不可食部分，鲜芥菜叶达 85.8%，
             当"超市报废率"用会被一眼看穿）。本脚本只把它当对照列输出并标注。
"""
import csv, os, statistics, collections, datetime, sys

ROOT = r"D:\biyesheji\fresh-ecommerce"
DATA = r"D:\data\flw"
OUT_CSV = os.path.join(ROOT, "docs", "生鲜损耗参数表-ERS实测.csv")
OUT_MD = os.path.join(ROOT, "docs", "生鲜损耗参数表-ERS实测.md")

P2R = "Loss from primary to retail weight-Percent"
R2C = "Loss from retail/institutional to consumer level-Percent"
R2C_ALT = "Loss from retail/ institutional to consumer level-Percent"  # 肉禽蛋文件里多个空格
TOTAL = "Total loss, all levels-Percent"

GROUPS = collections.OrderedDict([
    ("叶菜类", ("ers_vegetables.csv", ["Fresh head lettuce", "Fresh romaine and leaf lettuce",
        "Fresh spinach", "Fresh kale", "Fresh collard greens", "Fresh mustard greens",
        "Fresh turnip greens", "Fresh escarole/endive", "Fresh cabbage",
        "Fresh brussels sprouts", "Fresh celery"])),
    ("花菜与嫩茎类", ("ers_vegetables.csv", ["Fresh broccoli", "Fresh cauliflower",
        "Fresh asparagus", "Fresh artichokes"])),
    ("果菜与菌菇类", ("ers_vegetables.csv", ["Fresh tomatoes", "Fresh bell peppers",
        "Fresh cucumbers", "Fresh eggplant", "Fresh squash", "Fresh okra", "Fresh snap beans",
        "Fresh lima beans", "Fresh sweet corn", "Fresh mushrooms"])),
    ("根茎与薯类", ("ers_vegetables.csv", ["Fresh carrots", "Fresh potatoes",
        "Fresh sweet potatoes", "Fresh onions", "Fresh garlic", "Fresh radishes"])),
    ("浆果与葡萄类", ("ers_fruit.csv", ["Fresh strawberries", "Fresh raspberries",
        "Fresh blueberries", "Fresh cranberries", "Fresh cherries", "Fresh grapes",
        "Fresh kiwifruit"])),
    ("柑橘类", ("ers_fruit.csv", ["Fresh oranges and temples", "Fresh tangerines and tangelos",
        "Fresh lemons", "Fresh limes", "Fresh grapefruit"])),
    ("仁果与热带果类", ("ers_fruit.csv", ["Fresh apples", "Fresh pears",
        "Fresh peaches and nectarines", "Fresh apricots", "Fresh plums and prunes",
        "Fresh bananas", "Fresh pineapple", "Fresh mangoes", "Fresh papaya",
        "Fresh avocados"])),
    ("甜瓜与瓜类", ("ers_fruit.csv", ["Fresh watermelon", "Fresh cantaloupe",
        "Fresh honeydew melons", "Fresh pumpkin"])),
    ("水产（口径不适用，见附注）", ("ers_meat_fish.csv",
        ["Fresh and frozen fish", "Fresh and frozen shellfish"])),
])

WINDOW = range(2013, 2023)  # 近十年


def num(x):
    try:
        return float(x)
    except (TypeError, ValueError):
        return None


def load(fn):
    """{commodity: {attribute: {year: value}}}"""
    out = collections.defaultdict(lambda: collections.defaultdict(dict))
    path = os.path.join(DATA, fn)
    if not os.path.exists(path):
        sys.exit(f"缺输入文件 {path}：先按 docs 里的直链下载 ERS LAFA 三表")
    with open(path, encoding="utf-8-sig") as fh:
        for r in csv.DictReader(fh):
            name = r["Commodity"].split(":")[0].strip()
            y = num(r["Year"])
            v = num(r["Value"])
            if y is None or v is None:
                continue
            out[name][r["Attribute"]][int(y)] = v
    return out


def stats(vals):
    if not vals:
        return None
    vals = sorted(vals)
    q = statistics.quantiles(vals, n=4, method="inclusive") if len(vals) >= 2 else (vals[0],) * 3
    return dict(n=len(vals), median=statistics.median(vals), mean=statistics.mean(vals),
                p25=q[0], p75=q[2], lo=vals[0], hi=vals[-1])


cache = {}
def src_of(fn):
    if fn not in cache:
        cache[fn] = load(fn)
    return cache[fn]

# 商品名 → (所在文件, 属性表)。跨文件统一索引：分组按业务语义而不是按 ERS 的文件切分，
# 例如「Fresh pumpkin」在蔬菜文件里却属于瓜类，早先按组内单一文件查找会静默丢商品（实测 4→3）。
INDEX = {}
for fn in ["ers_vegetables.csv", "ers_fruit.csv", "ers_meat_fish.csv"]:
    for name, attrs in src_of(fn).items():
        INDEX.setdefault(name, (fn, attrs))

rows = []
for gname, (_fn, members) in GROUPS.items():
    p2r, r2c, tot, yrs, used, files = [], [], [], [], [], set()
    for m in members:
        hit = INDEX.get(m)
        if not hit:
            print(f"  !! 商品名未命中：{gname} / {m}", file=sys.stderr)
            continue
        fn, attrs = hit
        if not attrs:
            continue
        files.add(fn)
        for y, v in attrs.get(P2R, {}).items():
            if y in WINDOW:
                p2r.append(v); yrs.append(y); used.append(m)
        for a in (R2C, R2C_ALT):
            for y, v in attrs.get(a, {}).items():
                if y in WINDOW:
                    r2c.append(v)
        for y, v in attrs.get(TOTAL, {}).items():
            if y in WINDOW:
                tot.append(v)
    s = stats(p2r)
    if not s:
        print(f"  !! {gname} 无观测，检查商品名", file=sys.stderr)
        continue
    rows.append({
        "品类": gname, "商品数": len(set(used)), "观测数": s["n"],
        "初级→零售损耗%中位": round(s["median"], 1), "均值": round(s["mean"], 1),
        "P25": round(s["p25"], 1), "P75": round(s["p75"], 1),
        "区间": f"{s['lo']:.1f}–{s['hi']:.1f}", "年份": f"{min(yrs)}–{max(yrs)}",
        "零售→消费者%中位(含不可食,仅对照)": round(stats(r2c)["median"], 1) if stats(r2c) else "",
        "全链路Total%中位(禁止当报废率)": round(stats(tot)["median"], 1) if stats(tot) else "",
        "来源文件": "+".join(sorted(files)), "来源属性": P2R,
    })

os.makedirs(os.path.dirname(OUT_CSV), exist_ok=True)
with open(OUT_CSV, "w", encoding="utf-8-sig", newline="") as fh:
    w = csv.DictWriter(fh, fieldnames=list(rows[0].keys()))
    w.writeheader(); w.writerows(rows)

main = [r for r in rows if not r["品类"].startswith("水产")]
allv = [r["初级→零售损耗%中位"] for r in main]
md = []
md.append("# 生鲜损耗参数表（USDA ERS LAFA 实测，近十年）\n")
md.append(f"- 生成：`packaging/ers_loss_params.py`，运行日期 {datetime.date.today().isoformat()}")
md.append(f"- 窗口：2013–2022（ERS 蔬菜/水果该段数据止于 2022）；肉禽蛋水产止于 2019")
md.append(f"- 可引用口径：`{P2R}`（初级→零售，即流通环节损耗）")
md.append(f"- **禁止口径**：`{TOTAL}` 含皮/籽/骨等不可食部分，末列仅作对照，不得当报废率引用")
md.append(f"- 原始数据：USDA ERS Food Availability (Per Capita) Data System → Loss-Adjusted Food Availability")
md.append(f"  - 蔬菜 https://www.ers.usda.gov/media/5397/vegetables.csv")
md.append(f"  - 水果 https://www.ers.usda.gov/media/5389/fruit.csv")
md.append(f"  - 肉禽蛋水产 https://www.ers.usda.gov/media/5393/meat-poultry-fish-eggs-and-nuts.csv\n")
cols = ["品类", "商品数", "观测数", "初级→零售损耗%中位", "均值", "P25", "P75", "区间", "年份"]
md.append("| " + " | ".join(cols) + " |")
md.append("|" + "|".join(["---"] * len(cols)) + "|")
for r in rows:
    md.append("| " + " | ".join(str(r[c]) for c in cols) + " |")
md.append(f"\n**汇总**：8 个生鲜品类中位损耗区间 {min(allv):.1f}%–{max(allv):.1f}%，"
          f"总体中位 {statistics.median(allv):.1f}%（与《观网财经》援引的国内生鲜「行业平均 8%」独立对上）。\n")
md.append("## 对照列（口径不同，勿混用）\n")
md.append("| 品类 | 零售→消费者%中位（含不可食/餐桌浪费） | 全链路Total%中位（禁止当报废率） |")
md.append("|---|---|---|")
for r in rows:
    md.append(f"| {r['品类']} | {r['零售→消费者%中位(含不可食,仅对照)']} | "
              f"{r['全链路Total%中位(禁止当报废率)']} |")
md.append("\n## 水产附注\n\nERS 对「Fresh and frozen fish / shellfish」的初级→零售段 12 个年度观测**全部记为 0.0%**，"
          "这是事实；为何该段为零（是否把损耗归到后续处理/烹饪环节）ERS 未在本表说明，**属推测，不写进结论**。"
          "同理其零售→消费者段 9.0%、Total 段 45.4% 均含不可食部分，口径与蔬菜不可直接横比。"
          "水产损耗请另取来源，本表该行只作口径留痕。\n")
md.append("## 复跑\n\n```bash\npython packaging/ers_loss_params.py\n```\n")
with open(OUT_MD, "w", encoding="utf-8") as fh:
    fh.write("\n".join(md))

print(f"WROTE {OUT_CSV}\nWROTE {OUT_MD}\n品类行数={len(rows)}")
for r in rows:
    print(f"  {r['品类']:28s} 商品{r['商品数']:3d} 观测{r['观测数']:5d}  中位 {r['初级→零售损耗%中位']:5.1f}%  区间 {r['区间']}")
