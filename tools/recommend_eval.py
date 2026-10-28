#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""推荐离线评估：留一法 HR@K，把线上协同过滤与两个基线放进同一口径对比。

离线工具：零网络、零模型调用、不连业务库，只吃一份行为流水导出（CSV/TSV）。

评估口径（三条与线上对齐，两条比线上更严）
------------------------------------------------
1. 行为白名单与 `CollaborativeFilteringServiceImpl` 一致：CLICK / CART / ORDER
   （中文方言在表头与取值两处归一，白名单外的行只计数不参与评估）。
2. 留一法：按行为时间排序，取每个用户「最后一个新出现的商品」为测试目标，训练集只用该行之前的交互。
   不满 2 个商品的用户属冷启动，计入 users_skipped_cold_start，不进 HR 分母。
3. 三个模型共用同一份训练集、同一候选池、同一 K：
   - cf          —— 镜像线上算法（邻居用户共现计数，不做相似度归一），评的是线上真实效果；
   - popularity  —— 全局交互计数基线，赢不过它就不该上线；
   - random      —— 固定种子打乱未交互商品，用来戳穿「候选池太小导致命中率虚高」。
4. 并列一律按商品 ID 升序、随机用 md5 而非内置 hash()，保证同一输入永远同一输出。

已知与线上的差异（写进报告 caveats，不粉饰）
    线上 SQL 带 limit 300/2000/3000 行上限，离线按全量计算；数据量小时两者一致，
    行为规模大时线上会截断，命中率会低于本工具的估计。

用法：
  python tools/recommend_eval.py --input tools/examples/recommend/interactions_sample.csv
  python tools/recommend_eval.py --input 行为导出.csv --topk 5,10 --json
  python tools/recommend_eval.py --export-sql          # 打印从业务库导出行为表的 SQL

退出码：0=完成 1=输入不可用 2=参数错误
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
import sys
from collections import Counter, defaultdict
from pathlib import Path

from encoding_io import read_text_auto

# ---------- 列头别名（现场导出方言） ----------
ALIASES = {
    "user": ["用户", "用户id", "用户编号", "user", "user_id", "uid"],
    "item": ["商品", "商品id", "商品编号", "产品id", "item", "item_id", "product_id", "pid"],
    "event": ["行为", "行为类型", "动作", "事件", "event", "action", "behavior", "behavior_type"],
    "time": ["时间", "行为时间", "创建时间", "ts", "time", "created_at", "create_time"],
}

# ---------- 行为归一：白名单外的取值一律不入库（与线上 in(...) 过滤同口径） ----------
EVENT_NORMALIZE = {
    "click": "CLICK", "view": "CLICK", "browse": "CLICK",
    "点击": "CLICK", "浏览": "CLICK", "查看": "CLICK",
    "cart": "CART", "addcart": "CART", "add_cart": "CART",
    "加购": "CART", "加入购物车": "CART", "购物车": "CART",
    "order": "ORDER", "buy": "ORDER", "purchase": "ORDER", "pay": "ORDER",
    "下单": "ORDER", "购买": "ORDER", "支付": "ORDER",
}
ALLOWED_EVENTS = ("CLICK", "CART", "ORDER")

DEFAULT_SEED = "fresh-recommend-eval"

EXPORT_SQL = """-- 从业务库导出行为流水（列名与本项目 user_behavior 表一致）
SELECT user_id, product_id, behavior_type, created_at
FROM user_behavior
WHERE behavior_type IN ('CLICK', 'CART', 'ORDER')
ORDER BY created_at;
"""


def _norm(s: str) -> str:
    return "".join(str(s or "").split()).strip().lower()


def resolve_headers(fieldnames):
    """返回 {逻辑列: 原始列名}；缺 user/item 时报错（没有时间就只能按文件顺序留一）。"""
    mapping = {}
    lowered = {_norm(f): f for f in fieldnames or [] if f}
    for logical, names in ALIASES.items():
        for n in names:
            if _norm(n) in lowered:
                mapping[logical] = lowered[_norm(n)]
                break
    return mapping


