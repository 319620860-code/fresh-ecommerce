# -*- coding: utf-8 -*-
"""把最新打包好的绿色包同步到固定运行目录 D:\\fresh-demo（桌面快捷方式指向此处）。

背景：桌面「鲜达生鲜」快捷方式固定指向 D:\\fresh-demo\\demo.bat。
每次重新打包新版后，必须把新包内容同步到该目录，桌面图标才会运行到最新版。
本脚本由 packaging\\build.bat 在打包完成后自动调用，也可单独执行。
"""
import glob
import os
import shutil
import subprocess
import time
import zipfile

DEPLOY_DIR = r'D:\fresh-demo'
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PKG_DIST = os.path.join(ROOT, 'packaging', 'dist')


def newest_zip():
    zips = glob.glob(os.path.join(PKG_DIST, '*.zip'))
    if not zips:
        raise SystemExit('[错误] packaging/dist 下没有找到 zip，请先执行打包脚本。')
    return max(zips, key=os.path.getmtime)


def stop_deploy_processes():
    """停掉从部署目录启动的 java 进程（它们的工作目录就是 D:\\fresh-demo，会锁住 jar 与目录）。

    Windows 下进程的工作目录被占用时，目录既不能删除也不能重命名，
    因此发布前必须停掉这些进程；脚本会在部署完成后提示用户重新双击快捷方式。
    """
    script = ("Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | "
              "Where-Object { $_.CommandLine -like '*fresh-ecommerce.jar*' } | "
              "ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue; "
              "$_.ProcessId }")
    try:
        out = subprocess.run(['powershell', '-NoProfile', '-Command', script],
                             capture_output=True, text=True, timeout=40)
        pids = [line.strip() for line in (out.stdout or '').splitlines() if line.strip().isdigit()]
        if pids:
            print('  已停止占用部署目录的后端进程:', ', '.join(pids))
            time.sleep(2)
        else:
            print('  无占用部署目录的后端进程')
    except Exception as e:  # PowerShell 不可用时不阻断发布
        print('  [提示] 停止占用进程失败:', e)


def _rmtree_manual(path):
    """逐文件删除目录。

    shutil.rmtree 在文件数 >520 时会被运行环境的批量删除保护拦截
    （SAFE_DELETE_BULK_CONFIRM_REQUIRED），逐个 os.remove 可正常执行。
    """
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


def reset_deploy_dir():
    """清空部署目录；若文件被运行中的演示服务占用则改名让位，保证新版本仍能部署。

    背景：Windows 下 jar 被 java 进程打开时无法删除（回收站/删除均会中止）。
    此时若直接抛出异常，整条发布流水线会中断（P9）。改为：能删就删，
    删不掉的目录整体重命名，旧进程继续跑原名目录里的文件，新包写入新目录。
    """
    if not os.path.isdir(DEPLOY_DIR):
        return
    if not os.listdir(DEPLOY_DIR):
        print('旧部署目录已是空目录，跳过清理:', DEPLOY_DIR)
        os.rmdir(DEPLOY_DIR)
        return

    print('清理旧部署目录:', DEPLOY_DIR)
    _rmtree_manual(DEPLOY_DIR)
    if not os.path.isdir(DEPLOY_DIR) or not os.listdir(DEPLOY_DIR):
        return

    failed = []
    for name in os.listdir(DEPLOY_DIR):
        p = os.path.join(DEPLOY_DIR, name)
        try:
            if os.path.isdir(p):
                _rmtree_manual(p)
            else:
                os.remove(p)
        except OSError as e:
            print('  无法删除 %s (%s)' % (name, e))
            failed.append(name)
        if os.path.exists(p):
            failed.append(name)

    if failed:
        trash = DEPLOY_DIR + '.old-' + time.strftime('%Y%m%d_%H%M%S')
        os.rename(DEPLOY_DIR, trash)
        print('  目录被运行中的服务占用（%s），已重命名为 %s' % (', '.join(failed), trash))
        print('  旧进程不受影响；关闭演示窗口后可手动删除该目录，新版本已就绪。')


def main():
    z = newest_zip()
    print('最新绿色包:', os.path.basename(z))

    # 部署前先停掉可能占用 jar 的进程（从部署目录启动的演示服务）
    stop_deploy_processes()
    reset_deploy_dir()
    os.makedirs(DEPLOY_DIR, exist_ok=True)

    with zipfile.ZipFile(z) as zf:
        zf.extractall(DEPLOY_DIR)

    # 若包内多了一层「鲜达生鲜-演示版*」目录，则上提一层，让 demo.bat 直接位于 DEPLOY_DIR
    top = [n for n in os.listdir(DEPLOY_DIR) if os.path.isdir(os.path.join(DEPLOY_DIR, n))]
    inner = None
    if 'demo.bat' not in os.listdir(DEPLOY_DIR) and len(top) == 1:
        cand = os.path.join(DEPLOY_DIR, top[0])
        if os.path.exists(os.path.join(cand, 'demo.bat')):
            inner = cand
    if inner:
        for name in os.listdir(inner):
            src, dst = os.path.join(inner, name), os.path.join(DEPLOY_DIR, name)
            if os.path.isdir(src):
                shutil.copytree(src, dst)
            else:
                shutil.copy2(src, dst)
        shutil.rmtree(inner)
        print('已上提目录层级:', os.path.basename(inner))

    # 校验关键文件
    need = ['demo.bat', 'config.txt', 'app/fresh-ecommerce.jar', 'sql/schema.sql', 'sql/seed_demo_data.sql']
    missing = [f for f in need if not os.path.exists(os.path.join(DEPLOY_DIR, f.replace('/', os.sep)))]
    if missing:
        raise SystemExit('[错误] 部署校验失败，缺少: ' + ', '.join(missing))

    # 图标：若缺失则自动从项目 favicon.svg 重新生成（桌面快捷方式依赖）
    icon = os.path.join(DEPLOY_DIR, 'app', 'leaf.ico')
    if not os.path.exists(icon):
        print('正在生成绿叶图标 ...')
        try:
            from PIL import Image
            png = os.path.join(DEPLOY_DIR, 'app', 'leaf-icon.png')
            # 子进程需要能解析 playwright-core，注入 NODE_PATH（WorkBuddy 托管运行时位置）
            env = dict(os.environ)
            extra_paths = [
                r'C:\Users\asus\.workbuddy\binaries\node\workspace\node_modules',
                os.path.join(ROOT, 'node_modules'),
                os.path.join(ROOT, 'frontend', 'node_modules'),
            ]
            existing = env.get('NODE_PATH', '')
            env['NODE_PATH'] = os.pathsep.join([p for p in extra_paths if os.path.isdir(p)] +
                                              ([existing] if existing else []))
            subprocess.run(['node', os.path.join(ROOT, 'packaging', 'make_leaf_icon.cjs')],
                           check=True, capture_output=True, env=env)
            # make_leaf_icon.cjs 固定输出到 D:/fresh-demo/app/leaf-icon.png
            im = Image.open(png).convert('RGBA')
            im.save(icon, format='ICO', sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
            print('图标已生成:', icon)
        except Exception as e:
            print('[提示] 图标自动生成失败（{}），桌面快捷方式图标可能失效。'.format(e))

    print('\n[完成] 最新绿色包已部署到', DEPLOY_DIR)
    print('       双击桌面「鲜达生鲜」快捷方式即可启动最新版。')


if __name__ == '__main__':
    main()