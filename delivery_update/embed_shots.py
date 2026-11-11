import zipfile, os, io
from PIL import Image

SHOTS = r"D:/biyesheji/fresh-ecommerce/delivery_update/shots"

THESIS_MAP = {
    "word/media/image4.jpeg": "user_home.jpg",
    "word/media/image5.jpeg": "user_products.jpg",
    "word/media/image6.jpeg": "user_product_detail.jpg",
    "word/media/image7.jpeg": "user_cart.jpg",
    "word/media/image8.jpeg": "user_checkout.jpg",
    "word/media/image9.jpeg": "user_checkout.jpg",
    "word/media/image10.jpeg": "user_orders.jpg",
    "word/media/image12.jpeg": "merchant_dashboard.jpg",
    "word/media/image13.jpeg": "merchant_sales_forecast.jpg",
    "word/media/image15.jpeg": "admin_dashboard.jpg",
}
SRS_MAP = {
    "word/media/image6.jpeg": "user_home.jpg",
    "word/media/image7.jpeg": "user_products.jpg",
    "word/media/image8.jpeg": "user_cart.jpg",
    "word/media/image9.jpeg": "merchant_dashboard.jpg",
    "word/media/image10.jpeg": "admin_dashboard.jpg",
}

def replace_media(docx_path, mapping):
    with zipfile.ZipFile(docx_path, 'r') as z:
        names = set(z.namelist())
        repl = {}
        for media, shot in mapping.items():
            if media not in names: continue
            shot_path = os.path.join(SHOTS, shot)
            if not os.path.exists(shot_path): continue
            orig = Image.open(io.BytesIO(z.read(media))); ow, oh = orig.size
            img = Image.open(shot_path).convert("RGB").resize((ow, oh), Image.LANCZOS)
            buf = io.BytesIO(); img.save(buf, format="JPEG", quality=92)
            repl[media] = (buf.getvalue(), ow, oh)
        if not repl:
            return []
        tmp = docx_path + ".tmp"
        with zipfile.ZipFile(tmp, 'w', zipfile.ZIP_DEFLATED) as out:
            for item in z.infolist():
                if item.filename in repl:
                    out.writestr(item, repl[item.filename][0])
                else:
                    out.writestr(item, z.read(item.filename))
    os.replace(tmp, docx_path)
    return [(m,)+v for m,v in repl.items()]

if __name__ == '__main__':
    base = r"D:/biyesheji/fresh-ecommerce/delivery_update/pkg/鲜达生鲜-交付-20261109"
    pairs = [
        (os.path.join(base, "文档/基于Web的生鲜电商平台设计与实现-毕业论文.docx"), THESIS_MAP),
        (os.path.join(base, "文档/基于SpringBoot+Vue的智能生鲜电商平台-需求规格说明书.docx"), SRS_MAP),
        (os.path.join(base, "鲜达生鲜-演示版V3.3_20261109_022823/鲜达生鲜-演示版V3.3/文档/基于Web的生鲜电商平台设计与实现-毕业论文.docx"), THESIS_MAP),
        (os.path.join(base, "鲜达生鲜-演示版V3.3_20261109_022823/鲜达生鲜-演示版V3.3/文档/基于SpringBoot+Vue的智能生鲜电商平台-需求规格说明书.docx"), SRS_MAP),
    ]
    for t, m in pairs:
        if not os.path.exists(t):
            print("MISSING", t); continue
        ch = replace_media(t, m)
        print("==", os.path.basename(t), "replaced", len(ch))
        for c in ch: print("   ", c[0], "->", c[1], c[2])