def detect_delimiter(text: str) -> str:
    """`mysql --batch` / `SELECT ... INTO OUTFILE` 导出的是制表符分隔；按表头行里谁多取谁。"""
    first = next((line for line in text.splitlines() if line.strip()), "")
    return "\t" if first.count("\t") > first.count(",") else ","


def load_interactions(text: str):
    """解析行为流水。返回 (rows, stats)，rows 为 (user, item, event, time, seq) 时间升序列表。"""
    reader = csv.reader(io.StringIO(text), delimiter=detect_delimiter(text))
    header = next((line for line in reader if line and any(c.strip() for c in line)), None)
    if header is None:
        return [], {"total_rows": 0, "usable_rows": 0, "ignored_rows": 0,
                    "ignored_reasons": {"空文件": 1}}
    cols = resolve_headers(header)
    stats = {"total_rows": 0, "usable_rows": 0, "ignored_rows": 0, "ignored_reasons": Counter()}
    if "user" not in cols or "item" not in cols:
        stats["ignored_reasons"]["缺少 user/item 列"] = 1
        return [], stats
    idx = {k: header.index(v) for k, v in cols.items()}
    width = max(idx.values()) + 1
    rows = []
    for seq, line in enumerate(reader):
        if not line or all(not c.strip() for c in line):
            continue
        stats["total_rows"] += 1
        if len(line) < width:
            stats["ignored_rows"] += 1
            stats["ignored_reasons"]["列数不足"] += 1
            continue
        user = line[idx["user"]].strip()
        item = line[idx["item"]].strip()
        raw_event = line[idx["event"]].strip() if "event" in idx else "CLICK"
        when = line[idx["time"]].strip() if "time" in idx else ""
        if not user or not item:
            stats["ignored_rows"] += 1
            stats["ignored_reasons"]["缺 user 或 item"] += 1
            continue
        event = EVENT_NORMALIZE.get(_norm(raw_event))
        if raw_event and event is None:
            stats["ignored_rows"] += 1
            stats["ignored_reasons"]["行为不在白名单"] += 1
            continue
        rows.append((user, item, event, when, seq))
    stats["usable_rows"] = len(rows)
    return rows, stats


def leave_one_out(rows):
    """按用户切留一法样本。

    返回 (cases, skipped_cold)：cases 元素为 dict(user, target, seen, train_rows)。
    目标是「最后一个新出现的商品」，训练集只取该行之前的交互——留出之后的重复行为
    若还留在训练集里，目标商品会被算进已见集合，候选池直接把它排除，该用户永远不可能命中。
    """
    rows = sorted(rows, key=lambda r: (r[3], r[4]))  # 时间列缺失时退回文件顺序（seq），保证全序可复现
    by_user = defaultdict(list)
    for r in rows:
        by_user[r[0]].append(r)

    cases = []
    skipped = 0
    for user in sorted(by_user):
        seq = by_user[user]
        first_seen_order = []
        seen = set()
        for r in seq:
            if r[1] not in seen:
                seen.add(r[1])
                first_seen_order.append(r)
        if len(first_seen_order) < 2:
            skipped += 1
            continue
        target_row = first_seen_order[-1]
        train_rows = seq[:seq.index(target_row)]
        cases.append({"user": user, "target": target_row[1],
                      "seen": {r[1] for r in train_rows}, "train_rows": train_rows})
    return cases, skipped


def build_indexes(cases):
    """训练集倒排：商品→交互次数（全局）、商品→用户集合、用户→训练交互商品列表。"""
    item_count = Counter()
    item_users = defaultdict(set)
    user_train_items = {}
    for c in cases:
        items = [r[1] for r in c["train_rows"]]
        user_train_items[c["user"]] = items
        for it in items:
            item_count[it] += 1
            item_users[it].add(c["user"])
    return item_count, item_users, user_train_items


