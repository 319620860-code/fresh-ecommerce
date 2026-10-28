# -*- coding: utf-8 -*-
"""2026 版成都信息工程大学学士学位论文格式的 DOCX 公共构建模块。

版式依据：
- 页面：A4，上下 2.5cm，左右 3.0cm，页眉 1.5cm，页脚 1.75cm
- 正文：宋体小四（12pt），固定 20 磅，首行缩进 2 字符，左端对齐
- 标题：三号/四号/小四加粗，固定 20 磅，段前段后 0.5 行
- 图表题：宋体五号（10.5pt），居中，固定 20 磅
- 页眉：宋体小五（9pt），居中
- 页码：前置部分小写罗马数字，正文“第 X 页 共 Y 页”，TNR 小五
"""
import os
import re

from docx import Document
from docx.enum.section import WD_SECTION
from docx.enum.style import WD_STYLE_TYPE
from docx.enum.table import WD_ALIGN_VERTICAL, WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_LINE_SPACING, WD_TAB_ALIGNMENT, WD_TAB_LEADER
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Cm, Pt, RGBColor

SONG = "宋体"
HEI = "黑体"
FANGSONG = "仿宋_GB2312"
TNR = "Times New Roman"
BLACK = RGBColor(0, 0, 0)

PAGE_W = Cm(21.0)
PAGE_H = Cm(29.7)
MARGIN_TB = Cm(2.5)
MARGIN_LR = Cm(3.0)
HEADER_DIST = Cm(1.5)
FOOTER_DIST = Cm(1.75)
CONTENT_W_PT = (21.0 - 3.0 - 3.0) / 2.54 * 72  # 15cm -> 425.2pt

FIG_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "figs")


def _ensure_run_fonts(run, name, size, bold=False, color=BLACK):
    # 规范各处均要求「中文宋体 + 英文/数字 Times New Roman」；封面向日一行等
    # 明确要求仿宋_GB2312 的字段整段沿用仿宋，不做西文替换。
    latin = TNR if name in (SONG, HEI) else name
    run.font.name = latin
    run.font.size = Pt(size)
    run.font.bold = bold
    if color is not None:
        run.font.color.rgb = color
    rpr = run._element.get_or_add_rPr()
    rfonts = rpr.find(qn("w:rFonts"))
    if rfonts is None:
        rfonts = OxmlElement("w:rFonts")
        rpr.append(rfonts)
    rfonts.set(qn("w:ascii"), latin)
    rfonts.set(qn("w:hAnsi"), latin)
    rfonts.set(qn("w:eastAsia"), name if name != TNR else SONG)


def set_run_font(run, name=SONG, size=12, bold=False, color=BLACK):
    _ensure_run_fonts(run, name, size, bold, color)


def _set_exact_line(p, pt=20):
    pf = p.paragraph_format
    pf.line_spacing_rule = WD_LINE_SPACING.EXACTLY
    pf.line_spacing = Pt(pt)


def _clear_paragraph(p):
    for r in list(p.runs):
        r._element.getparent().remove(r._element)
    p.text = ""


def _add_inline(p, text, size=12, font=SONG, bold=False, citations=True):
    pattern = r"(\*\*[^*]+\*\*|`[^`]+`"
    if citations:
        pattern += r"|\[\d+\]"
    pattern += r")"
    tokens = re.split(pattern, text)
    for tok in tokens:
        if not tok:
            continue
        if tok.startswith("**") and tok.endswith("**") and len(tok) > 4:
            r = p.add_run(tok[2:-2])
            set_run_font(r, font, size, True)
        elif tok.startswith("`") and tok.endswith("`") and len(tok) > 2:
            r = p.add_run(tok[1:-1])
            set_run_font(r, TNR, size, bold)
        elif citations and re.match(r"^\[\d+\]$", tok):
            _add_ref_field(p, int(tok[1:-1]), size, font)
        else:
            r = p.add_run(tok)
            set_run_font(r, font, size, bold)


_BM_STATE = {"id": 1000, "used": set()}


def _reset_bookmarks():
    _BM_STATE["id"] = 1000
    _BM_STATE["used"] = set()


def _sup_run(p, text, size, font):
    r = p.add_run(text)
    set_run_font(r, font, size)
    r.font.superscript = True
    return r


def _bookmark_text(p, name, text, size, font):
    """把 text 包进隐藏书签，作为 REF 交叉引用的锚点。"""
    _BM_STATE["id"] += 1
    bid = str(_BM_STATE["id"])
    start = OxmlElement("w:bookmarkStart")
    start.set(qn("w:id"), bid)
    start.set(qn("w:name"), name)
    p._p.append(start)
    r = p.add_run(text)
    set_run_font(r, font, size)
    end = OxmlElement("w:bookmarkEnd")
    end.set(qn("w:id"), bid)
    p._p.append(end)


