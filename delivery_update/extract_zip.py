import zipfile, os, sys

src = r"C:/Users/asus/Desktop/鲜达生鲜-交付-20261109.zip"
dst = r"D:/biyesheji/fresh-ecommerce/delivery_update/pkg"

def fix_name(info):
    raw = info.filename  # zipfile already gave a str (likely cp437 mojibake)
    # Try to recover GBK: re-encode cp437 then decode gbk
    for mid in ('cp437',):
        try:
            cand = raw.encode(mid).decode('gbk')
            # if it now contains CJK, accept
            if any('\u4e00' <= ch <= '\u9fff' for ch in cand):
                return cand
        except Exception:
            pass
    # fallback: try utf-8
    try:
        cand = raw.encode('cp437').decode('utf-8')
        if any('\u4e00' <= ch <= '\u9fff' for ch in cand):
            return cand
    except Exception:
        pass
    return raw

os.makedirs(dst, exist_ok=True)
with zipfile.ZipFile(src, 'r') as z:
    infos = z.infolist()
    for info in infos:
        name = fix_name(info)
        target = os.path.join(dst, name)
        if name.endswith('/'):
            os.makedirs(target, exist_ok=True)
            continue
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with z.open(info) as srcf, open(target, 'wb') as outf:
            outf.write(srcf.read())
    # Save the mapping for debugging
    with open(os.path.join(dst, '..', 'name_map.txt'), 'w', encoding='utf-8') as fm:
        for info in infos:
            fm.write(info.filename + '  ->  ' + fix_name(info) + '\n')

print("Extracted", len(infos), "entries to", dst)
