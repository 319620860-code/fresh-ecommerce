import os, zipfile, glob

REPO = r'D:\biyesheji\fresh-ecommerce'
OUT = r'C:\Users\asus\Desktop\鲜达生鲜-毕设文档与源码-20261028.zip'
BS = chr(92)
doc_files = sorted(glob.glob(r'D:\biyesheji\fresh-ecommerce\docs\毕设论文\*.docx'))
assert len(doc_files) == 8

SKIP_DIR_NAMES = {
    'node_modules', 'target', '.git', '.idea', '.vscode', 'logs', 'uploads',
    'app-data', 'backups', '.tmp_e2e_state', '__pycache__', 'dist', 'dist_green',
    'dist_green2', 'dist_green3', 'web-online', '_archive_appendix', '.recon',
    '.verify-tmp', '.wbapp',
    'test-report', 'ui-audit', 'screenshots', 'shots_audit', 'shots_heuristic',
}
SKIP_REL_PREFIX = ('frontend/public/products/', 'packaging/dist/', 'frontend/dist/')
SKIP_EXT = {'.log', '.bak', '.pyc', '.genie'}
SKIP_NAMES = {'Thumbs.db', 'desktop.ini', '.DS_Store', 'state.json'}
SCRATCH_DIRS = {'', 'docs/毕设论文'}
FORBIDDEN = ('.jwt-secret', '/.env', 'application-local.yml',
             'application-local.properties', '.pem', 'id_rsa')

def skip_file(rel):
    base = os.path.basename(rel)
    if os.path.splitext(base)[1].lower() in SKIP_EXT or base in SKIP_NAMES:
        return True
    if os.path.dirname(rel) in SCRATCH_DIRS and base.startswith('_'):
        return True
    if rel.startswith(SKIP_REL_PREFIX):
        return True
    if rel.startswith('docs/') and rel.endswith('.html'):
        return True
    return False

picked = []
for root, dirs, files in os.walk(REPO):
    dirs[:] = sorted(d for d in dirs if d not in SKIP_DIR_NAMES)
    for fn in sorted(files):
        full = os.path.join(root, fn)
        rel = os.path.relpath(full, REPO).replace(BS, '/')
        if not skip_file(rel):
            picked.append((rel, full))
for rel, _ in picked:
    low = '/' + rel.lower()
    for key in FORBIDDEN:
        assert key not in low, (rel, key)

target = OUT
try:
    zf = zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED)
except PermissionError:
    target = OUT.replace('20261028.zip', '20261028b.zip')
    zf = zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED)
count = len(doc_files)
with zf:
    for p in doc_files:
        zf.write(p, '文档/' + os.path.basename(p))
    for rel, full in picked:
        zf.write(full, '源码/' + rel)
        count += 1
size = os.path.getsize(target) / 1048576
print('wrote:', target)
print('files:', count, 'size MB: %.1f' % size)
with zipfile.ZipFile(target) as z:
    print('testzip:', z.testzip())