def _add_ref_field(p, num, size, font):
    """上标 [n]，其中 n 是指向文献表书签的 REF 域。"""
    _sup_run(p, "[", size, font)
    r1 = p.add_run()
    f1 = OxmlElement("w:fldChar")
    f1.set(qn("w:fldCharType"), "begin")
    it = OxmlElement("w:instrText")
    it.set(qn("xml:space"), "preserve")
    it.text = " REF _Ref%09d  \\h  \\* MERGEFORMAT " % num
    f2 = OxmlElement("w:fldChar")
    f2.set(qn("w:fldCharType"), "separate")
    r1._r.append(f1)
    r1._r.append(it)
    r1._r.append(f2)
    set_run_font(r1, font, size)
    r1.font.superscript = True
    r2 = p.add_run(str(num))
    set_run_font(r2, font, size)
    r2.font.superscript = True
    r3 = p.add_run()
    f3 = OxmlElement("w:fldChar")
    f3.set(qn("w:fldCharType"), "end")
    r3._r.append(f3)
    set_run_font(r3, font, size)
    r3.font.superscript = True
    _sup_run(p, "]", size, font)


def _add_field(paragraph, instr, placeholder="1", size=9, font=TNR):
    r1 = paragraph.add_run()
    f1 = OxmlElement("w:fldChar")
    f1.set(qn("w:fldCharType"), "begin")
    it = OxmlElement("w:instrText")
    it.set(qn("xml:space"), "preserve")
    it.text = " " + instr + " "
    f2 = OxmlElement("w:fldChar")
    f2.set(qn("w:fldCharType"), "separate")
    r1._r.append(f1)
    r1._r.append(it)
    r1._r.append(f2)
    set_run_font(r1, font, size)
    r2 = paragraph.add_run(placeholder)
    set_run_font(r2, font, size)
    r3 = paragraph.add_run()
    f3 = OxmlElement("w:fldChar")
    f3.set(qn("w:fldCharType"), "end")
    r3._r.append(f3)
    set_run_font(r3, font, size)


def _set_pgnum(section, fmt=None, start=None):
    sectPr = section._sectPr
    pg = sectPr.find(qn("w:pgNumType"))
    if pg is None:
        pg = OxmlElement("w:pgNumType")
        sectPr.append(pg)
    if fmt:
        pg.set(qn("w:fmt"), fmt)
    else:
        if pg.get(qn("w:fmt")) is not None:
            del pg.attrib[qn("w:fmt")]
    if start is not None:
        pg.set(qn("w:start"), str(start))
    else:
        if pg.get(qn("w:start")) is not None:
            del pg.attrib[qn("w:start")]


def setup_page(section):
    section.page_width = PAGE_W
    section.page_height = PAGE_H
    section.top_margin = MARGIN_TB
    section.bottom_margin = MARGIN_TB
    section.left_margin = MARGIN_LR
    section.right_margin = MARGIN_LR
    section.header_distance = HEADER_DIST
    section.footer_distance = FOOTER_DIST


def _set_header(section, text="成都信息工程大学学士学位论文"):
    section.header.is_linked_to_previous = False
    hp = section.header.paragraphs[0]
    _clear_paragraph(hp)
    hp.alignment = WD_ALIGN_PARAGRAPH.CENTER
    hp.paragraph_format.space_before = Pt(0)
    hp.paragraph_format.space_after = Pt(0)
    r = hp.add_run(text)
    set_run_font(r, SONG, 9)


def _set_footer_roman(section):
    section.footer.is_linked_to_previous = False
    fp = section.footer.paragraphs[0]
    _clear_paragraph(fp)
    fp.alignment = WD_ALIGN_PARAGRAPH.CENTER
    fp.paragraph_format.space_before = Pt(0)
    fp.paragraph_format.space_after = Pt(0)
    _add_field(fp, "PAGE", "i", 9, TNR)
    _set_pgnum(section, "lowerRoman", 1)


def _set_footer_body(section):
    section.footer.is_linked_to_previous = False
    fp = section.footer.paragraphs[0]
    _clear_paragraph(fp)
    fp.alignment = WD_ALIGN_PARAGRAPH.CENTER
    fp.paragraph_format.space_before = Pt(0)
    fp.paragraph_format.space_after = Pt(0)
    r = fp.add_run("第 ")
    set_run_font(r, TNR, 9)
    _add_field(fp, "PAGE", "1", 9, TNR)
    r = fp.add_run(" 页 共 ")
    set_run_font(r, TNR, 9)
    _add_field(fp, "NUMPAGES", "1", 9, TNR)
    r = fp.add_run(" 页")
    set_run_font(r, TNR, 9)
    _set_pgnum(section, "decimal", 1)


