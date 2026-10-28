"""从外文原文.pdf 抽取正文插图与整页原文图，供外文译文.docx 使用。"""
import os
import pymupdf

HERE = os.path.dirname(os.path.abspath(__file__))
PDF = os.path.join(HERE, "外文原文.pdf")
OUT = os.path.join(HERE, "waiwen_figs")
os.makedirs(OUT, exist_ok=True)

# (xref, 输出名)：按 bbox 自上而下、自左而右对应论文 Figure 1~10
FIGS = [
    (261, "fig01.png"),
    (295, "fig02a.png"),
    (294, "fig02b.png"),
    (301, "fig03.png"),
    (307, "fig04.png"),
    (328, "fig05.png"),
    (339, "fig06.png"),
    (359, "fig07.png"),
    (386, "fig08.png"),
    (392, "fig09.png"),
    (402, "fig10.png"),
]

doc = pymupdf.open(PDF)
for xref, name in FIGS:
    pix = pymupdf.Pixmap(doc, xref)
    if pix.n - pix.alpha >= 4:
        pix = pymupdf.Pixmap(pymupdf.csRGB, pix)
    pix.save(os.path.join(OUT, name))
    print(name, pix.width, pix.height)

for i in range(len(doc)):
    pix = doc[i].get_pixmap(dpi=140)
    pix.save(os.path.join(OUT, "page%02d.png" % (i + 1)))
print("pages", len(doc))
