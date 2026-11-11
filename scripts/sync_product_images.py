# -*- coding: utf-8 -*-
"""把样张目录里的 16×7 个商品图写回三个物理副本目录，并出账。

流程：备份 → 写入 images → 逐文件 MD5 三份对账 → 生成「旧→新」映射清单与总账。

用法:
  python scripts/sync_product_images.py            # 备份 + 写入 + 校验 + 出账
  python scripts/sync_product_images.py --check    # 只校验，不写入
"""
import argparse
import hashlib
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SAMPLE = ROOT / "_img_work" / "samples"
BACKUP = ROOT / "backups" / "products_before_scene_20261111"
REPORT = ROOT / "_img_work" / "reports"
DIRS = [
    ROOT / "web-preview" / "products",
    ROOT / "frontend" / "public" / "products",
    ROOT / "backend" / "src" / "main" / "resources" / "static" / "products",
]
BASES = ["apple", "apple-fuji", "pear", "cherry", "blueberry", "strawberry", "durian",
         "crab", "egg", "spinach", "lamb", "tomato", "shrimp", "milk", "chicken", "dumpling"]
SPECS = ["", "-300", "-600"]
EXTS = ["jpg", "webp", "avif"]


def names_of(base):
    out = [f"{base}.jpg"]                       # 700 主图只有 jpg
    for s in ("-300", "-600"):                  # 派生档 jpg/webp/avif
        out += [f"{base}{s}.{e}" for e in EXTS]
    return out


def md5(p: Path):
    h = hashlib.md5()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()

    files = [n for b in BASES for n in names_of(b)]
    missing = [n for n in files if not (SAMPLE / n).exists()]
    if missing:
        print(f"样张缺文件 {len(missing)} 个: {missing[:8]}")
        return 1

    # 1) 备份：只备一次，已有就复用
    if not BACKUP.exists():
        if not args.check:
            shutil.copytree(DIRS[0], BACKUP)
            print(f"[backup] {BACKUP.relative_to(ROOT)}  ({len(list(BACKUP.iterdir()))} files)")
    else:
        print(f"[backup] 已存在，复用：{BACKUP.relative_to(ROOT)}")

    # 2) 写回三个目录
    if not args.check:
        for d in DIRS:
            for n in files:
                shutil.copy2(SAMPLE / n, d / n)
        print(f"[write] 已写入 {len(files)} 个文件 × {len(DIRS)} 个目录")

    # 3) 逐文件三份 MD5
    bad = []
    for n in files:
        hs = [md5(d / n) for d in DIRS]
        if len(set(hs)) != 1:
            bad.append((n, hs))
    print(f"[md5] 三份一致 {len(files) - len(bad)}/{len(files)}"
          + ("" if not bad else f"  不一致 {len(bad)}: {[b[0] for b in bad][:6]}"))

    # 4) 出账
    REPORT.mkdir(parents=True, exist_ok=True)
    rows, old_sum, new_sum = [], 0, 0
    for b in BASES:
        for n in names_of(b):
            old_p = BACKUP / n
            old = old_p.stat().st_size if old_p.exists() else 0
            new = (SAMPLE / n).stat().st_size
            old_sum += old
            new_sum += new
            rate = (new - old) / old * 100 if old else 0.0
            rows.append((b, n, old, new, rate))

    with (REPORT / "image_mapping.csv").open("w", encoding="utf-8-sig") as f:
        f.write("商品,文件,旧体积(B),新体积(B),变化率(%)\n")
        for b, n, old, new, rate in rows:
            f.write(f"{b},{n},{old},{new},{rate:.1f}\n")

    oversize = [(b, n, new) for b, n, old, new, rate in rows if new > 1024 * 1024]
    from PIL import Image
    non_square = []
    for b in BASES:
        w, h = Image.open(SAMPLE / f"{b}.jpg").size
        if w != h:
            non_square.append((b, w, h))

    md = [
        "# 商品图实景化总账",
        "",
        f"- 商品数：{len(BASES)}　文件数：{len(files)}（每商品 700 主图 + 600/300 × jpg/webp/avif）",
        f"- 旧总体积：{old_sum/1024/1024:.2f} MB　新总体积：{new_sum/1024/1024:.2f} MB"
        f"　变化：{(new_sum-old_sum)/1024/1024:+.2f} MB（{(new_sum-old_sum)/old_sum*100:+.1f}%）",
        f"- 单图 >1MB：{len(oversize)} 个" + ("" if not oversize else "：" + "、".join(f"{n}({s/1024/1024:.2f}MB)" for _, n, s in oversize)),
        f"- 主图非 1:1：{len(non_square)} 个" + ("" if not non_square else "：" + "、".join(f"{b}({w}×{h})" for b, w, h in non_square)),
        f"- 三份副本 MD5：{len(files) - len(bad)}/{len(files)} 一致",
        "",
        "| 商品 | 文件数 | 旧 KB | 新 KB | 变化率 |",
        "|---|---:|---:|---:|---:|",
    ]
    for b in BASES:
        o = sum(r[2] for r in rows if r[0] == b)
        nw = sum(r[3] for r in rows if r[0] == b)
        md.append(f"| {b} | 7 | {o/1024:.1f} | {nw/1024:.1f} | {(nw-o)/o*100:+.1f}% |")
    md.append(f"| **合计** | **{len(files)}** | **{old_sum/1024:.1f}** | **{new_sum/1024:.1f}** | "
              f"**{(new_sum-old_sum)/old_sum*100:+.1f}%** |")
    (REPORT / "totals.md").write_text("\n".join(md), encoding="utf-8")

    print(f"\n旧 {old_sum/1024/1024:.2f} MB → 新 {new_sum/1024/1024:.2f} MB "
          f"({(new_sum-old_sum)/old_sum*100:+.1f}%)")
    print(f"单图 >1MB: {len(oversize)}  非 1:1: {len(non_square)}")
    print(f"账目: {REPORT.relative_to(ROOT)}/image_mapping.csv, totals.md")
    return 0 if not bad else 1


if __name__ == "__main__":
    sys.exit(main())
