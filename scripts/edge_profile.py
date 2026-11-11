# -*- coding: utf-8 -*-
"""沿主体边界的亮度径向剖面：判断环带变亮是「白边」还是「果实自身高光」。"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "scripts"))

import cv2
import numpy as np
from PIL import Image
from scipy import ndimage

from edge_montage import product_mask
from check_final_image import luma

p = Path(sys.argv[1] if len(sys.argv) > 1 else "_img_work/samples/tomato.jpg")
arr = np.asarray(Image.open(p).convert("RGB")).astype(np.float32)
bgr = cv2.cvtColor(arr.astype(np.uint8), cv2.COLOR_RGB2BGR)
m = product_mask(bgr) > 127
out = ~m
d_in = ndimage.distance_transform_edt(m)
d_out = ndimage.distance_transform_edt(out)
L = luma(arr)

print(f"{p.name}  主体覆盖率 {m.mean()*100:.1f}%")
print(f"{'位置':<22}{'平均L':>8}{'相对内侧基准':>14}")
base = L[m & (d_in > 6) & (d_in <= 12)].mean()
rows = [
    ("外侧 4–6px", out & (d_out > 4) & (d_out <= 6)),
    ("外侧 2–4px", out & (d_out > 2) & (d_out <= 4)),
    ("外侧 0–2px(背景侧)", out & (d_out <= 2)),
    ("内侧 0–1px(过渡)", m & (d_in <= 1)),
    ("内侧 1–2px", m & (d_in > 1) & (d_in <= 2)),
    ("内侧 2–3px", m & (d_in > 2) & (d_in <= 3)),
    ("内侧 3–5px", m & (d_in > 3) & (d_in <= 5)),
    ("内侧 5–8px", m & (d_in > 5) & (d_in <= 8)),
    ("内侧 8–12px(基准)", m & (d_in > 8) & (d_in <= 12)),
]
for name, sel in rows:
    if sel.sum() == 0:
        print(f"{name:<22}{'—':>8}")
        continue
    v = L[sel].mean()
    print(f"{name:<22}{v:>8.1f}{v - base:>+14.1f}")
print(f"基准（内侧 6–12px）L = {base:.1f}")
