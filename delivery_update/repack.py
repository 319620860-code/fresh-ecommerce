# -*- coding: utf-8 -*-
"""将 pkg/鲜达生鲜-交付-20261109/ 内容重新打包为交付 zip（UTF-8 文件名，deflate）。"""
import os, sys, zipfile, time

BASE = r"D:/biyesheji/fresh-ecommerce/delivery_update"
SRC = os.path.join(BASE, "pkg", "鲜达生鲜-交付-20261109")
OUT = r"C:/Users/asus/Desktop/鲜达生鲜-交付-20261109-updated.zip"

def main():
    if not os.path.isdir(SRC):
        print("SRC missing:", SRC); sys.exit(1)
    entries = sorted(os.listdir(SRC))
    print("zip root entries:", entries)

    files = []
    for root, dirs, names in os.walk(SRC):
        for n in names:
            p = os.path.join(root, n)
            files.append(p)
    total = sum(os.path.getsize(p) for p in files)
    print("files:", len(files), "total bytes:", total)

    t0 = time.time()
    with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for p in files:
            arc = os.path.relpath(p, SRC).replace("\\", "/")
            z.write(p, arc)
    dt = time.time() - t0
    print("packed in %.1fs ->" % dt, OUT, "size:", os.path.getsize(OUT))

    # 校验
    with zipfile.ZipFile(OUT) as z:
        bad = z.testzip()
        assert bad is None, "testzip failed: %s" % bad
        infos = z.infolist()
        n_files = sum(1 for i in infos if not i.is_dir())
        ztotal = sum(i.file_size for i in infos)
        print("verify: entries=%d files=%d uncompressed=%d" % (len(infos), n_files, ztotal))
        assert n_files == len(files), "file count mismatch"
        assert ztotal == total, "byte size mismatch"
        # 抽查关键产物
        names = set(i.filename for i in infos)
        for probe in [
            "文档",
            "鲜达生鲜-演示版V3.3_20261109_022823/鲜达生鲜-演示版V3.3/app/fresh-ecommerce.jar",
            "鲜达生鲜-演示版V3.3_20261109_022823/鲜达生鲜-演示版V3.3/sql/migration_address_unlocatable_20261109.sql",
            "鲜达生鲜-演示版V3.3_20261109_022823/鲜达生鲜-演示版V3.3/config.txt",
        ]:
            hit = [n for n in names if n == probe or n.endswith("/" + probe.split("/")[-1]) and probe.split("/")[-1] in n]
            print("probe:", probe, "->", "OK" if any(n == probe for n in names) else [n for n in names if probe.split("/")[-1] in n][:3])
    print("ALL OK")

if __name__ == "__main__":
    main()
