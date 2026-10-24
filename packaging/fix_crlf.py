# -*- coding: utf-8 -*-
"""把所有 .bat / .cmd 脚本与 config.txt 统一转为 CRLF 换行（cmd.exe 硬性要求）。

背景：LF 换行的批处理文件在 cmd 下会出现 for/if 块被错误拆行、
出现 "'xxx' 不是内部或外部命令" 等解析错误。UTF-8 BOM 也可能导致首行解析异常，
因此统一转为「UTF-8 无 BOM + CRLF」。
"""
import os
import sys

ROOT = r'D:\biyesheji\fresh-ecommerce'
DEPLOY = r'D:\fresh-demo'
TARGET_EXT = ('.bat', '.cmd')
EXTRA_FILES = ('config.txt',)


def fix(path):
    """把单个文件转为 UTF-8 无 BOM + CRLF，返回是否发生修改。"""
    with open(path, 'rb') as f:
        raw = f.read()
    # 去掉 BOM
    if raw.startswith(b'\xef\xbb\xbf'):
        raw = raw[3:]
    try:
        text = raw.decode('utf-8')
    except UnicodeDecodeError:
        text = raw.decode('gbk', errors='replace')
    # 统一换行为 CRLF
    normalized = text.replace('\r\n', '\n').replace('\r', '\n').replace('\n', '\r\n')
    changed = normalized.encode('utf-8') != raw
    if changed:
        with open(path, 'wb') as f:
            f.write(normalized.encode('utf-8'))
    return changed


def main():
    targets = []
    # 项目内所有 bat/cmd
    for dirpath, dirnames, filenames in os.walk(ROOT):
        # 跳过依赖目录与构建产物
        dirnames[:] = [d for d in dirnames
                       if d not in ('node_modules', 'target', '.git', 'dist', 'dist_green',
                                    'dist_green2', 'dist_green3')]
        for fn in filenames:
            if fn.lower().endswith(TARGET_EXT):
                targets.append(os.path.join(dirpath, fn))
    # 部署目录
    if os.path.isdir(DEPLOY):
        for fn in os.listdir(DEPLOY):
            p = os.path.join(DEPLOY, fn)
            if os.path.isfile(p) and (fn.lower().endswith(TARGET_EXT) or fn in EXTRA_FILES):
                targets.append(p)
    # 项目内 config.txt
    for dirpath, dirnames, filenames in os.walk(ROOT):
        dirnames[:] = [d for d in dirnames
                       if d not in ('node_modules', 'target', '.git')]
        for fn in filenames:
            if fn == 'config.txt':
                targets.append(os.path.join(dirpath, fn))

    fixed, skipped = [], []
    seen = set()
    for t in targets:
        if t in seen:
            continue
        seen.add(t)
        try:
            if fix(t):
                fixed.append(t)
            else:
                skipped.append(t)
        except Exception as e:
            print('[警告] 处理失败:', t, e)

    print('已修复为 CRLF 的文件 ({}):'.format(len(fixed)))
    for p in fixed:
        print('  ', os.path.relpath(p, ROOT) if p.startswith(ROOT) else p)
    print('\n原本已符合 CRLF 的文件:', len(skipped))


if __name__ == '__main__':
    main()