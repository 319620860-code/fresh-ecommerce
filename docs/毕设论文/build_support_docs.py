# -*- coding: utf-8 -*-
"""构建六份支撑文档 DOCX：文献综述、可行性分析报告、需求规格说明书、
概要设计说明书、数据库设计说明书、软件系统测试报告。"""
import io
import json
import os
import sys

import docx_common as dc

BASE = os.path.dirname(os.path.abspath(__file__))
SUPPORT = os.path.join(BASE, "support")

TITLE = "基于SpringBoot+Vue的智能生鲜电商平台设计与实现"

DOCS = [
    ("01_文献综述.md", "文献综述", "基于SpringBoot+Vue的智能生鲜电商平台-文献综述.docx"),
    ("02_可行性分析报告.md", "可行性分析报告", "基于SpringBoot+Vue的智能生鲜电商平台-可行性分析报告.docx"),
    ("03_需求规格说明书.md", "需求规格说明书", "基于SpringBoot+Vue的智能生鲜电商平台-需求规格说明书.docx"),
    ("04_概要设计说明书.md", "概要设计说明书", "基于SpringBoot+Vue的智能生鲜电商平台-概要设计说明书.docx"),
    ("05_数据库设计说明书.md", "数据库设计说明书", "基于SpringBoot+Vue的智能生鲜电商平台-数据库设计说明书.docx"),
    ("06_软件系统测试报告.md", "软件系统测试报告", "基于SpringBoot+Vue的智能生鲜电商平台-软件系统测试报告.docx"),
    ("07_开题报告.md", "开题报告", "基于SpringBoot+Vue的智能生鲜电商平台-开题报告.docx"),
]


def main():
    only = sys.argv[1] if len(sys.argv) > 1 else None
    cont_path = os.path.join(BASE, "continuations.json")
    cont = {}
    if os.path.exists(cont_path):
        with io.open(cont_path, encoding="utf-8") as f:
            cont = json.load(f)
    report = []
    for src, doc_type, out_name in DOCS:
        if only and only not in src:
            continue
        dc.CONT_SPLITS = cont.get(out_name, {})
        src_path = os.path.join(SUPPORT, src)
        out_path = os.path.join(BASE, out_name)
        dc.build_markdown(src_path, out_path, TITLE, doc_type=doc_type)
        pages = dc.update_fields_with_word(out_path)
        size = os.path.getsize(out_path)
        report.append("%s\t%s pages\t%d bytes" % (out_name, pages, size))
        print("BUILT", out_name.encode("ascii", "replace").decode(), pages, size)
    with io.open(os.path.join(SUPPORT, "_build_report.txt"), "w", encoding="utf-8") as f:
        f.write("\n".join(report))


if __name__ == "__main__":
    main()
