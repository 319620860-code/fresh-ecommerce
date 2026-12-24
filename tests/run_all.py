#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
鲜达生鲜 · 统一回归入口（run_all.py）

按《系统化测试与回归方案》第三节的分层体系编排既有测试资产，一条命令复跑：

    python tests/run_all.py --tier L0          # 冒烟：52 断言 + 16 UI 流程（约 10 分钟）
    python tests/run_all.py --tier L1          # 核心：274 断言 + 16 UI 流程（约 30 分钟）
    python tests/run_all.py --tier L2          # 全量：520 断言 + 16 UI 流程 + 全站遍历 + 截图 + 多实例（约 25 分钟）

能力：
  1. 分层编排：套件组合见 SUITES，全部复用 tests/ 与 packaging/ 下既有脚本，不新写断言；
  2. 前置条件：启动前健康检查（--base）；需要时灌种子数据（--seed，内部调 seed.bat auto）；
     可选的「自管后端」模式（--start-backend）：由本脚本按 ORDER_THROTTLE_SECONDS 拉起
     后端实例，结束后自动回收，避免手工起停与场景间配置串味；
  3. 双判据：既看进程退出码，也解析各脚本末尾的「PASS n / FAIL m」汇总行——
     refund_e2e / p1_lifecycle_e2e / p2_gap_e2e 等脚本历史上有「失败也退 0」的情况，
     已于 2026-10-28 统一在 __main__ 收口按 FAIL 非 0 退出，双判据保留以防回退；
  4. 结果留痕：每个套件一份日志 + 一份 summary.json，落盘
     docs/test-report/runs/<时间戳>-<层级>/，可用 --save-baseline 存入基线目录；
  5. 失败通知：--notify 时把汇总交给 tests/notify.py 投递到告警中心（站内信 + 邮件）。

