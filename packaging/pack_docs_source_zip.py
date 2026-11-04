# -*- coding: utf-8 -*-
"""打包毕设交付包：文档/（九份 docx）+ 绿色包/（最新便携演示版）。

绿色包目录取自 packaging/build_green_package.py 的解包产物，随源码同步重打。
包内文件一律按原样写入、不改动任何内容，交付后双击 demo.bat 的行为与本机绿色包完全一致；
config.txt 保留本机已配置的凭证（含支付、短信、邮件、大模型密钥），属用户明确要求的交付形态，
外发范围由使用者自行控制。
"""
import os
import re
import zipfile

REPO = r'D:\biyesheji\fresh-ecommerce'
DOC_DIR = os.path.join(REPO, 'docs', '毕设论文')
GREEN_DIR = os.path.join(REPO, 'packaging', 'dist', '鲜达生鲜-演示版V3.0')
OUT = r'C:\Users\asus\Desktop\鲜达生鲜-毕设文档与绿色包-20261104-v2.zip'

# jar 本身已是 zip，再 deflate 只省 10%，却要求解压端为单个 110MB 条目准备 inflate 缓冲，
# 系统自带「全部解压缩」与部分在线解压会因此报内存不足——这类条目直接 STORE。
STORED_EXT = {'.jar', '.zip', '.png', '.jpg', '.jpeg', '.gif', '.ico', '.crt', '.pdf'}


def is_stored(name):
    return os.path.splitext(name)[1].lower() in STORED_EXT


# 这些文件名一旦出现在包里说明误带了不该带的东西，直接失败
FORBIDDEN_NAMES = re.compile(r'(\.pem|id_rsa|application-local\.yml|\.jwt-secret)$', re.I)


def collect_docs():
    docs = sorted(f for f in os.listdir(DOC_DIR) if f.endswith('.docx') and not f.startswith('~$'))
    assert len(docs) == 9, '期望九份文档，实际 %d 份: %s' % (len(docs), docs)
    return docs


def collect_green():
    items = []
    for root, dirs, files in os.walk(GREEN_DIR):
        dirs[:] = sorted(d for d in dirs if d not in {'__pycache__', 'logs'})
        for fn in sorted(files):
            full = os.path.join(root, fn)
            rel = os.path.relpath(full, GREEN_DIR).replace('\\', '/')
            items.append((rel, full))
    return items


def pack():
    docs = collect_docs()
    green = collect_green()
    target = OUT
    for attempt in range(1, 6):
        try:
            zf = zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED)
            break
        except PermissionError:
            if attempt == 5:
                raise
            target = '%s-r%d.zip' % (os.path.splitext(OUT)[0], attempt + 1)

    with zf:
        for fn in docs:
            zf.write(os.path.join(DOC_DIR, fn), '文档/' + fn,
                     compress_type=zipfile.ZIP_STORED if is_stored(fn) else zipfile.ZIP_DEFLATED)
        for rel, full in green:
            assert not FORBIDDEN_NAMES.search(rel), '包内出现不该出现的文件: ' + rel
            zf.write(full, '绿色包/鲜达生鲜-演示版V3.0/' + rel,
                     compress_type=zipfile.ZIP_STORED if is_stored(rel) else zipfile.ZIP_DEFLATED)

    # 回读自检：包内每个文件与本机绿色包逐字节一致
    with zipfile.ZipFile(target) as z:
        bad = z.testzip()
        diff = []
        for rel, full in green:
            arc = '绿色包/鲜达生鲜-演示版V3.0/' + rel
            if z.read(arc) != open(full, 'rb').read():
                diff.append(rel)
    print('wrote:', target)
    print('files: %d (文档 %d + 绿色包 %d)  size MB: %.1f'
          % (len(docs) + len(green), len(docs), len(green), os.path.getsize(target) / 1048576))
    print('与本机绿色包逐字节不一致的文件:', diff if diff else '无')
    print('testzip:', bad)


if __name__ == '__main__':
    pack()