def setup_styles(doc):
    styles = doc.styles

    normal = styles["Normal"]
    normal.font.name = SONG
    normal.font.size = Pt(12)
    normal.font.color.rgb = BLACK
    rpr = normal.element.get_or_add_rPr()
    rfonts = rpr.find(qn("w:rFonts"))
    if rfonts is None:
        rfonts = OxmlElement("w:rFonts")
        rpr.append(rfonts)
    rfonts.set(qn("w:ascii"), TNR)
    rfonts.set(qn("w:hAnsi"), TNR)
    rfonts.set(qn("w:eastAsia"), SONG)
    pf = normal.paragraph_format
    pf.alignment = WD_ALIGN_PARAGRAPH.LEFT
    pf.first_line_indent = Pt(24)
    pf.space_before = Pt(0)
    pf.space_after = Pt(0)
    pf.line_spacing_rule = WD_LINE_SPACING.EXACTLY
    pf.line_spacing = Pt(20)
    pf.widow_control = True

    spec = {
        "Heading 1": (16, True, WD_ALIGN_PARAGRAPH.CENTER, 0, 0),
        "Heading 2": (14, True, WD_ALIGN_PARAGRAPH.LEFT, 0, 0),
        "Heading 3": (12, True, WD_ALIGN_PARAGRAPH.LEFT, 0, 0),
        "Heading 4": (12, True, WD_ALIGN_PARAGRAPH.LEFT, 0, 0),
    }
    for name, (size, bold, align, first, left) in spec.items():
        st = styles[name]
        st.font.name = SONG
        st.font.size = Pt(size)
        st.font.bold = bold
        st.font.color.rgb = BLACK
        rpr = st.element.get_or_add_rPr()
        rfonts = rpr.find(qn("w:rFonts"))
        if rfonts is None:
            rfonts = OxmlElement("w:rFonts")
            rpr.append(rfonts)
        rfonts.set(qn("w:ascii"), TNR)
        rfonts.set(qn("w:hAnsi"), TNR)
        rfonts.set(qn("w:eastAsia"), SONG)
        pf = st.paragraph_format
        pf.alignment = align
        pf.first_line_indent = Pt(first)
        pf.left_indent = Pt(left)
        pf.space_before = Pt(10)
        pf.space_after = Pt(10)
        pf.line_spacing_rule = WD_LINE_SPACING.EXACTLY
        pf.line_spacing = Pt(20)
        pf.keep_with_next = True

    # TOC 样式（Word 生成目录时使用）
    for name, indent in (("TOC 1", 0), ("TOC 2", 24), ("TOC 3", 48)):
        try:
            st = styles[name]
        except KeyError:
            st = styles.add_style(name, WD_STYLE_TYPE.PARAGRAPH)
        st.base_style = normal
        st.font.name = SONG
        st.font.size = Pt(12)
        st.font.bold = False
        st.font.color.rgb = BLACK
        rpr = st.element.get_or_add_rPr()
        rfonts = rpr.find(qn("w:rFonts"))
        if rfonts is None:
            rfonts = OxmlElement("w:rFonts")
            rpr.append(rfonts)
        rfonts.set(qn("w:ascii"), TNR)
        rfonts.set(qn("w:hAnsi"), TNR)
        rfonts.set(qn("w:eastAsia"), SONG)
        pf = st.paragraph_format
        pf.left_indent = Pt(indent)
        pf.first_line_indent = Pt(0)
        pf.space_before = Pt(0)
        pf.space_after = Pt(0)
        pf.line_spacing_rule = WD_LINE_SPACING.EXACTLY
        pf.line_spacing = Pt(20)
        pf.alignment = WD_ALIGN_PARAGRAPH.LEFT
        pf.tab_stops.add_tab_stop(Pt(CONTENT_W_PT), WD_TAB_ALIGNMENT.RIGHT, WD_TAB_LEADER.DOTS)


