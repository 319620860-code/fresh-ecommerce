#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""离线引擎共用的输入读取：现场导出的台账/报价文件编码不统一（UTF-8 或 Windows GBK）。

读不出正确中文，比对的每一行都是垃圾，所以这里按 UTF-8(BOM) → GBK → 替换兜底依次尝试，
而不是默默用 errors="replace" 把汉字变成 U+FFFD。
"""
from __future__ import annotations

from pathlib import Path

ENCODINGS = ("utf-8-sig", "gbk")


def read_text_auto(path: Path) -> str:
    raw = path.read_bytes()
    for enc in ENCODINGS:
        try:
            return raw.decode(enc)
        except UnicodeDecodeError:
            continue
    return raw.decode("utf-8", errors="replace")
