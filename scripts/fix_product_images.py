# -*- coding: utf-8 -*-
"""商品图数据质量修复（P0-1）

1) 扩展名与内容不符：把「PNG 内容 + .jpg 扩展名」的 10 张主图转码为真 JPEG
2) 假规格：用高分辨率母图重出 blueberry / strawberry 的 700 主图与 -300/-600 三格式变体
3) 写出前后对照报告，保证 LazyImg 的 srcset 约定（300/600 × jpg/webp/avif）零 404

用法: python scripts/fix_product_images.py [--dry-run]
"""
import argparse
import shutil
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
SRC_DIR = ROOT / "web-preview" / "products"
MAINS = ["apple", "blueberry", "chicken", "crab", "dumpling", "durian",
         "egg", "lamb", "milk", "pear", "shrimp", "spinach", "strawberry", "tomato"]
VARIANT_WIDTHS = (300, 600)
FORMATS = {"jpg": "JPEG", "webp": "WEBP", "avif": "AVIF"}


def content_format(path: Path) -> str:
    with path.open("rb") as fh:
        head = fh.read(16)
    if head[:8] == b"\x89PNG\r\n\x1a\n":
        return "png"
    if head[:2] == b"\xff\xd8":
        return "jpg"
    if head[:4] == b"RIFF" and head[8:12] == b"WEBP":
        return "webp"
    if head[4:12].find(b"ftyp") >= 0:
        return "avif"
    return "?"


def to_rgb(img: Image.Image) -> Image.Image:
    if img.mode in ("RGBA", "LA"):
        bg = Image.new("RGB", img.size, (255, 255, 255))
        bg.paste(img, mask=img.split()[-1])
        return bg
    return img.convert("RGB")


def strip_watermark(img: Image.Image, band: int = 48) -> Image.Image:
    """AI 母图右下角带生成水印：白底图上直接以白色覆盖底部条带。"""
    out = img.copy()
    out.paste((255, 255, 255), (0, out.height - band, out.width, out.height))
    return out


def save_variants(master: Image.Image, base: str, out_dir: Path) -> list[str]:
    written = []
    for width in VARIANT_WIDTHS:
        ratio = width / master.width
        resized = master.resize((width, round(master.height * ratio)), Image.LANCZOS)
        for ext, pil_fmt in FORMATS.items():
            dst = out_dir / f"{base}-{width}.{ext}"
            kwargs = {"quality": 88, "optimize": True} if pil_fmt in ("JPEG", "WEBP") else {"quality": 60}
            resized.save(dst, pil_fmt, **kwargs)
            written.append(f"{dst.name} {resized.width}x{resized.height}")
    return written


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--blueberry", help="blueberry 高分辨率母图路径")
    parser.add_argument("--strawberry", help="strawberry 高分辨率母图路径")
    parser.add_argument("--force", action="store_true", help="规格已达标也重出")
    args = parser.parse_args()

    backup = ROOT / "backups" / "products_backup_20261024"
    if not backup.exists() and not args.dry_run:
        backup.parent.mkdir(parents=True, exist_ok=True)
        shutil.copytree(SRC_DIR, backup)
        print(f"[backup] backups/{backup.name}/")

    print("\n== 1. 扩展名与内容不符 ==")
    fixed = 0
    for path in sorted(SRC_DIR.glob("*.jpg")):
        fmt = content_format(path)
        if fmt == "jpg":
            continue
        print(f"  {path.name}: 内容={fmt} -> 转码 JPEG", end="")
        if args.dry_run:
            print(" (dry-run)")
            continue
        img = to_rgb(Image.open(path))
        img.save(path, "JPEG", quality=92, optimize=True)
        print(" 完成")
        fixed += 1
    print(f"  修复 {fixed} 张")

    print("\n== 2. 假 600 规格 ==")
    gen_map = {"blueberry": args.blueberry, "strawberry": args.strawberry}
    for base, gen in gen_map.items():
        width = Image.open(SRC_DIR / f"{base}-600.jpg").width
        if width >= 600 and not args.force:
            print(f"  {base}: 已达标 {width}px，跳过")
            continue
        if not gen:
            print(f"  {base}: 仍为 {width}px，需 --{base} 指定母图", file=sys.stderr)
            continue
        if args.dry_run:
            print(f"  {base}: {(SRC_DIR / f'{base}-600.jpg').name} {width}px -> 母图 {gen} (dry-run)")
            continue
        master = to_rgb(Image.open(gen))
        master = strip_watermark(master)
        master = master.resize((700, 700), Image.LANCZOS)
        master.save(SRC_DIR / f"{base}.jpg", "JPEG", quality=92, optimize=True)
        for line in save_variants(master, base, SRC_DIR):
            print(f"  {base}: {line}")

    print("\n== 3. 终检 ==")
    problems = 0
    for base in MAINS:
        for width in (None,) + VARIANT_WIDTHS:
            name = f"{base}.jpg" if width is None else f"{base}-{width}.jpg"
            p = SRC_DIR / name
            if not p.exists():
                print(f"  缺失 {name}")
                problems += 1
                continue
            if content_format(p) != "jpg":
                print(f"  格式不符 {name} 实际={content_format(p)}")
                problems += 1
            if width and Image.open(p).width < width:
                print(f"  假规格 {name} 实际={Image.open(p).width}px")
                problems += 1
        for width in VARIANT_WIDTHS:
            for ext in ("webp", "avif"):
                if not (SRC_DIR / f"{base}-{width}.{ext}").exists():
                    print(f"  缺失 {base}-{width}.{ext}")
                    problems += 1
    print(f"  问题项: {problems}")
    return 0 if problems == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
