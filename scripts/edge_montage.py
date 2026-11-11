# -*- coding: utf-8 -*-
"""生成 400% 边缘放大对照图：沿主体外轮廓取 4 处，拼成一张，肉眼可直接看白圈/描边。

用法:
  python scripts/edge_montage.py <图片路径> <输出png> [--scale 4] [--win 44]
"""
import argparse
import sys
from pathlib import Path

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont
from scipy import ndimage

FONT_CANDIDATES = [
    r"C:\Windows\Fonts\msyh.ttc",
    r"C:\Windows\Fonts\msyhbd.ttc",
    r"C:\Windows\Fonts\simhei.ttf",
]


def load_font(size: int):
    for f in FONT_CANDIDATES:
        if Path(f).exists():
            return ImageFont.truetype(f, size)
    return ImageFont.load_default()


def product_mask(bgr: np.ndarray, hard: bool = True) -> np.ndarray:
    """场景图主体掩码：以边框颜色聚类为背景调色板，色差超阈值即主体。

    不用 GrabCut：整图矩形初始化会把浅色墙面并进前景 GMM，
    实测会把番茄上方的墙一起判成主体，环带统计因此全部失真。
    """
    h, w = bgr.shape[:2]
    cv2.setRNGSeed(0)  # k-means++ 是随机初始化，固定种子保证掩码与指标可复现
    lab = cv2.cvtColor(bgr, cv2.COLOR_BGR2LAB).astype(np.float32)
    ring = 16
    border = np.zeros((h, w), bool)
    border[:ring, :] = border[-ring:, :] = True
    border[:, :ring] = border[:, -ring:] = True
    crit = (cv2.TERM_CRITERIA_EPS + cv2.TERM_CRITERIA_MAX_ITER, 30, 0.5)
    _, _, centers = cv2.kmeans(lab[border], 6, None, crit, 3, cv2.KMEANS_PP_CENTERS)
    centers = centers.astype(np.float32)

    flat = lab.reshape(-1, 3)
    dist = np.full(flat.shape[0], 1e9, np.float32)
    for c in centers:
        dist = np.minimum(dist, np.linalg.norm(flat - c, axis=1))
    dist = dist.reshape(h, w)

    m = ((dist > 22) * 255).astype(np.uint8)
    m = cv2.morphologyEx(m, cv2.MORPH_OPEN, np.ones((5, 5), np.uint8))
    m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, np.ones((15, 15), np.uint8))
    n, lb, stats, _ = cv2.connectedComponentsWithStats(m, 8)
    best_id, best_area = 0, 0
    for i in range(1, n):
        x, y, bw, bh, area = stats[i]
        if x <= 2 or y <= 2 or x + bw >= w - 2 or y + bh >= h - 2:
            continue  # 贴边连通域是桌面/餐布，不是主体
        if area > best_area:
            best_id, best_area = i, area
    if best_id == 0 or best_area < h * w * 0.06:
        # 龙门阵：深色主体压在深色台面上（蟹/虾/羊排）时，边框调色板会把主体一起吃掉，
        # 覆盖率塌到 1% 以下，这里退回 GrabCut 矩形初始化兜底。
        return _grabcut_mask(bgr)
    out = ((lb == best_id) * 255).astype(np.uint8)
    out = ndimage.binary_fill_holes(out > 0).astype(np.uint8) * 255
    out = cv2.morphologyEx(out, cv2.MORPH_CLOSE, np.ones((9, 9), np.uint8))
    return out


