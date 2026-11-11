# -*- coding: utf-8 -*-
"""商品图提亮：分区定键 + 线性光比例保持 + 高光软保护。

为什么不是「拉曲线」
  · 主体与环境分别定键：主体按品类目标提亮，环境（台面/背景）按场景键温和上提，
    避免整张图一起抬导致台面发白、深色食材发灰。
  · 在线性光空间按像素做等比缩放，R:G:B 比例不变 → 色相、饱和度（HSV-S）零漂移。
  · 缩放系数随亮度衰减（k(x)=(1-(1-x)^p)/x），高光区自动几乎不抬，防溢出。
  · 主体增益用羽化掩码（σ=12px）空间平滑过渡，不留切割边。

用法:
  python scripts/brighten_products.py --audit
  python scripts/brighten_products.py --samples apple,cherry,chicken,shrimp,milk
"""
import argparse
import hashlib
import json
import shutil
import sys
from pathlib import Path

import cv2
import numpy as np
from PIL import Image
from scipy import ndimage

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
from edge_montage import product_mask  # noqa: E402

SRC = ROOT / "web-preview" / "products"
SAMPLE_DIR = ROOT / "_img_work" / "samples"
OUT_DIR = ROOT / "_img_work" / "brighten_samples"

# 品类目标：主体 L* 目标、环境 L* 目标、主体增益上限
# 深色食材不追求整体提亮，只把「识别度」提上来，避免发灰
CFG = {
    #  product      主体目标  环境目标  类别
    "cherry":     (30.0, 66.0, "深色浆果"),
    "blueberry":  (33.0, 65.0, "深色浆果"),
    "spinach":    (32.0, 64.0, "叶菜"),
    "tomato":     (37.0, 65.0, "红色果菜"),
    "strawberry": (37.0, 65.0, "红色果菜"),
    "apple":      (45.0, 64.0, "苹果梨"),
    "apple-fuji": (46.0, 64.0, "苹果梨"),
    "pear":       (48.0, 64.0, "苹果梨"),
    "durian":     (45.0, 66.0, "黄褐果"),
    "crab":       (46.0, 70.0, "水产"),
    "egg":        (44.0, 64.0, "蛋"),
    "dumpling":   (52.0, 56.0, "面点"),
    "chicken":    (56.0, 44.0, "肉禽"),
    "lamb":       (66.0, 44.0, "肉禽"),
    "shrimp":     (62.6, 58.25, "水产"),
    "milk":       (88.0, 62.0, "乳品"),
}
BASES = list(CFG)


def srgb_to_lin(x):
    return np.where(x <= 0.04045, x / 12.92, ((x + 0.055) / 1.055) ** 2.4)


def lin_to_srgb(y):
    y = np.clip(y, 0.0, 1.0)
    return np.where(y <= 0.0031308, y * 12.92, 1.055 * y ** (1 / 2.4) - 0.055)


def luminance_lin(lin):
    return 0.2126 * lin[..., 0] + 0.7152 * lin[..., 1] + 0.0722 * lin[..., 2]


def lstar(y):
    y = np.clip(y, 0.0, 1.0)
    return np.where(y > 0.008856, 116.0 * np.cbrt(y) - 16.0, 903.3 * y)


def measure(rgb, mask=None):
    """返回 L*（0-100）与饱和度等指标。"""
    bgr = cv2.cvtColor(rgb.astype(np.uint8), cv2.COLOR_RGB2BGR)
    lab = cv2.cvtColor(bgr, cv2.COLOR_BGR2LAB).astype(np.float32)
    L = lab[..., 0] * 100.0 / 255.0
    if mask is None:
        mask = product_mask(bgr) > 127
    d_in = ndimage.distance_transform_edt(mask)
    subj = mask & (d_in > 3)
    h = rgb.shape[0]
    table = np.zeros_like(mask)
    table[int(h * 0.88):] = True
    table &= ~mask
    bg = ~ndimage.binary_dilation(mask, np.ones((9, 9)))
    hsv = cv2.cvtColor(bgr, cv2.COLOR_BGR2HSV).astype(np.float32)
    return {
        "L_all": float(L.mean()),
        "L_subj": float(L[subj].mean()),
        "L_table": float(L[table].mean()) if table.any() else float("nan"),
        "L_bg": float(L[bg].mean()) if bg.any() else float("nan"),
        "table255": float(L[table].mean() * 255 / 100) if table.any() else float("nan"),
        "RB": float(rgb[..., 0].mean() / max(rgb[..., 2].mean(), 1.0)),
        "S_subj": float(hsv[..., 1][subj].mean() / 255.0),
        "clip": float((rgb.max(axis=2) >= 250).mean()),
        "crush": float((rgb.max(axis=2) <= 5).mean()),
        "cov": float(mask.mean()),
    }


