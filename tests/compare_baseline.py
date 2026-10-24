#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
基线对比（compare_baseline.py）——《系统化测试与回归方案》第五节「基线管理机制」的落地。

读取 docs/test-report/baseline/ 下最近两份汇总（run_all.py --save-baseline 产出），
输出「新增失败 / 新增通过 / 断言数变化」，存在劣化时以非零码退出，供 CI 门禁调用。

用法：
    python tests/compare_baseline.py                       # 自动取最近两份
    python tests/compare_baseline.py old.json new.json     # 指定两份（old=基线，new=本次）
    python tests/compare_baseline.py --json out.json       # 额外输出机器可读结果

判定规则（劣化 = 以下任一成立）：
  1. 任一共同套件 从 PASS → FAIL/ERROR；
  2. 总失败断言数上升（total_fail 变大）；
  3. 总通过断言数下降且总失败数未降（total_pass 变少）。
退出码：0=无劣化；1=检出劣化；2=用法/数据错误。
"""

import argparse
import glob
import json
import os
import sys

PROJECT_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BASELINE_DIR = os.path.join(PROJECT_ROOT, "docs", "test-report", "baseline")


def load(path):
    with open(path, "r", encoding="utf-8") as f:
        return json.load(f)


def suite_map(summary):
    return {s["name"]: s for s in summary.get("suites", [])}


def verdict_of(s):
    return s.get("verdict", "UNKNOWN")


def main():
    ap = argparse.ArgumentParser(description="回归基线对比：检出劣化并以非零码退出")
    ap.add_argument("files", nargs="*",
                    help="[old, new] 两份 summary.json；缺省自动取 baseline/ 最近两份")
    ap.add_argument("--json", dest="json_out", default="",
                    help="把对比结果写成 JSON（供 CI 归档）")
    args = ap.parse_args()

    if len(args.files) == 0:
        files = sorted(glob.glob(os.path.join(BASELINE_DIR, "*.json")))
        if len(files) < 2:
            print("[错误] %s 下不足两份基线（现有 %d 份）。"
                  "先用 run_all.py --save-baseline 积累至少两次。" % (BASELINE_DIR, len(files)))
            return 2
        old_path, new_path = files[-2], files[-1]
    elif len(args.files) == 2:
        old_path, new_path = args.files
    else:
        print("[错误] 需要 0 或 2 个文件参数")
        return 2

    try:
        old, new = load(old_path), load(new_path)
    except Exception as e:
        print("[错误] 读取基线失败：%s" % e)
        return 2

    old_suites, new_suites = suite_map(old), suite_map(new)
    common = sorted(set(old_suites) & set(new_suites))
    added = sorted(set(new_suites) - set(old_suites))
    removed = sorted(set(old_suites) - set(new_suites))

    if old.get("tier") != new.get("tier"):
        print("[提示] 两份基线层级不同（%s vs %s），仅对比共同套件。"
              % (old.get("tier"), new.get("tier")))

    new_failures, new_passes = [], []
    for name in common:
        before, after = verdict_of(old_suites[name]), verdict_of(new_suites[name])
        if before == "PASS" and after != "PASS":
            new_failures.append((name, before, after))
        elif before != "PASS" and after == "PASS":
            new_passes.append((name, before, after))

    old_fail_total = old.get("total_fail", 0)
    new_fail_total = new.get("total_fail", 0)
    old_pass_total = old.get("total_pass", 0)
    new_pass_total = new.get("total_pass", 0)

    fail_delta = new_fail_total - old_fail_total
    pass_delta = new_pass_total - old_pass_total

    degraded = bool(new_failures) or fail_delta > 0 or (pass_delta < 0 and fail_delta >= 0)

    # ---- 报告 ----
    print("=" * 74)
    print("基线对比")
    print("  基线(旧)：%s  [%s %s] PASS=%d FAIL=%d %s"
          % (os.path.basename(old_path), old.get("tier"), old.get("started_at"),
             old_pass_total, old_fail_total, old.get("verdict")))
    print("  本次(新)：%s  [%s %s] PASS=%d FAIL=%d %s"
          % (os.path.basename(new_path), new.get("tier"), new.get("started_at"),
             new_pass_total, new_fail_total, new.get("verdict")))
    print("-" * 74)
    print("  断言通过：%+d   断言失败：%+d" % (pass_delta, fail_delta))
    if new_failures:
        print("  \033[31m新增失败（劣化）：\033[0m")
        for name, before, after in new_failures:
            print("    ✗ %s：%s → %s" % (name, before, after))
    if new_passes:
        print("  \033[32m新增通过（改善）：\033[0m")
        for name, before, after in new_passes:
            print("    ✓ %s：%s → %s" % (name, before, after))
    if not new_failures and not new_passes:
        print("  共同套件结论无变化")
    if added:
        print("  新增套件：%s" % ", ".join(added))
    if removed:
        print("  移除套件：%s" % ", ".join(removed))
    print("=" * 74)
    print("结论：%s" % ("\033[31m检出劣化，应阻断发布\033[0m" if degraded
                        else "\033[32m无劣化\033[0m"))
    print("=" * 74)

    if args.json_out:
        payload = {
            "old": os.path.basename(old_path), "new": os.path.basename(new_path),
            "tier_old": old.get("tier"), "tier_new": new.get("tier"),
            "pass_delta": pass_delta, "fail_delta": fail_delta,
            "new_failures": [n for n, _, _ in new_failures],
            "new_passes": [n for n, _, _ in new_passes],
            "added_suites": added, "removed_suites": removed,
            "degraded": degraded,
        }
        with open(args.json_out, "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False, indent=2)
        print("  已写出：%s" % args.json_out)

    return 1 if degraded else 0


if __name__ == "__main__":
    raise SystemExit(main())
