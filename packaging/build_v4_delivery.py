# -*- coding: utf-8 -*-
"""打包 V4.0 交付物：全过程文档整合版 + 最新源码（剔除构建产物/依赖/证据媒体）"""
import io
import os
import sys
import time
import zipfile

SRC_ROOT = "D:/biyesheji/fresh-ecommerce"
DOC_FILE = "D:/biyesheji/fresh-ecommerce/docs/00-全过程文档-整合版.md"
ZIP_PATH = "D:/biyesheji/鲜达生鲜V4.0-全过程文档与源码.zip"
TOP = "鲜达生鲜V4.0"

# —— 目录级排除（按相对路径匹配）——
EXCLUDE_DIRS_EXACT = {
    ".git", "node_modules", "__pycache__", "target",
    "app-data", "logs", "backups", ".workbuddy", "web-online",
    "ui-audit", "screenshots", "shots_audit", "shots_heuristic",
    "dist", "dist_green", "dist_green2", "dist_green3", "uploads",
}
# 前缀排除（相对路径 startswith）
EXCLUDE_PREFIX = (
    "web-preview/products_backup_",
    "docs/test-report/runs",
    "docs/test-report/latest",
    "docs/test-report/shots",
    "docs/test-report/product-image-opt",
    "tests/gatling/results",
)
# 文件级排除
EXCLUDE_FILE_EXACT = {"_rv.json", "_rv2.json"}
EXCLUDE_FILE_EXT = (".log", ".tmp", ".class", ".jar.original")

EXCLUDE_DIR_PREFIX = ("dist",)  # 兜底：任何 dist* 目录


def is_excluded_dir(rel):
    parts = rel.replace("\\", "/").split("/")
    base = parts[-1]
    if base in EXCLUDE_DIRS_EXACT:
        return True
    if base.startswith(EXCLUDE_DIR_PREFIX):
        return True
    for pfx in EXCLUDE_PREFIX:
        if rel.startswith(pfx):
            return True
    return False


def is_excluded_file(rel):
    rel = rel.replace("\\", "/")
    base = rel.split("/")[-1]
    if base in EXCLUDE_FILE_EXACT:
        return True
    if base.endswith(EXCLUDE_FILE_EXT):
        return True
    return False


def main():
    t0 = time.time()
    files = []
    skipped_dirs = []
    for dirpath, dirnames, filenames in os.walk(SRC_ROOT):
        rel_dir = os.path.relpath(dirpath, SRC_ROOT).replace("\\", "/")
        if rel_dir == ".":
            rel_dir = ""
        # 剪枝
        keep = []
        for d in dirnames:
            child = (rel_dir + "/" + d) if rel_dir else d
            if is_excluded_dir(child):
                skipped_dirs.append(child)
            else:
                keep.append(d)
        dirnames[:] = keep
        for f in filenames:
            rel = (rel_dir + "/" + f) if rel_dir else f
            if is_excluded_file(rel):
                continue
            files.append(os.path.join(dirpath, f))

    total_raw = sum(os.path.getsize(p) for p in files)
    print("待打包源文件数: %d" % len(files))
    print("待打包源总大小: %.1f MB" % (total_raw / 1048576.0))
    print("剪掉的目录数: %d" % len(skipped_dirs))

    if os.path.exists(ZIP_PATH):
        os.remove(ZIP_PATH)
    with zipfile.ZipFile(ZIP_PATH, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        # 1) 整合文档置于包内顶层
        zf.write(DOC_FILE, TOP + "/全过程文档-整合版.md")
        # 2) 源码树
        for p in files:
            rel = os.path.relpath(p, SRC_ROOT).replace("\\", "/")
            zf.write(p, TOP + "/fresh-ecommerce/" + rel)

    zsize = os.path.getsize(ZIP_PATH)
    print("\n=== 打包完成 ===")
    print("zip 路径: %s" % ZIP_PATH)
    print("zip 大小: %.2f MB (%d 字节)" % (zsize / 1048576.0, zsize))
    print("耗时: %.1fs" % (time.time() - t0))

    # 自检：列出包内顶层条目 + 关键路径存在性 + 排除项不得出现
    with zipfile.ZipFile(ZIP_PATH) as zf:
        names = zf.namelist()
    tops = sorted(set(n.split("/")[1] for n in names if len(n.split("/")) > 1))
    print("\n包内顶层条目:")
    for t in tops:
        print("  - %s/" % t if not t.endswith(".md") else "  - %s" % t)
    must_have = [
        TOP + "/全过程文档-整合版.md",
        TOP + "/fresh-ecommerce/backend/src",
        TOP + "/fresh-ecommerce/frontend/src",
        TOP + "/fresh-ecommerce/frontend/public",
        TOP + "/fresh-ecommerce/sql/schema.sql",
        TOP + "/fresh-ecommerce/tests/run_all.py",
        TOP + "/fresh-ecommerce/packaging/rebuild.py",
        TOP + "/fresh-ecommerce/web-preview/server.js",
        TOP + "/fresh-ecommerce/docs/00-全过程文档-整合版.md",
        TOP + "/fresh-ecommerce/README.md",
    ]
    print("\n关键路径校验:")
    for m in must_have:
        hit = any(n == m or n.startswith(m + "/") for n in names)
        print("  %s %s" % ("OK " if hit else "MISS", m))
    bad_patterns = ["node_modules/", "/target/", "/.git/", "products_backup_", "dist_green",
                    "ui-audit/", "test-report/runs/", "test-report/latest/"]
    print("\n排除项校验(应全部为 0):")
    for bp in bad_patterns:
        cnt = sum(1 for n in names if bp in n)
        print("  %s : %d" % (bp, cnt))
    print("\n包内文件总数: %d" % len(names))


if __name__ == "__main__":
    sys.exit(main())
