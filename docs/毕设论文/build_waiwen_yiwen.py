# -*- coding: utf-8 -*-
"""按参考稿《外文译文.docx》的版式，生成叶峻城的外文译文（中文）DOCX。

做法：复制参考稿 → 保留封面（含 8×2 信息表、样式定义、分节与页眉页脚）→
清空正文 → 用参考稿自身的段落样式逐段回填译文。
"""
import copy
import os
import re
import shutil

import docx
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Cm

import waiwen_content as C

HERE = os.path.dirname(os.path.abspath(__file__))
REF = r"C:\Users\asus\Desktop\school\中期检查\外文译文.docx"
OUT = os.path.join(HERE, "外文译文.docx")
FIGDIR = os.path.join(HERE, "waiwen_figs")

TEXT_W = 8306          # 版心宽度（twip）：正文节页宽 11906 - 左右边距 1800×2
CITE = re.compile(r"(\[[0-9]+(?:[,\u2013-][0-9]+)*\])")

# 参考稿正文元素下标 -> 供体段落（克隆其 pPr 与首个 run 的 rPr）
DONORS = {
    "blank": 18, "subtitle": 17, "author": 19, "affil": 20, "abstract": 21,
    "h1": 23, "body": 24, "center": 38, "figcap": 43, "refshead": 48,
    "refitem": 49, "apphead": 69, "appimg": 70,
}
BODY_START, BODY_END = 17, 72

# 参考稿把引用角标写成下标，且部分 run 带临时位移；这些属性不能随供体扩散到正文
DROP_RPR = (qn("w:vertAlign"), qn("w:position"), qn("w:shd"))


def _ppr_rpr(el):
    ppr = el.find(qn("w:pPr"))
    runs = el.findall(qn("w:r"))
    rpr = runs[0].find(qn("w:rPr")) if runs else None
    if rpr is not None:
        rpr = copy.deepcopy(rpr)
        for tag in DROP_RPR:
            for junk in rpr.findall(tag):
                rpr.remove(junk)
        if len(rpr) == 0:
            rpr = None
    return (copy.deepcopy(ppr) if ppr is not None else None, rpr)


def _superscript(run):
    run.font.superscript = True


def rpr(size, bold=False, cjk="宋体", sup=False):
    rp = OxmlElement("w:rPr")
    f = OxmlElement("w:rFonts")
    f.set(qn("w:ascii"), "Times New Roman")
    f.set(qn("w:hAnsi"), "Times New Roman")
    f.set(qn("w:eastAsia"), cjk)
    rp.append(f)
    if bold:
        rp.append(OxmlElement("w:b"))
    for tag in ("w:sz", "w:szCs"):
        el = OxmlElement(tag)
        el.set(qn("w:val"), str(size))
        rp.append(el)
    if sup:
        va = OxmlElement("w:vertAlign")
        va.set(qn("w:val"), "superscript")
        rp.append(va)
    return rp


def _relax_line_spacing(ppr):
    """Normal 样式是固定行距 20 磅，内联图片会被裁成一行高；图片段改成单倍行距且不贴网格。"""
    for sp in ppr.findall(qn("w:spacing")):
        ppr.remove(sp)
    snap = ppr.find(qn("w:snapToGrid"))
    if snap is None:
        snap = OxmlElement("w:snapToGrid")
        anchor = ppr.find(qn("w:adjustRightInd"))
        if anchor is None:
            anchor = ppr.find(qn("w:pStyle"))
        if anchor is not None:
            anchor.addnext(snap)
        else:
            ppr.insert(0, snap)
    snap.set(qn("w:val"), "0")
    sp = OxmlElement("w:spacing")
    sp.set(qn("w:line"), "240")
    sp.set(qn("w:lineRule"), "auto")
    ind = ppr.find(qn("w:ind"))
    if ind is not None:      # 中文正文样式带 2 字符首行缩进，会把整行图片挤出去
        ind.set(qn("w:firstLine"), "0")
        ind.set(qn("w:firstLineChars"), "0")
        ind.set(qn("w:left"), "0")
        ind.set(qn("w:leftChars"), "0")
    anchor = None
    for tag in ("w:ind", "w:jc", "w:textAlignment", "w:rPr"):
        anchor = ppr.find(qn(tag))
        if anchor is not None:
            break
    if anchor is not None:
        anchor.addprevious(sp)
    else:
        ppr.append(sp)
    return ppr


