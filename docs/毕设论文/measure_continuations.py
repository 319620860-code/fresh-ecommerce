# -*- coding: utf-8 -*-
"""实测每份 DOCX 中跨页表格的分页行号，写 continuations.json 供构建加续表。

用法：先导出与 DOCX 同名的 PDF 到某个目录，然后
  python measure_continuations.py <pdf目录>
输出 docs/毕设论文/continuations.json：{docx文件名: {"表x-x": [拆分行号...]}}
拆分行号 = rows 中第一段结束位置（含表头行数）。
"""
import glob
import io
import json
import os
import re
import sys

import fitz
from docx import Document
from docx.oxml.ns import qn

BASE = os.path.dirname(os.path.abspath(__file__))
OUT_JSON = os.path.join(BASE, "continuations.json")


def norm(s):
    return re.sub(r"\s+", "", s)


def iter_logical_tables(doc_path):
    """按文档顺序产出 (key, caption, 全部行文本列表)，跨页已拆分的表合并为一逻辑表。"""
    doc = Document(doc_path)
    body = doc.element.body
    # 遍历块级元素，段落在前、表格紧随其后
    pending_caption = None
    pending_cont = False
    logical = []  # (key, caption, row_texts list, part_offset list)
    for child in body.iterchildren():
        if child.tag == qn("w:p"):
            texts = child.xpath(".//w:t")
            txt = "".join(t.text or "" for t in texts).strip()
            m = re.match(r"^表\s*(\d+[-.]\d+)", txt)
            # 续表段落形如 "\t表4-7 订单表\t续表4-7"，须先于表题识别
            if re.search(r"续表\s*\d+[-.]\d+", txt):
                pending_cont = True
                pending_caption = None
            elif m:
                pending_caption = txt
                pending_cont = False
            elif txt.startswith("续表") and re.search(r"\d+[-.]\d+", txt):
                pending_cont = True
        elif child.tag == qn("w:tbl"):
            rows = []
            for tr in child.xpath("./w:tr"):
                cells = []
                for tc in tr.xpath("./w:tc"):
                    cells.append("".join(t.text or "" for t in tc.xpath(".//w:t")))
                rows.append(norm("".join(cells)))
            if pending_cont and logical:
                logical[-1][2].extend(rows[1:])  # 去掉重复表头
            else:
                m = re.match(r"^表\s*(\d+[-.]\d+)", pending_caption or "")
                key = m.group(1) if m else None
                logical.append([key, pending_caption, list(rows)])
            pending_caption = None
            pending_cont = False
    return [l for l in logical if l[0]]


def measure(doc_path, pdf_path):
    d = fitz.open(pdf_path)
    # 不用 sort=True：会把换行单元格的行序打乱，导致整行文本不连续
    pages = [norm(d[i].get_text()) for i in range(d.page_count)]
    npages = len(pages)

    def find_page(needle, start):
        for pg in range(start, npages):
            if needle and needle in pages[pg]:
                return pg
        return None

    splits = {}
    tables = iter_logical_tables(doc_path)
    prev_cap_page = 0
    for key, caption, rows in tables:
        cap = norm(caption)
        pg = find_page(cap, prev_cap_page)
        if pg is None:
            continue
        prev_cap_page = pg
        cur = pg
        for ri in range(1, len(rows)):
            found = find_page(rows[ri], cur)
            if found is None:
                found = cur
            if found > cur:
                # 每次页码跳变都是一个续表拆分点（表可能跨 3 页以上）
                splits.setdefault(key, []).append(ri)
            cur = found
        # 大表可能跨多页，游标推进到最后一行所在页，否则后续表题会搜不到
        prev_cap_page = cur
    # 相邻 2 行内的拆分点合并保留较早者，避免产生 1-2 行的孤儿续段
    for key in list(splits):
        merged = []
        for b in splits[key]:
            if merged and b - merged[-1] <= 2:
                continue
            merged.append(b)
        splits[key] = merged
    return splits


def main():
    pdf_dir = sys.argv[1]
    result = {}
    for p in sorted(glob.glob(os.path.join(BASE, "*.docx"))):
        name = os.path.basename(p)
        pdf = os.path.join(pdf_dir, name.replace(".docx", ".pdf"))
        if not os.path.exists(pdf):
            continue
        sp = measure(p, pdf)
        if sp:
            result[name] = sp
            print(name.encode("unicode_escape").decode()[:50], sp)
    with io.open(OUT_JSON, "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=1)
    print("written", OUT_JSON)


if __name__ == "__main__":
    main()
