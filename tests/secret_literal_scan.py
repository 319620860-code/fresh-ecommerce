import re, os, sys
sys.stdout.reconfigure(encoding='utf-8', errors='replace')
BS = chr(92)
pats = {
    'sharecode': re.compile(r'sharecode=([A-Za-z0-9]{8,})'),
    'JWT字面量': re.compile(r'JWT_SECRET["\'=:\s]{1,6}([A-Za-z0-9_\-]{16,})'),
    'PEM私钥块': re.compile(r'-----BEGIN [A-Z ]*PRIVATE KEY-----'),
    'SMTP授权码': re.compile(r'(?:SMTP_PASSWORD|授权码)["\'=:\s]{1,8}([A-Za-z0-9]{12,20})'),
    'AMAP密钥': re.compile(r'(?:AMAP_[A-Z_]*KEY|key=)([a-f0-9]{24,32})'),
    'MySQL口令字面量': re.compile(r'(?:-p|DB_PASS(?:WORD)?)[=:\s"\']{1,4}([0-9A-Za-z#$%@\.\-_]{6,20})'),
}
skip = re.compile(r'node_modules|/\.git/|web-online/|app-data|/dist/|assets/|\.secrets|ui_live|\.png$|\.jpg$|\.ico$')
hits = {}
# 只扫 git 跟踪的文件：os.walk 会把 .workbuddy/、.secrets/ 这些「本机上存在但不入库」的
# 目录一并算进来，报出来的都是噪声，真正的推送闸门要盯的是会被外发的那一份。
import subprocess
tracked = subprocess.run(['git', 'ls-files', '-z'], capture_output=True).stdout.split(bytes([0]))
for raw in tracked:
    if not raw:
        continue
    p = raw.decode('utf-8', 'replace').replace(BS, '/')
    if skip.search('/' + p):
        continue
    if not re.search(r'\.(md|html?|py|bat|ps1|sh|yml|yaml|js|cjs|ts|json|java|vue|txt|env|cmd)$', p, re.I):
        continue
    if True:
        try:
            t = open(p, encoding='utf-8', errors='replace').read()
        except Exception:
            continue
        if len(t) > 4000000:
            continue
        for n, re_ in pats.items():
            ms = list(re_.finditer(t))
            if ms:
                vals = sorted({(m.group(1) if m.groups() else m.group(0)) for m in ms}, key=len, reverse=True)[:2]
                hits.setdefault(n, []).append((p, [v[:2] + '…' + str(len(v)) for v in vals]))
if not hits:
    print('已跟踪文件：无任何凭证字面量命中（可推送）')
for n, rows in hits.items():
    print('[%s] %d 个文件' % (n, len(rows)))
    for p, v in rows[:14]:
        print('    %s  %s' % (p, v))