def _grabcut_mask(bgr: np.ndarray) -> np.ndarray:
    h, w = bgr.shape[:2]
    m = np.zeros((h, w), np.uint8)
    rect = (int(w * 0.08), int(h * 0.10), int(w * 0.84), int(h * 0.80))
    bgd, fgd = np.zeros((1, 65), np.float64), np.zeros((1, 65), np.float64)
    cv2.grabCut(bgr, m, rect, bgd, fgd, 8, cv2.GC_INIT_WITH_RECT)
    m = np.where((m == 1) | (m == 3), 255, 0).astype(np.uint8)
    m = cv2.morphologyEx(m, cv2.MORPH_CLOSE, np.ones((9, 9), np.uint8))
    n, lb, stats, _ = cv2.connectedComponentsWithStats(m, 8)
    best_id, best_area = 0, 0
    for i in range(1, n):
        x, y, bw, bh, area = stats[i]
        if x <= 2 or y <= 2 or x + bw >= w - 2 or y + bh >= h - 2:
            continue
        if area > best_area:
            best_id, best_area = i, area
    if best_id == 0:
        raise RuntimeError("未找到主体轮廓")
    out = ((lb == best_id) * 255).astype(np.uint8)
    out = ndimage.binary_fill_holes(out > 0).astype(np.uint8) * 255
    return cv2.morphologyEx(out, cv2.MORPH_CLOSE, np.ones((9, 9), np.uint8))


def pick_points(mask: np.ndarray, n: int = 4) -> list:
    """沿轮廓等角度取点，避开贴边的裁切边。"""
    cnts, _ = cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
    c = max(cnts, key=cv2.contourArea)
    M = cv2.moments(c)
    cx, cy = M["m10"] / M["m00"], M["m01"] / M["m00"]
    pts = c.reshape(-1, 2)
    h, w = mask.shape
    pts = [p for p in pts if 30 < p[0] < w - 30 and 30 < p[1] < h - 30]
    ang = np.degrees(np.arctan2([p[1] - cy for p in pts], [p[0] - cx for p in pts]))
    picked = []
    for target in (225, 315, 45, 135):
        idx = int(np.argmin(np.abs(((ang - target + 180) % 360) - 180)))
        picked.append(tuple(int(v) for v in pts[idx]))
    return picked


def build(img_path: Path, out: Path, scale: int = 4, win: int = 44):
    img = Image.open(img_path).convert("RGB")
    arr = np.asarray(img)
    bgr = cv2.cvtColor(arr, cv2.COLOR_RGB2BGR)
    mask = product_mask(bgr)
    pts = pick_points(mask, 4)

    W, H = img.size
    half = win // 2
    cell = win * scale
    pad = 14
    label_h = 30
    head_h = 34
    thumb_w = 170
    total_w = pad + thumb_w + pad + 4 * (cell + pad)
    total_h = head_h + label_h + cell + pad * 2 + 190
    canvas = Image.new("RGB", (total_w, total_h), "#f7f8f6")
    d = ImageDraw.Draw(canvas)
    f_title = load_font(17)
    f_label = load_font(13)

    # 缩略图 + 取样点标记
    thumb = img.resize((thumb_w, thumb_w), Image.LANCZOS)
    ty = head_h + label_h
    canvas.paste(thumb, (pad, ty))
    for i, (x, y) in enumerate(pts, 1):
        tx, tyy = pad + x * thumb_w / W, ty + y * thumb_w / H
        d.ellipse([tx - 9, tyy - 9, tx + 9, tyy + 9], outline="#d9480f", width=2)
        d.text((tx - 4, tyy - 7), str(i), fill="#d9480f", font=f_label)

    # 4 张 400% 放大
    for i, (x, y) in enumerate(pts, 1):
        box = (max(0, x - half), max(0, y - half), min(W, x + half), min(H, y + half))
        crop = img.crop(box).resize((cell, cell), Image.LANCZOS)
        px = pad + thumb_w + pad + (i - 1) * (cell + pad)
        canvas.paste(crop, (px, ty))
        d.rectangle([px, ty, px + cell - 1, ty + cell - 1], outline="#c9d1c9")
        d.text((px, ty - label_h + 6), f"#{i}  ({x},{y})  {scale*100}%", fill="#3c4b43", font=f_label)

    d.text((pad, 9), f"边缘 400% 放大检查 · {img_path.name} · {W}×{H}", fill="#22302a", font=f_title)
    out.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(out, "PNG", optimize=True)
    print(f"{img_path.name}: 取样点 {pts} -> {out}")
    return pts


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("image")
    ap.add_argument("out")
    ap.add_argument("--scale", type=int, default=4)
    ap.add_argument("--win", type=int, default=44)
    a = ap.parse_args()
    build(Path(a.image), Path(a.out), a.scale, a.win)