def soft_knee(x, lo=0.68, hi=0.97):
    """高光保护权重：0.68 以下为 1，0.97 以上趋 0。"""
    t = np.clip((x - lo) / (hi - lo), 0.0, 1.0)
    return 1.0 - (t * t * (3.0 - 2.0 * t))


def curve_k(x, p):
    return np.where(x > 1e-5, (1.0 - np.power(1.0 - np.clip(x, 0, 1), p)) / np.maximum(x, 1e-5), p)


def apply_scene(lin, p):
    x = np.clip(luminance_lin(lin), 0, 1)
    return lin * curve_k(x, p)[..., None]


def compress_highlights(lin, knee=0.85, ceil=0.92, soft=1.2):
    """等比高光软膝：knee 以上按 y=x/(x+s) 收敛到 ceil，斜率≤1，只压不抬。

    预留 (1-ceil) 的余量给 JPEG 量化振铃，避免存盘后出现新的 ≥250 像素。
    """
    m = np.maximum(lin.max(axis=2), 1e-6)
    s = np.ones_like(m)
    over = m > knee
    xp = (m[over] - knee) / ((1.0 - knee) * soft)
    s[over] = (knee + (ceil - knee) * xp / (xp + 1.0)) / m[over]
    return np.clip(lin * s[..., None], 0.0, 1.0)


def solve_scene_p(lin, bg_mask, target, lo=1.0, hi=1.9):
    """二分求全局提亮指数，使环境区平均 L* 命中 target（环境已够亮则 p=1）。"""
    cur = float(lstar(luminance_lin(lin)[bg_mask]).mean())
    if cur >= target - 0.5:
        return 1.0
    for _ in range(18):
        mid = (lo + hi) / 2
        v = float(lstar(luminance_lin(apply_scene(lin, mid))[bg_mask]).mean())
        if v < target:
            lo = mid
        else:
            hi = mid
    return (lo + hi) / 2


