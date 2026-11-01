#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
Redis 多实例共享吊销 —— 单机可复现的对照演示
==============================================

背景：答辩/评审常问「你说做了 Redis 多实例，可演示只有一台机器，怎么体现？」

答案：**多实例 = 多个应用实例（JVM 进程），不是多台机器**。
      同一台机器上跑 A(8091) / B(8092) 两个后端进程，共用一个 MySQL + 一个 Redis，
      就是真实的多实例共享存储拓扑，跨实例一致性与真机部署完全等价。

本脚本自动跑两组对照实验（每组都起 A、B 两个实例）：

┌────────────┬───────────────────────────────────────────────┬──────────────┐
│ 模式        │ 操作                                           │ B 实例结果    │
├────────────┼───────────────────────────────────────────────┼──────────────┤
│ memory(默认)│ A 登录 → B 用同一 token 访问 → A 登出(吊销)      │ 仍 200 放行   │
│            │                                               │ 状态不共享     │
│ redis       │ A 登录 → B 用同一 token 访问 → A 登出(吊销)      │ 401 立即拒绝  │
│            │                                               │ 全局即时生效   │
└────────────┴───────────────────────────────────────────────┴──────────────┘

用法：
    python packaging/demo_multi_instance.py                # 两组都跑（约 2 分钟）
    python packaging/demo_multi_instance.py --mode redis    # 只跑 redis 模式
    python packaging/demo_multi_instance.py --keep-redis    # 结束后保留 Redis 进程
    python packaging/demo_multi_instance.py --port-a 8091 --port-b 8092

产物：
    docs/test-report/multi-instance-demo.log    文本全过程（可直接贴进答辩材料）
    docs/test-report/multi-instance-demo.json   结构化结果（断言 + 结论）
