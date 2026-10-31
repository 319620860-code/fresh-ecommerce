# -*- coding: utf-8 -*-
"""runtime.env 加载器回归：守住 web-preview/server.js 里「文件注入 + 进程环境优先」两条判据。

为什么需要：加载器必须在 lib/* 被 require 之前跑完（那些模块在文件顶层读 process.env），
一旦有人把 require 挪到它上面，注入会静默失效、线上配置面直接归零且没有任何报错。

用法：python tests/runtime_env_probe.py            # 自动起隔离实例，跑完自清理
退出码：0=全部 PASS；1=有 FAIL
"""
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
PREVIEW = os.path.join(ROOT, "web-preview")
SERVER = os.path.join(PREVIEW, "server.js")
ENVFILE = os.path.join(PREVIEW, "runtime.env")
PORT = int(os.environ.get("RTE_PROBE_PORT", "3141"))
URL = "http://127.0.0.1:%d/api/internal/alerts/dispatch" % PORT
FILE_TOKEN = "file-token-0123456789abcdef"
EXT_TOKEN = "external-token-0123456789ab"


def post(token):
    req = urllib.request.Request(URL, data=b"{}", method="POST")
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("x-alert-token", token)
    try:
        with urllib.request.urlopen(req, timeout=8) as r:
            return r.status, r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")


def start(extra_env):
    env = dict(os.environ)
    env.pop("ALERT_INTERNAL_TOKEN", None)
    env.update({"PORT": str(PORT), "PERSIST": "0", "QUIET": "1",
                "STATE_DIR": tempfile.mkdtemp(prefix="rte-state-")})
    env.update(extra_env)
    proc = subprocess.Popen(["node", SERVER], cwd=PREVIEW, env=env,
                            stdout=subprocess.DEVNULL, stderr=subprocess.STDOUT)
    for _ in range(80):
        if proc.poll() is not None:
            raise RuntimeError("实例提前退出，退出码 %s" % proc.returncode)
        try:
            urllib.request.urlopen("http://127.0.0.1:%d/" % PORT, timeout=2).read()
            return proc
        except Exception:
            time.sleep(0.5)
    proc.kill()
    raise RuntimeError("40 秒内未就绪")


def main():
    if not os.path.exists(SERVER):
        print("FAIL 找不到 %s" % SERVER)
        return 1
    checks = []
    proc = None
    try:
        if os.path.exists(ENVFILE):
            os.remove(ENVFILE)
        proc = start({})
        code0, body0 = post(None)
        checks.append(("无 runtime.env 时内部通道视为未启用", code0 == 401 and "未启用" in body0))
        proc.kill()
        proc.wait()
        time.sleep(1.2)

        with open(ENVFILE, "w", encoding="utf-8", newline="\n") as f:
            f.write("# 回归探针写入\nALERT_INTERNAL_TOKEN=%s\n" % FILE_TOKEN)
        proc = start({})
        code, body = post(None)
        checks.append(("文件里的令牌被注入并参与校验", code == 401 and "无效" in body))
        code2, _ = post(FILE_TOKEN)
        checks.append(("带文件令牌可通过鉴权", code2 == 200))
        proc.kill()
        proc.wait()
        time.sleep(1.2)

        proc = start({"ALERT_INTERNAL_TOKEN": EXT_TOKEN})
        _, bodyF = post(FILE_TOKEN)
        codeE, _ = post(EXT_TOKEN)
        checks.append(("进程环境同名值优先于文件", "无效" in bodyF and codeE == 200))
    finally:
        if proc is not None and proc.poll() is None:
            proc.kill()
            proc.wait()
        if os.path.exists(ENVFILE):
            os.remove(ENVFILE)

    bad = 0
    print("=" * 60)
    for name, ok in checks:
        print("  %-40s %s" % (name, "PASS" if ok else "FAIL"))
        bad += 0 if ok else 1
    print("=" * 60)
    print("  探针文件已清理：%s" % (not os.path.exists(ENVFILE)))
    print("  结论：%s" % ("全部 PASS" if not bad else "%d 条 FAIL" % bad))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