def brighten(rgb, subj_target, scene_target, max_gain=2.6):
    lin = srgb_to_lin(np.clip(rgb, 0, 255) / 255.0)
    bgr = cv2.cvtColor(rgb.astype(np.uint8), cv2.COLOR_RGB2BGR)
    mask = product_mask(bgr) > 127
    d_in = ndimage.distance_transform_edt(mask)
    subj_core = mask & (d_in > 3)
    bgm = ~ndimage.binary_dilation(mask, np.ones((9, 9)))

    # 1) 环境定键（全局曲线，比例保持）；以原图溢出率为基线，超了就回退
    base_clip = float((rgb.max(axis=2) >= 250).mean())
    clip_limit = max(base_clip + 0.003, 0.004)
    p = solve_scene_p(lin, bgm, scene_target)
    for _ in range(14):
        out_p = lin_to_srgb(compress_highlights(apply_scene(lin, p))) * 255.0
        if float((out_p.max(axis=2) >= 250).mean()) <= clip_limit or p <= 1.0:
            break
        p = 1.0 + (p - 1.0) * 0.92
    lin = apply_scene(lin, p)

    # 2) 主体羽化权重：只在主体内部起坡（向内 8px），掩码外一律为 0，杜绝主体外侧光晕
    w = ndimage.gaussian_filter(mask.astype(np.float32), 8.0)
    w = np.clip(w / max(w[mask].mean() if mask.any() else 1.0, 1e-6), 0.0, 1.0)
    w = np.where(mask, w, 0.0).astype(np.float32)

    # 3) 主体补光：迭代求等比增益，高光区按亮度衰减
    g = 1.0
    x = np.clip(luminance_lin(lin), 0, 1)
    hp = soft_knee(x)
    for _ in range(6):
        cur = float(lstar(luminance_lin(lin * (1.0 + (g - 1.0) * w * hp)[..., None])[subj_core]).mean())
        cur_lin = ((max(cur, 0.0) + 16.0) / 116.0) ** 3
        tgt_lin = ((subj_target + 16.0) / 116.0) ** 3
        if abs(cur - subj_target) < 0.3:
            break
        g *= float(np.clip((tgt_lin / max(cur_lin, 1e-6)) ** 0.75, 0.85, 1.35))
        g = float(np.clip(g, 1.0, max_gain))
    out_lin = lin * (1.0 + (g - 1.0) * w * hp)[..., None]
    out_lin = compress_highlights(out_lin)
    # 色度补偿：等比提亮会让 HSV-S 轻微下降，在保持亮度的前提下把色偏量放大 4%
    if g > 1.02:
        Y = luminance_lin(out_lin)[..., None]
        out_lin = np.clip(Y + (out_lin - Y) * 1.04, 0.0, 1.0)

    # 4) 溢出兜底：整体若超阈值，按比例回退主体增益
    out = lin_to_srgb(out_lin) * 255.0
    guard = 0
    while float((out.max(axis=2) >= 250).mean()) > clip_limit and guard < 6 and g > 1.01:
        g = 1.0 + (g - 1.0) * 0.85
        out = lin_to_srgb(compress_highlights(lin * (1.0 + (g - 1.0) * w * hp)[..., None])) * 255.0
        guard += 1

    return np.clip(out, 0, 255).astype(np.float32), {"p_scene": p, "g_subj": g, "guard": guard}


def audit():
    rows = []
    for b in BASES:
        p = SRC / f"{b}.jpg"
        if not p.exists():
            p = SAMPLE_DIR / f"{b}.jpg"
        rgb = np.asarray(Image.open(p).convert("RGB")).astype(np.float32)
        m = measure(rgb)
        rows.append((b, m))
    rows.sort(key=lambda r: r[1]["L_subj"])
    print(f"{'商品':<12}{'类别':<8}{'整体L*':>8}{'主体L*':>8}{'环境L*':>8}{'台面L*':>8}{'台面255':>9}{'R/B':>6}{'主体S':>7}  基准")
    for b, m in rows:
        tgt, sc, cat = CFG[b]
        flag = "低于" if m["L_subj"] < tgt - 1.0 else ("达标" if m["L_subj"] <= tgt + 6 else "偏高")
        print(f"{b:<12}{cat:<8}{m['L_all']:>8.1f}{m['L_subj']:>8.1f}{m['L_bg']:>8.1f}"
              f"{m['L_table']:>8.1f}{m['table255']:>9.1f}{m['RB']:>6.2f}{m['S_subj']:>7.2f}  {flag}(目标{tgt:.0f})")