def add_cover(doc, title, doc_type=None, english_title=None):
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    p.paragraph_format.line_spacing_rule = WD_LINE_SPACING.EXACTLY
    p.paragraph_format.line_spacing = Pt(20)
    r = p.add_run("中图分类号：TP311.5")
    set_run_font(r, SONG, 12, True)
    r = p.add_run("　　　　　　　　　　　　")
    set_run_font(r, SONG, 12, True)
    r = p.add_run("学校代码：10621")
    set_run_font(r, SONG, 12, True)

    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    p.paragraph_format.line_spacing_rule = WD_LINE_SPACING.EXACTLY
    p.paragraph_format.line_spacing = Pt(20)
    r = p.add_run("UDC 分类号：004.4")
    set_run_font(r, SONG, 12, True)
    r = p.add_run("　　　　　　　　　　　　")
    set_run_font(r, SONG, 12, True)
    r = p.add_run("密级：公开")
    set_run_font(r, SONG, 12, True)

    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(54)
    p.paragraph_format.space_after = Pt(12)
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    r = p.add_run("成都信息工程大学")
    set_run_font(r, HEI, 22, True)

    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(24)
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    r = p.add_run("学士学位论文")
    set_run_font(r, HEI, 22, True)

    if doc_type:
        p = doc.add_paragraph()
        p.paragraph_format.space_before = Pt(0)
        p.paragraph_format.space_after = Pt(22)
        p.alignment = WD_ALIGN_PARAGRAPH.CENTER
        r = p.add_run(doc_type)
        set_run_font(r, HEI, 22, True)

    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(8)
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    r = p.add_run(title)
    set_run_font(r, SONG, 16, True)

    if english_title:
        p = doc.add_paragraph()
        p.paragraph_format.space_before = Pt(0)
        p.paragraph_format.space_after = Pt(30)
        p.alignment = WD_ALIGN_PARAGRAPH.CENTER
        r = p.add_run(english_title)
        set_run_font(r, TNR, 16, True)

    rows = [
        ("姓　　名", "叶峻城"),
        ("学　　号", "2022081115"),
        ("学　　院", "软件工程学院"),
        ("专　　业", "软件工程"),
        ("研究方向", "应用软件设计开发"),
        ("指导教师", "王邦平　副教授"),
        ("提交日期", "2027 年 5 月"),
    ]
    table = doc.add_table(rows=len(rows), cols=2)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    table.autofit = False
    for ri, (k, v) in enumerate(rows):
        for ci, txt in enumerate((k, v)):
            cell = table.cell(ri, ci)
            cell.width = Cm(4.2) if ci == 0 else Cm(7.2)
            cp = cell.paragraphs[0]
            cp.alignment = WD_ALIGN_PARAGRAPH.CENTER
            cp.paragraph_format.space_before = Pt(0)
            cp.paragraph_format.space_after = Pt(0)
            cp.paragraph_format.line_spacing = 1.6
            r = cp.add_run(txt)
            if ci == 1 and k == "提交日期":
                set_run_font(r, TNR, 14)
            else:
                set_run_font(r, FANGSONG, 14)


def add_support_cover(doc, title, doc_type):
    """支撑文档封面，版式对齐六份参考文档：本科毕业论文（设计）+ 题目 + 文种 + 日期 + 学院。"""
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(96)
    p.paragraph_format.space_after = Pt(24)
    _set_exact_line(p, 40)
    r = p.add_run("本科毕业论文（设计）")
    set_run_font(r, SONG, 28, True)

    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(12)
    _set_exact_line(p, 36)
    title_main, title_rest = title, ""
    if len(title) > 20 and "的" in title:
        cut = title.index("的") + 1
        title_main, title_rest = title[:cut], title[cut:]
    r = p.add_run(title_main)
    set_run_font(r, TNR, 26, True)
    if title_rest:
        r.add_break()
        r = p.add_run(title_rest)
        set_run_font(r, TNR, 26, True)

    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(150)
    _set_exact_line(p, 36)
    r = p.add_run(doc_type)
    set_run_font(r, SONG, 26, True)

    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(6)
    _set_exact_line(p, 24)
    r = p.add_run("2027 年 5 月")
    set_run_font(r, TNR, 15)

    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    _set_exact_line(p, 24)
    r = p.add_run("成都信息工程大学 软件工程学院")
    set_run_font(r, SONG, 15)


def add_toc(doc):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(10)
    p.paragraph_format.space_after = Pt(10)
    _set_exact_line(p, 20)
    r = p.add_run("目 录")
    set_run_font(r, SONG, 16, True)

    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.RIGHT
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    _set_exact_line(p, 20)
    r = p.add_run("论文总页数：")
    set_run_font(r, SONG, 12)
    _add_field(p, "NUMPAGES", "1", 12, TNR)
    r = p.add_run("页")
    set_run_font(r, SONG, 12)

    p = doc.add_paragraph()
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    _set_exact_line(p, 20)
    r = p.add_run()
    f1 = OxmlElement("w:fldChar")
    f1.set(qn("w:fldCharType"), "begin")
    it = OxmlElement("w:instrText")
    it.set(qn("xml:space"), "preserve")
    it.text = ' TOC \\o "1-3" \\h \\z \\u '
    f2 = OxmlElement("w:fldChar")
    f2.set(qn("w:fldCharType"), "separate")
    r._r.append(f1)
    r._r.append(it)
    r._r.append(f2)
    set_run_font(r, SONG, 12)
    r2 = p.add_run("（目录将在打开文档时自动生成，如未显示请按 Ctrl+A 后 F9 更新域）")
    set_run_font(r2, SONG, 12)
    r3 = p.add_run()
    f3 = OxmlElement("w:fldChar")
    f3.set(qn("w:fldCharType"), "end")
    r3._r.append(f3)
    set_run_font(r3, SONG, 12)

    settings = doc.settings.element
    upd = OxmlElement("w:updateFields")
    upd.set(qn("w:val"), "true")
    settings.append(upd)


