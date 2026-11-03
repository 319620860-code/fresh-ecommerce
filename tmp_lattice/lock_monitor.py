# -*- coding: utf-8 -*-
"""监视 Redis 分布式调度锁：100ms 轮询 70s，记录锁键出现/持有者 token 轮换"""
import subprocess, time, collections

CLI = r'C:/Program Files/Redis/redis-cli.exe'
seen = collections.defaultdict(set)   # key -> {tokens}
hits = collections.Counter()

end = time.time() + 70
while time.time() < end:
    out = subprocess.run([CLI, '-p', '6379', 'keys', 'fresh:sched:lock:*'],
                         capture_output=True, text=True).stdout.split()
    for k in out:
        tok = subprocess.run([CLI, '-p', '6379', 'get', k],
                             capture_output=True, text=True).stdout.strip()
        seen[k].add(tok)
        hits[k] += 1
    time.sleep(0.1)

print('==== 70s 内观察到的锁 ====')
for k in sorted(seen):
    print('%-45s 出现 %3d 次, 不同持有者 token 数: %d' % (k, hits[k], len(seen[k])))
if not seen:
    print('(未捕获到任何锁键 —— 任务执行过快或未触发)')