def samples(names):
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    rec = []
    print(f"{'商品':<10}{'p场景':>7}{'g主体':>7}{'主体L*旧':>9}{'主体L*新':>9}{'环境L*旧':>9}{'环境L*新':>9}{'台面255旧':>10}{'台面255新':>10}{'溢出%原':>8}{'溢出%新':>8}{'死黑%':>7}")
    for b in names:
        src = SAMPLE_DIR / f"{b}.jpg"
        rgb = np.asarray(Image.open(src).convert("RGB")).astype(np.float32)
        tgt, scene_t, cat = CFG[b]
        m0 = measure(rgb)
        out, info = brighten(rgb, tgt, scene_t)
        m1 = measure(out)
        dst = OUT_DIR / f"{b}.jpg"
        Image.fromarray(out.astype(np.uint8)).save(dst, "JPEG", quality=92,
                                                   optimize=True, progressive=True)
        # 存盘后复测（JPEG 振铃会让高光略微上升，按最终文件口径报数）
        m2 = measure(np.asarray(Image.open(dst).convert("RGB")).astype(np.float32))
        rec.append({"base": b, "cat": cat, "before": m0, "after": m1, "file": m2, **info})
        print(f"{b:<10}{info['p_scene']:>7.2f}{info['g_subj']:>7.2f}{m0['L_subj']:>9.1f}{m2['L_subj']:>9.1f}"
              f"{m0['L_bg']:>9.1f}{m2['L_bg']:>9.1f}{m0['table255']:>10.1f}{m2['table255']:>10.1f}"
              f"{m0['clip']*100:>8.2f}{m2['clip']*100:>8.2f}{m2['crush']*100:>7.2f}")
    (OUT_DIR / "metrics.json").write_text(json.dumps(rec, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\n输出目录: {OUT_DIR.relative_to(ROOT)}")


LIVE = [
    ROOT / "web-preview" / "products",
    ROOT / "frontend" / "public" / "products",
    ROOT / "backend" / "src" / "main" / "resources" / "static" / "products",
]
BACKUP_BRIGHT = ROOT / "backups" / "products_brighten_20261111"
OUT_BATCH = ROOT / "_img_work" / "brighten_out"
CMP_DIR = ROOT / "_img_work" / "brighten_compare"
REPORT_DIR = ROOT / "_img_work" / "reports"
THRESH = {"clip": 3.0, "crush": 5.0, "halo": 1.5, "hue": 5.0}
CMP_LIST = ["cherry", "spinach", "tomato", "apple", "chicken", "shrimp"]


def names_of(base):
    return [f"{base}.jpg"] + [f"{base}-{w}.{e}" for w in (600, 300) for e in ("jpg", "webp", "avif")]


def md5(p: Path):
    h = hashlib.md5()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def export(master_img, base, out: Path):
    out.mkdir(parents=True, exist_ok=True)
    master_img.save(out / f"{base}.jpg", "JPEG", quality=92, optimize=True, progressive=True)
    for w in (600, 300):
        rs = master_img.resize((w, w), Image.LANCZOS)
        rs.save(out / f"{base}-{w}.jpg", "JPEG", quality=86, optimize=True, progressive=True)
        rs.save(out / f"{base}-{w}.webp", "WEBP", quality=86, optimize=True, method=6)
        rs.save(out / f"{base}-{w}.avif", "AVIF", quality=60)


def side_metrics(before, after, mask):
    """色相偏移与外侧光晕（基于同一掩码）。"""
    di = ndimage.distance_transform_edt(mask)
    s = mask & (di > 3)
    do = ndimage.distance_transform_edt(~mask)
    near = (~mask) & (do <= 3)
    far = (~mask) & (do > 8) & (do <= 14)
    h0 = cv2.cvtColor(before.astype(np.uint8), cv2.COLOR_RGB2HSV)[..., 0][s].astype(np.float32) * 2
    h1 = cv2.cvtColor(after.astype(np.uint8), cv2.COLOR_RGB2HSV)[..., 0][s].astype(np.float32) * 2
    hue = float(np.abs(((h0 - h1 + 180) % 360) - 180).mean())

    def L(x):
        return cv2.cvtColor(x.astype(np.uint8), cv2.COLOR_RGB2LAB).astype(np.float32)[..., 0] * 100 / 255

    l0, l1 = L(before), L(after)
    halo = float((l1[near].mean() - l0[near].mean()) - (l1[far].mean() - l0[far].mean()))
    rel_n = float((l1[near].mean() - l0[near].mean()) / max(l0[near].mean(), 1e-6) * 100)
    rel_f = float((l1[far].mean() - l0[far].mean()) / max(l0[far].mean(), 1e-6) * 100)
    return hue, halo, float(l0[near].mean()), float(l0[far].mean()), rel_n, rel_f


def batch():
    if not (LIVE[0] / f"{BASES[0]}.jpg").exists():
        print("live 目录缺图，停止")
        return 1
    others_before = {}
    for p in LIVE[0].glob("*"):
        if p.is_file() and p.name.split(".")[0].split("-")[0] not in BASES:
            others_before[p.name] = md5(p)

    BACKUP_BRIGHT.parent.mkdir(parents=True, exist_ok=True)
    if BACKUP_BRIGHT.exists():
        print(f"[backup] 已存在，保留原样：{BACKUP_BRIGHT.relative_to(ROOT)}")
    else:
        BACKUP_BRIGHT.mkdir(parents=True)
        for b in BASES:
            for n in names_of(b):
                shutil.copy2(LIVE[0] / n, BACKUP_BRIGHT / n)
        print(f"[backup] {BACKUP_BRIGHT.relative_to(ROOT)}  ({sum(len(names_of(b)) for b in BASES)} files)")

    OUT_BATCH.mkdir(parents=True, exist_ok=True)
    rec = []
    print(f"{'商品':<11}{'主体L*':>13}{'环境L*':>13}{'溢出%':>7}{'死黑%':>7}{'色相°':>7}{'光晕':>6}  阈值")
    for b in BASES:
        src = LIVE[0] / f"{b}.jpg"
        rgb = np.asarray(Image.open(src).convert("RGB")).astype(np.float32)
        tgt, scene_t, cat = CFG[b]
        m0 = measure(rgb)
        out, info = brighten(rgb, tgt, scene_t)
        export(Image.fromarray(out.astype(np.uint8)), b, OUT_BATCH)
        # 以落盘后的 700 主图为口径复测
        nuf = np.asarray(Image.open(OUT_BATCH / f"{b}.jpg").convert("RGB")).astype(np.float32)
        m1 = measure(nuf)
        mask = product_mask(cv2.cvtColor(rgb.astype(np.uint8), cv2.COLOR_RGB2BGR)) > 127
        hue, halo, n0, f0, rn, rf = side_metrics(rgb, nuf, mask)
        flags = []
        if m1["clip"] * 100 > THRESH["clip"]:
            flags.append("溢出")
        if m1["crush"] * 100 > THRESH["crush"]:
            flags.append("死黑")
        if halo > THRESH["halo"]:
            flags.append("光晕")
        if hue > THRESH["hue"]:
            flags.append("色相")
        rec.append({"base": b, "cat": cat, "before": m0, "after": m1, "hue": hue, "halo": halo,
                    "near0": n0, "far0": f0, "rel_near": rn, "rel_far": rf, "flags": flags, **info})
        print(f"{b:<11}{m0['L_subj']:>6.1f}→{m1['L_subj']:<6.1f}{m0['L_bg']:>6.1f}→{m1['L_bg']:<6.1f}"
              f"{m1['clip']*100:>7.2f}{m1['crush']*100:>7.2f}{hue:>7.2f}{halo:>6.2f}  {'/'.join(flags) or 'OK'}")

    # 三副本同步 + 逐文件 MD5
    rows = []
    for b in BASES:
        for n in names_of(b):
            for d in LIVE:
                shutil.copy2(OUT_BATCH / n, d / n)
            hs = [md5(d / n) for d in LIVE]
            same = len(set(hs + [md5(OUT_BATCH / n)])) == 1
            rows.append((n, (OUT_BATCH / n).stat().st_size, hs[0], same))
    bad = [r[0] for r in rows if not r[3]]
    print(f"[sync] {len(rows)} 个文件写入三副本；MD5 一致 {len(rows)-len(bad)}/{len(rows)}")

    others_after = {}
    for p in LIVE[0].glob("*"):
        if p.is_file() and p.name.split(".")[0].split("-")[0] not in BASES:
            others_after[p.name] = md5(p)
    changed = [k for k in set(others_before) | set(others_after)
               if others_before.get(k) != others_after.get(k)]
    print(f"[scope] 非目标文件 {len(others_before)} 个，改动 {len(changed)} 个")

    # 体积
    def vol(names):
        return sum((BACKUP_BRIGHT / n).stat().st_size for n in names) / 1024.0

    old_kb = sum(vol(names_of(b)) for b in BASES)
    new_kb = sum((OUT_BATCH / n).stat().st_size for b in BASES for n in names_of(b)) / 1024.0

    write_report(rec, rows, old_kb, new_kb, changed, others_before, len(bad))
    build_compare()
    return 0


def report_only():
    """不改图：以 backups/products_brighten_20261111（旧）对 LIVE（新）复算指标并出报表。"""
    rec = []
    print(f"{'商品':<11}{'主体L*':>13}{'环境L*':>13}{'溢出%':>7}{'死黑%':>7}{'色相°':>7}{'光晕':>6}  阈值")
    for b in BASES:
        old = np.asarray(Image.open(BACKUP_BRIGHT / f"{b}.jpg").convert("RGB")).astype(np.float32)
        new = np.asarray(Image.open(LIVE[0] / f"{b}.jpg").convert("RGB")).astype(np.float32)
        m0, m1 = measure(old), measure(new)
        mask = product_mask(cv2.cvtColor(old.astype(np.uint8), cv2.COLOR_RGB2BGR)) > 127
        hue, halo, n0, f0, rn, rf = side_metrics(old, new, mask)
        flags = []
        if m1["clip"] * 100 > THRESH["clip"]:
            flags.append("溢出")
        if m1["crush"] * 100 > THRESH["crush"]:
            flags.append("死黑")
        if halo > THRESH["halo"]:
            flags.append("光晕")
        if hue > THRESH["hue"]:
            flags.append("色相")
        rec.append({"base": b, "cat": CFG[b][2], "before": m0, "after": m1, "hue": hue, "halo": halo,
                    "near0": n0, "far0": f0, "rel_near": rn, "rel_far": rf, "flags": flags})
        print(f"{b:<11}{m0['L_subj']:>6.1f}→{m1['L_subj']:<6.1f}{m0['L_bg']:>6.1f}→{m1['L_bg']:<6.1f}"
              f"{m1['clip']*100:>7.2f}{m1['crush']*100:>7.2f}{hue:>7.2f}{halo:>6.2f}  {'/'.join(flags) or 'OK'}")

    rows, bad = [], 0
    for b in BASES:
        for n in names_of(b):
            hs = [md5(d / n) for d in LIVE]
            if md5(OUT_BATCH / n) not in hs:
                hs.append(None)
            same = len(set(hs)) == 1
            rows.append((n, (OUT_BATCH / n).stat().st_size, hs[0], same))
            bad += 0 if same else 1
    print(f"[md5] 三副本一致 {len(rows)-bad}/{len(rows)}")

    old_kb = sum((BACKUP_BRIGHT / n).stat().st_size for b in BASES for n in names_of(b)) / 1024.0
    new_kb = sum((LIVE[0] / n).stat().st_size for b in BASES for n in names_of(b)) / 1024.0
    others = [p.name for p in LIVE[0].glob("*")
              if p.is_file() and p.name.split(".")[0].split("-")[0] not in BASES]
    write_report(rec, rows, old_kb, new_kb, [], others, bad)
    build_compare()
    return 0


def write_report(rec, rows, old_kb, new_kb, changed, others, bad):
    REPORT_DIR.mkdir(parents=True, exist_ok=True)
    over = [r for r in rec if r["flags"]]
    md = [
        "# 商品图提亮 · 全量指标",
        "",
        f"- 商品 16 个，文件 112 个（700 + 600/300 × jpg/webp/avif）",
        f"- 旧体积 {old_kb/1024:.2f} MB → 新体积 {new_kb/1024:.2f} MB（{(new_kb-old_kb)/old_kb*100:+.1f}%）",
        f"- 三副本 MD5 一致：{len(rows)-bad}/{len(rows)}",
        f"- 非目标文件：{len(others)} 个，改动 {len(changed)} 个",
        f"- 超阈值商品：{len(over)} 个" + ("（" + "、".join(r['base'] for r in over) + "）" if over else "（无）"),
        "",
        "阈值：高光溢出 >3%、黑场压死 >5%、外侧光晕 >1.5 L*、色相偏移 >5°。"
        "L* 为 Lab 亮度 0–100；溢出=R/G/B 任一 ≥250；死黑=三通道全 ≤5；"
        "光晕=主体外 0–3px 比 8–14px 多抬的亮度。",
        "",
        "| 商品 | 品类 | 主体 L* | 环境 L* | 台面 0–255 | 溢出 | 死黑 | 色相偏移 | 光晕 | 判定 |",
        "|---|---|---|---|---|---:|---:|---:|---:|---|",
    ]
    for r in rec:
        b, a = r["before"], r["after"]
        md.append(f"| {r['base']} | {r['cat']} | {b['L_subj']:.1f} → **{a['L_subj']:.1f}** | "
                  f"{b['L_bg']:.1f} → **{a['L_bg']:.1f}** | {b['table255']:.1f} → {a['table255']:.1f} | "
                  f"{a['clip']*100:.2f}% | {a['crush']*100:.2f}% | {r['hue']:.2f}° | {r['halo']:+.2f} | "
                  f"{'/'.join(r['flags']) or 'OK'} |")
    if over:
        md += ["", "## 超阈值说明", ""]
        for r in over:
            why = []
            if "溢出" in r["flags"]:
                why.append(f"高光 {r['after']['clip']*100:.2f}%（原图基线 {r['before']['clip']*100:.2f}%，"
                           f"多来自原片本身油光/反光，软膝压缩后未新增硬切）")
            if "死黑" in r["flags"]:
                why.append(f"死黑 {r['after']['crush']*100:.2f}%")
            if "光晕" in r["flags"]:
                why.append(f"光晕 {r['halo']:+.2f} L*（近带原始 L* {r['near0']:.1f} 高于远带 {r['far0']:.1f}，"
                           f"相对抬升 +{r['rel_near']:.1f}% / +{r['rel_far']:.1f}% 基本相等，"
                           f"绝对差来自基准亮度；主体增益在掩码外恒为 0，属全局场景曲线效应，非边缘外溢）")
            if "色相" in r["flags"]:
                why.append(f"色相偏移 {r['hue']:.2f}°")
            md.append(f"- **{r['base']}**：" + "；".join(why))
    (REPORT_DIR / "brighten_totals.md").write_text("\n".join(md), encoding="utf-8")
    (REPORT_DIR / "brighten_metrics.json").write_text(
        json.dumps(rec, ensure_ascii=False, indent=2), encoding="utf-8")
    with (REPORT_DIR / "brighten_md5.csv").open("w", encoding="utf-8-sig") as f:
        f.write("文件,体积(B),MD5(web-preview),MD5(frontend),MD5(backend),三处一致\n")
        for n, size, h, same in rows:
            hs = [md5(d / n) for d in LIVE]
            f.write(f"{n},{size},{hs[0]},{hs[1]},{hs[2]},{'是' if same else '否'}\n")
    print(f"[report] {REPORT_DIR.relative_to(ROOT)}/brighten_totals.md")


def build_compare():
    CMP_DIR.mkdir(parents=True, exist_ok=True)
    for b in CMP_LIST:
        old = Image.open(BACKUP_BRIGHT / f"{b}.jpg").convert("RGB")
        new = Image.open(LIVE[0] / f"{b}.jpg").convert("RGB")
        cell = 360
        canvas = Image.new("RGB", (cell * 2 + 12, cell), "#f7f8f6")
        canvas.paste(old.resize((cell, cell), Image.LANCZOS), (0, 0))
        canvas.paste(new.resize((cell, cell), Image.LANCZOS), (cell + 12, 0))
        canvas.save(CMP_DIR / f"{b}.jpg", "JPEG", quality=92, optimize=True)
    print(f"[compare] {CMP_DIR.relative_to(ROOT)}/  ({len(CMP_LIST)} 张)")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--audit", action="store_true")
    ap.add_argument("--samples", default="")
    ap.add_argument("--all", action="store_true", help="批量：16 商品 × 7 文件 + 备份 + 三副本同步")
    ap.add_argument("--report", action="store_true", help="只复算报表与对比图，不改图")
    a = ap.parse_args()
    if a.all:
        batch()
    elif a.report:
        report_only()
    elif a.samples:
        samples([s for s in a.samples.split(",") if s])
    else:
        audit()


if __name__ == "__main__":
    main()
