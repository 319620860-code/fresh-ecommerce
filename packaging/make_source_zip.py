# -*- coding: utf-8 -*-
"""打一个干净的源码 zip（排除 node_modules/target/dist/.git 等构建产物），供上传资料库协作。"""
import os
import zipfile

ROOT = r'D:\biyesheji\fresh-ecommerce'
OUT = r'D:\biyesheji\fresh-ecommerce-源码.zip'

EXCLUDE_DIRS = {
    'node_modules', 'target', '.git', 'logs', 'uploads', '.workbuddy',
    'dist', 'dist_green', 'dist_green2', 'dist_green3',
    '.tmp_e2e_state',  # 内含 .jwt-secret 等本地测试密钥，绝不进交付包
}
EXCLUDE_EXT = {'.log', '.genie'}
EXCLUDE_FILES = {'.DS_Store', 'Thumbs.db'}
# packaging/dist 里是绿色包 zip（32MB，可重新生成），排除
EXCLUDE_REL_PREFIX = ('packaging/dist/', 'packaging\\dist\\')

count = 0
with zipfile.ZipFile(OUT, 'w', zipfile.ZIP_DEFLATED) as zf:
    for root, dirs, files in os.walk(ROOT):
        rel_root = os.path.relpath(root, os.path.dirname(ROOT))
        # 原地排除目录
        dirs[:] = [d for d in dirs if d not in EXCLUDE_DIRS]
        for fn in files:
            if os.path.splitext(fn)[1].lower() in EXCLUDE_EXT or fn in EXCLUDE_FILES:
                continue
            full = os.path.join(root, fn)
            rel = os.path.relpath(full, os.path.dirname(ROOT)).replace('\\', '/')
            if any(rel.startswith(p) for p in EXCLUDE_REL_PREFIX):
                continue
            zf.write(full, rel)
            count += 1

size = os.path.getsize(OUT) / 1024 / 1024
print(f'打包完成: {OUT}')
print(f'文件数: {count}, 大小: {size:.1f} MB')
