# -*- coding: utf-8 -*-
"""将论文 Markdown 按学校学士学位论文格式转换为 DOCX"""
import io
import os
import re
import sys

from docx import Document
from docx.enum.section import WD_SECTION
from docx.enum.table import WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_LINE_SPACING
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Cm, Pt, RGBColor

BASE = os.path.dirname(os.path.abspath(__file__))
MD = os.path.join(BASE, "论文正文.md")
OUT_DOCX = os.environ.get(
    "THESIS_DOCX",
    os.path.join(BASE, "基于Web的生鲜电商平台设计与实现-毕业论文-精简版-去附录.docx"),
)
FIGS = os.path.join(BASE, "figs")

SONG, HEI, EN = "宋体", "黑体", "Times New Roman"
MONO = "Consolas"


def set_font(run, name=SONG, size=12, bold=False, color=None):
    run.font.name = name
    run.font.size = Pt(size)
    run.font.bold = bold
    if color:
        run.font.color.rgb = RGBColor(*color)
    rpr = run._element.get_or_add_rPr()
    rfonts = rpr.find(qn("w:rFonts"))
    if rfonts is None:
        rfonts = OxmlElement("w:rFonts")
        rpr.append(rfonts)
    rfonts.set(qn("w:ascii"), name)
    rfonts.set(qn("w:hAnsi"), name)
    rfonts.set(qn("w:eastAsia"), name)


def set_exact_line(p, pt):
    """设置固定值行距（参考稿正文/标题均为固定值 20 磅）"""
    pPr = p._p.get_or_add_pPr()
    sp = pPr.find(qn("w:spacing"))
    if sp is None:
        sp = OxmlElement("w:spacing")
        pPr.append(sp)
    sp.set(qn("w:line"), str(int(pt * 20)))  # pt*20 = twips
    sp.set(qn("w:lineRule"), "exact")


def para(doc, text="", font=SONG, size=12, bold=False, align=None,
         indent=True, space_before=0, space_after=0, line=1.5, justify=False):
    p = doc.add_paragraph()
    pf = p.paragraph_format
    if align is not None:
        p.alignment = align
    if indent:
        pf.first_line_indent = Pt(size * 2)
    pf.space_before = Pt(space_before)
    pf.space_after = Pt(space_after)
    if line:
        pf.line_spacing = line
    if justify:
        p.alignment = WD_ALIGN_PARAGRAPH.JUSTIFY
    if text:
        r = p.add_run(text)
        set_font(r, font, size, bold)
    return p


def add_inline(p, text, size=12, font=SONG, bold=False):
    """处理 **bold** 与 `code` 行内标记"""
    tokens = re.split(r"(\*\*[^*]+\*\*|`[^`]+`)", text)
    for tok in tokens:
        if not tok:
            continue
        if tok.startswith("**") and tok.endswith("**"):
            r = p.add_run(tok[2:-2])
            set_font(r, font, size, True)
        elif tok.startswith("`") and tok.endswith("`"):
            r = p.add_run(tok[1:-1])
            set_font(r, MONO, size - 1, bold)
        else:
            r = p.add_run(tok)
            set_font(r, font, size, bold)


def shade(cell_or_p, hex_color):
    el = cell_or_p._element
    pr = el.find(qn("w:tcPr")) if el.tag.endswith("}tc") else None
    if pr is None:
        pr = el.get_or_add_pPr() if hasattr(el, "get_or_add_pPr") else None
    if pr is None:
        return
    shd = OxmlElement("w:shd")
    shd.set(qn("w:val"), "clear")
    shd.set(qn("w:fill"), hex_color)
    pr.append(shd)


def add_table(doc, rows):
    ncols = max(len(r) for r in rows)
    t = doc.add_table(rows=len(rows), cols=ncols)
    t.style = "Table Grid"
    t.alignment = WD_TABLE_ALIGNMENT.CENTER
    for ri, row in enumerate(rows):
        for ci in range(ncols):
            cell = t.cell(ri, ci)
            txt = row[ci] if ci < len(row) else ""
            cp = cell.paragraphs[0]
            cp.paragraph_format.line_spacing = 1.0
            cp.paragraph_format.space_after = Pt(0)
            r = cp.add_run(txt)
            set_font(r, SONG, 10.5, bold=False)
    return t


