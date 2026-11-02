import os, shutil, sys

ROOT = r"D:\biyesheji\fresh-ecommerce"
DIST = os.path.join(ROOT, "frontend", "dist")
PREVIEW = os.path.join(ROOT, "web-preview")
ONLINE = os.path.join(ROOT, "web-online")

def clean_mirror(src, dst, protect_top=None, remove_orphans=False):
    """把 src 覆盖式拷进 dst；remove_orphans=True 时才删 dst 里 src 没有的文件。

    默认不删。2026-11-02 两次实测删库：Step A 的 src 是 frontend/dist（只有 index.html/assets），
    按「src 里没有就删」会把 web-preview 的 server.js/lib/routes 当孤儿删光（573 个跟踪文件），
    把保护名单只按顶层目录算还会继续删掉 assets/ 里的旧 hash chunk（又删 517 个）。
    旧 chunk 留着无害（内容寻址、无人引用），删它换来的只是风险。
    """
    protect_top = protect_top or set()
    src_files = set()
    for root, _, files in os.walk(src):
        for f in files:
            src_files.add(os.path.relpath(os.path.join(root, f), src))
    # copy
    for rel in src_files:
        s = os.path.join(src, rel); d = os.path.join(dst, rel)
        os.makedirs(os.path.dirname(d), exist_ok=True)
        shutil.copy2(s, d)
    # remove orphans（默认关闭，见函数 docstring）
    removed = 0
    if not remove_orphans:
        return 0
    for root, _, files in os.walk(dst):
        for f in files:
            full = os.path.join(root, f)
            rel = os.path.relpath(full, dst)
            top = rel.split(os.sep)[0]
            if top in protect_top:
                continue
            if rel not in src_files:
                try:
                    os.remove(full); removed += 1
                except OSError as e:
                    print("  skip-delete", full, e)
    return removed


def prune_assets(dst, src):
    """只清 dst/assets/ 里 src/assets/ 没有的文件，assets 以外一个字节都不碰。

    为什么限定在 assets/：构建产物是内容寻址的 hash chunk，改名即改引用，
    旧 chunk 不会被任何现存文件引用（删前用引用面扫描证过：1299 个现存文本文件 0 命中），
    留着只会一路堆积（实测一次清理 517 个 / 已跟踪，web-online 再 646 个）。
    而 server.js/lib/routes/products/data 这些不在 dist 里、却必须活着的目录，
    正是上一轮「按 src 里没有就删」被删光的对象，所以删除面必须锁死在 assets/。
    """
    d_assets = os.path.join(dst, "assets")
    s_assets = os.path.join(src, "assets")
    if not (os.path.isdir(d_assets) and os.path.isdir(s_assets)):
        return 0
    keep = set(os.listdir(s_assets))
    removed = 0
    for name in sorted(os.listdir(d_assets)):
        full = os.path.join(d_assets, name)
        if name in keep or not os.path.isfile(full):
            continue
        try:
            os.remove(full)
            removed += 1
        except OSError as e:
            print("  skip-prune", full, e)
    return removed

# Step A: mirror dist -> web-preview (index.html + assets，只覆盖不删)
print("== A: dist -> web-preview (index.html + assets, copy-only) ==")
ra = clean_mirror(DIST, PREVIEW)
print("  removed orphans in web-preview:", ra)
print("  web-preview 关键文件仍在:",
      os.path.exists(os.path.join(PREVIEW, "server.js")),
      os.path.isdir(os.path.join(PREVIEW, "lib")),
      os.path.isdir(os.path.join(PREVIEW, "routes")))
pa = prune_assets(PREVIEW, DIST)
print("  pruned stale chunks in web-preview/assets:", pa)
print("  web-preview assets count:", len(os.listdir(os.path.join(PREVIEW,'assets'))))

# Step B: mirror web-preview -> web-online, protect runtime.env + data/uploads/products/products_backup_*
print("== B: web-preview -> web-online ==")
PROTECT = {"runtime.env","data","uploads","products"}
# also protect any products_backup_* dirs
for name in os.listdir(ONLINE):
    if name.startswith("products_backup_"):
        PROTECT.add(name)
rb = clean_mirror(PREVIEW, ONLINE, protect_top=PROTECT)  # 同样只覆盖；PROTECT 保留给未来显式开启删除时用
print("  removed orphans in web-online:", rb)
pb = prune_assets(ONLINE, PREVIEW)
print("  pruned stale chunks in web-online/assets:", pb)
print("  web-online assets count:", len(os.listdir(os.path.join(ONLINE,'assets'))))
print("  runtime.env preserved:", os.path.exists(os.path.join(ONLINE,'runtime.env')))

# Verify parity (excluding protected)
def tree_files(base, skip):
    out=set()
    for root,dirs,files in os.walk(base):
        rel_root=os.path.relpath(root,base)
        top=rel_root.split(os.sep)[0] if rel_root!='.' else ''
        if top in skip and rel_root!='.':
            dirs[:]=[d for d in dirs if not (os.path.relpath(os.path.join(root,d),base).split(os.sep)[0] in skip)]
            continue
        for f in files:
            out.add(os.path.relpath(os.path.join(root,f),base))
    return out

pset=tree_files(PREVIEW, set())
oset=tree_files(ONLINE, PROTECT)
only_p=pset-oset; only_o=oset-pset
print("== parity (code+assets, runtime.env/data excluded) ==")
print("  only in preview:", len(only_p), list(only_p)[:5])
print("  only in online (excl protected):", len(only_o), list(only_o)[:5])
print("DONE")
