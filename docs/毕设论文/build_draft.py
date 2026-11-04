# -*- coding: utf-8 -*-
"""组装毕业论文初稿：封面与前置声明、摘要、参考文献、致谢复用定稿，正文用精简稿。

初稿不含附录，正文规模控制在 1 万余字；改完 论文正文.md 或 论文初稿_body.md 后重跑本脚本，
再用 THESIS_MD 指向产物构建 docx，可避免初稿的前置件与定稿走样。
"""
import io
import os
import re

BASE = os.path.dirname(os.path.abspath(__file__))
FINAL = os.path.join(BASE, "论文正文.md")
BODY = os.path.join(BASE, "论文初稿_body.md")
OUT = os.path.join(BASE, "论文初稿.md")

MARKS = [("声明", "## 成都信息工程大学学士学位论文原创性声明"),
         ("摘要", "## 摘 要"),
         ("ABSTRACT", "## ABSTRACT"),
         ("第一章", "# 第一章"),
         ("参考文献", "# 参考文献"),
         ("致谢", "# 致")]


def positions(lines):
    pos = {}
    for key, pref in MARKS:
        pos[key] = next(i for i, l in enumerate(lines) if l.startswith(pref))
    return pos


def main():
    lines = io.open(FINAL, encoding="utf-8").read().split("\n")
    p = positions(lines)
    seg = {
        "head": "\n".join(lines[:p["声明"]]).strip("\n"),
        "front": "\n".join(lines[p["声明"]:p["摘要"]]).strip("\n"),
        "abs_cn": "\n".join(lines[p["摘要"]:p["ABSTRACT"]]).strip("\n"),
        "abs_en": "\n".join(lines[p["ABSTRACT"]:p["第一章"]]).strip("\n"),
        "refs": "\n".join(lines[p["参考文献"]:p["致谢"]]).strip("\n"),
        "thx": "\n".join(lines[p["致谢"]:]).strip("\n"),
    }
    body = io.open(BODY, encoding="utf-8").read().strip("\n")
    out = "\n\n".join([seg["head"], seg["front"], seg["abs_cn"], seg["abs_en"],
                       body, seg["refs"], seg["thx"]]) + "\n"
    io.open(OUT, "w", encoding="utf-8").write(out)

    han = lambda s: len(re.findall(r"[一-鿿]", s))
    rl = out.split("\n")
    ri = next(i for i, l in enumerate(rl) if l.startswith("# 参考文献"))
    order = []
    for l in rl[:ri]:
        for m in re.finditer(r"\[(\d+)\]", l):
            n = int(m.group(1))
            if n not in order:
                order.append(n)
    nums = [int(m.group(1)) for l in rl[ri:] for m in re.finditer(r"^\[(\d+)\]", l.strip())]
    ok = (nums == list(range(1, len(nums) + 1)) and order == sorted(order)
          and set(order) == set(nums))
    print("初稿汉字 %d | 文献 %d 条 | 引用首现 %s | %s"
          % (han(out), len(nums), "升序" if order == sorted(order) else "乱序",
             "引用与条目一致" if ok else "引用与条目不一致"))
    if not ok:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
