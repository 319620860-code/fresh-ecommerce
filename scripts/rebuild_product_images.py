# -*- coding: utf-8 -*-
"""商品图实景化重建 v2：trimap + KNN 闭式 matting + 边缘内缩 + 去溢色 + 投影重建。

关键约束（v1 的白描边缺陷回顾）
  v1 用「色差硬阈值」直接二值化 alpha，把抗锯齿边上的「商品色 × 白底」混合像素
  当成不透明前景，贴到深色木台面上就是一圈亮白描边。v2 改为：
    1. trimap（确定前景 / 确定背景 / 未知带）
    2. KNN matting 求连续 alpha（pymatting.estimate_alpha_knn）
    3. estimate_foreground_ml 反解前景 F —— 这一步同时完成去溢色
    4. alpha 内缩 1px（按边缘长度自适应可到 2px）+ 0.8px 羽化
    5. 边带亮度封顶：半透明带内亮度不得超过邻近主体内侧 + 阈值，彻底杀掉白晕
    6. 方向性投影：光从左上来，影落到右下，含接触阴影

用法:
  python scripts/rebuild_product_images.py --samples
  python scripts/rebuild_product_images.py --only tomato,shrimp
  python scripts/rebuild_product_images.py --all
  python scripts/rebuild_product_images.py --qc tomato
"""
import argparse
import shutil
import sys
from pathlib import Path

import numpy as np
import cv2
from PIL import Image, ImageFilter
from scipy import ndimage
from pymatting import estimate_alpha_knn, estimate_foreground_ml

ROOT = Path(__file__).resolve().parent.parent
SRC_DIR = ROOT / "web-preview" / "products"
PLATE_DIR = ROOT / "_img_work" / "plates"
SAMPLE_DIR = ROOT / "_img_work" / "samples"
BACKUP_DIR = ROOT / "backups" / "products_before_scene_20261111"

MASTER = 700
VARIANTS = (600, 300)
FORMATS = {"jpg": "JPEG", "webp": "WEBP", "avif": "AVIF"}

PLATE_OF = {
    "apple": "produce", "apple-fuji": "produce", "pear": "produce",
    "cherry": "produce", "blueberry": "produce", "strawberry": "produce",
    "durian": "produce", "tomato": "produce", "spinach": "produce",
    "chicken": "meat", "lamb": "meat",
    "shrimp": "seafood", "crab": "seafood",
    "egg": "dairy", "milk": "dairy",
    "dumpling": "noodle",
}
PHOTO_BASED = {"crab", "dumpling", "durian", "pear"}
# 亮面/高光/浅底软阴影类：轮廓本身带反光，抠像必留白圈，一律整图重生成
GLOSSY = {"tomato", "shrimp", "milk", "apple", "apple-fuji", "pear", "cherry",
          "blueberry", "strawberry", "egg", "durian", "crab"}
# 哑光、边缘干净：叶菜、肉块，走 matting 合成
MATTE = {"spinach", "chicken", "lamb"}

TARGET_LUMA = 150.0
TARGET_RB = 1.10
WB_STRENGTH = 0.6

# 白边 / 描边判据（v3 收紧）
WHITE_DL_MAX = 3.0         # 均值ΔL 上限，> +3 判白边
WHITE_RATIO_MAX = 0.05     # 近白占比上限，> 5% 判白边
DARK_DL_MIN = -25.0        # 局部ΔL 下限，< -25 判“边缘过暗有描边”
NEAR_WHITE = 200


def load_rgb(path: Path) -> np.ndarray:
    return np.asarray(Image.open(path).convert("RGB")).astype(np.float32)


def luma(x: np.ndarray) -> np.ndarray:
    return 0.299 * x[..., 0] + 0.587 * x[..., 1] + 0.114 * x[..., 2]


def box_mean(a: np.ndarray, r: int) -> np.ndarray:
    img = Image.fromarray(np.clip(a, 0, 255).astype(np.uint8), "L")
    return np.asarray(img.filter(ImageFilter.BoxBlur(max(1, r)))).astype(np.float32)