def add_heading(doc, text, level=1, page_break=False):
    p = doc.add_paragraph(style="Heading %d" % min(level, 4))
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER if level == 1 else WD_ALIGN_PARAGRAPH.LEFT
    p.paragraph_format.space_before = Pt(10)
    p.paragraph_format.space_after = Pt(10)
    _set_exact_line(p, 20)
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.keep_with_next = True
    if page_break:
        p.paragraph_format.page_break_before = True
    r = p.add_run(text)
    set_run_font(r, SONG, 16 if level == 1 else (14 if level == 2 else 12), True)
    return p


def add_body(doc, text, indent=True, align=WD_ALIGN_PARAGRAPH.LEFT, bold=False,
             font=SONG):
    p = doc.add_paragraph()
    p.alignment = align
    p.paragraph_format.first_line_indent = Pt(24) if indent else Pt(0)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    _set_exact_line(p, 20)
    _add_inline(p, text, 12, font, bold)
    return p


def add_front_title(doc, text, font=SONG, size=16, bold=True):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(10)
    p.paragraph_format.space_after = Pt(10)
    _set_exact_line(p, 20)
    p.paragraph_format.keep_with_next = True
    r = p.add_run(text)
    set_run_font(r, font, size, bold)
    return p


def add_caption(doc, text, keep_with_next=False):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(6 if text.startswith("图") else 10)
    p.paragraph_format.space_after = Pt(4)
    _set_exact_line(p, 20)
    if keep_with_next:
        p.paragraph_format.keep_with_next = True
    r = p.add_run(text)
    set_run_font(r, SONG, 10.5)
    return p


def add_figure(doc, file_name, width_cm=14.0, caption=None):
    path = file_name if os.path.isabs(file_name) else os.path.join(FIG_DIR, file_name)
    if not os.path.exists(path) and not os.path.splitext(path)[1]:
        for ext in (".png", ".jpg", ".jpeg"):
            if os.path.exists(path + ext):
                path = path + ext
                break
    if not os.path.exists(path):
        raise FileNotFoundError(path)
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(6)
    p.paragraph_format.space_after = Pt(0)
    p.paragraph_format.keep_with_next = True
    p.paragraph_format.line_spacing = 1.0
    p.add_run().add_picture(path, width=Cm(width_cm))
    if caption:
        add_caption(doc, caption, keep_with_next=False)


def _set_table_borders(table):
    tbl = table._tbl
    tblPr = tbl.tblPr
    borders = tblPr.find(qn("w:tblBorders"))
    if borders is None:
        borders = OxmlElement("w:tblBorders")
        tblPr.append(borders)
    for edge in ("top", "left", "bottom", "right", "insideH", "insideV"):
        el = borders.find(qn("w:%s" % edge))
        if el is None:
            el = OxmlElement("w:%s" % edge)
            borders.append(el)
        if edge in ("top", "bottom"):
            el.set(qn("w:val"), "single")
            el.set(qn("w:sz"), "12")
            el.set(qn("w:space"), "0")
            el.set(qn("w:color"), "000000")
        else:
            el.set(qn("w:val"), "nil")
            el.set(qn("w:sz"), "0")
            el.set(qn("w:space"), "0")
            el.set(qn("w:color"), "auto")


def _set_cell_bottom_border(cell, sz=6):
    tcPr = cell._tc.get_or_add_tcPr()
    tcBorders = tcPr.find(qn("w:tcBorders"))
    if tcBorders is None:
        tcBorders = OxmlElement("w:tcBorders")
        tcPr.append(tcBorders)
    bottom = tcBorders.find(qn("w:bottom"))
    if bottom is None:
        bottom = OxmlElement("w:bottom")
        tcBorders.append(bottom)
    bottom.set(qn("w:val"), "single")
    bottom.set(qn("w:sz"), str(sz))
    bottom.set(qn("w:space"), "0")
    bottom.set(qn("w:color"), "000000")


