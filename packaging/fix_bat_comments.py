# -*- coding: utf-8 -*-
"""把批处理文件中的 REM 注释行转为 ASCII 安全形式。

背景：cmd.exe 在 chcp 65001 下解析批处理时，含中文（尤其全角标点、引号）的 REM 注释行
可能被错误拆分，导致出现 "'xxx' is not recognized as an internal or external command"。
稳妥做法：REM 注释一律使用 ASCII；中文仅保留在 echo 面向用户的输出中。
"""
import os
import re

ROOT = r'D:\biyesheji\fresh-ecommerce'
DEPLOY = r'D:\fresh-demo'
SKIP_DIRS = {'node_modules', 'target', '.git', 'dist', 'dist_green', 'dist_green2', 'dist_green3'}

CJK = re.compile(r'[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]')

# 常见注释含义的英文映射（按关键字匹配，未命中则用通用前缀）
MAPPING = [
    ('刷新演示数据', 'Refresh demo data'),
    ('探测后端服务', 'Probe backend service'),
    ('打开浏览器', 'Open browser'),
    ('定位 mysql 客户端', 'Locate mysql client'),
    ('数据库连接参数', 'Database connection settings'),
    ('检查数据库是否存在', 'Check database exists'),
    ('执行演示数据种子脚本', 'Run demo data seed script'),
    ('询问是否立即打开浏览器', 'Ask to open browser'),
    ('定位工具', 'Locate build tools'),
    ('前端构建', 'Build frontend'),
    ('同步到后端静态目录', 'Sync to backend static'),
    ('重新打包后端 jar', 'Repackage backend jar'),
    ('组装绿色包', 'Assemble green package'),
    ('自动同步到固定运行目录', 'Auto deploy to fixed run dir'),
    ('检查/建库', 'Check and create database'),
    ('灌演示数据', 'Load demo data'),
    ('启动后端', 'Start backend'),
    ('端口占用检测', 'Detect port usage'),
    ('等待服务就绪并打开浏览器', 'Wait until ready and open browser'),
]


def to_ascii_comment(line):
    """把一行 REM 注释转为 ASCII；无法映射时返回 None 表示删除该注释。"""
    m = re.match(r'^(\s*)(REM|::)\s*(.*)$', line, re.IGNORECASE)
    if not m:
        return None
    indent, mark, body = m.groups()
    body = body.strip()
    if not CJK.search(body):
        return None  # 本来就 ASCII，无需改动
    for kw, en in MAPPING:
        if kw in body:
            return f'{indent}REM {en}'
    # 未映射：统一降级为通用分隔注释，避免残留中文触发解析错误
    ascii_only = ''.join(ch for ch in body if ord(ch) < 128).strip()
    ascii_only = re.sub(r'[-=]+$', '', ascii_only).strip(' -=')
    if ascii_only:
        return f'{indent}REM {ascii_only}'
    return f'{indent}REM ---'


def process(path):
    with open(path, 'rb') as f:
        raw = f.read()
    if raw.startswith(b'\xef\xbb\xbf'):
        raw = raw[3:]
    text = raw.decode('utf-8')
    lines = text.split('\r\n')
    changed = False
    out = []
    for line in lines:
        new = to_ascii_comment(line)
        if new is not None:
            out.append(new)
            changed = True
        else:
            out.append(line)
    if changed:
        with open(path, 'wb') as f:
            f.write('\r\n'.join(out).encode('utf-8'))
    return changed


def collect():
    targets = []
    for base in (ROOT, DEPLOY):
        if not os.path.isdir(base):
            continue
        for dirpath, dirnames, filenames in os.walk(base):
            dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
            for fn in filenames:
                if fn.lower().endswith(('.bat', '.cmd')):
                    targets.append(os.path.join(dirpath, fn))
    return targets


def main():
    targets = collect()
    fixed = []
    for t in targets:
        try:
            if process(t):
                fixed.append(t)
        except Exception as e:
            print('[警告]', t, e)
    print('已将中文 REM 注释转为 ASCII 的文件 ({}):'.format(len(fixed)))
    for p in fixed:
        print('  ', p)

    # 复查：是否仍存在含中文的 REM 注释
    remain = []
    for t in targets:
        with open(t, 'rb') as f:
            raw = f.read()
        if raw.startswith(b'\xef\xbb\xbf'):
            raw = raw[3:]
        for i, line in enumerate(raw.decode('utf-8').split('\r\n'), 1):
            m = re.match(r'^\s*(REM|::)\s*(.*)$', line, re.IGNORECASE)
            if m and CJK.search(m.group(2)):
                remain.append('{}:{}'.format(t, i))
    print('\n复查：残留中文注释行 =', len(remain))
    for r in remain[:10]:
        print('  ', r)


if __name__ == '__main__':
    main()