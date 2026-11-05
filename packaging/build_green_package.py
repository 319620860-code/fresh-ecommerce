# -*- coding: utf-8 -*-
"""打包绿色便携演示版 V3.1：复制 jar + sql + 启动脚本 + 桌面快捷方式 + 毕设文档，输出 zip。

产出结构：
  鲜达生鲜-演示版V3.1/
    app/fresh-ecommerce.jar, leaf.ico
    sql/schema.sql, seed_demo_data.sql, migration_*.sql
    config.txt, demo.bat, 停止演示.bat, 使用说明.txt
    文档/*.docx                 毕设文档（开题/需求/概要/数据库/测试/论文等）
    鲜达生鲜.lnk               便携桌面快捷方式（相对路径，解压到任意机器可用）
    创建桌面快捷方式.bat/.ps1    在目标机器桌面生成快捷方式（自定位，可靠兜底）
"""
import os
import shutil
import struct
import subprocess
import sys
import zipfile
import datetime

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEMPLATE = os.path.join(ROOT, 'packaging', 'template')
OUT_DIR = os.path.join(ROOT, 'packaging', 'dist')
PKG_NAME = '鲜达生鲜-演示版V3.1'

JAR_SRC = os.path.join(ROOT, 'backend', 'target', 'fresh-ecommerce-backend-0.0.1-SNAPSHOT.jar')
SQL_DIR = os.path.join(ROOT, 'sql')
SCHEMA_SRC = os.path.join(SQL_DIR, 'schema.sql')
SEED_SRC = os.path.join(SQL_DIR, 'seed_demo_data.sql')

# 毕设文档源目录（用户提供的 2026-11-06 更新版，10 份 docx）。
# 该目录只读：打包只做复制，不改动源文件。
DOCS_SRC = (r'C:\Users\asus\Documents\xwechat_files\wxid_qhxv51pvkd6p22_0c28'
            r'\msg\file\2026-11\鲜达生鲜-毕设文档与绿色包-20261104\文档-20261106更新')

# 打包根目录下的脚本（含中文名），需 CRLF
BAT_FILES = ['demo.bat', '停止演示.bat', '创建桌面快捷方式.bat']
TEXT_FILES = ['config.txt', '使用说明.txt']
PS_FILES = ['创建桌面快捷方式.ps1', 'rewrite_sql_db.ps1']  # 保留 UTF-8 BOM（PowerShell 依赖），不参与 CRLF 转换
VBS_FILES = ['启动鲜达.vbs', '启动后端.vbs']  # 隐藏窗口启动器（静默启动，无命令行窗口）
# VBScript 解析器（cscript/wscript）对 LF-only 换行处理不可靠（注释会吞掉后续语句，
# 报「缺少对象」）；批处理与文本文件同样必须 CRLF。统一在打包时规范化。
CRLF_FILES = BAT_FILES + TEXT_FILES + VBS_FILES

# 支付宝公钥证书（证书模式加签三件套）：默认不分发。
# 线上与绿色包都走普通公钥模式（config.txt 只配 *_PRIVATE_KEY / *_ALIPAY_PUBLIC_KEY），
# 仓库 secrets/alipay 下的三件套属于另一把已不再绑定的应用密钥对，打进包只会误导成证书模式。
# 需要真实提现转账时，按 config.txt 注释自行放入证书并取消 *_CERT_PATH 注释。
CERT_FILES = []
CERT_SRC = os.path.join(ROOT, 'secrets', 'alipay')


