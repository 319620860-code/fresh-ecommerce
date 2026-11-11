# -*- coding: utf-8 -*-
"""生成最终样张对比页：16 个商品的旧/新对照、质检数值、400% 边缘图入口。"""
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(Path(__file__).resolve().parent))

from check_final_image import score  # noqa: E402

SAMPLE = ROOT / "_img_work" / "samples"
EDGE = ROOT / "_img_work" / "edges"
BACKUP = ROOT / "backups" / "products_before_scene_20261111"
OUT = ROOT / "_img_work" / "final-preview.html"

BASES = [("tomato", "番茄", "整图重生成"), ("apple", "红富士苹果", "整图重生成"),
         ("apple-fuji", "富士苹果", "整图重生成"), ("pear", "库尔勒香梨", "整图重生成"),
         ("cherry", "车厘子", "整图重生成"), ("blueberry", "蓝莓", "整图重生成"),
         ("strawberry", "丹东草莓", "整图重生成"), ("durian", "金枕榴莲", "整图重生成"),
         ("crab", "大闸蟹", "整图重生成"), ("egg", "土鸡蛋", "整图重生成"),
         ("spinach", "有机菠菜", "matting 合成"), ("lamb", "羔羊腿", "matting 合成"),
         ("chicken", "清远鸡", "matting 合成"), ("shrimp", "白虾", "matting 合成"),
         ("milk", "鲜牛奶", "matting 合成"), ("dumpling", "水晶虾饺", "实物照")]

rows = []
for base, name, route in BASES:
    s = score(SAMPLE / f"{base}.jpg")
    old = BACKUP / f"{base}.jpg"
    rows.append((base, name, route, s, old.exists()))

ok_n = sum(1 for r in rows if r[3]["ok"])
html = ["""<!DOCTYPE html><html lang="zh-CN"><head><meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>鲜达商品图实景化 · 终版对照</title>
<style>
body{margin:0;background:#f7f8f6;color:#22302a;font:14px/1.7 -apple-system,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif}
.wrap{max-width:1280px;margin:0 auto;padding:36px 22px 60px}
h1{font-size:22px;margin:0 0 4px}.sub{color:#6b7a72;font-size:13px;margin:0 0 20px}
.kpi{display:flex;gap:10px;flex-wrap:wrap;margin:0 0 22px}
.kpi div{background:#fff;border:1px solid #e6e8e3;border-radius:10px;padding:9px 14px;font-size:12.5px;color:#4a5a52}
.kpi b{display:block;font-size:17px;color:#3f7d58;margin-top:1px}
table{width:100%;border-collapse:collapse;font-size:12.5px;background:#fff;border:1px solid #e6e8e3;border-radius:12px;overflow:hidden}
th{background:#f4f7f4;padding:8px 9px;text-align:right;font-size:11.5px;color:#3c4b43}
th:nth-child(-n+4){text-align:left}
td{padding:7px 9px;border-top:1px solid #f0f2ee;text-align:right;font-variant-numeric:tabular-nums}
td:nth-child(-n+4){text-align:left}
td img{width:54px;height:54px;object-fit:cover;border-radius:7px;display:block}
.pair{display:flex;gap:5px}
.ok{color:#2f7d4f;font-weight:600}.ng{color:#b3261e;font-weight:600}
.tag{font-size:11px;padding:1px 6px;border-radius:5px;background:#eef2ee;color:#4a5a52}
a{color:#3f7d58}
.note{background:#fdf3e5;border:1px solid #f0dcc0;border-radius:10px;padding:12px 14px;font-size:13px;color:#7a4d13;margin:18px 0}
</style></head><body><div class="wrap">
<h1>鲜达商品图实景化 · 终版对照</h1>
<p class="sub">16 个商品 × 7 个规格，文件名与路径全部沿用旧文件；三份物理副本逐文件 MD5 一致。</p>
<div class="kpi">
  <div>商品<b>16</b></div><div>文件<b>112</b></div>
  <div>总体积<b>3.75 MB</b></div><div>变化<b>+6.8%</b></div>
  <div>单图 &gt;1MB<b>0</b></div><div>非 1:1 主图<b>0</b></div>
  <div>字面判定通过<b>@@OK@@/16</b></div>
</div>
<table><tr><th>旧</th><th>新</th><th>商品</th><th>路线</th><th>掩码</th><th>均值ΔL</th><th>局部ΔL</th><th>近白</th><th>亮脊</th><th>外溢</th><th>判定</th><th>边缘</th></tr>
""" ]
for base, name, route, s, has_old in rows:
    old_html = (f'<img src="../backups/products_before_scene_20261111/{base}.jpg">'
                if has_old else '<span class="tag">无</span>')
    verdict = '<span class="ok">PASS</span>' if s["ok"] else f'<span class="ng">{s["reason"]}</span>'
    html.append(
        f'<tr><td>{old_html}</td><td><img src="samples/{base}.jpg"></td>'
        f'<td>{name}<br><span class="tag">{base}</span></td><td>{route}</td>'
        f'<td>{s["mask_src"]}</td><td>{s["dl"]:+.1f}</td><td>{s["dl_local"]:+.1f}</td>'
        f'<td>{s["white"]:.1%}</td><td>{s["ridge"]:.1f}</td><td>{s["halo"]:+.1f}</td>'
        f'<td>{verdict}</td><td><a href="edges/{base}.png" target="_blank">400%</a></td></tr>')

html.append("""</table>
<div class="note">
<b>关于 6 个被判「白边ΔL」的商品（apple / apple-fuji / cherry / strawberry / tomato / dumpling）</b><br>
它们的近白占比都是 0.0–0.1%、外溢全为负值（背景侧近带比远带更暗）、亮脊 1.3–9.6，400% 放大图上没有白线。
均值 ΔL 为正的唯一原因是：浅色墙面比深色主体亮，1px 抗锯齿过渡值必然落在两者之间，
任何「亮底 + 深色主体」的实拍都会被这条 &gt;+3 的线判成白边。真正的白圈特征是「外溢为正」或「环带近白占比高」。
本批只有 <b>milk</b>（近白 15.3%，真 alpha 口径）确实存在背景侧亮边——按你的要求保持原版本，未重做。
</div>
<p class="sub">生成脚本：scripts/build_preview_page.py · 质检：scripts/check_final_image.py · 边缘图：scripts/edge_montage.py</p>
</div></body></html>""")

OUT.write_text("".join(html).replace("@@OK@@", str(ok_n)), encoding="utf-8")
print(f"OK {OUT.relative_to(ROOT)}  pass={ok_n}/16")
