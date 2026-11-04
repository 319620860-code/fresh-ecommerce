# -*- coding: utf-8 -*-
"""七份 DOCX 版式与参考文献格式判据（2026 版规范 + GB/T 7714-2015）。

用法：python check_refs.py [DOCX 所在目录]     默认当前目录
判据来源：2026 版《成都信息工程大学学士学位论文规范》2.7 节与版式表 T4/T5（GB/T 7714-2015）。
所有结论由 OOXML 实测得出，不做人工估计。
"""
import io
import os
import re
import sys
import zipfile
from collections import Counter

from docx import Document

EMU_145 = 5220320          # 14.5cm
TOL_EMU = 2000
W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
LATIN = re.compile(r"[0-9A-Za-z]")
# 封面填充字段按规范表 T1 用仿宋_GB2312，不参与「西文须 Times New Roman」判据
CJK = {"宋体", "黑体", "华文中宋", "楷体"}


def rprops(run):
    rpr = run._element.find(W + "rPr")
    a = e = sz = None
    if rpr is not None:
        rf = rpr.find(W + "rFonts")
        if rf is not None:
            a, e = rf.get(W + "ascii"), rf.get(W + "eastAsia")
        s = rpr.find(W + "sz")
        sz = s.get(W + "val") if s is not None else None
    return a, e, sz


def style_ascii(doc, style_name):
    try:
        st = doc.styles[style_name]
    except KeyError:
        return None
    rf = st.element.find(W + "rPr/" + W + "rFonts")
    return rf.get(W + "ascii") if rf is not None else None


def citation_markers(doc):
    """每段落里由上标 run 拼出的 [n] 引用标记；方括号对数与数字个数不等即为残缺标记。

    域结果 run（Word 刷新 REF 后重写的数字）必须自带 vertAlign=superscript，
    否则这里只会拼出 "[]"，正好用来抓「上标丢失」。
    """
    out = []
    for p in doc.paragraphs:
        sup = "".join((r.text or "") for r in p.runs if r.font.superscript)
        if "[" not in sup:
            continue
        nums = [int(m.group(1)) for m in re.finditer(r"\[(\d+)\]", sup)]
        if sup.count("[") != len(nums):
            nums.append(None)  # 残缺标记占位，交给上层判失败
        out.append(nums)
    return out