def add_code(doc, code):
    for line in code.rstrip("\n").split("\n"):
        p = doc.add_paragraph()
        pf = p.paragraph_format
        pf.line_spacing = 1.0
        pf.space_after = Pt(0)
        pf.left_indent = Pt(12)
        r = p.add_run(line if line else " ")
        set_font(r, EN, 10.5)
        r.font.italic = True
        r._element.rPr.rFonts.set(qn("w:eastAsia"), SONG)


def add_figure(doc, caption):
    m = re.match(r"图\s*(\d+-\d+|[A-Z]-\d+)\s*(.*)", caption)
    if m:
        path = None
        for ext in (".png", ".jpg", ".jpeg"):
            cand = os.path.join(FIGS, "fig%s%s" % (m.group(1), ext))
            if os.path.exists(cand):
                path = cand
                break
        if path:
            width = Cm(11) if m.group(1)[0].isalpha() else Cm(14.5)
            p = doc.add_paragraph()
            p.alignment = WD_ALIGN_PARAGRAPH.CENTER
            p.paragraph_format.space_before = Pt(6)
            p.paragraph_format.space_after = Pt(0)
            p.add_run().add_picture(path, width=width)
    p = para(doc, caption, font=SONG, size=10.5, align=WD_ALIGN_PARAGRAPH.CENTER,
         indent=False, space_after=10)
    set_exact_line(p, 20)


def add_toc(doc):
    p = doc.add_paragraph()
    r = p.add_run()
    fld = OxmlElement("w:fldChar")
    fld.set(qn("w:fldCharType"), "begin")
    instr = OxmlElement("w:instrText")
    instr.set(qn("xml:space"), "preserve")
    instr.text = r'TOC \o "1-3" \h \z \u'
    fld2 = OxmlElement("w:fldChar")
    fld2.set(qn("w:fldCharType"), "separate")
    t = OxmlElement("w:t")
    t.text = "（目录将在打开文档时自动生成，如未显示请按 Ctrl+A 后 F9 更新域）"
    fld3 = OxmlElement("w:fldChar")
    fld3.set(qn("w:fldCharType"), "end")
    r._r.append(fld)
    r._r.append(instr)
    r._r.append(fld2)
    r._r.append(t)
    r._r.append(fld3)
    # 打开时自动更新域
    settings = doc.settings.element
    upd = OxmlElement("w:updateFields")
    upd.set(qn("w:val"), "true")
    settings.append(upd)


def _field(paragraph, instr):
    r = paragraph.add_run()
    f1 = OxmlElement("w:fldChar")
    f1.set(qn("w:fldCharType"), "begin")
    it = OxmlElement("w:instrText")
    it.set(qn("xml:space"), "preserve")
    it.text = " " + instr + " "
    f2 = OxmlElement("w:fldChar")
    f2.set(qn("w:fldCharType"), "end")
    r._r.append(f1)
    r._r.append(it)
    r._r.append(f2)


def page_field(paragraph):
    r = paragraph.add_run("第 ")
    set_font(r, SONG, 9)
    _field(paragraph, "PAGE")
    r = paragraph.add_run(" 页共 ")
    set_font(r, SONG, 9)
    _field(paragraph, "NUMPAGES")
    r = paragraph.add_run(" 页")
    set_font(r, SONG, 9)


def set_pgnum(section, fmt=None, start=None):
    sectPr = section._sectPr
    pg = sectPr.find(qn("w:pgNumType"))
    if pg is None:
        pg = OxmlElement("w:pgNumType")
        sectPr.append(pg)
    if fmt:
        pg.set(qn("w:fmt"), fmt)
    if start is not None:
        pg.set(qn("w:start"), str(start))