def cf_scores(user, seen, item_users, user_train_items):
    """镜像线上协同过滤：邻居 = 与我有任一共同交互商品的用户；候选分 = 邻居对我不曾交互商品的交互次数。"""
    neighbors = set()
    for it in seen:
        neighbors |= item_users.get(it, set())
    neighbors.discard(user)
    scores = Counter()
    for nb in sorted(neighbors):
        for it in user_train_items[nb]:
            if it not in seen:
                scores[it] += 1
    return scores


def popularity_scores(seen, item_count):
    return {it: n for it, n in item_count.items() if it not in seen}


def stable_rank(scores: dict, k: int, salt: str = "") -> list:
    """分数降序、并列按商品 ID 升序；salt 非空时先做 md5 打乱（随机基线）。"""
    if salt:
        return sorted(scores, key=lambda it: (hashlib.md5(f"{salt}:{it}".encode("utf-8")).hexdigest(), _rank_key(it)))[:k]
    return sorted(scores, key=lambda it: (-scores[it], _rank_key(it)))[:k]


def _rank_key(item_id: str):
    """商品 ID 可能是纯数字也可能是编码串：数字按数值排，其余按字符串排，避免混型比较报错。"""
    s = str(item_id)
    return (0, float(s), "") if s.lstrip("-").isdigit() else (1, 0.0, s)


def evaluate(rows, topk=(5, 10), seed=DEFAULT_SEED):
    cases, skipped = leave_one_out(rows)
    item_count, item_users, user_train_items = build_indexes(cases)
    all_items = set(item_count)
    ks = sorted({k for k in topk if k > 0})
    models = ("cf", "popularity", "random")
    hits = {(m, k): 0 for m in models for k in ks}
    empty_candidates = {m: 0 for m in models}

    for c in cases:
        seen = c["seen"]
        cand = {
            "cf": cf_scores(c["user"], seen, item_users, user_train_items),
            "popularity": popularity_scores(seen, item_count),
            "random": {it: 0 for it in all_items if it not in seen},
        }
        for m in models:
            if not cand[m]:
                empty_candidates[m] += 1
            for k in ks:
                ranked = stable_rank(cand[m], k, salt=seed if m == "random" else "")
                if c["target"] in ranked:
                    hits[(m, k)] += 1

    n = len(cases)
    metrics = {m: {f"hr@{k}": (round(hits[(m, k)] / n, 4) if n else 0.0) for k in ks} for m in models}
    for m in models:
        for k in ks:
            metrics[m][f"hits@{k}"] = hits[(m, k)]
        metrics[m]["empty_candidates"] = empty_candidates[m]
    return {
        "users_evaluated": n,
        "users_skipped_cold_start": skipped,
        "interactions_usable": len(rows),
        "item_pool": len(all_items),
        "topk": ks,
        "seed": seed,
        "metrics": metrics,
        "caveats": [
            "线上 SQL 有 limit 300/2000/3000 行上限，离线按全量计算，行为规模大时线上命中率会低于本估计",
            "留一法只评「最后一个新商品」，无法反映线上多目标/多兴趣的召回上限",
            "候选池 = 训练集中出现过的商品，未曝光的新商品（冷启动商品）不在评估范围内",
        ],
    }


