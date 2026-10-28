# -*- coding: utf-8 -*-
"""外文译文.docx 离线验收：与参考稿逐项比对（本机无 LibreOffice，全部走包结构判定）。"""
import re
import zipfile

from docx import Document
from docx.oxml.ns import qn
from lxml import etree

OUT = r"D:\biyesheji\fresh-ecommerce\docs\毕设论文\外文译文.docx"
REF = r"C:\Users\asus\Desktop\school\中期检查\外文译文.docx"
EMU_CM = 360000.0
TEXT_W = 8306  # 正文节版心：11906 - 1800*2 (twip)

fails, infos = [], []


def check(name, cond, detail=""):
    (infos if cond else fails).append("%-26s %s" % (name, detail))


def pstyle(p):
    ppr = p._p.find(qn("w:pPr"))
    if ppr is None:
        return None
    e = ppr.find(qn("w:pStyle"))
    return e.get(qn("w:val")) if e is not None else None


def sect_sig(d):
    body = list(d.element.body)
    out = []
    for el in d.element.body.iter(qn("w:sectPr")):
        par = el.getparent()
        loc = "末尾" if par.tag == qn("w:body") else "段%d" % body.index(par.getparent())
        kids = [etree.QName(c).localname for c in el]
        refs = []
        for r in el.findall(qn("w:headerReference")) + el.findall(qn("w:footerReference")):
            kind = "H" if "header" in etree.QName(r).localname else "F"
            rid = r.get(qn("r:id"))
            root = etree.fromstring(d.part.rels[rid].target_part.blob)
            txt = "".join(t.text or "" for t in root.iter(qn("w:t")))
            fld = [f.text.strip() for f in root.iter(qn("w:instrText"))]
            refs.append((kind, r.get(qn("w:type")), txt[:24], str(fld)))
        out.append((loc, tuple(kids), tuple(refs)))
    return out


ref = Document(REF)
doc = Document(OUT)
paras = doc.paragraphs
z = zipfile.ZipFile(OUT)
media = [n for n in z.namelist() if n.startswith("word/media/")]
docxml = z.read("word/document.xml").decode("utf-8")

# ---------- 1. 包结构 / 图片 ----------
rels_targets = set()
for n in z.namelist():
    if n.endswith(".rels"):
        for r in etree.fromstring(z.read(n)):
            if r.get("Type", "").endswith("/image"):
                holder = n.replace("/_rels/", "/").replace(".rels", "")
                rels_targets.add(r.get("Id") + "@" + holder)
referenced_ids = {rid for rid in re.findall(r'r:(?:id|embed)="(rId\d+)"', docxml)}
check("文档 rels 无孤立图片关系",
      all(rid.split("@")[0] in referenced_ids for rid in rels_targets
          if rid.split("@")[1].endswith("document.xml")),
      "rels图片关系=%d" % len(rels_targets))
check("全部 XML 可解析",
      all(etree.fromstring(z.read(n)) is not None
          for n in z.namelist() if n.endswith(".xml") or n.endswith(".rels")))
check("round-trip 打开", len(paras) > 120,
      "段落%d 表格%d media%d" % (len(paras), len(doc.tables), len(media)))

extents = [int(e.get("cx")) for e in doc.element.body.iter(qn("wp:extent"))]
check("插图总数28+校徽1", len(extents) == 29, "drawing=%d" % len(extents))
appx = [e for e in extents if abs(e / EMU_CM - 14.64) < 0.02]
check("附页原图宽14.64cm", len(appx) == 17, "命中%d/17" % len(appx))
check("无图超版心", all(e / EMU_CM <= 14.65 for e in extents),
      "最宽=%.2fcm" % (max(extents) / EMU_CM))
figs = sorted(round(e / EMU_CM, 2) for e in extents if e / EMU_CM < 14.5 and e / EMU_CM > 8)
check("正文插图<=14.5cm", all(f <= 14.5 for f in figs), "图宽=%s" % figs)
# 参考稿 Normal 样式是固定行距 20 磅，图片段若不放开行距会被裁成一行高
clipped = []
for p in paras:
    if not p._p.findall(".//" + qn("w:drawing")):
        continue
    sp = p._p.find(qn("w:pPr")).find(qn("w:spacing")) if p._p.find(qn("w:pPr")) is not None else None
    if sp is not None and sp.get(qn("w:lineRule")) == "exact":
        clipped.append(p.style.style_id if p.style else "?")