# ---------------------------------------------------------------- 背景建模
def fit_bg_model(a: np.ndarray) -> np.ndarray:
    """按行稳健拟合垂直渐变背景，返回同尺寸 B。原图背景是纯色垂直渐变。"""
    h, w, _ = a.shape
    m = max(6, w // 24)
    left = a[:, :m, :].mean(axis=1)
    right = a[:, -m:, :].mean(axis=1)
    lstd = a[:, :m, :].std(axis=1).max(axis=1)
    rstd = a[:, -m:, :].std(axis=1).max(axis=1)
    gap = np.abs(left - right).max(axis=1)

    valid = (lstd < 4.0) & (rstd < 4.0) & (gap < 10.0)
    if valid.sum() < h * 0.12:
        valid = (lstd < 9.0) & (rstd < 9.0) & (gap < 22.0)
    if valid.sum() < 8:
        raise RuntimeError("背景行样本不足，无法建模")

    ys = np.arange(h, dtype=np.float64)
    yv = ys[valid][:, None]
    est = (left + right) / 2.0
    model = np.zeros((h, 3))
    for c in range(3):
        target = est[valid, c]
        X = np.concatenate([np.ones_like(yv), yv, yv ** 2], axis=1)
        coef, *_ = np.linalg.lstsq(X, target, rcond=None)
        for _ in range(6):
            res = target - X @ coef
            s = 1.4826 * np.median(np.abs(res - np.median(res))) + 1e-3
            wgt = np.where(np.abs(res) <= 1.345 * s, 1.0,
                           1.345 * s / np.maximum(np.abs(res), 1e-6))
            coef, *_ = np.linalg.lstsq(X * wgt[:, None], target * wgt, rcond=None)
        Xf = np.concatenate([np.ones_like(ys)[:, None], ys[:, None], (ys ** 2)[:, None]], axis=1)
        model[:, c] = Xf @ coef
    return np.repeat(model[:, None, :], w, axis=1).astype(np.float32)


# ---------------------------------------------------------------- trimap + matting
def build_trimap(a: np.ndarray, b: np.ndarray) -> np.ndarray:
    """0=确定背景 0.5=未知带 1=确定前景。"""
    dist = np.abs(a - b).max(axis=2)
    fg_core = dist > 46
    bg_core = dist < 12
    fg = ndimage.binary_erosion(fg_core, np.ones((5, 5)))
    bg = ndimage.binary_dilation(bg_core, np.ones((3, 3)))
    tri = np.full(a.shape[:2], 0.5, dtype=np.float64)
    tri[bg] = 0.0
    tri[fg] = 1.0
    # 保证未知带确实存在（否则 matting 退化成二值）
    if (tri == 0.5).sum() < 500:
        tri = np.where(ndimage.binary_dilation(fg_core, np.ones((5, 5))) & ~fg, 0.5, tri)
    return tri


def matte(a: np.ndarray, b: np.ndarray) -> np.ndarray:
    tri = build_trimap(a, b)
    img01 = np.clip(a, 0, 255).astype(np.float64) / 255.0
    alpha = estimate_alpha_knn(img01, tri)
    alpha = np.clip(alpha, 0.0, 1.0).astype(np.float32)

    # 边缘内缩：1px 起步，边缘越长（细节越多）收到 2px，避免白圈残留
    perimeter = float((ndimage.binary_dilation(alpha > 0.5) ^ (alpha > 0.5)).sum())
    shrink = 2 if perimeter / alpha.size > 0.08 else 1
    alpha = ndimage.grey_erosion(alpha, size=(2 * shrink + 1, 2 * shrink + 1))
    # 羽化 0.8px
    alpha = ndimage.gaussian_filter(alpha, sigma=0.8)
    alpha[alpha < 0.03] = 0.0
    return np.clip(alpha, 0, 1).astype(np.float32)


def despill(a: np.ndarray, alpha: np.ndarray) -> np.ndarray:
    """反解前景（去除底色混入），并对边带做亮度封顶 + 色度回收。

    关键：边带内没有可靠的主体采样，必须用「最近的主体内部像素」作为参考色，
    不能用邻域盒均值（边带处主体占比趋零，归一化会爆炸成随机暗色）。
    """
    img01 = np.clip(a, 0, 255).astype(np.float64) / 255.0
    f = estimate_foreground_ml(img01, alpha.astype(np.float64))
    f = np.clip(f * 255.0, 0, 255).astype(np.float32)

    interior = alpha > 0.97
    if not interior.any():
        return f

    band = (alpha > 0.0) & (alpha < 0.985)

    # 「更深的主体内部」作参考色：避开轮廓处的高光，避免把高光当参考而放过白边
    mask = alpha > 0.5
    d_in = ndimage.distance_transform_edt(mask)
    deep = d_in > 8
    if not deep.any():
        return f
    _, idx = ndimage.distance_transform_edt(~deep, return_indices=True)
    ref = f[idx[0], idx[1]].astype(np.float32)
    ref_l = luma(ref) + 10.0

    # 边缘环带 1–4px：先做亮度封顶，再按偏移强度向参考色混合（保留纹理、去掉白晕）
    edge = mask & (d_in <= 4)
    cur_l = luma(f)
    over = (edge | band) & (cur_l > ref_l)
    f[over] *= (ref_l[over] / np.maximum(cur_l[over], 1e-3))[:, None]

    cur_l = luma(f)
    halo = edge & (cur_l > luma(ref) + 4.0)
    t = np.clip((cur_l - luma(ref)) / 18.0, 0.0, 1.0) * 0.6
    t = ndimage.gaussian_filter(t, sigma=max(0.8, 1.2))
    t = (t * halo)[..., None]
    f = f * (1 - t) + ref * t

    if band.any():
        w = (np.clip(1.0 - alpha, 0, 1) ** 1.8 * 0.85)[..., None]
        f = f * (1 - w) + ref * w
    return np.clip(f, 0, 255).astype(np.float32)


# ---------------------------------------------------------------- 背景板
def plate_stats(p: np.ndarray):
    return float(luma(p).mean()), float(p.reshape(-1, 3).mean(axis=0)[0] /
                                     max(p.reshape(-1, 3).mean(axis=0)[2], 1.0))


def grade_plate(p: np.ndarray) -> np.ndarray:
    l, _ = plate_stats(p)
    q = p * float(np.clip(TARGET_LUMA / max(l, 1.0), 0.55, 1.9))
    cur = q[:, :, 0].mean() / max(q[:, :, 2].mean(), 1.0)
    want = cur * (TARGET_RB / cur) ** WB_STRENGTH
    q[:, :, 0] *= (want / cur) ** 0.5
    q[:, :, 2] *= (cur / want) ** 0.5
    return np.clip(q, 0, 255)


def grade_subject(f: np.ndarray, alpha: np.ndarray, plate: np.ndarray) -> np.ndarray:
    ys, xs = np.where(alpha > 0.9)
    if len(ys) < 500:
        return f
    sub = f[ys, xs]
    sub_l = float(luma(sub).mean())
    plate_l, _ = plate_stats(plate)
    k = float(np.clip(1.0 + (plate_l - sub_l) / 2400.0, 0.94, 1.05))
    return np.clip(f * k, 0, 255)


def contact_shadow(alpha: np.ndarray, plate: np.ndarray) -> np.ndarray:
    """光自左上 → 投影落右下；含接触阴影。"""
    h, w = alpha.shape
    solid = alpha > 0.5
    if not solid.any():
        return plate

    cols = np.where(solid.any(axis=0))[0]
    bottom = np.full(w, -1.0)
    for x in cols:
        ys = np.where(solid[:, x])[0]
        if len(ys):
            bottom[x] = ys.max()
    valid = bottom >= 0
    bottom = np.interp(np.arange(w), np.where(valid)[0], bottom[valid])

    off_x, off_y = int(w * 0.010), int(h * 0.012)     # 右下方偏移
    band = max(8, int(h * 0.085))
    yy = np.arange(h)[:, None]
    xs = np.arange(w)[None, :]

    base = np.roll(bottom, off_x)
    dist = yy - (base[None, :] + off_y)
    prof = np.clip(1.0 - np.abs(dist) / band, 0, 1) ** 1.7
    # 横向压扁到主体宽度，柔化两端
    wide = ndimage.gaussian_filter1d(prof.astype(np.float32), sigma=max(2, w // 80), axis=1)
    shadow = ndimage.gaussian_filter(wide, sigma=max(3, w // 70))

    contact = np.clip(1.0 - np.abs(dist + off_y * 0.4) / (band * 0.35), 0, 1) ** 2
    contact = ndimage.gaussian_filter(contact, sigma=max(1.5, w // 220))

    out = plate * (1.0 - 0.30 * shadow[..., None]) * (1.0 - 0.26 * contact[..., None])
    return np.clip(out, 0, 255)


def apply_corner_soften(img: np.ndarray) -> np.ndarray:
    h, w, _ = img.shape
    yy, xx = np.mgrid[0:h, 0:w]
    r = np.sqrt(((yy - (h - 1) / 2) / ((h - 1) / 2)) ** 2 +
                ((xx - (w - 1) / 2) / ((w - 1) / 2)) ** 2) / 1.4142
    return img * (1.0 - 0.10 * np.clip(r, 0, 1) ** 2)[..., None]


def to_square(img: np.ndarray, size: int = MASTER) -> np.ndarray:
    im = Image.fromarray(np.clip(img, 0, 255).astype(np.uint8))
    w, h = im.size
    if w != h:
        side = min(w, h)
        im = im.crop(((w - side) // 2, (h - side) // 2,
                      (w - side) // 2 + side, (h - side) // 2 + side))
    return np.asarray(im.resize((size, size), Image.LANCZOS)).astype(np.float32)


# ---------------------------------------------------------------- 白边质检
def white_edge_score(out: np.ndarray, alpha: np.ndarray, fg: np.ndarray = None) -> dict:
    """沿 alpha 边缘：环内 2–3px 与主体内侧 5px 比较亮度与近白占比。

    判据只针对「边缘更亮」（白边/光晕）。边缘更暗属于半透明边与深色台面的正常混合，
    不算白边。近白占比用相对判据，避免白色商品（牛奶、虾仁）自身被误判。
    """
    mask = alpha > 0.5
    if not mask.any():
        return {"dl": float("nan"), "ratio": 1.0, "ok": False}
    d_in = ndimage.distance_transform_edt(mask)
    ring = mask & (d_in <= 3)
    inner = mask & (d_in > 5) & (d_in <= 12)
    if ring.sum() < 30 or inner.sum() < 30:
        return {"dl": float("nan"), "ratio": 1.0, "ok": False}

    l_ring = float(luma(out[ring]).mean())
    l_inner = float(luma(out[inner]).mean())
    bright = (luma(out[ring]) > l_inner + 18) & (out[ring].min(axis=1) >= NEAR_WHITE)
    white = float(bright.mean())
    dl = l_ring - l_inner

    # 逐像素局部判据：环带像素 vs 其最近的主体内侧像素（避免拿远处高光区做均值比较）
    deep = d_in > 6
    _, idx = ndimage.distance_transform_edt(~deep, return_indices=True)
    ref_l_map = luma(out)[idx[0], idx[1]]
    dl_local = float((luma(out)[ring] - ref_l_map[ring]).mean())
    dl_fg = float(luma(fg[ring]).mean() - luma(fg[inner]).mean()) if fg is not None else float("nan")

    # v3 判据：均值ΔL > +3 / 近白占比 > 5% / 局部ΔL < -25（暗描边）任一命中即 FAIL
    ok = (dl <= WHITE_DL_MAX) and (white <= WHITE_RATIO_MAX) and (dl_local >= DARK_DL_MIN)
    reason = []
    if dl > WHITE_DL_MAX:
        reason.append("白边")
    if white > WHITE_RATIO_MAX:
        reason.append("近白过多")
    if dl_local < DARK_DL_MIN:
        reason.append("暗描边")
    return {"dl": dl, "dl_local": dl_local, "dl_fg": dl_fg, "ratio": white,
            "ok": bool(ok), "reason": "+".join(reason),
            "l_ring": l_ring, "l_inner": l_inner}


# ---------------------------------------------------------------- 组装
def build_one(base: str):
    src = SRC_DIR / f"{base}.jpg"
    plate_path = PLATE_DIR / f"plate_{PLATE_OF[base]}.jpg"
    if not plate_path.exists():
        raise RuntimeError(f"缺少背景板 {plate_path}")

    a = load_rgb(src)
    plate = to_square(grade_plate(load_rgb(plate_path)))

    b = fit_bg_model(a)
    alpha = matte(a, b)
    f = despill(a, alpha)
    f = grade_subject(f, alpha, plate)

    h, w, _ = a.shape
    bg = np.asarray(Image.fromarray(np.clip(plate, 0, 255).astype(np.uint8))
                    .resize((w, h), Image.LANCZOS)).astype(np.float32)
    bg = contact_shadow(alpha, bg)
    out = bg * (1.0 - alpha[..., None]) + f * alpha[..., None]
    out = to_square(out, MASTER)
    out = apply_corner_soften(out)

    al_sq = np.asarray(Image.fromarray((alpha * 255).astype(np.uint8))
                       .resize((MASTER, MASTER), Image.LANCZOS)).astype(np.float32) / 255.0
    f_sq = np.asarray(Image.fromarray(np.clip(f, 0, 255).astype(np.uint8))
                      .resize((MASTER, MASTER), Image.LANCZOS)).astype(np.float32)
    qc = white_edge_score(out, al_sq, f_sq)
    return Image.fromarray(np.clip(out, 0, 255).astype(np.uint8)), qc, al_sq


def suppress_rim(arr: np.ndarray, ceiling: float = 2.0, band: int = 12,
                 deepd: int = None) -> np.ndarray:
    """把主体轮廓内侧一圈镜面高光压回内部基准亮度。

    整图重生成没有合成边缘，但扩散模型习惯给圆形果实加一圈轮廓高光，
    肉眼就是「白边」。这里只做局部提暗（burn），不改形状、不加蒙版贴图：
    取最近的主体内部像素作参考色，轮廓 band 像素内亮度超过 ref+ceiling 的按比例压下，
    权重沿法线羽化，避免出现硬边。
    """
    from edge_montage import product_mask

    bgr = cv2.cvtColor(np.clip(arr, 0, 255).astype(np.uint8), cv2.COLOR_RGB2BGR)
    m = product_mask(bgr) > 127
    env = ndimage.binary_closing(m, np.ones((9, 9), bool))
    env = ndimage.binary_fill_holes(env)
    d_in = ndimage.distance_transform_edt(env)

    deepd = band + 3 if deepd is None else deepd
    deep = d_in > deepd
    _, idx = ndimage.distance_transform_edt(~deep, return_indices=True)
    ref = arr[idx[0], idx[1]]
    ref_l = luma(ref)
    L = luma(arr)

    over = env & (d_in <= band) & (L > ref_l + ceiling)
    gain = np.ones_like(L)
    gain[over] = (ref_l[over] + ceiling) / np.maximum(L[over], 1.0)
    t = np.clip((band + 1.0 - d_in) / (band + 1.0), 0, 1) ** 1.4
    t = np.where(env, t, 0.0)  # 只作用在主体内侧，背景一层都不许动
    g = ndimage.gaussian_filter(1.0 - t * (1.0 - gain), 0.8)
    return np.clip(arr * g[..., None], 0, 255)


def build_from_photo(src: Path):
    a = load_rgb(src)
    h, w, _ = a.shape
    g = a.max(axis=2)
    var = np.abs(g - box_mean(g, 12))
    act = var > np.percentile(var, 88)
    ys, xs = np.where(act)
    cx, cy = (xs.min() + xs.max()) / 2.0, (ys.min() + ys.max()) / 2.0
    side = int(min(w, h) * 0.94)
    x0 = int(np.clip(cx - side / 2, 0, w - side))
    y0 = int(np.clip(cy - side / 2, 0, h - side))
    im = Image.fromarray(np.clip(a[y0:y0 + side, x0:x0 + side], 0, 255).astype(np.uint8))
    arr = np.asarray(im.resize((MASTER, MASTER), Image.LANCZOS)).astype(np.float32)

    # 以「台面区域」（画面下 25%）为基准对齐曝光与色温，跨品类的商品颜色不参与归一
    band = arr[int(MASTER * 0.75):, :, :].reshape(-1, 3)
    band = band[band.max(axis=1) > 40]
    if len(band) > 500:
        bl = float(luma(band).mean())
        k = float(np.clip(TARGET_LUMA / max(bl, 1.0), 0.70, 1.40))
        arr = arr * k
        cur = band[:, 0].mean() / max(band[:, 2].mean(), 1.0)
        want = cur * (TARGET_RB / cur) ** WB_STRENGTH
        arr[:, :, 0] *= (want / cur) ** 0.5
        arr[:, :, 2] *= (cur / want) ** 0.5
    arr = np.clip(arr, 0, 255)
    arr = suppress_rim(arr)
    arr = apply_corner_soften(arr)
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8))


def save_all(master: Image.Image, base: str, out_dir: Path) -> list:
    out_dir.mkdir(parents=True, exist_ok=True)
    master.save(out_dir / f"{base}.jpg", "JPEG", quality=92, optimize=True, progressive=True)
    names = [f"{base}.jpg"]
    for width in VARIANTS:
        rs = master.resize((width, width), Image.LANCZOS)
        for ext, fmt in FORMATS.items():
            dst = out_dir / f"{base}-{width}.{ext}"
            if fmt == "AVIF":
                rs.save(dst, fmt, quality=60)
            else:
                rs.save(dst, fmt, quality=86, optimize=True, method=6)
            names.append(dst.name)
    return names


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--samples", action="store_true")
    ap.add_argument("--all", action="store_true")
    ap.add_argument("--qc", action="store_true", help="只对已出样张跑白边质检")
    ap.add_argument("--only", default="")
    ap.add_argument("--from-photo", default="", help="base:路径，整图重生成路线")
    ap.add_argument("--rebuild-kept", action="store_true",
                    help="按原参数重跑已定稿的 matting 商品，仅用于补出 alpha 复检")
    args = ap.parse_args()

    if args.qc:
        for base in [t for t in (args.only.split(",") if args.only else []) if t]:
            img = load_rgb(SAMPLE_DIR / f"{base}.jpg")
            alpha = None
            print(f"{base}: 需要 alpha，改用 build 流程")  # 由 --samples 输出
        return 0

    if args.from_photo:
        base, src = args.from_photo.split(":", 1)
        out_dir = SAMPLE_DIR if args.samples else SRC_DIR
        img = build_from_photo(Path(src))
        names = save_all(img, base, out_dir)
        print(f"  OK {base:10s} (photo) files={len(names)} -> {out_dir}")
        return 0

    if args.all and not BACKUP_DIR.exists():
        shutil.copytree(SRC_DIR, BACKUP_DIR)
        print(f"[backup] {BACKUP_DIR.relative_to(ROOT)}")

    targets = [t for t in args.only.split(",") if t] or sorted(PLATE_OF)
    if not args.rebuild_kept:
        targets = [t for t in targets if t in MATTE]
    out_dir = SAMPLE_DIR if args.samples else SRC_DIR
    if not targets:
        print("没有可走 matting 的商品（亮面类需整图重生成）")
        return 0

    failed = []
    print(f"{'商品':<12}{'均值ΔL':>9}{'局部ΔL':>9}{'近白占比':>10}{'判定':>7}{'主图KB':>9}")
    for base in targets:
        try:
            img, qc, al = build_one(base)
            names = save_all(img, base, out_dir)
            if out_dir == SAMPLE_DIR:
                # 存一份真 alpha，成品图复检时可直接用它取环带，不必再猜主体掩码
                Image.fromarray((al * 255).astype(np.uint8), "L").save(
                    out_dir / f"{base}_alpha.png")
            kb = (out_dir / f"{base}.jpg").stat().st_size / 1024
            verdict = "PASS" if qc["ok"] else qc["reason"]
            if not qc["ok"]:
                failed.append(base)
            print(f"{base:<12}{qc['dl']:>9.1f}{qc['dl_local']:>9.1f}{qc['ratio']:>10.1%}{verdict:>7}{kb:>9.0f}")
        except Exception as e:  # noqa: BLE001
            failed.append(base)
            print(f"{base:<12}{'-':>9}{'-':>9}{'-':>10}{'ERR':>7}  {e}")
    print(f"\n输出: {out_dir}")
    if failed:
        print(f"未通过/异常: {', '.join(failed)}  → 需改走整图重生成")
    return 0 if not failed else 1


if __name__ == "__main__":
    sys.exit(main())