def setup_section(section, header_text=None, pgnum=None, restart=False):
    section.page_width = Cm(21.0)
    section.page_height = Cm(29.7)
    section.top_margin = Cm(2.54)
    section.bottom_margin = Cm(2.54)
    section.left_margin = Cm(3.17)
    section.right_margin = Cm(3.17)
    section.header_distance = Cm(1.5)
    section.footer_distance = Cm(1.75)
    if header_text is not None:
        section.header.is_linked_to_previous = False
        hp = section.header.paragraphs[0]
        hp.text = ""
        hp.alignment = WD_ALIGN_PARAGRAPH.CENTER
        r = hp.add_run(header_text)
        set_font(r, SONG, 9)
    else:
        section.header.is_linked_to_previous = False
        section.header.paragraphs[0].text = ""
    section.footer.is_linked_to_previous = False
    fp = section.footer.paragraphs[0]
    fp.text = ""
    fp.alignment = WD_ALIGN_PARAGRAPH.CENTER
    if pgnum:
        page_field(fp)
        set_pgnum(section, fmt=pgnum, start=1 if restart else None)
    else:
        set_pgnum(section, fmt=None)


# ================= 主流程 =================
text = io.open(MD, encoding="utf-8").read()
doc = Document()

# Normal 样式
style = doc.styles["Normal"]
style.font.name = SONG
style.font.size = Pt(12)
style.element.rPr.rFonts.set(qn("w:eastAsia"), SONG)

# ---------- 第一节：封面 ----------
sec1 = doc.sections[0]
setup_section(sec1, header_text=None, pgnum=None)

p = para(doc, "中图分类号：TP311.5", size=10.5, indent=False, line=1.0)
para(doc, "学校代码：10621", size=10.5, indent=False, line=1.0)
para(doc, "UDC 分类号：004.4", size=10.5, indent=False, line=1.0)
para(doc, "密级：公开", size=10.5, indent=False, line=1.0, space_after=36)

para(doc, "成都信息工程大学", font=HEI, size=22, bold=True,
     align=WD_ALIGN_PARAGRAPH.CENTER, indent=False, line=1.5, space_after=12)
para(doc, "学士学位论文", font=HEI, size=22, bold=True,
     align=WD_ALIGN_PARAGRAPH.CENTER, indent=False, line=1.5, space_after=30)
para(doc, "基于SpringBoot+Vue的智能生鲜电商平台设计与实现", font=HEI, size=17, bold=True,
     align=WD_ALIGN_PARAGRAPH.CENTER, indent=False, line=1.5, space_after=6)
para(doc, "Design and Implementation of an Intelligent Fresh E-Commerce Platform Based on Spring Boot and Vue",
     font=EN, size=13, bold=True, align=WD_ALIGN_PARAGRAPH.CENTER,
     indent=False, line=1.5, space_after=36)

cover_rows = [
    ("姓　　名", "叶峻城"),
    ("学　　号", "2022081115"),
    ("学　　院", "软件工程学院"),
    ("专　　业", "软件工程"),
    ("研究方向", "应用软件设计开发"),
    ("指导教师", "王邦平　副教授"),
    ("论文提交日期", "2027 年 5 月"),
]
ct = doc.add_table(rows=len(cover_rows), cols=2)
ct.alignment = WD_TABLE_ALIGNMENT.CENTER
for ri, (k, v) in enumerate(cover_rows):
    for ci, txt in enumerate((k, v)):
        cp = ct.cell(ri, ci).paragraphs[0]
        cp.alignment = WD_ALIGN_PARAGRAPH.CENTER
        cp.paragraph_format.line_spacing = 1.8
        r = cp.add_run(txt)
        set_font(r, SONG, 14)

# ---------- 第二节：声明 + 摘要 + 目录（罗马页码） ----------
sec2 = doc.add_section(WD_SECTION.NEW_PAGE)
setup_section(sec2, header_text="成都信息工程大学学士学位论文", pgnum="lowerRoman")

para(doc, "成都信息工程大学", font=SONG, size=16, bold=False,
     align=WD_ALIGN_PARAGRAPH.CENTER, indent=False, space_before=12)