check("图片段未被固定行距裁切", not clipped, "被裁段落=%d" % len(clipped))

# ---------- 2. 上标角标，正文不得残留参考稿的下标 ----------
sup = docxml.count('w:val="superscript"')
sub = docxml.count('w:val="subscript"')
check("角标为上标", sup > 30, "superscript=%d" % sup)
check("正文无下标残留", sub == 0, "subscript=%d" % sub)
check("同一 run 不重复 vertAlign",
      not re.search(r"<w:vertAlign[^>]*/>(?:(?!</w:rPr>).)*<w:vertAlign", docxml))
bad = [r.text for p in paras for r in p.runs
       if re.fullmatch(r"\[[0-9]+(?:[,\-][0-9]+)*\]", r.text or "") and not r.font.superscript]
check("角标 run 全部已上标", not bad, "漏网=%s" % bad[:5])

# ---------- 3. 分节 / 页眉页脚：与参考稿对应节逐字段一致 ----------
rs, os_ = sect_sig(ref), sect_sig(doc)
check("分节数=2", len(os_) == 2, "REF=%d节 OUT=%d节" % (len(rs), len(os_)))
check("封面节与参考稿一致", os_[0][1] == rs[0][1] and os_[0][2] == rs[0][2],
      "refs=%s" % (os_[0][2],))
check("正文末节与参考稿一致", os_[-1][1] == rs[-1][1] and os_[-1][2] == rs[-1][2],
      "kids=%s refs=%s" % (os_[-1][1], os_[-1][2]))
check("正文页码 - N - 从1起",
      "pgNumType" in os_[-1][1] and 'w:fmt="numberInDash"' in docxml and 'w:start="1"' in docxml)
check("页脚由 PAGE 域供号",
      any("PAGE" in r[3] for _, _, refs in os_ for r in refs))
check("封面无 first 页眉页脚",
      all(t != "first" for _, _, refs in [os_[0]] for _, t, _, _ in refs))

# ---------- 4. 三线表 ----------
check("表格数=4", len(doc.tables) == 4, "封面1+三线表3")
for ti, t in enumerate(doc.tables):
    if ti == 0:
        continue
    grid = [int(g.get(qn("w:w"))) for g in t._tbl.find(qn("w:tblGrid"))]
    tblW = t._tbl.find(qn("w:tblPr")).find(qn("w:tblW"))
    check("表%d 宽度贴合版心" % ti,
          sum(grid) == TEXT_W and tblW.get(qn("w:w")) == str(TEXT_W),
          "grid=%d tblW=%s" % (sum(grid), tblW.get(qn("w:w"))))
    b = t._tbl.find(qn("w:tblPr")).find(qn("w:tblBorders"))
    vals = {etree.QName(e).localname: e.get(qn("w:val")) for e in b}
    szs = {etree.QName(e).localname: e.get(qn("w:sz")) for e in b}
    check("表%d 三线表" % ti,
          vals["top"] == vals["bottom"] == "single"
          and vals["left"] == vals["right"] == vals["insideV"] == vals["insideH"] == "none"
          and szs["top"] == szs["bottom"] == "12", "%s %s" % (vals, szs))
    hb = t.cell(0, 0)._tc.find(qn("w:tcPr")).find(qn("w:tcBorders"))
    check("表%d 表头细分线" % ti,
          hb is not None and hb.find(qn("w:bottom")).get(qn("w:sz")) == "6")
    trpr = t.rows[0]._tr.find(qn("w:trPr"))
    check("表%d 表头跨页重复" % ti,
          trpr is not None and trpr.find(qn("w:tblHeader")) is not None)

# ---------- 5. 结构完整性 ----------
heads = [(pstyle(p), p.text) for p in paras if pstyle(p) in ("2", "4")]
print("== 标题 ==")
for sid, t in heads:
    print("  %s %s" % ("H1" if sid == "2" else "   H2", t[:36]))