def _set_repeat_header(row):
    trPr = row._tr.get_or_add_trPr()
    el = OxmlElement("w:tblHeader")
    el.set(qn("w:val"), "true")
    trPr.append(el)


def _text_units(s):
    w = 0.0
    for ch in s:
        w += 2.0 if ord(ch) > 0x2E80 else 1.0
    return w


def _soft_break(text):
    out = []
    for seg in str(text).split("\n"):
        if len(seg) >= 8 and not re.search(r"[\u4e00-\u9fff]", seg):
            if "/" in seg:
                seg = seg.replace("/", "/ ")
            elif len(seg) > 16 and "." in seg:
                seg = seg.replace(".", ". ")
        out.append(seg)
    return "\n".join(out)


def _calc_col_widths(rows, total=14.5):
    ncols = max(len(r) for r in rows)
    units, toks = [], []
    for ci in range(ncols):
        m, t = 1.0, 1.0
        for r in rows:
            txt = str(r[ci]) if ci < len(r) else ""
            for seg in txt.split("\n"):
                m = max(m, _text_units(seg))
                for w in re.split(r"[\s/，、；;,.。]+", seg):
                    if w and not re.search(r"[\u4e00-\u9fff]", w):
                        t = max(t, _text_units(w))
        units.append(m)
        toks.append(t)
    PAD = 0.4
    floors = [max(1.2, min(t * 0.235 + 0.5, 5.8)) for t in toks]
    for ci in range(ncols):
        h = str(rows[0][ci]) if ci < len(rows[0]) else ""
        floors[ci] = max(floors[ci], min(_text_units(h) * 0.235 + 0.5, 5.8))
    wants = [max(min(u * 0.19 + PAD, total * 0.55), f) for u, f in zip(units, floors)]
    ssum = sum(wants)
    if ssum <= total:
        extra = total - ssum
        return [w + extra * w / ssum for w in wants]
    avail = total - sum(floors)
    flex = [max(w - f, 0.0) for w, f in zip(wants, floors)]
    xsum = sum(flex)
    if avail <= 0 or xsum == 0:
        k = total / sum(floors)
        return [f * k for f in floors]
    return [f + x * avail / xsum for f, x in zip(floors, flex)]


CONT_SPLITS = {}


def _emit_table(doc, rows, caption=None, spacer=True):
    if caption:
        add_caption(doc, caption, keep_with_next=True)
    ncols = max(len(r) for r in rows)
    widths = _calc_col_widths(rows)
    table = doc.add_table(rows=len(rows), cols=ncols)
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    table.autofit = False
    table.style = "Table Grid"
    grid = table._tbl.find(qn("w:tblGrid"))
    for gc, w in zip(grid.findall(qn("w:gridCol")), widths):
        gc.set(qn("w:w"), str(int(w * 567)))
    for row in table.rows:
        for ci, cell in enumerate(row.cells):
            cell.width = Cm(widths[ci])
    _set_table_borders(table)
    for ri, row in enumerate(rows):
        tr = table.rows[ri]
        if ri == 0:
            _set_repeat_header(tr)
        for ci in range(ncols):
            cell = table.cell(ri, ci)
            cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
            cp = cell.paragraphs[0]
            _clear_paragraph(cp)
            cp.paragraph_format.first_line_indent = Pt(0)
            cp.paragraph_format.space_before = Pt(0)
            cp.paragraph_format.space_after = Pt(0)
            cp.paragraph_format.line_spacing = 1.0
            txt = _soft_break(str(row[ci])) if ci < len(row) else ""
            cp.alignment = WD_ALIGN_PARAGRAPH.CENTER if ri == 0 else WD_ALIGN_PARAGRAPH.LEFT
            _add_inline(cp, txt, 10.5, SONG, ri == 0)
        if ri == 0:
            for ci in range(ncols):
                _set_cell_bottom_border(table.cell(0, ci), 6)
    if spacer:
        p = doc.add_paragraph()
        p.paragraph_format.space_before = Pt(0)
        p.paragraph_format.space_after = Pt(0)
        p.paragraph_format.line_spacing = Pt(6)
        p.paragraph_format.first_line_indent = Pt(0)


def _emit_cont_header(doc, caption, key):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.LEFT
    p.paragraph_format.first_line_indent = Pt(0)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(4)
    _set_exact_line(p, 20)
    p.paragraph_format.page_break_before = True
    p.paragraph_format.keep_with_next = True
    p.paragraph_format.tab_stops.add_tab_stop(Cm(7.375), WD_TAB_ALIGNMENT.CENTER)
    p.paragraph_format.tab_stops.add_tab_stop(Cm(14.75), WD_TAB_ALIGNMENT.RIGHT)
    r = p.add_run("\t" + caption + "\t")
    set_run_font(r, SONG, 10.5)
    r = p.add_run("续表" + key)
    set_run_font(r, SONG, 9)


