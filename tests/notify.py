#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
回归失败通知钩子（notify.py）——《系统化测试与回归方案》第七节落地。

run_all.py 汇总失败时调用（--notify），把「层级 / 失败套件 / 失败断言 / 报告位置」
组装成一条告警事件，POST 到后端内部告警入口，由 AlertDispatcher 按
alert.channels 白名单扇出到站内信 / 邮件（短信资质就绪后同一事件模型自动扩展）。

不在本脚本里实现任何发送逻辑——邮件、短信、站内信全部由后端告警中心负责，
测试侧只负责「把失败事实说清楚」。

用法：
    python tests/notify.py --summary docs/test-report/runs/20261022-163135-L1/summary.json
    python tests/notify.py --summary <path> --dry-run      # 只打印不发送
    python tests/notify.py --tier L1 --suite api_e2e --detail "手工描述"   # 免汇总文件的临时用法

环境变量：
    ALERT_INTERNAL_TOKEN   内部告警入口共享密钥（也可用 --token）
    REGRESSION_ALERT_TARGET_USER_ID   告警接收人 user_id（默认 1=管理员）

退出码：0=投递成功（或 dry-run）；1=投递失败；2=用法/配置错误（如未配置 token）。
"""

import argparse
import datetime as dt
import json
import os
import sys
import urllib.error
import urllib.request

PROJECT_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def fail(msg, code=2):
    print("\033[31m[notify] %s\033[0m" % msg)
    return code


def load_summary(path):
    with open(path, "r", encoding="utf-8") as f:
        return json.load(f)


def build_event_from_summary(summary, target_user_id):
    tier = summary.get("tier", "?")
    stamp = summary.get("finished_at") or dt.datetime.now().isoformat(timespec="seconds")
    failed = [s for s in summary.get("suites", []) if s.get("verdict") != "PASS"]
    if not failed:
        return None, "汇总中没有失败套件，无需通知"

    lines = []
    for s in failed:
        pc = s.get("pass_count")
        fc = s.get("fail_count")
        counts = "PASS=%s FAIL=%s" % (pc, fc) if pc is not None else "退出码=%s" % s.get("exit_code")
        extra = s.get("extra") or {}
        if extra.get("console_errors"):
            counts += " 控制台错误=%s" % extra["console_errors"]
        if extra.get("abnormal_pages") is not None:
            counts += " 异常页=%s" % extra["abnormal_pages"]
        lines.append("· %s：%s（%s）" % (s["name"], counts, s.get("error") or "详见运行日志"))
    total = "总断言 PASS=%d FAIL=%d" % (summary.get("total_pass", 0), summary.get("total_fail", 0))
    report = summary.get("report_dir", "docs/test-report/runs")

    title = "【回归失败】%s 层级 %d 个套件未通过" % (tier, len(failed))
    content = (("%s\n时间：%s\n目标：%s\n%s\n失败套件：\n%s\n报告目录：%s")
               % (total, stamp, summary.get("base", "?"), "—" * 24, "\n".join(lines), report))
    event_key = "REGRESSION_FAIL:%s:%s" % (tier, stamp.replace(":", "").replace("-", "")[:15])
    return dict(eventKey=event_key, eventType="REGRESSION_FAIL",
                targetUserId=target_user_id, title=title, content=content,
                link="/admin/dashboard"), None


def build_event_inline(tier, suite, detail, target_user_id):
    stamp = dt.datetime.now().isoformat(timespec="seconds")
    title = "【回归失败】%s 层级 %s" % (tier, suite)
    content = "时间：%s\n套件：%s\n说明：%s" % (stamp, suite, detail)
    event_key = "REGRESSION_FAIL:%s:%s" % (tier, stamp.replace(":", "").replace("-", "")[:15])
    return dict(eventKey=event_key, eventType="REGRESSION_FAIL",
                targetUserId=target_user_id, title=title, content=content, link="/admin/dashboard")


def post_event(base, token, event, timeout=10):
    url = base.rstrip("/") + "/api/internal/alerts/dispatch"
    req = urllib.request.Request(
        url, data=json.dumps(event, ensure_ascii=False).encode("utf-8"),
        method="POST", headers={
            "Content-Type": "application/json",
            "X-Alert-Token": token,
        })
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            body = resp.read().decode("utf-8", errors="replace")
            return resp.status, body
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", errors="replace")
    except Exception as e:
        return None, str(e)


def main():
    ap = argparse.ArgumentParser(description="回归失败通知：投递告警事件到通知中心")
    ap.add_argument("--summary", help="run_all.py 产出的 summary.json 路径")
    ap.add_argument("--base", default=os.environ.get("BASE", "http://localhost:8081"))
    ap.add_argument("--token", default=os.environ.get("ALERT_INTERNAL_TOKEN", ""))
    ap.add_argument("--target-user-id", type=int,
                    default=int(os.environ.get("REGRESSION_ALERT_TARGET_USER_ID", "1")))
    ap.add_argument("--dry-run", action="store_true", help="只组装并打印事件，不发送")
    # 免汇总文件的临时用法
    ap.add_argument("--tier", help="临时用法：层级（配合 --suite/--detail）")
    ap.add_argument("--suite", help="临时用法：套件名")
    ap.add_argument("--detail", default="（未提供明细）", help="临时用法：失败说明")
    args = ap.parse_args()

    if not args.token and not args.dry_run:
        return fail("未配置内部告警令牌：设置环境变量 ALERT_INTERNAL_TOKEN 或传 --token。"
                    "（后端 alert.internal-token 为空时该入口不开放）")

    if args.summary:
        try:
            event, err = build_event_from_summary(load_summary(args.summary), args.target_user_id)
        except Exception as e:
            return fail("读取汇总失败：%s" % e)
        if err:
            print("[notify] %s" % err)
            return 0
    elif args.tier and args.suite:
        event = build_event_inline(args.tier, args.suite, args.detail, args.target_user_id)
    else:
        return fail("必须提供 --summary，或用 --tier + --suite 的临时用法")

    print("[notify] 告警事件：")
    print("  eventKey   : %s" % event["eventKey"])
    print("  eventType  : %s" % event["eventType"])
    print("  targetUser : %s" % event["targetUserId"])
    print("  title      : %s" % event["title"])
    for ln in event["content"].splitlines():
        print("  | %s" % ln)

    if args.dry_run:
        print("[notify] dry-run，未发送")
        return 0

    status, body = post_event(args.base, args.token, event)
    # 后端约定：HTTP 恒 200，业务码在 body.code 里（Result 统一响应体）
    biz_ok = False
    try:
        biz_ok = json.loads(body).get("code") == 200
    except Exception:
        biz_ok = False
    if status == 200 and biz_ok:
        print("[notify] 投递成功：%s" % body[:200])
        return 0
    return fail("投递失败（HTTP %s）：%s" % (status, body[:300]), code=1)


if __name__ == "__main__":
    raise SystemExit(main())