def render_report(payload: dict, stats: dict, source: str) -> str:
    m = payload["metrics"]
    ks = payload["topk"]
    lines = [
        "# 推荐离线评估报告（留一法 HR@K）",
        "",
        f"- 行为来源：`{source}`",
        f"- 可用交互 {payload['interactions_usable']} 条 / 忽略 {stats.get('ignored_rows', 0)} 条"
        f"（{'、'.join(f'{r}×{c}' for r, c in stats.get('ignored_reasons', {}).items()) or '无'}）",
        f"- 参与评估用户 {payload['users_evaluated']} 人，冷启动（仅 1 个商品）跳过 "
        f"{payload['users_skipped_cold_start']} 人，候选池 {payload['item_pool']} 个商品",
        f"- 随机基线种子：`{payload['seed']}`（并列一律按商品 ID 升序，结果可复现）",
        "",
        "| 模型 | " + " | ".join(f"HR@{k}" for k in ks) + " | 候选为空人数 |",
        "|---|---|---|",
    ]
    label = {"cf": "协同过滤（线上同款）", "popularity": "热度基线", "random": "随机基线"}
    for model in ("cf", "popularity", "random"):
        row = [label[model]] + [f"{m[model][f'hr@{k}'] * 100:.2f}%"
                                f"（{m[model][f'hits@{k}']}/{payload['users_evaluated']}）" for k in ks]
        row.append(str(m[model]["empty_candidates"]))
        lines.append("| " + " | ".join(row) + " |")

    cf, pop, rnd = m["cf"], m["popularity"], m["random"]
    k_main = ks[0] if ks else 5
    verdict = ("协同过滤未跑赢热度基线，该参数不该上线"
               if cf[f"hr@{k_main}"] < pop[f"hr@{k_main}"]
               else "协同过滤优于或持平热度基线")
    lines += [
        "",
        f"**判读**：HR@{k_main} 协同过滤 {cf[f'hr@{k_main}'] * 100:.2f}% vs 热度 "
        f"{pop[f'hr@{k_main}'] * 100:.2f}% vs 随机 {rnd[f'hr@{k_main}'] * 100:.2f}% —— {verdict}。",
        "",
        "## 口径边界（不要过度解读）",
        "",
    ]
    lines += [f"- {c}" for c in payload["caveats"]]
    return "\n".join(lines) + "\n"


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="推荐离线评估：留一法 HR@K，对比协同过滤与热度/随机基线")
    ap.add_argument("--input", type=Path, help="行为流水 CSV/TSV（列头认中英文别名）")
    ap.add_argument("--topk", default="5,10", help="命中率截断，逗号分隔，默认 5,10")
    ap.add_argument("--seed", default=DEFAULT_SEED, help="随机基线种子（保证可复现）")
    ap.add_argument("--out-dir", type=Path, default=Path("dist/recommend-eval"))
    ap.add_argument("--json", action="store_true", help="stdout 只输出 JSON 载荷（与同目录离线工具一致，可直接重定向给 CI）")
    ap.add_argument("--export-sql", action="store_true", help="打印从业务库导出行为表的 SQL 后退出")
    args = ap.parse_args(argv)

    if args.export_sql:
        print(EXPORT_SQL)
        return 0

    try:
        ks = [int(x) for x in str(args.topk).replace(" ", "").split(",") if x]
    except ValueError:
        print("参数错误：--topk 需为逗号分隔的正整数", file=sys.stderr)
        return 2
    if not ks or any(k <= 0 for k in ks):
        print("参数错误：--topk 需为逗号分隔的正整数", file=sys.stderr)
        return 2
    if not args.input:
        print("参数错误：需要 --input 行为流水文件（或用 --export-sql 取数）", file=sys.stderr)
        return 2
    if not args.input.exists():
        print(f"输入不可用：文件不存在 {args.input}", file=sys.stderr)
        return 1

    text = read_text_auto(args.input)
    rows, stats = load_interactions(text)
    if not rows:
        print(f"输入不可用：没有可用行为行（{dict(stats.get('ignored_reasons', {}))}）", file=sys.stderr)
        return 1

    payload = evaluate(rows, ks, args.seed)
    report = render_report(payload, stats, str(args.input))
    args.out_dir.mkdir(parents=True, exist_ok=True)
    report_path = args.out_dir / "recommend_eval_report.md"
    report_path.write_text(report, encoding="utf-8")

    if payload["users_evaluated"] == 0:
        # 无样本时 HR 全 0，容易被读成「模型很差」，这条警告走 stderr，不污染 --json 的机器可读输出
        print("警告：没有满足留一法条件的用户（每用户至少 2 个不同商品），HR 全部为 0 属无样本。", file=sys.stderr)
    if args.json:
        print(json.dumps({**payload, "report_file": str(report_path),
                          "input_stats": {**stats, "ignored_reasons": dict(stats.get("ignored_reasons", {}))}},
                         ensure_ascii=False))
    else:
        print(report)
        print(f"报告：{report_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
