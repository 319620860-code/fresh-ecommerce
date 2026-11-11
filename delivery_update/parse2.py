import zipfile, re, os, sys
import io
from PIL import Image

def parse(path):
    z = zipfile.ZipFile(path)
    rels = z.read('word/_rels/document.xml.rels').decode('utf-8')
    rid2target = dict(re.findall(r'Id="(rId\d+)"[^>]*Target="([^"]+)"', rels))
    doc = z.read('word/document.xml').decode('utf-8')
    # tokenize: paragraphs
    out = []
    last_cap = None
    for blk in re.finditer(r'<w:p\b.*?</w:p>', doc, re.S):
        b = blk.group(0)
        emb = re.search(r'r:embed="(rId\d+)"', b)
        texts = re.findall(r'<w:t[^>]*>(.*?)</w:t>', b, re.S)
        text = ''.join(texts)
        cap = re.search(r'图\s*([0-9]+(?:\.[0-9]+)?)\s*([^\n<（(]{0,50})', text)
        if cap:
            last_cap = f"图{cap.group(1)} {cap.group(2).strip()}"
        if emb:
            tgt = rid2target.get(emb.group(1), '?')
            dim = None
            if tgt.startswith('media/'):
                try:
                    im = Image.open(io.BytesIO(z.read('word/'+tgt))); dim = im.size
                except Exception: dim=None
            out.append({'media':tgt,'dims':dim,'cap_before':last_cap})
            last_cap = None
    return out

if __name__ == '__main__':
    for p in sys.argv[1:]:
        print("="*80); print(os.path.basename(p))
        for i,f in enumerate(parse(p)):
            print(f"  [{i}] {f['media']:18s} {f['dims']}  <- {f['cap_before']}")