class Builder:
    def __init__(self, doc, donors):
        self.doc = doc
        self.donors = donors

    def para(self, kind, first_page_break=False):
        ppr, rpr_src = self.donors[kind]
        p = self.doc.add_paragraph()
        el = p._p
        old = el.find(qn("w:pPr"))
        if old is not None:
            el.remove(old)
        if ppr is not None:
            new = copy.deepcopy(ppr)
            if first_page_break:
                new.insert(1, OxmlElement("w:pageBreakBefore"))
            el.insert(0, new)
        return p, rpr_src

    def text(self, kind, txt, cite=True, own_rpr=None, page_break=False):
        p, donor_rpr = self.para(kind, page_break)
        for part in (CITE.split(txt) if cite else [txt]):
            if not part:
                continue
            run = p.add_run(part)
            if own_rpr is not None:
                run._r.insert(0, own_rpr(part))
            elif donor_rpr is not None:
                run._r.insert(0, copy.deepcopy(donor_rpr))
            if cite and CITE.fullmatch(part):
                _superscript(run)
        return p

    def picture(self, kind, path, width_cm, page_break=False):
        p, _ = self.para(kind, page_break)
        p.add_run().add_picture(path, width=Cm(width_cm))
        return p

    def picture_pair(self, left, lw, right, rw):
        p, _ = self.para("pic")
        p.add_run().add_picture(left, width=Cm(lw))
        p.add_run(" ")          # 两张 7cm 图并排，间隔再大就会换行拆成两页
        p.add_run().add_picture(right, width=Cm(rw))
        return p


# ---------------------------------------------------------------- 封面
COVER_VALUES = [
    C.TITLE_EN, "叶峻城", "2022081115", "软件工程", "2022级",
    "王邦平", "软件工程学院", "2027年5月",
]


def _set_cell_text(p, text):
    runs = [r for r in p.iter(qn("w:r"))]
    assert runs, "封面表格单元格无 run"
    keep = runs[0]
    for r in runs[1:]:
        r.getparent().remove(r)
    for t in keep.findall(qn("w:t")):
        keep.remove(t)
    t = OxmlElement("w:t")
    t.set(qn("xml:space"), "preserve")
    t.text = text
    keep.append(t)
    return keep


def fill_cover(body):
    tbl = body[12]
    rows = tbl.findall(qn("w:tr"))
    assert len(rows) == 8, len(rows)
    for ri, tr in enumerate(rows):
        tc = tr.findall(qn("w:tc"))[1]
        p = tc.find(qn("w:p"))
        keep = _set_cell_text(p, COVER_VALUES[ri])
        if ri == 0:                       # 英文题名较长，降为小四以免撑破封面
            rp = keep.find(qn("w:rPr"))
            for tag in ("w:sz", "w:szCs"):
                el = rp.find(qn(tag))
                if el is not None:
                    el.set(qn("w:val"), "24")
        elif ri == 7:                     # 提交日期是 Word 日期内容控件
            for dt in p.iter(qn("w:date")):
                dt.set(qn("w:fullDate"), "2027-05-01T00:00:00Z")
                fmt = dt.find(qn("w:dateFormat"))
                if fmt is not None:
                    fmt.set(qn("w:val"), "yyyy年M月")
    date_p = body[14]
    txt = "".join(t.text or "" for t in date_p.iter(qn("w:t")))
    assert "2026" in txt, txt
    _set_cell_text(date_p, "2027 年 5 月")


# ---------------------------------------------------------------- 三线表
def _tblpr(widths):
    tbl_pr = OxmlElement("w:tblPr")
    st = OxmlElement("w:tblStyle")
    st.set(qn("w:val"), "20")
    tbl_pr.append(st)
    w = OxmlElement("w:tblW")
    w.set(qn("w:w"), str(sum(widths)))
    w.set(qn("w:type"), "dxa")
    tbl_pr.append(w)
    jc = OxmlElement("w:jc")
    jc.set(qn("w:val"), "center")
    tbl_pr.append(jc)
    borders = OxmlElement("w:tblBorders")
    for edge in ("top", "left", "bottom", "right", "insideH", "insideV"):
        el = OxmlElement("w:%s" % edge)
        el.set(qn("w:val"), "single" if edge in ("top", "bottom") else "none")
        el.set(qn("w:sz"), "12" if edge in ("top", "bottom") else "0")
        el.set(qn("w:color"), "000000" if edge in ("top", "bottom") else "auto")
        el.set(qn("w:space"), "0")
        borders.append(el)
    tbl_pr.append(borders)
    lay = OxmlElement("w:tblLayout")
    lay.set(qn("w:type"), "fixed")
    tbl_pr.append(lay)
    mar = OxmlElement("w:tblCellMar")
    for edge, val in (("top", 20), ("left", 57), ("bottom", 20), ("right", 57)):
        el = OxmlElement("w:%s" % edge)
        el.set(qn("w:w"), str(val))
        el.set(qn("w:type"), "dxa")
        mar.append(el)
    tbl_pr.append(mar)
    return tbl_pr


