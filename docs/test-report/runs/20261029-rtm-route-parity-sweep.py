#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""20261029 红队 T24：Java 路由清单 vs Node 镜像路由清单（授权自检，静态横扫）

线上演示站跑的是 web-preview 镜像：Java 有、镜像无的端点 = 线上点即 404 的功能缺口，
「以销定采/损耗治理」这条主创新链一旦缺接口，演示与答辩现场直接断。
口径：只比 method + 归一化路径（{id}/:id 统一为 :x），前缀统一到 /api。
"""
import re
import pathlib

ROOT = pathlib.Path(r"D:/biyesheji/fresh-ecommerce")
CTRL = ROOT / "backend/src/main/java/com/fresh/controller"
PREVIEW = ROOT / "web-preview/routes"
ONLINE = ROOT / "web-online/routes"

CLASS_MAP = re.compile(r'@RequestMapping\(\s*"([^"]+)"')
METHOD_MAP = re.compile(r'@(Get|Post|Put|Delete|Patch)Mapping(?:\(\s*(?:value\s*=\s*)?"([^"]*)")?')
NODE_MAP = re.compile(r"app\.(get|post|put|delete|patch)\(\s*'([^']+)'")


def norm(p):
    p = re.sub(r"\{[^}]*\}", ":x", p)
    p = re.sub(r":[A-Za-z_][A-Za-z0-9_]*", ":x", p)
    return re.sub(r"/+", "/", ("/" + p.strip("/"))).rstrip("/") or "/"


def java_routes():
    out = set()
    for f in sorted(CTRL.glob("*.java")):
        src = f.read_text(encoding="utf-8", errors="replace")
        m = CLASS_MAP.search(src)
        base = m.group(1) if m else ""
        for mm in METHOD_MAP.finditer(src):
            verb, sub = mm.group(1).lower(), mm.group(2) or ""
            path = norm((base + sub)) if (base.startswith("/api") or base) else ""
            if not path.startswith("/api"):
                path = norm("/api" + base + sub)
            out.add((verb, path))
    return out


def node_routes(d):
    out = set()
    for f in sorted(d.glob("*.js")):
        src = f.read_text(encoding="utf-8", errors="replace")
        for mm in NODE_MAP.finditer(src):
            out.add((mm.group(1), norm(mm.group(2))))
    return out


def main():
    ja = java_routes()
    nd = node_routes(PREVIEW)
    ol = node_routes(ONLINE)
    only_java = sorted(ja - nd)
    only_mirror = sorted(nd - ja)
    drift = sorted(nd - ol)
    drift2 = sorted(ol - nd)
    print("Java 端点 %d 个；镜像 web-preview %d 个；线上源 web-online %d 个" % (len(ja), len(nd), len(ol)))
    print("\n== 镜像缺失（Java 有、镜像无）%d 项 ==" % len(only_java))
    for v, p in only_java:
        print("  %-6s %s" % (v.upper(), p))
    print("\n== 镜像独有（镜像有、Java 无）%d 项 ==" % len(only_mirror))
    for v, p in only_mirror:
        print("  %-6s %s" % (v.upper(), p))
    print("\n== web-preview 与 web-online 漂移 %d / %d 项 ==" % (len(drift), len(drift2)))
    for v, p in drift:
        print("  仅在 preview: %-6s %s" % (v.upper(), p))
    for v, p in drift2:
        print("  仅在线上源: %-6s %s" % (v.upper(), p))


if __name__ == "__main__":
    main()
