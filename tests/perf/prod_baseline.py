# -*- coding: utf-8 -*-
"""生产环境只读压测器（零三方依赖，仅标准库）。

与 tmp_lattice/loadtest_mp.py 的区别：
  1. 支持 HTTPS（生产站点经 CDN + 隧道回源，必须走 TLS）；
  2. 有独立的预热阶段，预热期数据不计入统计（JIT 未热的首跑会严重低估容量）；
  3. 输出状态码分布与错误类型分布，便于区分「限流」「网关错误」与「应用错误」；
  4. 分级加压 + 每级之间留恢复间隔，避免把上一级的尾延迟带进下一级。

用法：
    python prod_baseline.py --base https://www.example.com \
        --path "/api/products?page=1&size=10" \
        --levels 5,10,20 --seconds 30 --warmup 8

输出：每个压力级别一行 JSON，最后一行汇总数组。
"""
import argparse
import http.client
import json
import ssl
import statistics
import sys
import threading
import time
from collections import Counter
from urllib.parse import urlsplit


def _worker(scheme, host, port, path, deadline, warm_deadline, samples, errors, statuses, lock):
    """单个工作线程：短连接循环请求，直到 deadline。预热期的样本不落库。"""
    ctx = ssl.create_default_context() if scheme == "https" else None
    conn = None
    while time.time() < deadline:
        try:
            if conn is None:
                conn = (http.client.HTTPSConnection(host, port, timeout=10, context=ctx)
                        if scheme == "https" else
                        http.client.HTTPConnection(host, port, timeout=10))
            t0 = time.perf_counter()
            conn.request("GET", path, headers={"User-Agent": "xianda-perf-baseline/1.0",
                                               "Accept-Encoding": "gzip"})
            resp = conn.getresponse()
            resp.read()
            cost = (time.perf_counter() - t0) * 1000
            with lock:
                statuses[resp.status] += 1
                if resp.status == 200 and time.time() >= warm_deadline:
                    samples.append(cost)
        except Exception as exc:  # 连接层异常：短连接复用失败后必须重建
            with lock:
                errors[type(exc).__name__] += 1
            try:
                if conn:
                    conn.close()
            except Exception:
                pass
            conn = None
    try:
        if conn:
            conn.close()
    except Exception:
        pass


def percentile(sorted_values, fraction):
    if not sorted_values:
        return 0.0
    idx = min(len(sorted_values) - 1, int(len(sorted_values) * fraction))
    return round(sorted_values[idx], 1)


def run_level(base, path, threads, seconds, warmup):
    parts = urlsplit(base)
    scheme = parts.scheme or "https"
    host = parts.hostname
    port = parts.port or (443 if scheme == "https" else 80)

    samples, errors, statuses = [], Counter(), Counter()
    lock = threading.Lock()
    start = time.time()
    deadline = start + warmup + seconds
    warm_deadline = start + warmup

    pool = [threading.Thread(target=_worker, daemon=True,
                             args=(scheme, host, port, path, deadline, warm_deadline,
                                   samples, errors, statuses, lock))
            for _ in range(threads)]
    for th in pool:
        th.start()
    for th in pool:
        th.join()

    samples.sort()
    measured = max(1.0, (time.time() - (start + warmup)))
    total_ok = len(samples)
    total_err = sum(errors.values()) + sum(v for k, v in statuses.items() if k != 200)
    return {
        "concurrency": threads,
        "seconds": seconds,
        "requests_ok": total_ok,
        "qps": round(total_ok / seconds, 1),
        "errors": total_err,
        "error_detail": dict(errors),
        "status": dict(statuses),
        "avg_ms": round(statistics.mean(samples), 1) if samples else 0.0,
        "p50_ms": percentile(samples, 0.50),
        "p90_ms": percentile(samples, 0.90),
        "p95_ms": percentile(samples, 0.95),
        "p99_ms": percentile(samples, 0.99),
        "max_ms": round(samples[-1], 1) if samples else 0.0,
        "wall_s": round(measured, 1),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", required=True, help="站点根地址，如 https://www.example.com")
    ap.add_argument("--path", default="/api/products?page=1&size=10")
    ap.add_argument("--levels", default="5,10,20", help="并发级别，逗号分隔")
    ap.add_argument("--seconds", type=int, default=30, help="每级正式计时秒数")
    ap.add_argument("--warmup", type=int, default=8, help="每级预热秒数（不计入统计）")
    ap.add_argument("--gap", type=int, default=5, help="级别之间的恢复间隔秒数")
    args = ap.parse_args()

    levels = [int(x) for x in args.levels.split(",") if x.strip()]
    results = []
    for i, c in enumerate(levels):
        if i > 0 and args.gap:
            time.sleep(args.gap)
        sys.stderr.write("[perf] 并发 %d 起跑（预热 %ds + 计时 %ds）\n" % (c, args.warmup, args.seconds))
        sys.stderr.flush()
        r = run_level(args.base, args.path, c, args.seconds, args.warmup)
        r["target"] = args.base + args.path
        results.append(r)
        print(json.dumps(r, ensure_ascii=False))
        sys.stdout.flush()

    print(json.dumps({"summary": results}, ensure_ascii=False))


if __name__ == "__main__":
    main()