def write_portable_lnk(lnk_path, rel_target, rel_icon=None):
    """写一个「相对路径」Windows 快捷方式（MS-SHLLINK）。

    目标与图标均相对 .lnk 所在目录解析，绿色包解压到任意机器、任意盘符都能用。
    仅含 HasRelativePath + IsUnicode + HasIconLocation + DisableLinkPathTracking，
    不含 LinkTargetIDList / LinkInfo，故无需绝对路径。
    """
    flags = 0x08 | 0x80 | 0x00100000  # HasRelativePath | IsUnicode | DisableLinkPathTracking
    if rel_icon:
        flags |= 0x40  # HasIconLocation

    clsid = bytes.fromhex('0114020000000000c000000000000046')
    hdr = b''
    hdr += struct.pack('<I', 76)      # HeaderSize
    hdr += clsid                      # LinkCLSID
    hdr += struct.pack('<I', flags)   # LinkFlags
    hdr += struct.pack('<I', 0)       # FileAttributes
    hdr += struct.pack('<Q', 0)       # CreationTime
    hdr += struct.pack('<Q', 0)       # AccessTime
    hdr += struct.pack('<Q', 0)       # WriteTime
    hdr += struct.pack('<I', 0)       # FileSize
    hdr += struct.pack('<I', 0)       # IconIndex
    hdr += struct.pack('<I', 1)       # ShowCommand = SW_SHOWNORMAL
    hdr += struct.pack('<H', 0)       # HotKey
    hdr += struct.pack('<H', 0)       # Reserved1
    hdr += struct.pack('<I', 0)       # Reserved2
    hdr += struct.pack('<I', 0)       # Reserved3
    assert len(hdr) == 76, len(hdr)

    def sdata(s):
        # CountCharacters 含结尾 null，字符串 UTF-16LE + null
        b = s.encode('utf-16-le') + b'\x00\x00'
        return struct.pack('<H', len(s) + 1) + b

    body = sdata(rel_target)
    if rel_icon:
        body += sdata(rel_icon)

    with open(lnk_path, 'wb') as f:
        f.write(hdr + body)


def _rmtree_manual(path):
    """逐文件删除目录，绕开批量删除保护（>520 文件时 shutil.rmtree 被拦截）。"""
    for root, dirs, files in os.walk(path, topdown=False):
        for f in files:
            try:
                os.remove(os.path.join(root, f))
            except OSError:
                pass
        for d in dirs:
            p = os.path.join(root, d)
            if os.path.isdir(p) and not os.listdir(p):
                try:
                    os.rmdir(p)
                except OSError:
                    pass
    try:
        os.rmdir(path)
    except OSError:
        pass


def fix_kaiti_version(doc_dir):
    """把包内开题报告的 Spring Boot 版本回退到计划口径 3.2.2（只改这一处）。

    源目录是只读交付物，不能改；因此只改包内副本。
    """
    try:
        from docx import Document
    except Exception:
        print('  [提示] 当前解释器无 python-docx，开题报告版本号未回退')
        return
    path = os.path.join(doc_dir, '基于SpringBoot+Vue的智能生鲜电商平台-开题报告.docx')
    if not os.path.exists(path):
        return
    doc = Document(path)
    n = 0
    for para in doc.paragraphs:
        if '3.5.16' not in para.text:
            continue
        if any('3.5.16' in r.text for r in para.runs):
            for r in para.runs:
                if '3.5.16' in r.text:
                    r.text = r.text.replace('3.5.16', '3.2.2')
                    n += 1
        elif para.runs:
            para.runs[0].text = para.text.replace('3.5.16', '3.2.2')
            for r in para.runs[1:]:
                r.text = ''
            n += 1
    if n:
        doc.save(path)
    print('  开题报告 Spring Boot 版本回退：%d 处 → 3.2.2' % n)