def add_table(doc, rows, caption=None):
    if not rows:
        return
    key = None
    if caption:
        m = re.match(r"^表\s*(\d+[-.]\d+)", caption)
        if m:
            key = m.group(1)
    # 拆分点允许 s=1：表题页只装得下表头时，续页也要有表名+续表标+表头
    splits = sorted(s for s in CONT_SPLITS.get(key, []) if 1 <= s < len(rows))
    if not splits:
        _emit_table(doc, rows, caption)
        return
    bounds = [0] + splits + [len(rows)]
    for pi in range(len(bounds) - 1):
        lo, hi = bounds[pi], bounds[pi + 1]
        part = rows[:hi] if pi == 0 else [rows[0]] + rows[lo:hi]
        # 非末段不垫尾段落：垫尾若溢到新页，会与续表段的双重换页产生空白页
        _emit_table(doc, part, caption if pi == 0 else None,
                    spacer=(pi == len(bounds) - 2))
        if pi < len(bounds) - 2:
            _emit_cont_header(doc, caption, key)


def add_reference(doc, text):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.LEFT
    p.paragraph_format.left_indent = Pt(24)
    p.paragraph_format.first_line_indent = Pt(-24)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    _set_exact_line(p, 20)
    m = re.match(r"^\[(\d+)\]\s*", text)
    name = "_Ref%09d" % int(m.group(1)) if m else None
    if m and name not in _BM_STATE["used"]:
        _BM_STATE["used"].add(name)
        r = p.add_run("[")
        set_run_font(r, SONG, 12)
        _bookmark_text(p, name, m.group(1), 12, SONG)
        r = p.add_run("] ")
        set_run_font(r, SONG, 12)
        _add_inline(p, text[m.end():], 12, SONG, False, citations=False)
    else:
        _add_inline(p, text, 12, SONG, False, citations=False)
    return p


def add_code_block(doc, lines):
    """关键代码块：1×1 细线框表格，逐行斜体五号（同参考论文版式）。"""
    tbl = doc.add_table(rows=1, cols=1)
    tbl.alignment = WD_TABLE_ALIGNMENT.CENTER
    borders = OxmlElement("w:tblBorders")
    for edge in ("top", "left", "bottom", "right", "insideH", "insideV"):
        el = OxmlElement("w:" + edge)
        el.set(qn("w:val"), "single")
        el.set(qn("w:sz"), "4")
        el.set(qn("w:space"), "0")
        el.set(qn("w:color"), "auto")
        borders.append(el)
    tbl._tbl.tblPr.append(borders)
    cell = tbl.cell(0, 0)
    cell.width = Cm(14.5)
    for k, text in enumerate(lines):
        p = cell.paragraphs[0] if k == 0 else cell.add_paragraph()
        pf = p.paragraph_format
        pf.alignment = WD_ALIGN_PARAGRAPH.LEFT
        pf.first_line_indent = Pt(0)
        pf.space_before = Pt(0)
        pf.space_after = Pt(0)
        pf.line_spacing_rule = WD_LINE_SPACING.SINGLE
        r = p.add_run(text if text else " ")
        set_run_font(r, SONG, 10.5)
        r.italic = True


def new_document():
    doc = Document()
    _reset_bookmarks()
    setup_styles(doc)
    sec = doc.sections[0]
    setup_page(sec)
    sec.header.is_linked_to_previous = False
    sec.footer.is_linked_to_previous = False
    for p in list(sec.header.paragraphs):
        _clear_paragraph(p)
    for p in list(sec.footer.paragraphs):
        _clear_paragraph(p)
    return doc


def start_front_section(doc):
    """声明页、摘要与目录所在节：页眉 + 小写罗马页码。"""
    sec = doc.add_section(WD_SECTION.NEW_PAGE)
    setup_page(sec)
    _set_header(sec)
    _set_footer_roman(sec)
    return sec


def start_toc_section(doc):
    return start_front_section(doc)


def start_body_section(doc):
    sec = doc.add_section(WD_SECTION.NEW_PAGE)
    setup_page(sec)
    _set_header(sec)
    _set_footer_body(sec)
    return sec


def _parse_table(lines):
    rows = []
    for ln in lines:
        s = ln.strip()
        if not s.startswith("|"):
            continue
        if re.match(r"^\|[\s:\-|]+\|$", s):
            continue
        cells = [c.strip() for c in s.strip().strip("|").split("|")]
        rows.append(cells)
    return rows


