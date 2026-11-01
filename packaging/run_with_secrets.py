#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
外部能力「到底会不会真起来」的自检与注入器。

为什么需要它：所有外部能力都是「环境变量开关 + 凭证」，application.yml 与代码里的默认值
全是 mock / 空：
    sms.provider=${SMS_PROVIDER:mock}      email.provider=${EMAIL_PROVIDER:mock}
    alipay.app-id=${ALIPAY_APP_ID:}        amap.web.key / amap.js.key / ai.api-key 默认空
凭证可能存在于三个地方，进程实际生效值取决于「哪个进程、什么时候启动」：
    1) 当前进程环境（os.environ，父进程传下来的）
    2) 用户级环境变量（HKCU\\Environment，setx 写的，只对新开的终端生效）
    3) 项目内的 .secrets/*.env（仓库不提交）
所以「明明接过了，系统还是全模拟」通常是：老进程继承不到 setx、开关本身没设、
或者 .secrets 里的变量名写错。本脚本把三层合并后逐能力判定，并可据此生成注入语句。

用法：
    python packaging/run_with_secrets.py --check
    python packaging/run_with_secrets.py --only alipay,email --check
    python packaging/run_with_secrets.py --only alipay -- mvn -q -f backend/pom.xml spring-boot:run
    python packaging/run_with_secrets.py --emit-cmd           # 输出 cmd 的 set 语句（start.bat 用）

安全：--check 只输出变量名与来源，绝不输出值；--emit-cmd 的输出只被批处理消费、不要贴日志。
"""
import argparse
import os
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SECRETS_DIR = os.path.join(ROOT, '.secrets')
# 线上载荷那份运行时配置（gitignore，只在本机存在）：里面是「站点侧」变量——
# ALIPAY_GATEWAY / ALIPAY_RETURN_URL（带 sharecode）等。不读它就会起出「密钥是真、
# 网关与回跳是默认」的半真实例，且发给骑手的外链不随站点带 sharecode。
RUNTIME_ENV = os.path.join(ROOT, 'web-online', 'runtime.env')

# 判定语义三种：
#   need      —— 这些变量必须全部有值
#   any_of    —— 每个子列表只要「有一个」有值即可（用于「内联值或文件路径」这类替代写法）
#   by_provider —— 开关取不同值时需要不同变量（如 sms 的 tencent / cloud 两条路）
CAPABILITIES = {
    'alipay': {
        # AlipayGatewayService.enabled() = app-id + 应用私钥(或私钥路径) + 支付宝公钥(或公钥路径)
        'need': ['ALIPAY_APP_ID'],
        'any_of': [
            ['ALIPAY_PRIVATE_KEY', 'ALIPAY_PRIVATE_KEY_PATH'],
            ['ALIPAY_ALIPAY_PUBLIC_KEY', 'ALIPAY_ALIPAY_PUBLIC_KEY_PATH'],
        ],
        'extra': ['ALIPAY_GATEWAY', 'ALIPAY_NOTIFY_URL', 'ALIPAY_RETURN_URL',
                  'ALIPAY_SELLER_ID', 'ALIPAY_SELLER_EMAIL'],
        'note': '网关默认沙箱；生产需显式 ALIPAY_GATEWAY=https://openapi.alipay.com/gateway.do',
    },
    'email': {
        'switch': ('EMAIL_PROVIDER', 'smtp'),
        'need': ['EMAIL_SMTP_USERNAME', 'EMAIL_SMTP_PASSWORD'],
        'extra': ['EMAIL_SMTP_HOST', 'EMAIL_SMTP_PORT', 'EMAIL_SMTP_STARTTLS', 'EMAIL_FROM'],
        'note': '启用后告警/兜底邮件会真实投递到收件人',
    },
    'sms': {
        'switch': ('SMS_PROVIDER', ('tencent', 'cloud')),
        'by_provider': {
            'tencent': ['SMS_TENCENT_SECRET_ID', 'SMS_TENCENT_SECRET_KEY',
                        'SMS_TENCENT_SDK_APP_ID', 'SMS_TENCENT_SIGN_NAME', 'SMS_TENCENT_TEMPLATE_ID'],
            'cloud': ['SMS_CLOUD_PUBLISHABLE_KEY'],
        },
        'extra': ['SMS_CLOUD_ENDPOINT', 'SMS_TENCENT_REGION', 'SMS_TENCENT_NOTIFY_TEMPLATE_ID',
                  'SMS_RATELIMIT_WINDOW_SECONDS', 'SMS_RATELIMIT_DAILY_MAX'],
        'note': 'provider=tencent 需企业资质与 5 项凭证；provider=cloud 走云端 OTP（只需 publishable key，已有）',
    },
    'amap': {
        'any_of': [['AMAP_WEB_KEY'], ['AMAP_JS_KEY']],
        'extra': ['AMAP_JS_SECURITY', 'AMAP_WEB_GEOCODE_URL', 'AMAP_WEB_ROUTE_URL'],
        'note': 'web key 供服务端地理编码/路径规划，js key 供前端地图 SDK（两者独立生效）',
    },
    'ai': {
        'any_of': [['AI_API_KEY', 'ZHIPU_API_KEY', 'GLM_API_KEY']],
        'extra': ['AI_API_BASE', 'GLM_API_BASE', 'AI_MODEL', 'AI_TIMEOUT_MS', 'AI_ENABLED'],
        'note': 'GLM（open.bigmodel.cn）；缺 key 时 AI 问答回落规则引擎',
    },
}


def registry_user_env():
    """读用户级环境变量（setx 写入的那份）。仅 Windows。"""
    if os.name != 'nt':
        return {}
    try:
        out = subprocess.run(['reg', 'query', r'HKCU\Environment'],
                             capture_output=True, text=True, encoding='utf-8', errors='replace').stdout
    except Exception:
        return {}
    env = {}
    for line in out.splitlines():
        s = line.strip()
        if not s or s.startswith('HKEY_') or 'REG_' not in s:
            continue
        name, rest = s.split(None, 1)
        # 值里可能含空格：取类型标记之后的部分
        for marker in ('REG_SZ', 'REG_EXPAND_SZ', 'REG_MULTI_SZ', 'REG_BINARY'):
            if marker in rest:
                env[name] = rest.split(marker, 1)[1].strip()
                break
    return env


def secrets_env():
    """读 .secrets/*.env：去 UTF-8 BOM，忽略注释/空行/空值。"""
    env, files = {}, []
    if not os.path.isdir(SECRETS_DIR):
        return env, files
    for name in sorted(os.listdir(SECRETS_DIR)):
        if not name.endswith('.env'):
            continue
        files.append(name)
        with open(os.path.join(SECRETS_DIR, name), 'rb') as f:
            text = f.read().decode('utf-8-sig', 'replace')
        for line in text.splitlines():
            s = line.strip()
            if not s or s.startswith('#') or '=' not in s:
                continue
            k, v = s.split('=', 1)
            k, v = k.strip(), v.strip().strip('"').strip("'")
            if k and v:
                env[k] = v
    return env, files


def runtime_env():
    """读 web-online/runtime.env（线上载荷那份配置的本机副本），缺文件即空。"""
    if not os.path.exists(RUNTIME_ENV):
        return {}
    with open(RUNTIME_ENV, 'rb') as f:
        text = f.read().decode('utf-8-sig', 'replace')
    env = {}
    for line in text.splitlines():
        s = line.strip()
        if not s or s.startswith('#') or '=' not in s:
            continue
        k, v = s.split('=', 1)
        k, v = k.strip(), v.strip().strip('"').strip("'")
        if k and v:
            env[k] = v
    return env


def build_layers():
    """四层取值来源，优先级：.secrets > 用户级注册表 > 当前进程环境 > 线上载荷 runtime.env。

    列表按「后写覆盖先写」排，所以最低优先级的 runtime.env 排在最前。"""
    reg = registry_user_env()
    sec, sec_files = secrets_env()
    proc = dict(os.environ)
    merged = {}
    source = {}
    for layer_name, layer in (('runtime.env', runtime_env()), ('进程环境', proc),
                              ('用户级', reg), ('.secrets', sec)):
        for k, v in layer.items():
            if v:
                merged[k] = v
                source[k] = layer_name
    return merged, source, sec_files, reg


def capability_vars(cap):
    names = list(cap.get('need', []))
    for g in cap.get('any_of', []):
        names.extend(g)
    for group in cap.get('by_provider', {}).values():
        names.extend(group)
    names.extend(cap.get('extra', []))
    if cap.get('switch'):
        names.append(cap['switch'][0])
    return names


def evaluate(merged):
    rows = []
    for name, cap in CAPABILITIES.items():
        have, missing = [], []
        switch_name, want = (cap['switch'] if cap.get('switch') else (None, None))
        switch_val = merged.get(switch_name) if switch_name else None
        switch_ok = True
        if switch_name:
            if want is None:
                switch_ok = bool(switch_val)
            elif isinstance(want, tuple):
                switch_ok = switch_val in want
            else:
                switch_ok = switch_val == want

        for k in cap.get('need', []):
            (have if merged.get(k) else missing).append(k)
        for g in cap.get('any_of', []):
            got = [k for k in g if merged.get(k)]
            if got:
                have.append(got[0])
            else:
                missing.append('|'.join(g))
        if cap.get('by_provider'):
            need_list = cap['by_provider'].get(switch_val)
            if need_list is None:
                missing.append(f'{switch_name}=({switch_val or "未设"})，需为 {"/".join(cap["by_provider"])} 之一')
            else:
                for k in need_list:
                    (have if merged.get(k) else missing).append(k)

        ready = (not missing) and switch_ok
        rows.append({
            'capability': name, 'ready': ready, 'have': have, 'missing': missing,
            'switch': None if not switch_name else f'{switch_name}={switch_val or "(未设→mock)"}',
            'switch_ok': switch_ok, 'note': cap['note'],
        })
    return rows


def selected_vars(merged, only):
    keep = set()
    caps = CAPABILITIES.items()
    for name, cap in caps:
        if only and name not in only:
            continue
        for k in capability_vars(cap):
            if merged.get(k):
                keep.add(k)
    return {k: merged[k] for k in sorted(keep)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--check', action='store_true', help='只打印能力状态（不输出任何值）')
    ap.add_argument('--emit-cmd', action='store_true', help='输出 cmd 的 set "K=V" 注入语句')
    ap.add_argument('--only', default='', help='逗号分隔：仅关注这些能力（如 alipay 或 alipay,email）')
    ap.add_argument('rest', nargs='*', help='-- 之后是要启动的命令')
    args = ap.parse_args()

    cmd = list(args.rest)
    if cmd and cmd[0] == '--':
        cmd = cmd[1:]
    only = {o.strip() for o in args.only.split(',') if o.strip()}

    merged, source, sec_files, reg = build_layers()
    picked = selected_vars(merged, only)
    # 状态判定始终按全量取值来判（--only 只影响「注入哪些变量」，不影响诊断口径）
    rows = evaluate(merged)

    if args.emit_cmd:
        for k, v in picked.items():
            if '"' in v or '%' in v or '^' in v:
                print(f'echo [secrets] 跳过 {k}：值含批处理不安全字符，建议改用 *PATH 文件路径变量')
                continue
            print(f'set "{k}={v}"')
        return 0

    print(f'== 取值来源：进程环境 {len(os.environ)} 项 / 用户级 {len(reg)} 项 / '
          f'.secrets {len(sec_files)} 个文件（{", ".join(sec_files) or "无"}） / '
          f'runtime.env {len(runtime_env())} 项==')
    if only:
        print(f'   仅关注能力：{", ".join(sorted(only))}')
    for r in rows:
        flag = '真实' if r['ready'] else '模拟'
        src = ', '.join(f'{k}←{source.get(k, "?")}' for k in r['have'][:4]) or '—'
        print(f'  [{flag}] {r["capability"]:<7} {r["switch"] or "(无开关)"}')
        print(f'          具备: {src}')
        if r['missing']:
            print(f'          缺变量: {", ".join(r["missing"])}')
        if r['missing'] or not r['switch_ok']:
            print(f'          └ {r["note"]}')

    real = [r['capability'] for r in rows if r['ready']]
    blocked = [r['capability'] for r in rows if not r['ready']]
    print(f'\n结论：新开终端按本工具注入后，会真实启用 {real or "无"}；仍为模拟：{blocked}。')
    print('说明：模拟不等于代码没接入——默认值即 mock，缺的是对应变量/开关，或进程是在 setx 之前启动的。')
    if cmd and args.check:
        return 0
    if not cmd:
        return 0

    child = dict(os.environ)
    child.update(picked)
    if not child.get('DB_PASSWORD'):
        child['DB_PASSWORD'] = '123456'
    if not child.get('JWT_SECRET'):
        import secrets as _s
        child['JWT_SECRET'] = _s.token_hex(24)
    resolved = [shutil.which(cmd[0]) or cmd[0]] + cmd[1:] if os.name == 'nt' else cmd
    print(f'\n启动：{" ".join(cmd)}（注入 {len(picked)} 个变量，不打印其值）')
    return subprocess.call(resolved, cwd=ROOT, env=child)


if __name__ == '__main__':
    sys.exit(main())
