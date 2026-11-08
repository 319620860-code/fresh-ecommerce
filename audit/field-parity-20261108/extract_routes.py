#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""提取 Java 控制器与 web-online 的 method+path 路由清单并求交集。"""
import json
import re
from pathlib import Path

ROOT = Path(r"D:\biyesheji\fresh-ecommerce")
CTRL = ROOT / "backend/src/main/java/com/fresh/controller"
NODE = ROOT / "web-online/routes"
OUT = Path(__file__).parent / "routes.json"

CLASS_RE = re.compile(r'@RequestMapping\(\s*(?:value\s*=\s*)?["\']([^"\']+)["\']')
METHOD_RE = re.compile(
    r'@(Get|Post|Put|Delete|Patch)Mapping(?:\(\s*(?:value\s*=\s*|path\s*=\s*)?["\']([^"\']*)["\'])?'
)
NODE_RE = re.compile(r"app\.(get|post|put|delete|patch)\(\s*['\"]([^'\"]+)['\"]")


def norm(p: str) -> str:
    p = re.sub(r"\{[^}]*\}", ":x", p)
    p = re.sub(r":[A-Za-z_][A-Za-z0-9_]*", ":x", p)
    p = "/" + p.strip("/")
    p = re.sub(r"/+", "/", p)
    p = re.sub(r"/api/api/", "/api/", p)
    return p.rstrip("/") or "/"


def java_routes():
    out = {}
    for f in sorted(CTRL.glob("*.java")):
        src = f.read_text(encoding="utf-8", errors="replace")
        m = CLASS_RE.search(src)
        base = m.group(1).strip() if m else ""
        if base and not base.startswith("/api"):
            base = "/api" + base
        if base == "/api":
            base = ""
        for mm in METHOD_RE.finditer(src):
            verb = mm.group(1).lower()
            sub = (mm.group(2) or "").strip()
            if sub and not sub.startswith("/"):
                sub = "/" + sub
            path = norm(base + sub)
            out.setdefault((verb, path), []).append(f.name)
    return out


def node_routes():
    out = {}
    for f in sorted(NODE.glob("*.js")):
        src = f.read_text(encoding="utf-8", errors="replace")
        for mm in NODE_RE.finditer(src):
            verb = mm.group(1)
            out.setdefault((verb, norm(mm.group(2))), []).append(f.name)
    return out


def main():
    ja = java_routes()
    nd = node_routes()
    shared = sorted(set(ja) & set(nd))
    only_ja = sorted(set(ja) - set(nd))
    only_nd = sorted(set(nd) - set(ja))
    data = {
        "counts": {
            "java": len(ja), "node": len(nd), "shared": len(shared),
            "only_java": len(only_ja), "only_node": len(only_nd),
        },
        "shared": [{"method": v.upper(), "path": p, "java": ja[(v, p)], "node": nd[(v, p)]} for v, p in shared],
        "only_java": [{"method": v.upper(), "path": p, "java": ja[(v, p)]} for v, p in only_ja],
        "only_node": [{"method": v.upper(), "path": p, "node": nd[(v, p)]} for v, p in only_nd],
    }
    OUT.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(data["counts"], ensure_ascii=False))
    print("only_java:")
    for x in data["only_java"]:
        print(" ", x["method"], x["path"], x["java"])
    print("only_node:")
    for x in data["only_node"]:
        print(" ", x["method"], x["path"], x["node"])


if __name__ == "__main__":
    main()
