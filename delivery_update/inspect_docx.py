import os, re, zipfile, glob

base = r"D:/biyesheji/fresh-ecommerce/delivery_update/pkg/鲜达生鲜-交付-20261109/文档"
docs = sorted(glob.glob(os.path.join(base, "*.docx")))

for d in docs:
    name = os.path.basename(d)
    with zipfile.ZipFile(d) as z:
        names = z.namelist()
        media = [n for n in names if n.startswith("word/media/")]
        # count image refs in document.xml
        doc_xml = z.read("word/document.xml").decode("utf-8", "ignore")
        embeds = re.findall(r'embed="(rId\d+)"', doc_xml)
        # find captions: text containing 图 with number
        caps = re.findall(r'(图[\s]?\d+[^\n<]{0,40})', doc_xml)
        # also <w:t> with 图
        wt = re.findall(r'<w:t[^>]*>(图[一二三四五六七八九十\d][^<]{0,50})</w:t>', doc_xml)
    print("="*70)
    print(name)
    print("  media images:", len(media), "| embed refs:", len(embeds))
    for m in media:
        print("    ", m, z.getinfo(m).file_size)
    print("  sample captions (图X):")
    seen=set()
    for c in caps[:40]:
        if c not in seen:
            seen.add(c); print("    ", c.strip())