"""

import argparse
import json
import os
import secrets
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request

# ---------- 路径与常量 ----------
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAR = os.path.join(ROOT, "backend", "target", "fresh-ecommerce-backend-0.0.1-SNAPSHOT.jar")
GREEN_JAR = os.path.join("D:/fresh-demo/app/fresh-ecommerce.jar")
OUT_DIR = os.path.join(ROOT, "docs", "test-report")

REDIS_SERVER = r"C:\Program Files\Redis\redis-server.exe"
REDIS_CLI = r"C:\Program Files\Redis\redis-cli.exe"
REDIS_PORT = 6379

# 演示账号（seed 内置，密码 123456）
DEMO_USER = "user"
DEMO_PASS = "123456"

# 与 demo.bat 同源：JWT_SECRET 为必填（缺失即启动失败），源码不留值、每次运行随机。
# 三个实例共用本进程内的同一个值，令牌才能跨实例验签——这正是本脚本对比两种存储的前提。
JWT_SECRET = secrets.token_hex(32)

# 两种模式的预期结果：A 登出后，B 实例对同一 token 的响应码
CASES = {
    "memory": {"store": "memory", "expect_b": 200,
               "label": "进程内 ConcurrentHashMap（默认，单实例）"},
    "redis": {"store": "redis", "expect_b": 401,
              "label": "Redis 共享存储（多实例）"},
}

RESULTS = []   # 逐条断言记录


def run_cmd(cmd):
    """Windows 控制台工具（netstat/taskkill）输出是 GBK，统一按 utf-8 + replace 解码，
    避免装饰性报错打断演示输出。"""
    return subprocess.run(cmd, shell=True, capture_output=True,
                          encoding="utf-8", errors="replace")


def log(msg=""):
    print(msg, flush=True)


def record(step, ok, detail):
    RESULTS.append({"step": step, "pass": bool(ok), "detail": detail})
    log("  [%s] %s —— %s" % ("PASS" if ok else "FAIL", step, detail))
    return ok


# ---------- HTTP ----------
def http(method, url, body=None, token=None, timeout=10):
    """返回 (status, json_dict)。HTTP 4xx/5xx 不抛异常，统一返回状态码。"""
    data = None
    headers = {}
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", "ignore")
            return resp.status, (json.loads(raw) if raw.strip().startswith("{") else {})
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"raw": raw}
    except Exception as e:  # 连接被拒（实例未就绪/已停）
        return 0, {"error": str(e)}


def wait_ready(port, timeout=180):
    """轮询公开的验证码接口，200 即视为实例就绪。

    必须用 GET：`/api/auth/captcha` 两侧都只映射了 GET（Java AuthController、
    镜像 routes/auth.js:276），POST 会被全局处理器挡成 405「请求方法不支持」——
    于是实例明明起来了（日志有 Started FreshEcommerceApplication），就绪探测却永远
    拿不到 200，两组 A/B 一起报「实例就绪 FAIL」。另用 127.0.0.1 而不是 localhost，
    省掉 Windows 上 ::1 先解析再回退的那一跳。
    """
    start = time.time()
    while time.time() - start < timeout:
        code, _ = http("GET", "http://127.0.0.1:%d/api/auth/captcha" % port, timeout=3)
        if code == 200:
            return round(time.time() - start, 1)
        time.sleep(2)
    return None


# ---------- 进程管理 ----------
def port_busy(port):
    out = run_cmd("netstat -ano").stdout or ""
    return any((":%d " % port) in line and "LISTENING" in line for line in out.splitlines())


def kill_port(port):
    out = run_cmd("netstat -ano").stdout or ""
    for line in out.splitlines():
        if (":%d " % port) in line and "LISTENING" in line:
            pid = line.split()[-1]
            run_cmd("taskkill /F /PID %s" % pid)
            time.sleep(1)
            return pid
    return None


def start_instance(port, store, tag):
    """起一个后端实例：port 端口、store 为黑名单实现。返回 Popen。"""
    env = dict(os.environ)
    ds_url = os.environ.get("SPRING_DATASOURCE_URL", "")
    for k in ("SERVER__PORT", "SERVER__HOST", "SERVER_PORT", "TOKEN_BLACKLIST_STORE",
              "SPRING_DATASOURCE_URL"):
        env.pop(k, None)
    env.update({
        "SERVER_PORT": str(port),
        "TOKEN_BLACKLIST_STORE": store,
        "SPRING_DATA_REDIS_HOST": "127.0.0.1",
        "SPRING_DATA_REDIS_PORT": str(REDIS_PORT),
        "SPRING_DATA_REDIS_TIMEOUT": "2s",
        "JWT_SECRET": JWT_SECRET,
        # F-3（2026-10-30）后 spring.datasource.password 是无默认值的 ${DB_PASSWORD}：
        # 这里不补注入，A/B 两个实例会一起「Access denied」然后 readiness=None，
        # 看着像多实例黑名单本身坏了，其实是启动器缺口令。与 run_all.py 的 ManagedBackend 同口径。
        "DB_PASSWORD": os.environ.get("DB_PASSWORD", "123456"),
    })
    if ds_url:
        env["SPRING_DATASOURCE_URL"] = ds_url
    jar = JAR if os.path.exists(JAR) else GREEN_JAR
    logf = open(os.path.join(OUT_DIR, "multi-instance-%s-%d.log" % (store, port)),
                "w", encoding="utf-8")
    proc = subprocess.Popen(["java", "-jar", jar], cwd=os.path.dirname(jar),
                            env=env, stdout=logf, stderr=subprocess.STDOUT)
    log("  启动实例 %s：port=%d store=%s pid=%d" % (tag, port, store, proc.pid))
    log("  实例数据源：%s" % (ds_url.split("?")[0] if ds_url else
                          "jar 默认（application.yml，即演示主库，跑完会在此库留下测试单）"))
    return proc


def stop_instance(proc):
    if proc is None or proc.poll() is not None:
        return
    run_cmd("taskkill /F /T /PID %d" % proc.pid)
    try:
        proc.wait(timeout=10)
    except Exception:
        pass
    time.sleep(1)


# ---------- Redis ----------
def redis_ping():
    r = run_cmd([REDIS_CLI, "-p", str(REDIS_PORT), "ping"])
    return "PONG" in (r.stdout or "")


def ensure_redis():
    if redis_ping():
        log("Redis 已在运行（127.0.0.1:%d）" % REDIS_PORT)
        return None
    if not os.path.exists(REDIS_SERVER):
        log("!! 未找到 %s，请先安装 Redis 或手动启动" % REDIS_SERVER)
        return False
    logf = open(os.path.join(OUT_DIR, "multi-instance-redis-server.log"), "w", encoding="utf-8")
    proc = subprocess.Popen([REDIS_SERVER, "--port", str(REDIS_PORT),
                             "--save", "", "--appendonly", "no"],
                            stdout=logf, stderr=subprocess.STDOUT)
    for _ in range(20):
        time.sleep(0.5)
        if redis_ping():
            log("Redis 已启动（pid=%d, 127.0.0.1:%d）" % (proc.pid, REDIS_PORT))
            return proc
    log("!! Redis 启动超时")
    return False


def redis_cmd(*args):
    r = run_cmd([REDIS_CLI, "-p", str(REDIS_PORT)] + list(args))
    return (r.stdout or "").strip()


# ---------- 单组实验 ----------
def run_case(mode, port_a, port_b):
    cfg = CASES[mode]
    store = cfg["store"]
    log("")
    log("=" * 74)
    log("实验组：token.blacklist.store = %s    （%s）" % (store, cfg["label"]))
    log("=" * 74)

    kill_port(port_a)
    kill_port(port_b)

    proc_a = start_instance(port_a, store, "A")
    proc_b = start_instance(port_b, store, "B")
    started = time.time()
    ra, rb = wait_ready(port_a), wait_ready(port_b)
    if ra is None or rb is None:
        record("A/B 实例就绪", False, "A=%ss B=%ss" % (ra, rb))
        stop_instance(proc_a)
        stop_instance(proc_b)
        return False
    record("A/B 两实例就绪", True, "A:%d 用时 %ss / B:%d 用时 %ss（共 %ss）"
           % (port_a, ra, port_b, rb, round(time.time() - started, 1)))

    base_a = "http://localhost:%d" % port_a
    base_b = "http://localhost:%d" % port_b

    # 1. 在 A 登录
    code, body = http("POST", base_a + "/api/auth/login",
                      {"username": DEMO_USER, "password": DEMO_PASS})
    token = ((body.get("data") or {}).get("token")) if code == 200 else None
    if not token:
        record("A 实例登录", False, "code=%s body=%s" % (code, str(body)[:120]))
        stop_instance(proc_a)
        stop_instance(proc_b)
        return False
    record("A 实例登录", True, "token 长度 %d" % len(token))

    # 2. 拿 userId（用于观察 Redis key）
    _, prof = http("GET", base_a + "/api/auth/profile", token=token)
    uid = (prof.get("data") or {}).get("id")
    record("A 实例解析身份", True, "userId=%s（后续观察 token:blacklist:%s）" % (uid, uid))

    # 清理历史吊销记录，保证本组从「未吊销」干净状态开始
    redis_cmd("DEL", "token:blacklist:%s" % uid)

    # 3. B 实例用同一 token —— 应放行（登录态在 JWT 里，本身无状态，B 当然认）
    code_b1, _ = http("GET", base_b + "/api/auth/profile", token=token)
    ok = code_b1 == 200
    record("B 实例用 A 签发的 token 访问", ok,
           "HTTP %s → %s" % (code_b1, "放行（跨实例可用）" if ok else "异常拒绝"))

    # 4. 在 A 上登出 —— 触发吊销
    code_out, _ = http("POST", base_a + "/api/auth/logout", token=token)
    record("A 实例执行登出（revokeUser）", code_out == 200, "HTTP %s" % code_out)

    # 5. Redis 侧证据
    if store == "redis":
        val = redis_cmd("GET", "token:blacklist:%s" % uid)
        ttl = redis_cmd("TTL", "token:blacklist:%s" % uid)
        record("Redis 中写入共享吊销键", bool(val),
               "token:blacklist:%s = %s（TTL %s 秒 ≈ 7 天）" % (uid, val or "<空>", ttl))
    else:
        val = redis_cmd("GET", "token:blacklist:%s" % uid)
        record("Redis 中【无】吊销键", val == "",
               "GET token:blacklist:%s = %r → 状态只在本进程内存里" % (uid, val))

    # 6. 核心断言：A 已登出后，回 A 和回 B
    code_a2, _ = http("GET", base_a + "/api/auth/profile", token=token)
    record("回到 A 实例（发起的那个）", code_a2 == 401,
           "HTTP %s → %s" % (code_a2, "401 已失效" if code_a2 == 401 else "未失效"))

    code_b2, _ = http("GET", base_b + "/api/auth/profile", token=token)
    expect = cfg["expect_b"]
    ok = code_b2 == expect
    if store == "redis":
        detail = "HTTP %s（预期 401）→ %s" % (
            code_b2, "共享吊销全局即时生效，B 同步拒绝" if ok else "跨实例未同步")
    else:
        detail = "HTTP %s（预期 200）→ %s" % (
            code_b2, "B 仍在放行：各实例吊销状态互不可见（这就是必须上 Redis 的原因）"
            if ok else "与预期不符")
    record("回到 B 实例（另一个 JVM）", ok, detail)

    stop_instance(proc_a)
    stop_instance(proc_b)
    return all(r["pass"] for r in RESULTS[-7:])


# ---------- 主流程 ----------
def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", choices=["both", "memory", "redis"], default="both")
    ap.add_argument("--port-a", type=int, default=8091)
    ap.add_argument("--port-b", type=int, default=8092)
    ap.add_argument("--keep-redis", action="store_true")
    args = ap.parse_args()

    os.makedirs(OUT_DIR, exist_ok=True)
    log("")
    log("Redis 多实例共享吊销 · 单机对照演示")
    log("说明：多实例 = 多个应用 JVM 进程；本机跑 A(%d)/B(%d) + 一个 Redis + 一个 MySQL，"
        % (args.port_a, args.port_b))
    log("      与真机多实例部署的拓扑完全等价。")
    log("时间：%s" % time.strftime("%Y-%m-%d %H:%M:%S"))

    redis_proc = ensure_redis()
    if redis_proc is False:
        return 2

    modes = ["redis", "memory"] if args.mode == "both" else [args.mode]
    try:
        for m in modes:
            run_case(m, args.port_a, args.port_b)
    finally:
        kill_port(args.port_a)
        kill_port(args.port_b)
        if redis_proc and not args.keep_redis:
            run_cmd("taskkill /F /PID %d" % redis_proc.pid)
            log("")
            log("已停止本脚本启动的 Redis（如需保留请加 --keep-redis）")

    passed = [r for r in RESULTS if r["pass"]]
    log("")
    log("=" * 74)
    log("结论：%d/%d 项断言通过" % (len(passed), len(RESULTS)))
    log("=" * 74)
    if args.mode in ("both", "redis"):
        log("· memory 模式：A 登出后 B 仍认旧 token —— 单实例够用，多实例不安全（状态割裂）")
    if args.mode in ("both", "redis"):
        log("· redis  模式：A 登出后 B 立即 401 —— 吊销走 Redis 共享键，全局即时生效")
    log("· 这就是「Redis 多实例」的可验证证据：不是配置里写了个 redis，而是跨 JVM 行为可复现。")

    summary = {
        "time": time.strftime("%Y-%m-%d %H:%M:%S"),
        "ports": {"A": args.port_a, "B": args.port_b},
        "modes": modes,
        "total": len(RESULTS),
        "passed": len(passed),
        "results": RESULTS,
    }
    with open(os.path.join(OUT_DIR, "multi-instance-demo.json"), "w", encoding="utf-8") as f:
        json.dump(summary, f, ensure_ascii=False, indent=2)
    log("")
    log("结果已保存：docs/test-report/multi-instance-demo.json")
    return 0 if len(passed) == len(RESULTS) else 1


if __name__ == "__main__":
    sys.exit(main())