check("一级标题6个", sum(1 for s, _ in heads if s == "2") == 6)
check("二级标题3个", [t for s, t in heads if s == "4"] ==
      ["伦敦交通局", "苏格兰交通局", "跨案例对比分析"])

figcaps = [p.text for p in paras if pstyle(p) == "36"]
check("图题10条且连续",
      [re.match(r"图(\d+)", c).group(1) for c in figcaps] == [str(i) for i in range(1, 11)],
      "%d 条 %s" % (len(figcaps), [c[:5] for c in figcaps]))
tblcaps = [p.text for p in paras if re.match(r"^表\d+\.", p.text)]
check("表题3条", len(tblcaps) == 3, str([c[:8] for c in tblcaps]))

refp = [p for p in paras if re.match(r"^\[\d+\]", p.text.strip())]
refs_txt = [p.text for p in refp]
check("参考文献40条", len(refs_txt) == 40,
      "%d 条 pStyle=%s" % (len(refs_txt), sorted({pstyle(p) for p in refp})))
check("编号1-40无缺无重",
      [int(re.match(r"^\[(\d+)\]", t).group(1)) for t in refs_txt] == list(range(1, 41)))
cited = sorted({int(x) for p in paras for x in re.findall(
    r"\[(\d+)\]", "".join(r.text for r in p.runs if r.font.superscript))})
check("正文角标都落在40条内", all(1 <= c <= 40 for c in cited),
      "引用到 %d 个不同编号: %s" % (len(cited), cited[:14]))
brk = sum(1 for p in paras
          if any(e.get(qn("w:val")) not in ("0", "false")
                 for e in (p._p.find(qn("w:pPr")).findall(qn("w:pageBreakBefore"))
                           if p._p.find(qn("w:pPr")) is not None else [])))
check("附原文逐页分页", brk == 17, "生效 pageBreakBefore=%d" % brk)

# ---------- 6. 封面信息 ----------
t0 = doc.tables[0]
labels = [t0.cell(r, 0).text for r in range(8)]
check("封面表标签与参考稿一致", labels == [ref.tables[0].cell(r, 0).text for r in range(8)],
      str(labels))
vals = [t0.cell(r, 1).text for r in range(7)]
exp = ["Green Cold Chain Logistics", "叶峻城", "2022081115", "软件工程",
       "2022级", "王邦平", "软件工程学院"]
for i, (got, e) in enumerate(zip(vals, exp)):
    check("封面值%d" % (i + 1), e in got, got[:34])
date_p = paras[13]
full = [d.get(qn("w:fullDate")) for d in doc.element.body.iter(qn("w:date"))]
check("封面日期=2027 年 5 月", "2027" in date_p.text and "5" in date_p.text,
      "段落=%r 日期控件=%s（参考稿原值 %r）"
      % (date_p.text, full, ref.paragraphs[13].text))
titles = [p.text for p in paras if pstyle(p) == "18"]
check("封面大标题沿用参考稿", titles == [p.text for p in ref.paragraphs if pstyle(p) == "18"],
      str(titles))
check("英文原题写在封面表第1行", "Green Cold Chain Logistics" in t0.cell(0, 1).text,
      t0.cell(0, 1).text[:40])
check("中文题名(样式17 Subtitle)", any(pstyle(p) == "17" and "绿色冷链物流" in p.text for p in paras))
check("摘要/关键词样式53=2段", sum(1 for p in paras if pstyle(p) == "53") == 2)
app = [p for p in paras if pstyle(p) == "47"]
check("附英文原文节18段", len(app) == 18, "1行标题+17页图")

cn = len(re.findall(r"[\u4e00-\u9fff]", "".join(p.text for p in paras)))
tblcn = sum(len(re.findall(r"[\u4e00-\u9fff]", c.text)) for t in doc.tables for r in t.rows for c in r.cells)
print("\n== 结果 ==")
print("正文中文 %d 字 + 表格内 %d 字，包 %.1f MB"
      % (cn, tblcn, len(open(OUT, "rb").read()) / 1048576))
for i in infos:
    print(" +", i)
for f in fails:
    print(" -", f)
print("RESULT:", "ALL PASS (%d)" % len(infos) if not fails
      else "%d FAIL / %d PASS" % (len(fails), len(infos)))
