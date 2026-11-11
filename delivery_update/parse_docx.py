import zipfile, re, os, sys
import xml.etree.ElementTree as ET
from PIL import Image
import io

NS = {'w':'http://schemas.openxmlformats.org/wordprocessingml/2006/main',
      'a':'http://schemas.openxmlformats.org/drawingml/2006/main',
      'r':'http://schemas.openxmlformats.org/officeDocument/2006/relationships'}

def parse_docx(path):
    z = zipfile.ZipFile(path)
    rels = z.read('word/_rels/document.xml.rels').decode('utf-8')
    rel_root = ET.fromstring(rels)
    rid2target = {}
    for rel in rel_root:
        rid = rel.get('Id'); t = rel.get('Target')
        if t: rid2target[rid] = t
    doc_xml = z.read('word/document.xml').decode('utf-8')
    root = ET.fromstring(doc_xml)
    body = root.find('w:body', NS)
    # iterate paragraphs and drawings in order
    order = []  # list of ('img', media_target) or ('text', text)
    # We'll walk all elements; simpler: use regex on raw to preserve order of <w:drawing> and <w:p> text
    # Split by paragraph boundaries
    paras = re.split(r'(<w:p[ >])', doc_xml)
    figures = []
    pending_img = None
    last_caption = None
    # We'll scan tokens: either a <w:p ...>...</w:p> block (until </w:p>)
    # Use regex to extract each paragraph block
    for m in re.finditer(r'<w:p\b.*?</w:p>', doc_xml, re.S):
        block = m.group(0)
        # image embed in this paragraph?
        emb = re.search(r'r:embed="(rId\d+)"', block)
        # caption text?
        texts = re.findall(r'<w:t[^>]*>(.*?)</w:t>', block, re.S)
        text = ''.join(texts)
        cap = re.search(r'图\s*([0-9]+(?:\.[0-9]+)?)\s*([^\n<]{0,60})', text)
        if emb:
            media = rid2target.get(emb.group(1), '?')
            # get dims
            dim = None
            if media and media.startswith('media/'):
                try:
                    data = z.read('word/'+media)
                    im = Image.open(io.BytesIO(data))
                    dim = im.size
                except Exception as e:
                    dim = None
            figures.append({'rid':emb.group(1),'media':media,'caption':last_caption,'dims':dim})
            last_caption = None
        if cap:
            num = cap.group(1); desc = cap.group(2).strip()
            last_caption = f"图{num} {desc}"
    return figures

if __name__ == '__main__':
    for path in sys.argv[1:]:
        print("="*80)
        print(os.path.basename(path))
        figs = parse_docx(path)
        for f in figs:
            print(f"  {f['media']:20s} dims={f['dims']} caption_after={f['caption']}")