def _tcpr(width, bottom=None):
    tc_pr = OxmlElement("w:tcPr")
    tw = OxmlElement("w:tcW")
    tw.set(qn("w:w"), str(width))
    tw.set(qn("w:type"), "dxa")
    tc_pr.append(tw)
    if bottom:
        tb = OxmlElement("w:tcBorders")
        bo = OxmlElement("w:bottom")
        bo.set(qn("w:val"), "single")
        bo.set(qn("w:sz"), str(bottom))
        bo.set(qn("w:color"), "000000")
        bo.set(qn("w:space"), "0")
        tb.append(bo)
        tc_pr.append(tb)
    va = OxmlElement("w:vAlign")
    va.set(qn("w:val"), "center")
    tc_pr.append(va)
    return tc_pr


def _cell_ppr(center):
    ppr = OxmlElement("w:pPr")
    ps = OxmlElement("w:pStyle")
    ps.set(qn("w:val"), "3")
    ppr.append(ps)
    sp = OxmlElement("w:spacing")
    sp.set(qn("w:line"), "280")
    sp.set(qn("w:lineRule"), "exact")
    ppr.append(sp)
    ind = OxmlElement("w:ind")
    ind.set(qn("w:left"), "0")
    ind.set(qn("w:leftChars"), "0")
    ind.set(qn("w:firstLine"), "0")
    ind.set(qn("w:firstLineChars"), "0")
    ppr.append(ind)
    if center:
        jc = OxmlElement("w:jc")
        jc.set(qn("w:val"), "center")
        ppr.append(jc)
    return ppr


def add_table(b, head, rows, widths, size, caption, note=None):
    scale = TEXT_W / float(sum(widths))
    widths = [int(round(w * scale)) for w in widths]
    widths[-1] += TEXT_W - sum(widths)

    p, _ = b.para("center")
    p.add_run(caption)._r.insert(0, rpr(21, bold=True))

    table = b.doc.add_table(rows=len(rows) + 1, cols=len(head))
    tbl = table._tbl
    old = tbl.find(qn("w:tblPr"))
    if old is not None:
        tbl.remove(old)
    tbl.insert(0, _tblpr(widths))
    for gc, w in zip(tbl.find(qn("w:tblGrid")).findall(qn("w:gridCol")), widths):
        gc.set(qn("w:w"), str(w))
    header_tr = table.rows[0]._tr
    hpr = header_tr.find(qn("w:trPr"))
    if hpr is None:
        hpr = OxmlElement("w:trPr")
        header_tr.insert(0, hpr)
    th = OxmlElement("w:tblHeader")
    th.set(qn("w:val"), "true")
    hpr.append(th)

    for ri, row in enumerate([head] + rows):
        for ci, val in enumerate(row):
            cell = table.cell(ri, ci)
            tc = cell._tc
            old = tc.find(qn("w:tcPr"))
            if old is not None:
                tc.remove(old)
            tc.insert(0, _tcpr(widths[ci], 6 if ri == 0 else None))
            par = cell.paragraphs[0]
            cp = par._p
            old = cp.find(qn("w:pPr"))
            if old is not None:
                cp.remove(old)
            cp.insert(0, _cell_ppr(ri == 0 or len(str(val)) <= 3))
            par.add_run(str(val))._r.insert(0, rpr(size, bold=(ri == 0)))

    if note:
        p, _ = b.para("body")
        p.add_run(note)._r.insert(0, rpr(18))


# ---------------------------------------------------------------- 组装
def _emit_block(b, blk):
    if blk[0] == "p":
        b.text("body", blk[1])
    elif blk[0] == "fig":
        _, name, w, cap = blk
        b.picture("pic", os.path.join(FIGDIR, name + ".png"), w)
        b.text("figcap", cap, cite=False)
    elif blk[0] == "figpair":
        _, left, right, lw, rw, sub, cap = blk
        b.picture_pair(os.path.join(FIGDIR, left + ".png"), lw,
                       os.path.join(FIGDIR, right + ".png"), rw)
        p, _ = b.para("center")
        p.add_run(sub)._r.insert(0, rpr(21))
        b.text("figcap", cap, cite=False)
    else:
        raise ValueError(blk[0])