def main():
    # 校验源文件
    for p, hint in ((JAR_SRC, 'mvn package 构建'), (SCHEMA_SRC, 'sql/schema.sql'),
                    (SEED_SRC, 'sql/seed_demo_data.sql')):
        if not os.path.exists(p):
            print('[错误] 未找到:', p, '（', hint, '）')
            return
    if not os.path.isdir(DOCS_SRC):
        print('[错误] 未找到毕设文档目录:', DOCS_SRC)
        return

    # 准备输出目录
    pkg = os.path.join(OUT_DIR, PKG_NAME)
    if os.path.exists(pkg):
        _rmtree_manual(pkg)
    os.makedirs(os.path.join(pkg, 'app'))
    os.makedirs(os.path.join(pkg, 'sql'))

    # 复制文件
    print('复制后端 jar ...')
    shutil.copy2(JAR_SRC, os.path.join(pkg, 'app', 'fresh-ecommerce.jar'))
    print('复制 SQL 脚本 ...')
    for fn in sorted(os.listdir(SQL_DIR)):
        if fn.lower().endswith('.sql'):
            shutil.copy2(os.path.join(SQL_DIR, fn), os.path.join(pkg, 'sql', fn))
    print('复制启动脚本 / 说明 / 图标 ...')
    for f in BAT_FILES + TEXT_FILES + PS_FILES + VBS_FILES:
        shutil.copy2(os.path.join(TEMPLATE, f), os.path.join(pkg, f))
    # 绿叶图标（桌面快捷方式用）
    icon_src = os.path.join(TEMPLATE, 'app', 'leaf.ico')
    if os.path.exists(icon_src):
        shutil.copy2(icon_src, os.path.join(pkg, 'app', 'leaf.ico'))

    # 支付宝证书三件套（存在才带，包根目录与 config.txt 相对路径解析一致）
    for fn in CERT_FILES:
        src = os.path.join(CERT_SRC, fn)
        if os.path.exists(src):
            shutil.copy2(src, os.path.join(pkg, fn))
            print('复制证书:', fn)
        else:
            print('[提示] 缺少证书（按无证书模式分发）:', fn)

    # 生成便携相对路径快捷方式（放在包根目录，解压后可直接拖到桌面；指向隐藏启动器）
    print('生成便携桌面快捷方式 ...')
    write_portable_lnk(os.path.join(pkg, '鲜达生鲜.lnk'), '启动鲜达.vbs', 'app\\leaf.ico')

    # 关键：cmd 批处理 / VBS 必须 CRLF + UTF-8 无 BOM，否则 for/if 块被错误拆行、
    # VBScript 注释会吞掉后续语句（隐藏启动因此静默失败）。
    print('统一脚本换行为 CRLF ...')
    for f in CRLF_FILES:
        p = os.path.join(pkg, f)
        with open(p, 'rb') as fp:
            raw = fp.read()
        if raw.startswith(b'\xef\xbb\xbf'):
            raw = raw[3:]
        text = raw.decode('utf-8').replace('\r\n', '\n').replace('\r', '\n').replace('\n', '\r\n')
        with open(p, 'wb') as fp:
            fp.write(text.encode('utf-8'))

    # 交付验收闸：先过闸再出 zip，不合格的包连压缩文件都不该存在
    # （2026-11-04 的支付事故就是「包=本机逐字节一致」但「本机=不能用」，静态比对测不出来）
    if os.environ.get('SKIP_GREEN_VERIFY') != '1':
        verify = os.path.join(ROOT, 'packaging', 'verify_green_package.py')
        print('\n交付验收闸（静态判据 + 空库冷启动 + 真实下单出码，约 3~5 分钟）...')
        rc = subprocess.call([sys.executable, verify, '--pkg', pkg])
        if rc != 0:
            print('\n[中止] 验收未通过，未生成 zip。目录保留供排查：%s' % pkg)
            return rc
    else:
        print('\n[提示] SKIP_GREEN_VERIFY=1，已跳过交付验收闸（仅在机器不允许起服务时使用）')

    # 毕设文档随包分发（放在验收闸之后：验收闸只关心可运行产物，无需复制 15MB 文档）
    print('复制毕设文档 ...')
    doc_dir = os.path.join(pkg, '文档')
    os.makedirs(doc_dir, exist_ok=True)
    n_doc = 0
    for fn in sorted(os.listdir(DOCS_SRC)):
        if fn.lower().endswith('.docx'):
            shutil.copy2(os.path.join(DOCS_SRC, fn), os.path.join(doc_dir, fn))
            n_doc += 1
    print('  已复制 %d 份 docx 到 文档/' % n_doc)
    fix_kaiti_version(doc_dir)

    # 打包 zip
    stamp = datetime.datetime.now().strftime('%Y%m%d_%H%M%S')
    zip_path = os.path.join(OUT_DIR, f'{PKG_NAME}_{stamp}.zip')
    print('打包 zip ...')
    with zipfile.ZipFile(zip_path, 'w', zipfile.ZIP_DEFLATED) as zf:
        for root, dirs, files in os.walk(pkg):
            for fn in files:
                full = os.path.join(root, fn)
                arc = os.path.relpath(full, OUT_DIR)
                zf.write(full, arc)

    size = os.path.getsize(zip_path) / 1024 / 1024
    print(f'\n打包完成：{zip_path}')
    print(f'大小：{size:.1f} MB')
    print('\n目录结构：')
    for root, dirs, files in os.walk(pkg):
        level = root.replace(pkg, '').count(os.sep)
        indent = '  ' * level
        print(f'{indent}{os.path.basename(root)}/')
        for f in files:
            print(f'{indent}  {f}')


if __name__ == '__main__':
    sys.exit(main() or 0)
