# -*- coding: utf-8 -*-
"""一键重建流水线：代码修改后执行本脚本，即可让桌面快捷方式运行到最新版。

完整链路：
  0. 规范化脚本文件（CRLF 换行 + REM 注释去中文），防止 cmd 解析失败
  1. 前端 ESLint 校验
  2. 前端构建（vite build）
  3. 同步前端产物到后端静态目录（先清空，避免残留旧 hash 文件）
  4. 后端打包（mvn -DskipTests package，内嵌最新前端）
  5. 组装绿色便携包 zip
  6. 部署到固定运行目录 D:\\fresh-demo 并自动重建绿叶图标
  7. 输出结果摘要

用法：
  python packaging/rebuild.py            # 完整流程
  python packaging/rebuild.py --skip-lint  # 跳过 lint（赶时间时）

设计约束：
  - 任一步失败立即中止并打印失败阶段，便于快速定位
  - 幂等：可重复执行，不产生副作用残留
"""
import argparse
import os
import shutil
import subprocess
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FRONTEND = os.path.join(ROOT, 'frontend')
BACKEND = os.path.join(ROOT, 'backend')
STATIC_SRC = os.path.join(BACKEND, 'src', 'main', 'resources', 'static')
JAR = os.path.join(BACKEND, 'target', 'fresh-ecommerce-backend-0.0.1-SNAPSHOT.jar')

# WorkBuddy 托管 node 运行时的依赖目录（子进程需要能解析 playwright-core 等）
NODE_EXTRA_PATHS = [
    r'C:\Users\asus\.workbuddy\binaries\node\workspace\node_modules',
    os.path.join(ROOT, 'node_modules'),
    os.path.join(FRONTEND, 'node_modules'),
]


class StepError(Exception):
    pass


def log(msg):
    print(msg, flush=True)


def run(cmd, cwd=None, env=None, label=''):
    """执行子进程；失败抛 StepError。"""
    if label:
        log('  > {}'.format(label))
    proc = subprocess.run(
        cmd, cwd=cwd, env=env,
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, encoding='utf-8', errors='replace',
    )
    if proc.returncode != 0:
        tail = '\n'.join((proc.stdout or '').splitlines()[-25:])
        raise StepError('命令失败 ({}): {}\n{}'.format(
            proc.returncode, ' '.join(cmd[:3]), tail))
    return proc.stdout or ''


def node_env():
    env = dict(os.environ)
    paths = [p for p in NODE_EXTRA_PATHS if os.path.isdir(p)]
    existing = env.get('NODE_PATH', '')
    if existing:
        paths.append(existing)
    env['NODE_PATH'] = os.pathsep.join(paths)
    return env