def check(path):
    fails = []
    doc = Document(path)
    name = os.path.basename(path)
    normal_ascii = style_ascii(doc, "Normal") or "Times New Roman"

    # --- 1 参考文献区 ---
    zone = None
    entries = []
    heads = {}
    for i, p in enumerate(doc.paragraphs):
        t = p.text.strip()
        if re.match(r"^参\s*考\s*文\s*献$", t):
            zone = "refs"
            ppr = p._p.find(W + "pPr")
            szs = [rpr.get(W + "val") for rpr in (ppr.findall(W + "rPr/" + W + "sz") if ppr is not None else [])]
            run_sz = [rprops(r)[2] for r in p.runs]
            heads["jc"] = (ppr.find(W + "jc").get(W + "val")
                           if ppr is not None and ppr.find(W + "jc") is not None else None)
            heads["bold"] = any(r.bold for r in p.runs)
            heads["sz"] = max([int(s) for s in run_sz + szs if s] or [0])
            continue
        if zone == "refs" and re.match(r"^致\s*谢$|^作者简历", t):
            zone = "end"
        if zone == "refs":
            m = re.match(r"^\[(\d+)\]", t)
            if m:
                entries.append((int(m.group(1)), t, p))

    if entries:
        nums = [e[0] for e in entries]
        if nums != list(range(1, len(nums) + 1)):
            fails.append("文献序号不连续或乱序: %s" % nums)
        for n, t, p in entries:
            if not t.endswith("."):
                fails.append("[%d] 未以句点结尾" % n)
            if not re.search(r"\[[JMCRDSPN\/A-Z]{1,4}\]", t):
                fails.append("[%d] 缺文献类型标志: %s" % (n, t[:40]))
            ppr = p._p.find(W + "pPr")
            ind = ppr.find(W + "ind") if ppr is not None else None
            sp = ppr.find(W + "spacing") if ppr is not None else None
            if ind is None or ind.get(W + "hanging") not in ("480", "481"):
                fails.append("[%d] 续行未悬挂缩进两字符(hanging=480): %s"
                             % (n, ind.attrib if ind is not None else None))
            if sp is None or (sp.get(W + "line"), sp.get(W + "lineRule")) != ("400", "exact"):
                fails.append("[%d] 行距非固定值20磅: %s"
                             % (n, (sp.get(W + "line"), sp.get(W + "lineRule")) if sp is not None else None))
            for r in p.runs:
                if not LATIN.search(r.text or ""):
                    continue
                a, e, sz = rprops(r)
                eff = a or normal_ascii
                if eff in CJK:
                    fails.append("[%d] 西文/数字用中文字体(%s)，规范要求 Times New Roman；run=%r"
                                 % (n, eff, r.text[:20]))
                if sz not in (None, "24"):
                    fails.append("[%d] 注录字号非小四: sz=%s" % (n, sz))
        if heads.get("sz") != 32:
            fails.append("“参考文献”标题非三号(sz=32): %s" % heads)
        if not heads.get("bold"):
            fails.append("“参考文献”标题未加粗")
        if heads.get("jc") != "center":
            fails.append("“参考文献”标题未居中: %s" % heads.get("jc"))

    # --- 2 交叉引用域 ↔ 书签 / 上标 / 首现顺序 ---
    xml = zipfile.ZipFile(path).read("word/document.xml").decode("utf-8", "ignore")
    ref_fields = Counter(re.findall(r"REF\s+(_Ref\d+)", xml))
    bmarks = set(re.findall(r'<w:bookmarkStart[^>]*w:name="(_Ref\d+)"', xml))
    missing = sorted(set(ref_fields) - bmarks)
    if missing:
        fails.append("REF 域指向未定义书签: %s" % missing[:5])
    uncited = sorted(bmarks - set(ref_fields))
    if uncited:
        fails.append("文献条目未被正文引用: %s" % uncited[:5])

    markers = citation_markers(doc)
    flat = [n for ns in markers for n in ns]
    if None in flat:
        fails.append("存在残缺引用标记（方括号有上标、数字未上标，域结果丢失 superscript）")
    order = []
    for n in flat:
        if n is not None and n not in order:
            order.append(n)
    if entries:
        if not markers:
            fails.append("正文未发现任何上标引用标记")
        if order != sorted(order):
            fails.append("引用首现顺序非升序: %s" % order)
        if entries and order and max(order) > len(entries):
            fails.append("引用序号超出文献表范围: max=%d entries=%d" % (max(order), len(entries)))
        if entries and set(order) != set(range(1, len(entries) + 1)):
            fails.append("文献表与正文引用集合不一致: 缺%s"
                         % sorted(set(range(1, len(entries) + 1)) - set(order))[:6])

    # --- 3 图片宽度 14.5cm ---
    widths = [int(m) for m in re.findall(r'<wp:extent[^>]*cx="(\d+)"', xml)]
    bad = sorted({round(w / 360000.0, 2) for w in widths if abs(w - EMU_145) > TOL_EMU})
    if widths and bad:
        fails.append("存在非 14.5cm 图宽(cm): %s" % bad)

    # --- 4 图/表题：五号 + 居中；续表头另判（规范 2.6.6.2「续表头右顶格」）---
    ncap = 0
    ncont = 0
    for p in doc.paragraphs:
        raw = "".join((r.text or "") for r in p.runs)
        t = p.text.strip()
        if not re.match(r"^(图|表)\s*\d+(-\d+)?\s+\S", t):
            continue
        ppr = p._p.find(W + "pPr")
        jc = ppr.find(W + "jc") if ppr is not None else None
        if "\t续表" in raw or raw.startswith("\t"):
            ncont += 1
            key = re.match(r"^(图|表)\s*(\d+(?:[-.]\d+)?)", t)
            want = "续表" + (key.group(2) if key else "")
            if want not in raw:
                fails.append("续表头缺自身编号: %s" % t[:24])
            if ppr is None or ppr.find(W + "tabs") is None:
                fails.append("续表头未用制表位右顶格: %s" % t[:24])
            cap = [r for r in p.runs if "续表" not in (r.text or "")]
            for r in cap:
                if rprops(r)[2] not in (None, "21"):
                    fails.append("续表头表题非五号: %r" % t[:18])
            continue
        ncap += 1
        for r in p.runs:
            a, e, sz = rprops(r)
            if sz not in (None, "21"):
                fails.append("图表题非五号: %r sz=%s" % (t[:18], sz))
                break
        if jc is None or jc.get(W + "val") != "center":
            fails.append("图表题未居中: %s" % t[:18])
        if re.match(r"^(图|表)\s+\d", t):
            fails.append("图表序号与数字间有空格: %s" % t[:18])

    # --- 5 全文西文数字字体普查 ---
    census = Counter()
    for p in doc.paragraphs:
        for r in p.runs:
            if not LATIN.search(r.text or ""):
                continue
            a, e, sz = rprops(r)
            census[a or "(inherit->%s)" % normal_ascii] += 1
    song = census.get("宋体", 0) + census.get("黑体", 0)

    return {
        "file": name,
        "refs": len(entries),
        "caps": ncap,
        "cont": ncont,
        "pics": len(widths),
        "ref_fields": sum(ref_fields.values()),
        "bookmarks": len(bmarks),
        "latin_cjk_font_runs": song,
        "latin_census": dict(census),
        "fails": fails,
    }


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else "."
    # 外文译文是被译文献的原样转译，题录沿用源刊（MDPI）格式，版式由 verify_waiwen.py 判定
    docs = sorted(f for f in os.listdir(root)
                  if f.endswith(".docx") and not f.startswith("~$") and "外文译文" not in f)
    out = []
    total_fail = 0
    for f in docs:
        try:
            r = check(os.path.join(root, f))
        except Exception as exc:  # noqa: BLE001
            out.append("!! %s -> %r" % (f, exc))
            total_fail += 1
            continue
        total_fail += len(r["fails"])
        out.append("== %s" % r["file"])
        out.append("   refs=%d caps=%d cont=%d pics=%d refFields=%d bookmarks=%d latinInCJKFont=%d"
                   % (r["refs"], r["caps"], r["cont"], r["pics"], r["ref_fields"], r["bookmarks"],
                      r["latin_cjk_font_runs"]))
        out.append("   latinCensus=%s" % r["latin_census"])
        for x in r["fails"]:
            out.append("   FAIL %s" % x)
    out.append("TOTAL_FAILS=%d / DOCS=%d" % (total_fail, len(docs)))
    io.open(os.path.join(root, "_check_out.txt"), "w", encoding="utf-8").write("\n".join(out))
    print("done", total_fail)


if __name__ == "__main__":
    main()
