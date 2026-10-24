# -*- coding: utf-8 -*-
"""生成商品图多规格（WebP / AVIF / JPEG 300 / 600），供前端 <picture> + srcset 按视口/DPR 选择。

背景（维度6 移动端性能）：
  商品主图原图普遍 700~1440px、数百 KB，而列表卡片在手机上仅显示约 180px。
  预生成 300 / 600 两档 WebP + JPEG 规格，浏览器按 sizes 自动选最小够用图，
  首屏图片流量可降一个数量级。

透明通道（重要）：
  商品主图是抠图（PNG/带 alpha 的 JPEG），**必须保留透明底**。
  WebP / AVIF 原生支持 alpha，直接以 RGBA 保存；
  JPEG 不支持 alpha，统一以白底合成（切勿 convert('RGB')，那会把透明压成黑色）。

约束：
  - 只处理 frontend/public/products 下的内置图；p_ 前缀（后台上传图）跳过，
    上传图无规格时前端走单图，避免 404。
  - 不放大：目标宽大于原图宽时按原图宽保存（保证规格文件一定存在，无 404）。
  - 幂等：目标文件比原图新则跳过；--force 强制全部重建。

用法：python packaging/gen_image_variants.py [--force]
"""
import glob
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PRODUCTS = os.path.join(ROOT, 'frontend', 'public', 'products')
TARGETS = (300, 600)
QUALITY_JPG = 82
QUALITY_WEBP = 80
QUALITY_AVIF = 60
# 已生成的规格文件名形如 name-300.jpg / name-600.webp，避免被再次当作源图
VARIANT_RE = re.compile(r'-\d+$')


def has_alpha(im):
    return im.mode in ('RGBA', 'LA') or (im.mode == 'P' and 'transparency' in im.info)


def flatten_white(im):
    """将带 alpha 的图以白底合成，用于不支持透明的 JPEG。"""
    from PIL import Image

    rgba = im.convert('RGBA')
    bg = Image.new('RGB', rgba.size, (255, 255, 255))
    bg.paste(rgba, mask=rgba.getchannel('A'))
    return bg


def main():
    force = '--force' in sys.argv
    try:
        from PIL import Image
    except Exception as e:  # noqa: BLE001
        print('  [跳过] 未安装 Pillow，无法生成图片规格: {}'.format(e))
        return 0
    if not os.path.isdir(PRODUCTS):
        print('  [跳过] 目录不存在: {}'.format(PRODUCTS))
        return 0

    srcs = []
    for ext in ('*.jpg', '*.jpeg', '*.png'):
        srcs.extend(glob.glob(os.path.join(PRODUCTS, ext)))

    made, skipped, failed = 0, 0, 0
    for src in srcs:
        name = os.path.splitext(os.path.basename(src))[0]
        # 跳过上传图（无预生成规格）与已是规格的文件（name-300 / name-600）
        if name.startswith('p_') or VARIANT_RE.search(name):
            continue
        try:
            raw = Image.open(src)
            raw.load()
            alpha = has_alpha(raw)
            im = raw.convert('RGBA') if alpha else raw.convert('RGB')
        except Exception as e:  # noqa: BLE001
            print('  [警告] 无法读取 {}: {}'.format(os.path.basename(src), e))
            failed += 1
            continue
        src_mtime = os.path.getmtime(src)
        w, h = im.size
        for t in TARGETS:
            tw = min(t, w)
            th = max(1, round(h * tw / w))
            resized = im if tw == w else im.resize((tw, th), Image.LANCZOS)
            for ext, fmt, q, extra in (
                ('jpg', 'JPEG', QUALITY_JPG, {'optimize': True, 'progressive': True}),
                ('webp', 'WEBP', QUALITY_WEBP, {'method': 6}),
                ('avif', 'AVIF', QUALITY_AVIF, {'speed': 6}),
            ):
                out = os.path.join(PRODUCTS, '{}-{}.{}'.format(name, t, ext))
                if not force and os.path.exists(out) and os.path.getmtime(out) >= src_mtime:
                    skipped += 1
                    continue
                payload = flatten_white(resized) if fmt == 'JPEG' else resized
                payload.save(out, fmt, quality=q, **extra)
                made += 1

    print('  生成 {} 个规格，跳过 {} 个已最新，失败 {}'.format(made, skipped, failed))
    return 0


if __name__ == '__main__':
    sys.exit(main())