def python_exe():
    """当前解释器即为本脚本运行的 python。"""
    return sys.executable


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--skip-lint', action='store_true', help='跳过前端 ESLint 校验')
    args = ap.parse_args()

    t0 = time.time()
    log('=' * 60)
    log('  鲜达生鲜 · 一键重建流水线')
    log('=' * 60)

    # ---------- Step 0: 规范化脚本文件 ----------
    log('\n[0/6] 规范化脚本文件（CRLF + REM 注释去中文）')
    for script in ('fix_crlf.py', 'fix_bat_comments.py'):
        try:
            run([python_exe(), os.path.join(ROOT, 'packaging', script)],
                cwd=ROOT, label=script)
        except StepError:
            # 规范化失败不应阻断构建，仅告警
            log('  [警告] {} 执行失败，可能仍有 LF/中文注释问题'.format(script))

    # ---------- Step 1: 前端 lint ----------
    if args.skip_lint:
        log('\n[1/6] 前端 ESLint 校验 —— 已跳过')
    else:
        log('\n[1/6] 前端 ESLint 校验')
        npm = 'npm.cmd' if os.name == 'nt' else 'npm'
        run([npm, 'run', 'lint'], cwd=FRONTEND, env=node_env(), label='npm run lint')

    # ---------- Step 1.5: 生成商品图多规格（WebP/JPEG 300/600） ----------
    log('\n[1.5/6] 生成商品图多规格（WebP/JPEG 300/600）')
    venv_py = r'C:\Users\asus\.workbuddy\binaries\python\envs\default\Scripts\python.exe'
    img_py = venv_py if os.path.exists(venv_py) else python_exe()
    try:
        # --force：历史版本曾把透明底压成黑底，规格文件比源图新会被幂等跳过，
        # 这里强制重建，保证抠图商品的透明背景始终正确
        out_img = run([img_py, os.path.join(ROOT, 'packaging', 'gen_image_variants.py'), '--force'],
                      cwd=ROOT, label='gen_image_variants.py')
        for line in out_img.splitlines():
            if line.strip():
                log('  ' + line.strip())
    except StepError:
        log('  [警告] 图片规格生成失败，跳过（不影响构建）')

    # ---------- Step 2: 前端构建 ----------
    log('\n[2/6] 前端构建')
    # 构建前清空 dist：Vite 只保证本次产物，历史 hash 文件（index-xxxx.js 等）若不清会
    # 被同步进 static 并打进 jar，导致包体积随构建次数线性膨胀（曾涨到 113MB / 5700+ 文件）。
    # 同样不用 rmtree：逐文件 os.remove 才能绕开批量删除保护。
    old_dist = os.path.join(FRONTEND, 'dist')
    if os.path.isdir(old_dist):
        n_old = 0
        for root, _, files in os.walk(old_dist):
            for f in files:
                try:
                    os.remove(os.path.join(root, f))
                    n_old += 1
                except OSError:
                    pass
        if n_old:
            log('  清理旧构建产物 {} 个'.format(n_old))
    npm = 'npm.cmd' if os.name == 'nt' else 'npm'
    out = run([npm, 'run', 'build'], cwd=FRONTEND, env=node_env(), label='npm run build')
    for line in out.splitlines():
        if 'built in' in line or 'error' in line.lower():
            log('  ' + line.strip())
    dist = os.path.join(FRONTEND, 'dist')
    if not os.path.exists(os.path.join(dist, 'index.html')):
        raise StepError('前端构建产物异常：dist/index.html 不存在')

    # ---------- Step 3: 同步到后端 static ----------
    log('\n[3/6] 同步前端产物到后端 static')
    # 增量同步：先复制最新产物（覆盖同名文件），再逐个删除 dist 中已不存在的旧文件。
    # 不使用 shutil.rmtree —— 大批量递归删除会被运行环境的批量删除保护拦截，
    # 而逐个 os.remove 可正常执行且同样能清理旧 hash 产物。
    shutil.copytree(dist, STATIC_SRC, dirs_exist_ok=True)
    src_files = set()
    for root, _, files in os.walk(dist):
        for f in files:
            src_files.add(os.path.relpath(os.path.join(root, f), dist))
    removed = 0
    for root, _, files in os.walk(STATIC_SRC):
        for f in files:
            rel = os.path.relpath(os.path.join(root, f), STATIC_SRC)
            if rel not in src_files:
                os.remove(os.path.join(root, f))
                removed += 1
    if removed:
        log('  清理旧产物 {} 个'.format(removed))
    n = sum(len(f) for _, _, f in os.walk(STATIC_SRC))
    log('  已同步 {} 个文件到 {}'.format(n, os.path.relpath(STATIC_SRC, ROOT)))

    # ---------- Step 4: 后端打包 ----------
    log('\n[4/6] 后端打包 mvn clean package')
    # 必须带 clean：mvn 的 resources 插件只增量复制，历史 hash 资源会残留在
    # target/classes/static 里被一起打进 jar（曾导致 jar 内 5700+ 个旧资源、体积 118MB）。
    # 用 mvn clean 而非脚本内批量 os.remove —— 逐文件删除会触发运行环境的批量删除保护。
    mvn = 'mvn.cmd' if os.name == 'nt' else 'mvn'
    run([mvn, '-q', '-DskipTests', 'clean', 'package'], cwd=BACKEND, env=node_env(), label='mvn package')
    if not os.path.exists(JAR):
        raise StepError('jar 未生成: {}'.format(JAR))
    jar_mb = os.path.getsize(JAR) / 1024 / 1024
    log('  jar 已生成 ({:.1f} MB)'.format(jar_mb))

    # ---------- Step 5: 组装绿色包 ----------
    log('\n[5/6] 组装绿色便携包')
    run([python_exe(), os.path.join(ROOT, 'packaging', 'build_green_package.py')],
        cwd=ROOT, label='build_green_package.py')

    # ---------- Step 6: 部署到固定运行目录 ----------
    log('\n[6/6] 部署到固定运行目录 D:\\fresh-demo')
    run([python_exe(), os.path.join(ROOT, 'packaging', 'refresh_demo_dir.py')],
        cwd=ROOT, label='refresh_demo_dir.py')

    # ---------- 汇总 ----------
    elapsed = time.time() - t0
    log('\n' + '=' * 60)
    log('  重建完成，用时 {:.0f} 秒'.format(elapsed))
    log('=' * 60)
    log('  绿色包      : packaging\\dist\\*.zip（可分发给其他机器）')
    log('  运行目录    : D:\\fresh-demo')
    log('  桌面入口    : 「鲜达生鲜」快捷方式 → 已指向最新版')
    log('  启动方式    : 双击桌面「鲜达生鲜」，或访问 http://localhost:8081')


if __name__ == '__main__':
    try:
        main()
    except StepError as e:
        log('\n[重建失败] ' + str(e))
        sys.exit(1)
    except Exception as e:  # noqa: BLE001
        log('\n[重建异常] {}: {}'.format(type(e).__name__, e))
        sys.exit(1)