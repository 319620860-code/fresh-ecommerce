# -*- coding: utf-8 -*-
"""绿色包交付前验收闸：静态判据 + 空库冷启动 + 真实下单出码。

存在的理由（2026-11-04 事故）：交付包比线上站多走三条通路——config.txt 经 cmd 批处理解析、
密钥另存一份、库是全新空库冷启动。这三条线上永远走不到，所以「线上没问题」不能推「包没问题」，
而逐字节校验只证明「包=本机」，不证明「本机=能用」。本闸把这三条通路各自钉一条判据。

用法：
    python packaging/verify_green_package.py            # 校验 packaging/dist 下的绿色包（打包流水线用）
    python packaging/verify_green_package.py --pkg <目录>  # 校验指定副本（负对照/排障用）
    python packaging/verify_green_package.py --static     # 只跑秒级静态判据

退出码 0=全部通过，1=有失败项（build_green_package.py 据此中止交付）。
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
# 控制台默认 GBK，日志里的中文/西里尔字符会先把打印本身炸掉（红时最不该丢证据）
try:
    sys.stdout.reconfigure(encoding='utf-8', errors='replace')
except Exception:
    pass

DIST = os.path.join(ROOT, 'packaging', 'dist', '鲜达生鲜-演示版V3.1')
PROD_ENV = os.path.join(ROOT, 'web-online', 'runtime.env')

VERIFY_DB = 'fresh_gp_verify'          # 一次性隔离库，跑完即删
DEMO_ACCOUNTS = ['admin', 'shop', 'user', 'shop2', 'rider01', 'rider02',
                 'rider03', 'rider04', 'rider05']
BOOT_TIMEOUT = 300                      # 秒：空库冷启动含建表+种子+首次启动自愈
RESULTS = []


def check(name, ok, detail=''):
    RESULTS.append((name, bool(ok), detail))
    print('  [%s] %s%s' % ('PASS' if ok else 'FAIL', name, ('  -> ' + detail) if detail else ''))
    return bool(ok)


def read_text(path):
    with open(path, encoding='utf-8-sig', errors='ignore') as f:
        return f.read()


def cfg_map(text):
    out = {}
    for line in text.splitlines():
        m = re.match(r'^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$', line)
        if m:
            out[m.group(1)] = m.group(2).strip()
    return out


def free_port(start=8090):
    for p in range(start, start + 30):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            try:
                s.bind(('127.0.0.1', p))
                return p
            except OSError:
                continue
    raise SystemExit('找不到空闲端口')


def mysql(cfg, sql, db=None):
    cmd = ['mysql', '-h' + cfg.get('DB_HOST', 'localhost'), '-P' + cfg.get('DB_PORT', '3306'),
           '-u' + cfg.get('DB_USER', 'root'), '-p' + cfg.get('DB_PASS', ''),
           '--default-character-set=utf8mb4', '-N', '-B']
    if db:
        cmd += [db]
    cmd += ['-e', sql]
    p = subprocess.run(cmd, capture_output=True, text=True)
    if p.returncode != 0:
        raise RuntimeError('mysql 失败: ' + (p.stderr or '').strip()[:200])
    return p.stdout.strip()


# ---------------- 静态判据（秒级，不需要起服务） ----------------
def static_checks(pkg):
    print('\n[静态判据]')
    bat = read_text(os.path.join(pkg, 'demo.bat'))
    m = re.search(r'for /f "usebackq ([^"]*)" %%a in \("config\.txt"\)', bat)
    check('G1 demo.bat 解析 config.txt 不被截断',
          bool(m) and 'tokens=1,*' in m.group(1),
          '解析式=%s（tokens=1,2 会把 base64 末尾的 = 当第二个分隔符吃掉，私钥少 1 字符 → SDK 报 extra data at the end）'
          % (m.group(1) if m else '未找到'))

    cfg = cfg_map(read_text(os.path.join(pkg, 'config.txt')))
    prod = cfg_map(read_text(PROD_ENV)) if os.path.exists(PROD_ENV) else {}
    gp, pp = cfg.get('ALIPAY_PRIVATE_KEY', ''), prod.get('ALIPAY_PRIVATE_KEY', '')
    check('G2 包内支付宝私钥与生产同一把',
          bool(gp) and gp == pp,
          '包 md5=%s len=%s / 生产 md5=%s len=%s（pageExecute 只本地加签不出网，密钥绑定错测不出来，只能比指纹）'
          % (hashlib.md5(gp.encode()).hexdigest()[:10], len(gp),
             hashlib.md5(pp.encode()).hexdigest()[:10], len(pp)))

    cert_keys = [k for k in cfg if k.endswith('_CERT_PATH') and cfg[k]]
    crt_files = [f for f in os.listdir(pkg) if f.endswith('.crt')]
    check('G3 证书模式与包内证书一致',
          (not cert_keys) or (len(crt_files) >= 3),
          'config 里生效的 *_CERT_PATH=%d 个，包内 .crt=%d 个（配了路径却没证书会静默回落公钥模式）'
          % (len(cert_keys), len(crt_files)))
    return cfg


# ---------------- 运行判据：空库冷启动 + 真实出码 ----------------
def api(base, method, path, token=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    r = urllib.request.Request(base + path, data=data, method=method)
    r.add_header('Content-Type', 'application/json')
    if token:
        r.add_header('Authorization', 'Bearer ' + token)
    try:
        with urllib.request.urlopen(r, timeout=25) as x:
            return json.loads(x.read().decode()), x.status
    except urllib.error.HTTPError as e:
        raw = e.read().decode('utf-8', 'ignore')
        try:
            return json.loads(raw), e.code
        except Exception:
            return {'raw': raw[:200]}, e.code


def run_cold_start(pkg, cfg, port):
    """把 pkg 复制到临时目录，改成一次性库+空闲端口+mock 短信，跑 demo.bat 冷启动。"""
    work = os.path.join(tempfile.gettempdir(), 'fresh_green_verify_' + str(os.getpid()))
    shutil.rmtree(work, ignore_errors=True)
    shutil.copytree(pkg, work)
    cfp = os.path.join(work, 'config.txt')
    raw = read_text(cfp).replace('\r\n', '\n').replace('\r', '\n')
    text = re.sub(r'^DB_NAME=.*$', 'DB_NAME=' + VERIFY_DB, raw, flags=re.M)
    text = re.sub(r'^SRV_PORT=.*$', 'SRV_PORT=%d' % port, text, flags=re.M)
    text = re.sub(r'^SMS_PROVIDER=.*$', 'SMS_PROVIDER=mock', text, flags=re.M)
    with open(cfp, 'wb') as f:
        f.write(text.replace('\n', '\r\n').encode('utf-8'))
    env = dict(os.environ, DEMO_NO_BROWSER='1')
    log = open(os.path.join(work, 'demo_stdout.log'), 'w', encoding='utf-8', errors='ignore')
    print('  冷启动中（空库建表+种子，约 1~3 分钟）...')
    subprocess.Popen(['cmd', '/c', 'demo.bat', '__hidden__'], cwd=work, env=env,
                     stdout=log, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
    return work, cfg


def wait_ready(port, timeout=BOOT_TIMEOUT):
    """等到「服务起来且种子已落地」。

    Tomcat 在 Spring 上下文刷新阶段就开始监听，而 CommandLineRunner（建演示账号、补商品）
    在那之后才跑——只探测 HTTP 200 会在空库上放行，后面每条判据都假红。
    """
    url = 'http://127.0.0.1:%d/api/products?page=1&size=5' % port
    deadline = time.time() + timeout
    waited = 0
    while time.time() < deadline:
        t0 = time.time()
        try:
            with urllib.request.urlopen(url, timeout=6) as x:
                body = json.loads(x.read().decode('utf-8', 'ignore'))
            recs = (body.get('data') or {}).get('records') or (body.get('data') or {}).get('list') or []
            if recs:
                return int(waited + (time.time() - t0))
        except Exception:
            pass
        time.sleep(3)
        waited += 3
    return None


def kill_port(port):
    try:
        out = subprocess.run(['netstat', '-ano'], capture_output=True, text=True).stdout
    except Exception:
        return
    for line in out.splitlines():
        if (':%d ' % port) in line and 'LISTENING' in line:
            pid = line.split()[-1]
            subprocess.run(['taskkill', '/PID', pid, '/F'], capture_output=True)
            return


def runtime_checks(pkg, cfg, port):
    print('\n[运行判据]')
    assert VERIFY_DB != cfg.get('DB_NAME'), '隔离库名不能等于交付库名'
    mysql(cfg, 'DROP DATABASE IF EXISTS `%s`;' % VERIFY_DB)
    work, _ = run_cold_start(pkg, cfg, port)
    base = 'http://127.0.0.1:%d/api' % port
    try:
        ready = wait_ready(port)
        if not check('G4a 空库冷启动后服务起来且种子已落地', ready is not None,
                     '%ds 内未就绪或商品仍为空' % BOOT_TIMEOUT if ready is None
                     else '用时 %ds（HTTP 200 早于种子落地，判据取「商品非空」）' % ready):
            return
        vcfg = cfg_map(read_text(os.path.join(work, 'config.txt')))
        # 骑手账号在 DemoDataInitializer 后半段才建，商品先落地不代表种子跑完，限时轮询而不是抓一次快照
        deadline = time.time() + 120
        names = []
        while time.time() < deadline:
            names = mysql(vcfg, 'SELECT username FROM `%s`.`user`;' % VERIFY_DB).split()
            if all(u in names for u in DEMO_ACCOUNTS):
                break
            time.sleep(5)
        miss = [u for u in DEMO_ACCOUNTS if u not in names]
        check('G4b 演示账号齐全（使用说明里那三个必须能登）', not miss,
              '库内 %d 个账号，缺 %s' % (len(names), miss or '无'))

        r, _ = api(base, 'POST', '/auth/login', body={'username': 'user', 'password': '123456'})
        tok = (r.get('data') or {}).get('token')
        check('G5 消费者登录', bool(tok), 'code=%s' % r.get('code'))
        if not tok:
            return

        r, _ = api(base, 'GET', '/products?page=1&size=50', tok)
        items = (r.get('data') or {}).get('records') or (r.get('data') or {}).get('list') or []
        pid = next((p['id'] for p in items if (p.get('stock') or 0) > 2), None)
        r, _ = api(base, 'GET', '/addresses', tok)
        addr = ((r.get('data') or [{}])[0]).get('id')
        r, _ = api(base, 'POST', '/orders', tok, {'addressId': addr, 'productId': pid, 'quantity': 1})
        od = r.get('data') or {}
        check('G6 下单', bool(od.get('id')), 'code=%s msg=%s productId=%s addressId=%s'
              % (r.get('code'), r.get('message'), pid, addr))
        if not od.get('id'):
            return

        r, _ = api(base, 'POST', '/payments/create', tok, {'orderId': od['id'], 'channel': 'ALIPAY'})
        pd = r.get('data') or {}
        html = pd.get('paymentHtml') or ''
        app_id = cfg.get('ALIPAY_APP_ID', '')
        ok = (r.get('code') == 200 and len(html) > 100 and 'openapi.alipay.com' in html
              and 'sign=' in html and 'RSA2' in html and app_id in html and pd.get('mock') == 0)
        check('G7 支付宝支付单出码（真实生产网关表单）', ok,
              'code=%s msg=%s 表单长度=%d mock=%s' % (r.get('code'), r.get('message'), len(html), pd.get('mock')))

        log = read_text(os.path.join(work, 'logs', 'backend.log'))
        n = log.count('RSA2签名遭遇异常')
        cert = re.findall(r'certMode=(true|false)', log)
        check('G8 后端日志无加签异常', n == 0,
              'RSA2 异常 %d 次，certMode=%s' % (n, cert[-1] if cert else '未打印'))
    finally:
        kill_port(port)
        time.sleep(2)
        try:
            mysql(cfg, 'DROP DATABASE IF EXISTS `%s`;' % VERIFY_DB)
        except Exception as e:
            print('  [提示] 隔离库未删净（可手工 DROP %s）: %s' % (VERIFY_DB, e))
        failed = [n for n, ok, _ in RESULTS if not ok]
        if failed:
            # 红的时候必须留下证据，否则下次只能靠猜（假阴性比假阳性危险）
            for name in ('demo_stdout.log', os.path.join('logs', 'backend.log')):
                p = os.path.join(work, name)
                if os.path.exists(p):
                    tail = read_text(p).splitlines()[-12:]
                    print('\n  ---- %s 末 %d 行 ----' % (name, len(tail)))
                    for l in tail:
                        print('   ', l[:200])
            print('  现场保留在：%s' % work)
        else:
            shutil.rmtree(work, ignore_errors=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--pkg', default=DIST)
    ap.add_argument('--static', action='store_true', help='只跑秒级静态判据')
    ap.add_argument('--port', type=int, default=0)
    args = ap.parse_args()

    if not os.path.isdir(args.pkg):
        raise SystemExit('绿色包目录不存在: %s' % args.pkg)
    print('验收闸目标：%s' % args.pkg)
    cfg = static_checks(args.pkg)
    if not args.static:
        runtime_checks(args.pkg, cfg, args.port or free_port())

    bad = [n for n, ok, _ in RESULTS if not ok]
    print('\n结果：%d 项，通过 %d，失败 %d%s'
          % (len(RESULTS), len(RESULTS) - len(bad), len(bad),
             ('  失败项: ' + ', '.join(bad)) if bad else ''))
    if bad:
        print('交付中止：这个包不能发。')
        return 1
    print('交付放行。')
    return 0


if __name__ == '__main__':
    sys.exit(main())