def add_markdown_body(doc, lines):
    """把正文 Markdown 行写入文档；首个一级标题不另起页，后续一级标题另起页。"""
    i = 0
    first_h1 = True
    in_references = False
    while i < len(lines):
        raw = lines[i]
        s = raw.strip()
        if not s:
            i += 1
            continue
        if s == "---":
            i += 1
            continue
        if s.startswith("# "):
            heading = s[2:].strip()
            add_heading(doc, heading, 1, page_break=not first_h1)
            first_h1 = False
            in_references = heading.strip() in ("参考文献", "参 考 文 献")
            i += 1
            continue
        if s.startswith("## "):
            add_heading(doc, s[3:].strip(), 2)
            i += 1
            continue
        if s.startswith("### "):
            add_heading(doc, s[4:].strip(), 3)
            i += 1
            continue
        if s.startswith("#### "):
            add_heading(doc, s[5:].strip(), 4)
            i += 1
            continue
        m = re.match(r"^\[\[FIG:([^|\]]+)(?:\|([0-9.]+))?\]\]$", s)
        if m:
            file_name = m.group(1).strip()
            width = float(m.group(2)) if m.group(2) else 14.0
            caption = None
            j = i + 1
            while j < len(lines) and not lines[j].strip():
                j += 1
            if j < len(lines) and re.match(r"^图\s*\d+[-.]\d+", lines[j].strip()):
                caption = lines[j].strip()
                i = j + 1
            else:
                i += 1
            add_figure(doc, file_name, width, caption)
            continue
        m = re.match(r"^图\s*(\d+-\d+|[A-Z]-\d+)\s+\S", s)
        if m:
            fig_id = m.group(1)
            width = 11.0 if fig_id[0].isalpha() else 14.5
            add_figure(doc, "fig" + fig_id, width, s)
            i += 1
            continue
        if re.match(r"^表\s*\d+[-.]\d+", s):
            j = i + 1
            while j < len(lines) and not lines[j].strip():
                j += 1
            if j < len(lines) and lines[j].strip().startswith("|"):
                table_lines = []
                k = j
                while k < len(lines) and lines[k].strip().startswith("|"):
                    table_lines.append(lines[k])
                    k += 1
                add_table(doc, _parse_table(table_lines), caption=s)
                i = k
                continue
        if s.startswith("|"):
            table_lines = []
            k = i
            while k < len(lines) and lines[k].strip().startswith("|"):
                table_lines.append(lines[k])
                k += 1
            add_table(doc, _parse_table(table_lines))
            i = k
            continue
        if s == "[[PAGEBREAK]]":
            doc.add_page_break()
            i += 1
            continue
        if s.startswith("```"):
            code_lines = []
            i += 1
            while i < len(lines) and not lines[i].strip().startswith("```"):
                code_lines.append(lines[i].rstrip())
                i += 1
            if i < len(lines):
                i += 1
            add_code_block(doc, code_lines)
            continue
        if in_references and re.match(r"^\[?\d+\]?\s*", s):
            add_reference(doc, s)
            i += 1
            continue
        add_body(doc, s)
        i += 1


def build_markdown(md_path, out_path, title, doc_type=None, english_title=None):
    import io

    text = io.open(md_path, encoding="utf-8").read()
    lines = text.split("\n")
    doc = new_document()
    add_support_cover(doc, title, doc_type or "毕业设计文档")
    start_toc_section(doc)
    add_toc(doc)
    start_body_section(doc)
    add_markdown_body(doc, lines)
    doc.save(out_path)
    return out_path


def update_fields_with_word(path):
    """用 Word COM 更新目录与页码域，返回页数；失败返回 None。"""
    try:
        import pythoncom
        import win32com.client

        pythoncom.CoInitialize()
        word = win32com.client.DispatchEx("Word.Application")
        word.Visible = False
        word.DisplayAlerts = 0
        doc = word.Documents.Open(os.path.abspath(path), ReadOnly=False)
        doc.Repaginate()
        doc.Fields.Update()
        for toc in doc.TablesOfContents:
            toc.Update()
        doc.Repaginate()
        doc.Fields.Update()
        for sec in doc.Sections:
            for footer in sec.Footers:
                footer.Range.Fields.Update()
        doc.Repaginate()
        for sec in doc.Sections:
            for footer in sec.Footers:
                footer.Range.Fields.Update()
        doc.Repaginate()
        pages = doc.ComputeStatistics(2)
        doc.Save()
        doc.Close(SaveChanges=-1)
        try:
            word.Quit()
        except Exception:
            pass
        pythoncom.CoUninitialize()
        return pages
    except Exception as exc:
        print("WORD_UPDATE_FAILED", path, exc)
        return None
