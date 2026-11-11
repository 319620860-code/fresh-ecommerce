# -*- coding: utf-8 -*-
"""成品图白边/暗边质检（不依赖 alpha，用 GrabCut 估主体掩码）。

判据（v3）: 均值ΔL > +3 或 近白占比 > 5% 或 局部ΔL < -25  → FAIL
"""
import sys
from pathlib import Path

import cv2
import numpy as np
from PIL import Image
from scipy import ndimage

sys.path.insert(0, str(Path(__file__).resolve().parent))
from edge_montage import product_mask  # noqa: E402


def luma(x):
    return 0.299 * x[..., 0] + 0.587 * x[..., 1] + 0.114 * x[..., 2]


def score(path: Path, mask_path: Path = None):
    arr = np.asarray(Image.open(path).convert("RGB")).astype(np.float32)
    if mask_path is None:
        # 走 matting 的商品会在同目录留一份真 alpha，优先用它，避免估掩码带来的误差
        cand = path.with_name(path.stem + "_alpha.png")
        if cand.exists():
            mask_path = cand
    if mask_path:
        m = np.asarray(Image.open(mask_path).convert("L")) > 127
        mask_src = "alpha"
    else:
        bgr = cv2.cvtColor(arr.astype(np.uint8), cv2.COLOR_RGB2BGR)
        m = product_mask(bgr) > 127
        mask_src = "auto"

    d_in = ndimage.distance_transform_edt(m)
    ring = m & (d_in <= 3)
    inner = m & (d_in > 5) & (d_in <= 12)
    L = luma(arr)
    dl = float(L[ring].mean() - L[inner].mean())

    deep = d_in > 6
    _, idx = ndimage.distance_transform_edt(~deep, return_indices=True)
    dl_local = float((L[ring] - L[idx[0], idx[1]][ring]).mean())

    white = float(((L[ring] > L[inner].mean() + 18) &
                   (arr[ring].min(axis=1) >= 200)).mean())

    # 细亮脊检测（白圈的本质是贴合轮廓的 1–2px 亮线）
    th = cv2.morphologyEx(L.astype(np.uint8), cv2.MORPH_TOPHAT,
                          np.ones((5, 5), np.uint8)).astype(np.float32)
    ridge = float(th[m & (d_in <= 2)].mean())

    # 外溢：背景侧近带若比远带更亮，才说明主体把亮色「漏」到了背景上（白圈的本质特征）
    d_out = ndimage.distance_transform_edt(~m)
    near = (~m) & (d_out <= 2)
    far = (~m) & (d_out > 4) & (d_out <= 6)
    halo = float(L[near].mean() - L[far].mean()) if near.any() and far.any() else 0.0

    reasons = []
    if dl > 3.0:
        reasons.append("白边ΔL")
    if white > 0.05:
        reasons.append("近白过多")
    if dl_local < -25.0:
        reasons.append("暗描边")
    return {"dl": dl, "dl_local": dl_local, "white": white, "ridge": ridge,
            "halo": halo, "ok": not reasons, "reason": "+".join(reasons),
            "coverage": float(m.mean()), "mask_src": mask_src}


if __name__ == "__main__":
    print(f"{'文件':<22}{'掩码':>6}{'覆盖率':>8}{'均值ΔL':>9}{'局部ΔL':>9}{'近白':>8}{'亮脊':>7}{'外溢':>8}{'判定':>14}")
    rc = 0
    for p in sys.argv[1:]:
        s = score(Path(p))
        print(f"{Path(p).name:<22}{s['mask_src']:>6}{s['coverage']:>8.1%}{s['dl']:>9.1f}{s['dl_local']:>9.1f}"
              f"{s['white']:>8.1%}{s['ridge']:>7.1f}{s['halo']:>8.1f}"
              f"{('PASS' if s['ok'] else s['reason']):>14}")
        rc |= 0 if s["ok"] else 1
    sys.exit(rc)
