# -*- coding: utf-8 -*-
"""多进程压测器：突破 GIL 客户端瓶颈。

用法: python loadtest_mp.py <host:port[,host:port2...]> <procs> <threads_per_proc> <seconds> [path]
输出: 合并后的 QPS、延迟分位数、错误数
"""
import http.client, sys, time, statistics, json, threading
import multiprocessing as mp

def run_proc(args, q):
    backends, nthreads, duration, path = args
    lat, errs = [], [0]
    threads = []
    per = len(backends)
    for t in range(nthreads):
        th = threading.Thread(target=_worker, args=(backends[t % per], duration, path, lat, errs))
        th.start(); threads.append(th)
    for th in threads: th.join()
    q.put((lat, errs[0]))

def _worker(backend, duration, path, lat, errs):
    h, p = backend
    conn = http.client.HTTPConnection(h, p, timeout=10)
    deadline = time.time() + duration
    while time.time() < deadline:
        t0 = time.perf_counter()
        try:
            conn.request("GET", path)
            r = conn.getresponse()
            r.read()
            if r.status == 200:
                lat.append((time.perf_counter() - t0) * 1000)
            else:
                errs[0] += 1
        except Exception:
            errs[0] += 1
            try: conn.close()
            except Exception: pass
            conn = http.client.HTTPConnection(h, p, timeout=10)
    try: conn.close()
    except Exception: pass

if __name__ == "__main__":
    backends = [(h, int(p)) for h, p in (b.split(":") for b in sys.argv[1].split(","))]
    procs, nthreads, duration = int(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4])
    path = sys.argv[5] if len(sys.argv) > 5 else "/api/products?page=1&size=10"

    q = mp.Queue()
    args = (backends, nthreads, duration, path)
    ps = [mp.Process(target=run_proc, args=(args, q)) for _ in range(procs)]
    t0 = time.time()
    for p in ps: p.start()
    lat, errs = [], 0
    for _ in ps:
        l, e = q.get(); lat.extend(l); errs += e
    for p in ps: p.join()
    wall = time.time() - t0

    lat.sort(); n = len(lat)
    pct = lambda f: lat[min(n - 1, int(n * f))] if n else 0
    print(json.dumps({
        "target": ",".join("%s:%d" % b for b in backends) + path,
        "procs": procs, "threads_each": nthreads, "duration_s": round(wall, 1),
        "requests_ok": n, "errors": errs,
        "qps": round(n / wall, 1), "avg_ms": round(statistics.mean(lat), 1) if n else 0,
        "p50_ms": round(pct(.5), 1), "p90_ms": round(pct(.9), 1),
        "p95_ms": round(pct(.95), 1), "p99_ms": round(pct(.99), 1),
        "max_ms": round(lat[-1], 1) if n else 0,
    }, ensure_ascii=False))
