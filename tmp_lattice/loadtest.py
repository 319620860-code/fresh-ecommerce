# -*- coding: utf-8 -*-
"""零依赖压测器（Locust 在 Py3.14/Windows 无 gevent wheel 的替代）。

用法: python loadtest.py <host:port[,host:port2...]> <threads> <seconds> [path]
     多后端逗号分隔时每线程轮询直连（模拟客户端侧负载均衡，无代理瓶颈）
输出: QPS、延迟 avg/P50/P90/P95/P99、错误数
"""
import http.client, sys, threading, time, statistics, json

BACKENDS = [tuple(b.split(":")) for b in sys.argv[1].split(",")]
BACKENDS = [(h, int(p)) for h, p in BACKENDS]
nthreads, duration = int(sys.argv[2]), int(sys.argv[3])
path = sys.argv[4] if len(sys.argv) > 4 else "/api/products?page=1&size=10"
host, port = BACKENDS[0]

lat, errs = [], [0]
lock = threading.Lock()
deadline = time.time() + duration
_tidx = [0]
_tlock = threading.Lock()

def worker():
    tid = 0
    with _tlock:
        tid = _tidx[0]; _tidx[0] += 1
    local_lat, local_err = [], 0
    conn = http.client.HTTPConnection(*BACKENDS[tid % len(BACKENDS)], timeout=10)
    try:
        while time.time() < deadline:
            t0 = time.perf_counter()
            try:
                conn.request("GET", path)
                r = conn.getresponse()
                r.read()
                dt = (time.perf_counter() - t0) * 1000
                if r.status == 200:
                    local_lat.append(dt)
                else:
                    local_err += 1
            except Exception:
                local_err += 1
                try: conn.close()
                except Exception: pass
                conn = http.client.HTTPConnection(*BACKENDS[tid % len(BACKENDS)], timeout=10)
    finally:
        conn.close()
        with lock:
            lat.extend(local_lat); errs[0] += local_err

threads = [threading.Thread(target=worker) for _ in range(nthreads)]
t0 = time.time()
for t in threads: t.start()
for t in threads: t.join()
wall = time.time() - t0

lat.sort()
n = len(lat)
def pct(p):
    return lat[min(n - 1, int(n * p))] if n else 0
result = {
    "target": "%s%s" % (",".join("%s:%d" % b for b in BACKENDS), path),
    "threads": nthreads, "duration_s": round(wall, 1),
    "requests_ok": n, "errors": errs[0],
    "qps": round(n / wall, 1) if wall else 0,
    "avg_ms": round(statistics.mean(lat), 1) if n else 0,
    "p50_ms": round(pct(0.50), 1), "p90_ms": round(pct(0.90), 1),
    "p95_ms": round(pct(0.95), 1), "p99_ms": round(pct(0.99), 1),
    "max_ms": round(lat[-1], 1) if n else 0,
}
print(json.dumps(result, ensure_ascii=False))