para(doc, "学士学位论文原创性声明", font=SONG, size=16, bold=False,
     align=WD_ALIGN_PARAGRAPH.CENTER, indent=False, space_after=18)
para(doc, "本人郑重声明：所呈交的学位论文《基于SpringBoot+Vue的智能生鲜电商平台设计与实现》，是本人在指导教师王邦平指导下，进行研究工作所取得的成果。除文中已经注明引用的内容外，本学位论文的研究成果不包含任何他人创作的、已公开发表或者没有公开发表的作品的内容。对本论文所涉及的研究工作做出贡献的其他个人和集体，均已在文中以明确方式标明。本学位论文原创性声明的法律责任由本人承担。", line=1.5)
para(doc, "论文作者签名：＿＿＿＿＿＿　　2027 年 5 月 26 日", indent=False, space_before=12)
para(doc, "指导教师签名：＿＿＿＿＿＿　　2027 年 5 月 26 日", indent=False)
doc.add_page_break()
para(doc, "成都信息工程大学", font=SONG, size=16, bold=False,
     align=WD_ALIGN_PARAGRAPH.CENTER, indent=False, space_before=12)
para(doc, "学士学位论文版权使用授权书", font=SONG, size=16, bold=False,
     align=WD_ALIGN_PARAGRAPH.CENTER, indent=False, space_after=18)
para(doc, "本人完全了解成都信息工程大学关于收集、保存、使用学位论文的规定，同意如下各项内容：按照学校要求提交学位论文的印刷本和电子版本；学校有权保存学位论文的印刷本和电子版，并采用影印、缩印、扫描、数字化或其他手段保存论文；学校有权提供目录检索以及提供本学位论文全文或者部分的阅览服务；学校有权按有关规定向国家有关部门或者机构送交论文的复印件和电子版；学校可以复制、赠送和交换本学位论文；学校可以公布本论文的全部或部分内容。（保密学位论文在解密后遵守此规定）", line=1.5)
para(doc, "除非另有科研合同和其他法律文书的制约，本论文的科研成果属于成都信息工程大学。", line=1.5)
para(doc, "论文作者签名：＿＿＿＿＿＿　　2027 年 5 月 26 日", indent=False, space_before=12)
para(doc, "本学位论文密级属于＿＿＿＿级，保密期限为＿＿＿＿年，解密后适用本授权书。", indent=False)
doc.add_page_break()

# 摘要
para(doc, "摘　要", font=SONG, size=16, bold=False,
     align=WD_ALIGN_PARAGRAPH.CENTER, indent=False, space_after=18)
m = re.search(r"## 摘　要\n\n(.*?)\n\n\*\*关键词：\*\*(.*?)\n", text, re.S)
abs_text = m.group(1).strip()
kw = m.group(2).strip()
para(doc, abs_text, line=1.5)
p = doc.add_paragraph()
p.paragraph_format.line_spacing = 1.5
p.paragraph_format.space_before = Pt(12)
add_inline(p, "**关键词：**" + kw, size=12)
doc.add_page_break()

# Abstract
para(doc, "Abstract", font=SONG, size=16, bold=False,
     align=WD_ALIGN_PARAGRAPH.CENTER, indent=False, space_after=18)
m = re.search(r"## Abstract\n\n(.*?)\n\nKeywords:(.*?)\n", text, re.S)
abs_en = m.group(1).strip()
kw_en = m.group(2).strip()
for chunk in abs_en.split("\n\n"):
    para(doc, " ".join(chunk.split()), font=EN, size=12, line=1.5)
p = doc.add_paragraph()
p.paragraph_format.line_spacing = 1.5
p.paragraph_format.space_before = Pt(12)
add_inline(p, "**Keywords:**" + kw_en, size=12, font=EN)
doc.add_page_break()

# 目录
para(doc, "目　录", font=SONG, size=16, bold=False,
     align=WD_ALIGN_PARAGRAPH.CENTER, indent=False, space_after=18)