def prune_orphan_media(path):
    """删除参考稿正文清空后残留的孤立图片，减小交付文件体积。"""
    import zipfile
    from lxml import etree
    IMG_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/image"
    zin = zipfile.ZipFile(path)
    entries = {n: zin.read(n) for n in zin.namelist()}
    zin.close()
    used_targets = set()
    dropped = {}
    for relname, relxml in list(entries.items()):
        if not relname.endswith(".rels"):
            continue
        holder = relname.replace("/_rels/", "/").replace(".rels", "")
        holder_xml = entries.get(holder)
        root = etree.fromstring(relxml)
        changed = False
        for rel in list(root):
            if rel.get("Type") != IMG_REL:
                continue
            rid = rel.get("Id")
            full = os.path.normpath(
                os.path.join(os.path.dirname(holder), rel.get("Target"))
            ).replace("\\", "/")
            if holder_xml is not None and rid.encode() in holder_xml:
                used_targets.add(full)
            else:
                root.remove(rel)
                dropped[full] = rid
                changed = True
        if changed:
            entries[relname] = etree.tostring(root, xml_declaration=True,
                                              encoding="UTF-8", standalone=True)
    remove = {n for n in dropped if n in entries and n not in used_targets}
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as zout:
        for n, blob in entries.items():
            if n in remove:
                continue
            zout.writestr(n, blob)
    return len(remove)


def main():
    assert os.path.isfile(REF), REF
    shutil.copy2(REF, OUT)
    doc = docx.Document(OUT)
    body = list(doc.element.body)

    donors = {k: _ppr_rpr(body[i]) for k, i in DONORS.items()}
    # 二级标题：克隆一级标题的段落格式，仅把样式换成 Heading 2（样式 id 4）
    h1_ppr, _ = donors["h1"]
    h2_ppr = copy.deepcopy(h1_ppr)
    h2_ppr.find(qn("w:pStyle")).set(qn("w:val"), "4")
    donors["h2"] = (h2_ppr, None)
    # 图片段：沿用居中段落格式，但把固定行距放开，否则内联图片会被裁成一行高
    donors["pic"] = (_relax_line_spacing(copy.deepcopy(donors["center"][0])), None)

    fill_cover(body)
    for el in body[BODY_START:BODY_END + 1]:
        el.getparent().remove(el)

    b = Builder(doc, donors)
    b.text("subtitle", C.TITLE_CN, cite=False)
    b.text("blank", "", cite=False)
    b.text("author", C.AUTHOR, cite=False)
    b.text("affil", C.AFFIL, cite=False)
    b.text("abstract", C.ABSTRACT)
    b.text("abstract", C.KEYWORDS)

    b.text("h1", "引言", cite=False)
    for t in C.INTRO:
        b.text("body", t)

    b.text("h1", "相关研究", cite=False)
    b.text("body", C.RELATED_P1)
    add_table(b, C.T1_HEAD, C.T1_ROWS, C.T1_WIDTHS, 18, "表1. 文献综述矩阵")
    b.text("body", C.RELATED_P2)
    b.text("body", C.RELATED_P3)
    add_table(b, C.T2_HEAD, C.T2_ROWS, C.T2_WIDTHS, 21,
              "表2. 冷链物流研究关键构念的跨研究映射", C.T2_NOTE)
    b.text("body", C.RELATED_P4)

    b.text("h1", "研究方法", cite=False)
    for t in C.METHOD:
        b.text("body", t)

    b.text("h1", "结果", cite=False)
    b.text("h2", "伦敦交通局")
    for blk in C.LONDON:
        _emit_block(b, blk)
    b.text("h2", "苏格兰交通局")
    for blk in C.SCOTLAND:
        _emit_block(b, blk)
    b.text("h2", "跨案例对比分析")
    for t in C.CROSSCASE:
        b.text("body", t)
    add_table(b, C.T3_HEAD, C.T3_ROWS, C.T3_WIDTHS, 21,
              "表3. 伦敦与苏格兰案例的构念映射")

    b.text("h1", "讨论与建议", cite=False)
    for t in C.DISCUSSION:
        b.text("body", t)

    b.text("h1", "结论", cite=False)
    for t in C.CONCLUSION:
        b.text("body", t)

    b.text("blank", "", cite=False)
    b.text("refshead", "参考文献", cite=False)
    for i, ref in enumerate(C.REFERENCES, 1):
        b.text("refitem", "[%d] %s" % (i, ref), cite=False)

    b.text("apphead", "附英文原文：", cite=False)
    for i in range(1, C.N_PAGES + 1):
        b.picture("appimg", os.path.join(FIGDIR, "page%02d.png" % i), 14.64,
                  page_break=True)

    doc.save(OUT)
    removed = prune_orphan_media(OUT)
    print("saved", OUT, os.path.getsize(OUT), "bytes; 清理孤立图片", removed, "张")


if __name__ == "__main__":
    main()
