# -*- coding: utf-8 -*-
"""合成结果自检：主体保留率、边缘溢色、背景纯度、接地位置。"""
import sys
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
from rebuild_product_images import (  # noqa: E402
    SRC_DIR, PLATE_DIR, SAMPLE_DIR, PLATE_OF, fit_bg_model, matte, load_rgb, to_square,
    grade_plate, contact_shadow,
)

for base in sys.argv[1:]:
    a = load_rgb(SRC_DIR / f"{base}.jpg")
    b = fit_bg_model(a)
    alpha = matte(a, b)
    out = load_rgb(SAMPLE_DIR / f"{base}.jpg")
    plate = to_square(grade_plate(load_rgb(PLATE_DIR / f"plate_{PLATE_OF[base]}.jpg")))

    a_sq = to_square(a)
    al_sq = np.asarray(Image.fromarray((alpha * 255).astype(np.uint8)).resize((700, 700), Image.LANCZOS)).astype(np.float32) / 255.0
    sub = al_sq > 0.6
    bgm = al_sq < 0.02
    plate_shadowed = contact_shadow(alpha, plate)

    # 1 主体保留：主体区与原始图的平均绝对差
    d = np.abs(out - a_sq).mean(axis=2)
    keep = float(d[sub].mean())

    # 2 背景纯度：背景区输出与（已投影的）背景板的差
    db = np.abs(out - plate_shadowed).mean(axis=2)
    bgdev = float(db[bgm].mean())

    # 3 边缘一致性：边缘环与邻近不透明主体色的差（越小说明无描边）
    from PIL import ImageFilter
    ring = (al_sq > 0.08) & (al_sq < 0.92)
    if ring.sum() > 50:
        inter = (al_sq > 0.98).astype(np.float32)
        num = np.dstack([np.asarray(Image.fromarray(out[:, :, c].astype(np.uint8)).filter(ImageFilter.BoxBlur(8))).astype(np.float32) * inter for c in range(3)])
        den = np.asarray(Image.fromarray((inter * 255).astype(np.uint8)).filter(ImageFilter.BoxBlur(8))).astype(np.float32) / 255.0
        near = num / np.maximum(den, 1e-3)[..., None]
        fringe = float(np.abs(out[ring] - near[ring]).mean())
    else:
        fringe = float("nan")

    # 4 接地：主体最低点
    ys = np.where(sub.any(axis=1))[0]
    bottom = int(ys.max()) if len(ys) else -1

    # 5 亮度/色温一致性
    lum = (0.299 * out[:, :, 0] + 0.587 * out[:, :, 1] + 0.114 * out[:, :, 2]).mean()
    rb = out[:, :, 0].mean() / max(out[:, :, 2].mean(), 1)

    print(f"{base:10s} 主体保留ΔMAE={keep:5.1f}  背景贴板Δ={bgdev:4.1f}  边缘偏色={fringe:6.1f}  "
          f"主体最低y={bottom:3d}  全图亮度={lum:5.1f}  R/B={rb:.3f}  主体占比={sub.mean():.1%}")
