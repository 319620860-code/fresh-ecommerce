# -*- coding: utf-8 -*-
"""按 2026 版论文规范构建毕业论文 DOCX。"""
import io
import os
import sys

import docx_common as dc

BASE = os.path.dirname(os.path.abspath(__file__))
MD = os.environ.get("THESIS_MD", os.path.join(BASE, "论文正文.md"))
OUT = os.environ.get(
    "THESIS_DOCX",
    os.path.join(BASE, "基于Web的生鲜电商平台设计与实现-毕业论文-精简版-去附录.docx"),
)
# 封面类型标注，如“（初稿）”；留空则为正式稿
DOC_TYPE = os.environ.get("THESIS_DOC_TYPE") or None
TITLE = "基于SpringBoot+Vue的智能生鲜电商平台设计与实现"
EN_TITLE = "Design and Implementation of an Intelligent Fresh E-Commerce Platform Based on SpringBoot and Vue"


def find_line(lines, pred, start=0):
    for i in range(start, len(lines)):
        if pred(lines[i].strip()):
            return i
    raise ValueError("marker not found")


def clean_paragraphs(lines):
    out = []
    for raw in lines:
        s = raw.strip()
        if not s or s == "---" or s == "[[PAGEBREAK]]":
            continue
        if s.startswith("#"):
            continue
        out.append(s)
    return out


def build():
    cont_path = os.path.join(BASE, "continuations.json")
    dc.CONT_SPLITS = {}
    if os.path.exists(cont_path):
        with io.open(cont_path, encoding="utf-8") as f:
            import json
            dc.CONT_SPLITS = json.load(f).get(os.path.basename(OUT), {})
    text = io.open(MD, encoding="utf-8").read()
    lines = text.split("\n")
    i_st1 = find_line(lines, lambda s: s.startswith("## 成都信息工程大学学士学位论文原创性声明"))
    i_st2 = find_line(lines, lambda s: s.startswith("## 成都信息工程大学学士学位论文版权使用授权书"))
    i_abs = find_line(lines, lambda s: s.startswith("## 摘 要"))
    i_en = find_line(lines, lambda s: s.startswith("## ABSTRACT"))
    i_body = find_line(lines, lambda s: s.startswith("# 第一章"))
    if not (i_st1 < i_st2 < i_abs < i_en < i_body):
        raise ValueError("front matter order is wrong")

    st1 = clean_paragraphs(lines[i_st1 + 1:i_st2])
    st2 = clean_paragraphs(lines[i_st2 + 1:i_abs])
    abs_lines = clean_paragraphs(lines[i_abs + 1:i_en])
    en_lines = clean_paragraphs(lines[i_en + 1:i_body])

    abs_paras, abs_kw = [], ""
    for s in abs_lines:
        if s.startswith("**关键词：**"):
            abs_kw = s[len("**关键词：**"):].strip()
        else:
            abs_paras.append(s)

    en_paras, en_kw = [], ""
    for s in en_lines:
        low = s.lower()
        if low.startswith("key words:") or s.startswith("**Key words:**"):
            en_kw = s.split(":", 1)[1].strip()
        else:
            en_paras.append(s)

    doc = dc.new_document()
    dc.add_cover(doc, TITLE, DOC_TYPE, EN_TITLE)

    dc.start_front_section(doc)

    dc.add_front_title(doc, "成都信息工程大学")
    dc.add_front_title(doc, "学士学位论文原创性声明")
    for s in st1:
        dc.add_body(doc, s)
    doc.add_page_break()

    dc.add_front_title(doc, "成都信息工程大学")
    dc.add_front_title(doc, "学士学位论文版权使用授权书")
    for s in st2:
        dc.add_body(doc, s)
    doc.add_page_break()

    dc.add_front_title(doc, "摘 要")
    for s in abs_paras:
        dc.add_body(doc, s)
    if abs_kw:
        dc.add_body(doc, "**关键词：**" + abs_kw, indent=False)
    doc.add_page_break()

    dc.add_front_title(doc, "ABSTRACT", font=dc.TNR, size=16)
    for s in en_paras:
        dc.add_body(doc, s, font=dc.TNR)
    if en_kw:
        dc.add_body(doc, "**Key words:** " + en_kw, indent=False, font=dc.TNR)
    doc.add_page_break()

    dc.add_toc(doc)
    dc.start_body_section(doc)
    dc.add_markdown_body(doc, lines[i_body:])

    doc.save(OUT)
    pages = dc.update_fields_with_word(OUT)
    size = os.path.getsize(OUT)
    report = "THESIS %s\npages=%s\nbytes=%d\n" % (os.path.basename(OUT), pages, size)
    io.open(os.path.join(BASE, "_thesis_build_report.txt"), "w", encoding="utf-8").write(report)
    print(report, end="")
    return pages


if __name__ == "__main__":
    build()