退出码：0=全部通过；1=存在失败套件；2=用法/环境错误（如后端不可达、node 缺失）。
"""

import argparse
import datetime as _dt
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import time
import urllib.request

PROJECT_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPORT_DIR = os.path.join(PROJECT_ROOT, "docs", "test-report")

# 自管后端的签名密钥：外部已设则尊重，否则每次运行随机（源码不留值）。
# 同一次运行内所有后端实例共用，跨实例令牌才能互认。
RUN_JWT_SECRET = os.environ.get("JWT_SECRET") or secrets.token_hex(32)
RUNS_DIR = os.path.join(REPORT_DIR, "runs")
BASELINE_DIR = os.path.join(REPORT_DIR, "baseline")

# ---------------------------------------------------------------------------
# 套件注册表：kind 决定用什么运行时；parse 决定怎么从输出里取结论
# ---------------------------------------------------------------------------
# parse 说明：
#   py_summary —— 解析最后一个「PASS=46  FAIL=0」/「PASS 46 / FAIL 0」汇总行
#   ui_flows   —— 解析「流程：PASS=13 FAIL=0 控制台错误=0」（JS 错误也算失败）
#   ui_sweep   —— 解析「汇总：页面 N，异常页 M，…」（异常页>0 即失败）
#   shots      —— 解析「截图完成：N 张 / 页面级错误合计：M」（M>0 即失败）
#   exit_only  —— 只信退出码（自身有 JSON 结果落盘）
SUITES = {
    # ---- L0 冒烟 ----
    "api_e2e": dict(path="tests/api_e2e.py", kind="python", parse="py_summary", timeout=600),
    "ui_flows": dict(path="tests/ui_flows.cjs", kind="node", parse="ui_flows", timeout=600),
    # ---- L1 核心 ----
    "scenario_business": dict(path="tests/scenario_business.py", kind="python", parse="py_summary", timeout=1800),
    "auth_register_captcha": dict(path="tests/auth_register_captcha.py", kind="python", parse="py_summary", timeout=900),
    "refund_e2e": dict(path="tests/refund_e2e.py", kind="python", parse="py_summary", timeout=900),
    "p1_lifecycle_e2e": dict(path="tests/p1_lifecycle_e2e.py", kind="python", parse="py_summary", timeout=1200),
    "p10_card_key_e2e": dict(path="tests/p10_card_key_e2e.py", kind="python", parse="py_summary", timeout=600),
    "scenario_throttle": dict(path="tests/scenario_throttle.py", kind="python", parse="py_summary", timeout=300),
    "probe_cancel_rollback": dict(path="tests/probe_cancel_rollback.py", kind="python", parse="py_summary", timeout=300),
    # ---- L2 全量 ----
    "p2_gap_e2e": dict(path="tests/p2_gap_e2e.py", kind="python", parse="py_summary", timeout=1200),
    "p3_capability_e2e": dict(path="tests/p3_capability_e2e.py", kind="python", parse="py_summary", timeout=1200),
    "rider_capacity_e2e": dict(path="tests/rider_capacity_e2e.py", kind="python", parse="py_summary", timeout=600),
    # 2026-11-01 批量落地的能力：Java 侧「超时必赔 / 工单超时自动同意 / 到货提醒 / 绿色账本口径」专项
    "sla_ticket_arrival_green_e2e": dict(path="tests/sla_ticket_arrival_green_e2e.py", kind="python",
                                         parse="py_summary", timeout=900),
    # 2026-11-01 第二批：供应商履约评分 / 报损原因与损耗结构 / 两级效期预警（Java 侧接口判据）
    "supplier_loss_expiry_e2e": dict(path="tests/supplier_loss_expiry_e2e.py", kind="python",
                                     parse="py_summary", timeout=900),
    # 镜像侧同四项 + 供应商记分卡、损耗结构的 check（各自起 PERSIST=0 临时实例，不碰演示数据）
    "sla_freight_compensate_check": dict(path="tests/sla_freight_compensate_check.cjs", kind="node",
                                         parse="py_summary", timeout=300),
    "aftersale_auto_approve_check": dict(path="tests/aftersale_auto_approve_check.cjs", kind="node",
                                         parse="py_summary", timeout=300),
    "arrival_reminder_check": dict(path="tests/arrival_reminder_check.cjs", kind="node",
                                   parse="py_summary", timeout=300),
    "green_ledger_scope_check": dict(path="tests/green_ledger_scope_check.cjs", kind="node",
                                     parse="py_summary", timeout=300),
    "supplier_scorecard_check": dict(path="tests/supplier_scorecard_check.cjs", kind="node",
                                     parse="py_summary", timeout=300),
    "loss_structure_check": dict(path="tests/loss_structure_check.cjs", kind="node",
                                 parse="py_summary", timeout=300),
    "expiry_two_tier_check": dict(path="tests/expiry_two_tier_check.cjs", kind="node",
                                  parse="py_summary", timeout=300),
    # 2026-11-02 节气秒杀来源（d18）：同一套断言分别打 Java 与镜像，两侧必须给同一答案
    "solar_term_seckill_e2e": dict(path="tests/solar_term_seckill_e2e.py", kind="python",
                                   parse="py_summary", timeout=600),
    "solar_term_source_check": dict(path="tests/solar_term_source_check.cjs", kind="node",
                                    parse="py_summary", timeout=300),
    # 消费者端节气专场页的浏览器实测（页头读数/角标/三处入口/无 4xx），BASE 指向被测后端
    "solar_term_ui_verify": dict(path="tests/solar_term_ui_verify.cjs", kind="node",
                                 parse="py_summary", timeout=600),
    # 2026-11-03 活动域可寻址/可分享/可投放三件套（对标实测的缺口）：
    # 深链分享文案——编排器给的 BASE 是真后端时，这一条就验的是 Java SpaMetaController 那一侧
    "spa_share_meta_check": dict(path="tests/spa_share_meta_check.cjs", kind="node",
                                 parse="py_summary", timeout=300),
    # 高德地图渲染回归：CSP 必须放行 'unsafe-eval' 且真实建图 canvas 非 0×0
    # （2026-12-18 底图空白事故：CSP 拦 AMap 2.0 WebGL 模块，当时被“SDK 噪音过滤”掩盖）
    "amap_csp_check": dict(path="tests/amap_csp_check.cjs", kind="node",
                           parse="py_summary", timeout=180),
    # 渠道落库与商家读数（脚本自带隔离实例 3171，PERSIST=0，不写演示数据）
    "traffic_source_check": dict(path="tests/traffic_source_check.cjs", kind="node",
                                 parse="py_summary", timeout=300),
    # 场次/盲盒/商品深链 + 切场回写地址 + 登录回跳与开放重定向的浏览器实测（Edge headless）
    "promotion_deeplink_verify": dict(path="tests/promotion_deeplink_verify.cjs", kind="node",
                                      parse="py_summary", timeout=1500),
    # SEO 收口：/scan?barcode= 参数化、/brand-hall?shop= 深链、robots/sitemap 两侧同口径
    "seo_extras_check": dict(path="tests/seo_extras_check.cjs", kind="node",
                             parse="py_summary", timeout=300),
    # 损耗机制指标（临期去化率/报废率）刻意**不在镜像侧实现**：它依赖批次归属流水，
    # 而演示镜像的下单主链不写批次、报废流水也不带 batchId，只能做商品级近似——
    # 为演示效果在两套实现里种下"同一指标两种算法"不值，该指标只由真后端提供。
    "p24_boolean_coercion_e2e": dict(path="tests/p24_boolean_coercion_e2e.py", kind="python", parse="py_summary", timeout=600),
    # 全站逐按钮遍历 29 页，每页都要等 networkidle + 逐个点击 450ms，实测约 16 分钟
    "ui_sweep": dict(path="tests/ui_sweep.cjs", kind="node", parse="ui_sweep", timeout=1800),
    "shots_full_sweep": dict(path="tests/shots_full_sweep.cjs", kind="node", parse="shots", timeout=900),
    "demo_multi_instance": dict(path="packaging/demo_multi_instance.py", kind="python", parse="exit_only", timeout=900),
}

TIERS = {
    "L0": ["api_e2e", "ui_flows"],
    "L1": ["api_e2e", "ui_flows", "scenario_business", "auth_register_captcha",
           "refund_e2e", "p1_lifecycle_e2e", "p10_card_key_e2e", "scenario_throttle", "probe_cancel_rollback"],
    "L2": ["api_e2e", "ui_flows", "scenario_business", "auth_register_captcha",
           "refund_e2e", "p1_lifecycle_e2e", "p10_card_key_e2e", "scenario_throttle", "probe_cancel_rollback",
           "p2_gap_e2e", "p3_capability_e2e", "rider_capacity_e2e",
           "sla_ticket_arrival_green_e2e", "supplier_loss_expiry_e2e",
           "expiry_two_tier_check", "sla_freight_compensate_check",
           "aftersale_auto_approve_check", "arrival_reminder_check", "green_ledger_scope_check",
           "supplier_scorecard_check", "loss_structure_check",
           "solar_term_seckill_e2e", "solar_term_source_check", "solar_term_ui_verify",
           "spa_share_meta_check", "amap_csp_check", "traffic_source_check", "promotion_deeplink_verify", "seo_extras_check",

           "p24_boolean_coercion_e2e",
           "ui_sweep", "shots_full_sweep", "demo_multi_instance"],
}

# scenario_throttle 依赖默认频控（10 秒窗口）；频控关闭时它必然失败，此时自动跳过并提示
THROTTLE_SENSITIVE = "scenario_throttle"

RE_PY_SUMMARY = re.compile(r"PASS[=\s]+(\d+)[^\d]+FAIL[=\s]+(\d+)")
RE_UI_FLOWS = re.compile(r"流程：PASS=(\d+)\s+FAIL=(\d+)\s+控制台错误=(\d+)")
RE_UI_SWEEP = re.compile(r"汇总：页面\s*(\d+)，异常页\s*(\d+)")
RE_SHOTS = re.compile(r"截图完成：(\d+)\s*张")
RE_SHOTS_ERR = re.compile(r"页面级错误合计：(\d+)")

# Windows 控制台默认 GBK，进度符号 ▶ 与部分中文会直接抛 UnicodeEncodeError 终止整轮回归；
# 统一切到 UTF-8 + replace，保证「日志难看」而不是「测试跑不起来」。
for _stream in (sys.stdout, sys.stderr):
    try:
        if (_stream.encoding or "").lower() not in ("utf-8", "utf8"):
            _stream.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass


def log(msg=""):
    print(msg, flush=True)


def c(text, code):
    return "\033[%sm%s\033[0m" % (code, text) if sys.stdout.isatty() else text


def decode_output(raw):
    """Windows 下脚本输出可能是 GBK，也可能是 UTF-8；两种都尝试。"""
    for enc in ("utf-8", "gbk"):
        try:
            return raw.decode(enc)
        except UnicodeDecodeError:
            continue
    return raw.decode("utf-8", errors="replace")


ANSI_RE = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")


def strip_ansi(s):
    """去掉 ANSI 转义（如 \x1b[32m / \x1b[31m / \x1b[0m）。

    部分套件（refund_e2e、p1_lifecycle_e2e）的汇总行带颜色码，而其中的
    数字（[32m 的 32、[31m 的 31、[0m 的 0）会卡死 RE_PY_SUMMARY 的 [^\\d]+
    段，导致 PASS/FAIL 计数解析失败、进而掩盖真实失败。解析前先剥离。"""
    return ANSI_RE.sub("", s)


def now_stamp():
    return _dt.datetime.now().strftime("%Y%m%d-%H%M%S")


# ---------------------------------------------------------------------------
# 前置条件
# ---------------------------------------------------------------------------
def http_ok(url, timeout=4):
    try:
        with urllib.request.urlopen(url, timeout=timeout) as resp:
            return 200 <= resp.status < 400
    except Exception:
        return False


def wait_healthy(base, attempts=45, interval=2.0):
    """健康检查：公开商品列表即可，无需登录。"""
    url = base.rstrip("/") + "/api/products?page=1&size=1"
    for i in range(1, attempts + 1):
        if http_ok(url):
            return True
        if i % 5 == 0:
            log("    …健康检查重试 %d/%d（%s）" % (i, attempts, url))
        time.sleep(interval)
    return False


def find_backend_jar():
    target = os.path.join(PROJECT_ROOT, "backend", "target")
    if not os.path.isdir(target):
        return None
    jars = [f for f in os.listdir(target) if f.endswith(".jar") and "sources" not in f]
    if not jars:
        return None
    jars.sort(key=lambda f: os.path.getmtime(os.path.join(target, f)), reverse=True)
    return os.path.join(target, jars[0])


class ManagedBackend:
    """--start-backend：按场景环境变量拉起后端，结束后整树回收。"""

    def __init__(self, port, throttle_seconds):
        self.port = port
        self.throttle = throttle_seconds
        self.proc = None
        self.log_path = os.path.join(REPORT_DIR, "runs", ".managed-backend.log")

    def start(self):
        jar = find_backend_jar()
        if not jar:
            log(c("  [错误] backend/target 下没有可执行的 jar，请先 mvn package", "31"))
            return False
        env = dict(os.environ)
        env["SERVER_PORT"] = str(self.port)
        env["ORDER_THROTTLE_SECONDS"] = str(self.throttle)
        # 回归后端不继承 shell 里残留的生产支付密钥（ALIPAY_* / WECHATPAY_*）：
        # 否则支付宝真实通道会被判定 enabled 并排第一，支付弹窗停在扫码页、无「模拟支付成功」，
        # ui_flows 的支付→商家发货→确认收货→评价会连锁假红（2026-12-18 实测）。
        # 线上由 systemd 独立注入密钥，不受此处影响。
        for _k in list(env):
            if _k.startswith(("ALIPAY_", "WECHATPAY_", "SMS_TENCENT_", "SMS_CLOUD_", "DASHSCOPE_")):
                env.pop(_k, None)
        # 大模型 / AI 修图同样按次计费：残留 AI_API_KEY 会让智能文案、主图修图走真实额度。
        # 回归只验证链路与降级，不消耗生产调用次数（与支付密钥同一条规避原则）。
        env.pop("AI_API_KEY", None)
        env.pop("AI_API_BASE", None)
        # 即使将来有人只注入部分微信支付变量，也强制走 mock 建单，避免真实下单
        env["WECHATPAY_FORCE_MOCK"] = "true"
        env["IMAGE_PROVIDER"] = "local"
        env["EMAIL_PROVIDER"] = "mock"
        # 回归固定短信 mock + 演示回显：shell 里残留 SMS_PROVIDER=cloud 时后端会走
        # CloudServiceSmsService（云端生成验证码，脚本拿不到码），auth_register_captcha
        # 等整套会失败；这里强制覆盖，不受外部环境影响。
        env["SMS_PROVIDER"] = "mock"
        env["SMS_ECHO_CODE"] = "true"
        # 上传目录对齐 start.bat（其工作目录是 backend/，默认 ./uploads 即 backend/uploads）：
        # 编排器 cwd 是项目根，若不指定会解析到根 uploads/（缺 AI 修图等商品图 → /products 404）。
        env.setdefault("UPLOAD_DIR", os.path.join(PROJECT_ROOT, "backend", "uploads"))
        env.setdefault("JWT_SECRET", RUN_JWT_SECRET)
        # F-3（2026-10-30）把 application.yml 的 spring.datasource.password 改成无默认值的
        # ${DB_PASSWORD}，start.bat / start.sh / ci.yml 都补了注入，只有这里漏了 ——
        # 不补的话自管后端起不来（Access denied for user 'root'@'localhost'）。
        env.setdefault("DB_PASSWORD", "123456")
        os.makedirs(os.path.dirname(self.log_path), exist_ok=True)
        logf = open(self.log_path, "w", encoding="utf-8", errors="replace")
        ds = os.environ.get("SPRING_DATASOURCE_URL", "")
        log("  · 拉起后端 %s（端口 %d，ORDER_THROTTLE_SECONDS=%d，SMS_PROVIDER=mock + SMS_ECHO_CODE=true）"
            % (os.path.basename(jar), self.port, self.throttle))
        log("  · 该后端数据源：%s" % (ds.split("?")[0] if ds else
            "jar 默认（application.yml，即演示主库 fresh_ecommerce，跑完会在主库留测试单）"))
        self.proc = subprocess.Popen(
            ["java", "-jar", jar], cwd=PROJECT_ROOT, env=env,
            stdout=logf, stderr=subprocess.STDOUT,
        )
        return True

    def stop(self):
        if not self.proc:
            return
        log("  · 回收自管后端（PID %s）" % self.proc.pid)
        if os.name == "nt":
            subprocess.run(["taskkill", "/F", "/T", "/PID", str(self.proc.pid)],
                           capture_output=True)
        else:
            self.proc.terminate()
        self.proc = None


def run_seed():
    """灌种子数据（seed.bat auto：无交互）。返回是否成功。"""
    bat = os.path.join(PROJECT_ROOT, "seed.bat")
    if os.name != "nt" or not os.path.exists(bat):
        log(c("  [跳过] 当前环境不支持自动执行 seed.bat（仅 Windows 提供）", "33"))
        return True
    log("  · 执行 seed.bat auto（重置演示数据）")
    r = subprocess.run(["cmd", "/c", bat, "auto"], cwd=PROJECT_ROOT,
                       capture_output=True, timeout=600)
    if r.returncode != 0:
        log(c("  [警告] seed.bat 退出码 %d：%s" % (r.returncode, decode_output(r.stdout)[-300:]), "33"))
        return False
    return True


# ---------------------------------------------------------------------------
# 套件执行与结果解析
# ---------------------------------------------------------------------------
def parse_suite_result(kind, parse, text, exit_code):
    """返回 (passed, failed, extra)。无法解析时 passed/failed 为 None，仅信退出码。"""
    passed = failed = None
    extra = {}
    if parse == "py_summary":
        matches = RE_PY_SUMMARY.findall(text)
        if matches:
            passed, failed = int(matches[-1][0]), int(matches[-1][1])
    elif parse == "ui_flows":
        m = None
        for m in RE_UI_FLOWS.finditer(text):
            pass
        if m:
            passed, failed = int(m.group(1)), int(m.group(2))
            extra["console_errors"] = int(m.group(3))
    elif parse == "ui_sweep":
        m = None
        for m in RE_UI_SWEEP.finditer(text):
            pass
        if m:
            extra["pages"] = int(m.group(1))
            extra["abnormal_pages"] = int(m.group(2))
            failed = extra["abnormal_pages"]
            passed = max(extra["pages"] - extra["abnormal_pages"], 0)
    elif parse == "shots":
        ms = RE_SHOTS.findall(text)
        me = RE_SHOTS_ERR.findall(text)
        if ms:
            extra["shots"] = int(ms[-1])
            extra["page_errors"] = int(me[-1]) if me else 0
            failed = extra["page_errors"]
            passed = extra["shots"] - extra["page_errors"]
    # exit_only：什么都不解析
    return passed, failed, extra


def run_suite(name, meta, run_dir, base, env_extra):
    script = os.path.join(PROJECT_ROOT, meta["path"])
    if not os.path.exists(script):
        return dict(name=name, path=meta["path"], kind=meta["kind"], exit_code=None,
                    verdict="ERROR", error="脚本不存在: " + meta["path"],
                    duration_sec=0.0, log=None)
    cmd = [sys.executable, script] if meta["kind"] == "python" else ["node", script]
    env = dict(os.environ)
    # 与后端对齐：测试固定短信 mock + 回显，避免 shell 残留 SMS_PROVIDER=cloud 影响脚本
    env["SMS_PROVIDER"] = "mock"
    env["SMS_ECHO_CODE"] = "true"
    # 本机 Python 环境会带上 __COMPAT_LAYER=RunAsAdmin，Edge 在该兼容层下静默拒绝启动
    # （launch 直接报 "Target page, context or browser has been closed"），必须摘掉再交给 node
    env.pop("__COMPAT_LAYER", None)
    # Windows 控制台默认 GBK：子进程打印 ¥/箭头等字符会抛 UnicodeEncodeError 中途崩溃
    env["PYTHONIOENCODING"] = "utf-8"
    env["PYTHONUTF8"] = "1"
    env["BASE"] = base
    # 套件读目标地址历史上分三口径（--base / BASE / BASE_URL），编排器只发 BASE 时
    # 认 BASE_URL 的套件会静默打回默认后端，测的就不是 --base 指定的那个实例。两个名字都发。
    env["BASE_URL"] = base
    if env_extra:
        env.update(env_extra)

    log("  ▶ %s（%s）" % (name, meta["path"]))
    started = time.time()
    try:
        proc = subprocess.run(cmd, cwd=PROJECT_ROOT, env=env, timeout=meta["timeout"],
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        raw, exit_code, timed_out = proc.stdout, proc.returncode, False
    except subprocess.TimeoutExpired as e:
        raw, exit_code, timed_out = e.stdout or b"", None, True
    duration = time.time() - started

    text = decode_output(raw)
    text = strip_ansi(text)  # 剥离 ANSI 颜色码，避免干扰汇总行正则解析（见 strip_ansi）
    log_name = name + ".log"
    with open(os.path.join(run_dir, log_name), "w", encoding="utf-8", errors="replace") as f:
        f.write(text)
    # 控制台回显：只回显汇总相关行，避免刷屏；完整输出在日志文件
    tail = [ln for ln in text.splitlines()
            if re.search(r"PASS|FAIL|结果|汇总|流程：|截图完成|错误|ERROR|Error", ln)]
    for ln in tail[-12:]:
        log("    " + ln.rstrip())

    if timed_out:
        return dict(name=name, path=meta["path"], kind=meta["kind"], exit_code=None,
                    verdict="FAIL", error="超时（>%ds）" % meta["timeout"],
                    duration_sec=round(duration, 1), log=log_name)

    passed, failed, extra = parse_suite_result(meta["kind"], meta["parse"], text, exit_code)
    ok = (exit_code == 0) and (failed is None or failed == 0) \
        and (extra.get("console_errors", 0) == 0)
    verdict = "PASS" if ok else "FAIL"
    return dict(name=name, path=meta["path"], kind=meta["kind"], exit_code=exit_code,
                pass_count=passed, fail_count=failed, extra=extra, verdict=verdict,
                duration_sec=round(duration, 1), log=log_name)


# ---------------------------------------------------------------------------
# 主流程
# ---------------------------------------------------------------------------
def main():
    ap = argparse.ArgumentParser(
        description="鲜达生鲜统一回归入口：--tier L0|L1|L2")
    ap.add_argument("--tier", required=True, choices=["L0", "L1", "L2"],
                    help="回归层级：L0 冒烟 / L1 核心 / L2 全量")
    ap.add_argument("--base", default=os.environ.get("BASE", "http://localhost:8081"),
                    help="后端地址（默认 http://localhost:8081）")
    ap.add_argument("--seed", action="store_true",
                    help="跑之前先执行 seed.bat auto 重置演示数据")
    ap.add_argument("--start-backend", action="store_true",
                    help="由本脚本拉起后端实例（backend/target 最新 jar），结束后回收")
    ap.add_argument("--port", type=int, default=8081, help="自管后端端口（默认 8081）")
    ap.add_argument("--throttle", type=int, default=10,
                    help="自管后端的 ORDER_THROTTLE_SECONDS（默认 10=生产默认；0=关闭）")
    ap.add_argument("--skip-ui", action="store_true",
                    help="跳过 node/UI 套件（无 playwright 环境用）")
    ap.add_argument("--only", default="",
                    help="只跑指定套件，逗号分隔（如 api_e2e,scenario_business）")
    ap.add_argument("--save-baseline", action="store_true",
                    help="把本次汇总存入 docs/test-report/baseline/ 供 compare_baseline.py 对比")
    ap.add_argument("--notify", action="store_true",
                    help="存在失败时调用 tests/notify.py 投递告警")
    args = ap.parse_args()

    # ---- 套件清单 ----
    names = list(TIERS[args.tier])
    if args.only:
        wanted = [s.strip() for s in args.only.split(",") if s.strip()]
        unknown = [s for s in wanted if s not in SUITES]
        if unknown:
            log(c("[错误] 未知套件：%s（可用：%s）" % (", ".join(unknown), ", ".join(SUITES)), "31"))
            return 2
        names = [n for n in names if n in wanted]
    if args.skip_ui:
        names = [n for n in names if SUITES[n]["kind"] != "node"]
    if not names:
        log(c("[错误] 过滤后没有可执行的套件", "31"))
        return 2
    if args.throttle == 0 and THROTTLE_SENSITIVE in names:
        names.remove(THROTTLE_SENSITIVE)
        log(c("  [提示] --throttle 0 下 %s 必然失败（它验证的就是默认 10 秒频控），已自动跳过" % THROTTLE_SENSITIVE, "33"))

    # ---- 运行目录 ----
    run_stamp = now_stamp()
    run_dir = os.path.join(RUNS_DIR, "%s-%s" % (run_stamp, args.tier))
    os.makedirs(run_dir, exist_ok=True)

    log("=" * 78)
    log("鲜达生鲜 · 统一回归  层级=%s  套件=%d 项  目标=%s"
        % (args.tier, len(names), args.base))
    log("运行目录：%s" % run_dir)
    log("=" * 78)

    # ---- 前置条件 ----
    managed = None
    if args.start_backend:
        managed = ManagedBackend(args.port, args.throttle)
        if not managed.start():
            return 2
    if args.seed and not run_seed():
        log(c("[警告] 种子数据重置失败，继续执行（数据可能不符合预期）", "33"))

    # 库断言库名由 MYSQL 环境变量决定：漏设时默认主库，指向隔离实例会整层假红
    if not os.environ.get("MYSQL") and any(SUITES[n]["kind"] == "python" for n in names):
        log(c("  [提示] 未设置 MYSQL，Python 套件的库断言默认连 mysql -uroot -p123456 fresh_ecommerce；"
              "若 --base 指向隔离实例，请先设置 MYSQL=\"mysql -uroot -p123456 <隔离库>\"", "33"))
    # demo_multi_instance 自己另起 8091/8092 两个 JVM，不设数据源就用 jar 默认（演示主库），会在主库留下测试单
    if ("demo_multi_instance" in names or args.start_backend) and not os.environ.get("SPRING_DATASOURCE_URL"):
        log(c("  [提示] 本套件会另起 JVM（demo_multi_instance 的 A/B 实例、--start-backend 自管后端），"
              "未设数据源时用 jar 默认数据源（演示主库 fresh_ecommerce），"
              "跑完后主库会多出测试单；隔离复跑请设 "
              "SPRING_DATASOURCE_URL=\"jdbc:mysql://localhost:3306/<隔离库>?useUnicode=true&characterEncoding=utf8"
              "&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true\"", "33"))

    log("  · 健康检查 %s" % args.base)
    if not wait_healthy(args.base):
        managed and managed.stop()
        log(c("[错误] 后端在 %s 不可达（已重试 90 秒）。先启动后端或用 --start-backend。" % args.base, "31"))
        return 2
    log("  · 后端就绪")

    # ---- 逐套件执行 ----
    results = []
    started_at = _dt.datetime.now()
    for name in names:
        meta = SUITES[name]
        r = run_suite(name, meta, run_dir, args.base, None)
        results.append(r)
        badge = c("PASS", "32") if r["verdict"] == "PASS" else c(r["verdict"], "31")
        counts = ""
        if r.get("pass_count") is not None:
            counts = "  PASS=%s FAIL=%s" % (r["pass_count"], r.get("fail_count"))
        log("  %s %s%s  （%.1fs）" % (badge, name, counts, r["duration_sec"]))
    finished_at = _dt.datetime.now()

    # ---- 汇总 ----
    total_pass = sum(r.get("pass_count") or 0 for r in results)
    total_fail = sum(r.get("fail_count") or 0 for r in results)
    failed_suites = [r["name"] for r in results if r["verdict"] != "PASS"]
    verdict = "PASS" if not failed_suites else "FAIL"
    summary = {
        "tier": args.tier,
        "started_at": started_at.isoformat(timespec="seconds"),
        "finished_at": finished_at.isoformat(timespec="seconds"),
        "duration_sec": round((finished_at - started_at).total_seconds(), 1),
        "base": args.base,
        "throttle_seconds": args.throttle if args.start_backend else None,
        "suites": results,
        "total_pass": total_pass,
        "total_fail": total_fail,
        "failed_suites": failed_suites,
        "verdict": verdict,
        "report_dir": os.path.relpath(run_dir, PROJECT_ROOT),
    }
    summary_path = os.path.join(run_dir, "summary.json")
    with open(summary_path, "w", encoding="utf-8") as f:
        json.dump(summary, f, ensure_ascii=False, indent=2)

    log("=" * 78)
    log("【%s】层级 %s 汇总：断言 PASS=%d FAIL=%d，失败套件：%s"
        % (verdict, args.tier, total_pass, total_fail,
           ", ".join(failed_suites) if failed_suites else "无"))
    log("汇总文件：%s" % summary_path)
    log("=" * 78)

    # ---- 基线 ----
    if args.save_baseline:
        if verdict == "PASS":
            os.makedirs(BASELINE_DIR, exist_ok=True)
            dst = os.path.join(BASELINE_DIR, "%s-%s.json" % (run_stamp, args.tier))
            shutil.copyfile(summary_path, dst)
            log("  · 已存基线：%s" % dst)
        else:
            log(c("  · 本次判定 FAIL，不存基线（避免用失败结果污染后续对比，修复后重跑即可）", "33"))

    # ---- 失败通知（必须在回收自管后端之前：告警端点依赖后端在线）----
    if failed_suites and args.notify:
        notify = os.path.join(PROJECT_ROOT, "tests", "notify.py")
        if os.path.exists(notify):
            log("  · 调用 notify.py 投递回归失败告警")
            r = subprocess.run([sys.executable, notify, "--summary", summary_path,
                                "--base", args.base], cwd=PROJECT_ROOT)
            if r.returncode != 0:
                log(c("  [警告] notify.py 退出码 %d（告警投递失败不影响回归结论）" % r.returncode, "33"))
        else:
            log(c("  [警告] 未找到 tests/notify.py，跳过失败通知", "33"))

    managed and managed.stop()
    return 0 if verdict == "PASS" else 1


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except KeyboardInterrupt:
        log("\n已中断")
        raise SystemExit(130)