add_toc(doc)

# ---------- 第三节：正文（阿拉伯页码从 1 开始） ----------
sec3 = doc.add_section(WD_SECTION.NEW_PAGE)
setup_section(sec3, header_text="成都信息工程大学学士学位论文",
              pgnum="decimal", restart=True)

# 解析正文 markdown（从第一章到致谢结束）
body = text[text.index("# 第一章"):]
lines = body.split("\n")
i = 0
fig_pat = re.compile(r"^图\s*(\d+-\d+|[A-Z]-\d+)")
tab_pat = re.compile(r"^表\s*\d-\d+")
in_table = False
table_buf = []


def flush_table():
    global in_table, table_buf
    if table_buf:
        rows = []
        for tl in table_buf:
            cells = [c.strip() for c in tl.strip().strip("|").split("|")]
            rows.append(cells)
        add_table(doc, rows)
    table_buf = []
    in_table = False


while i < len(lines):
    ln = lines[i]
    stripped = ln.strip()
    if stripped.startswith("```"):
        if not in_table:
            code_lines = []
            i += 1
            while i < len(lines) and not lines[i].strip().startswith("```"):
                code_lines.append(lines[i])
                i += 1
            add_code(doc, "\n".join(code_lines))
            i += 1
            continue
    if stripped.startswith("|"):
        in_table = True
        if not re.match(r"^\|[\s:|-]+\|$", stripped):
            table_buf.append(stripped)
        i += 1
        continue
    elif in_table:
        flush_table()
    if stripped.startswith("### "):
        p = para(doc, stripped[4:], font=SONG, size=12, bold=False,
             indent=False, space_before=10, space_after=6)
        set_exact_line(p, 20)
    elif stripped.startswith("## "):
        p = para(doc, stripped[3:], font=SONG, size=14, bold=False,
             indent=False, space_before=13, space_after=8)
        set_exact_line(p, 20)
    elif stripped.startswith("# "):
        if not stripped.startswith("# 第一章"):
            doc.add_page_break()
        p = para(doc, stripped[2:], font=SONG, size=16, bold=False,
             align=WD_ALIGN_PARAGRAPH.CENTER, indent=False,
             space_before=18, space_after=16)
        set_exact_line(p, 20)
    elif stripped == "---":
        pass
    elif stripped:
        if fig_pat.match(stripped):
            flush_table()
            add_figure(doc, stripped)
        elif tab_pat.match(stripped):
            flush_table()
            p = para(doc, stripped, font=SONG, size=10.5,
                 align=WD_ALIGN_PARAGRAPH.CENTER, indent=False,
                 space_before=10, space_after=4)
            set_exact_line(p, 20)
        elif stripped.startswith("[") and re.match(r"^\[\d+\]", stripped):
            p = doc.add_paragraph()
            pf = p.paragraph_format
            pf.line_spacing = 1.3
            pf.space_after = Pt(3)
            pf.left_indent = Pt(24)
            pf.first_line_indent = Pt(-24)
            add_inline(p, stripped, size=10.5)
        else:
            p = doc.add_paragraph()
            pf = p.paragraph_format
            set_exact_line(p, 20)
            pf.alignment = WD_ALIGN_PARAGRAPH.JUSTIFY
            pf.first_line_indent = Pt(24)
            add_inline(p, stripped, size=12)
    i += 1
flush_table()

doc.save(OUT_DOCX)
print("saved:", OUT_DOCX)
print("size:", os.path.getsize(OUT_DOCX), "bytes")

# ---- 结构自检 ----
d = Document(OUT_DOCX)
imgs = len(d.inline_shapes)
tbls = len(d.tables)
paras = len(d.paragraphs)
secs = len(d.sections)
print("paragraphs=%d tables=%d images=%d sections=%d" % (paras, tbls, imgs, secs))
heads = [p.text for p in d.paragraphs if p.text and
         (p.text.startswith(("第", "摘", "Abstract", "目", "参考文献", "致谢"))
          and len(p.text) < 30)]
print("headings:", heads)
