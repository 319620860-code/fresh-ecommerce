#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
发布前种子数据闸门。

一条命令跑完「连库 → 计数比对基线 → 账实/券计数/秒杀对账 → 三端登录与演示数据可用性」，
任何一项不过即退出码 1，发布流程必须中止；--restore 用既有种子脚本把数据恢复到基线，
恢复动作幂等，可重复执行。

用法（在项目根目录）：
  python scripts/prepublish_seed_check.py
  python scripts/prepublish_seed_check.py --restore
  python scripts/prepublish_seed_check.py --baseline scripts/seed_baseline.json

连接参数只从环境变量读取（也可由现有启动脚本注入），不接受命令行明文口令：
  DB_HOST / DB_PORT / DB_USERNAME 或 DB_USER / DB_PASSWORD 或 DB_PASS 或 MYSQL_PWD
  DB_NAME（默认 fresh_ecommerce）
  演示站登录校验：DEMO_LOGIN_PASSWORD（必填，缺省直接判失败）
  API 地址：PREPUBLISH_API_BASE（默认 http://127.0.0.1:8081）
"""

import argparse
import datetime
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

try:
    import pymysql
except ImportError:  # pragma: no cover - 环境缺驱动时给出可执行指令
    print("缺少 MySQL 驱动 pymysql，请先执行：pip install pymysql")
    sys.exit(2)

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_BASELINE = ROOT / "scripts" / "seed_baseline.json"
DEFAULT_LOG_DIR = ROOT / "docs" / "prepublish"
SEED_SQL = ROOT / "sql" / "seed_demo_data.sql"
SEED_FIX_SQL = ROOT / "sql" / "migration_demo_seed_fix_20261107.sql"

# WorkBuddy 的发布工具只负责上传 web-online 并执行 startCmd，没有 pre-deploy 钩子。
# 因此把闸门结果写成令牌放进发布目录，由 server.js 启动时校验：没有新鲜 PASS 令牌就拒绝起服务。
PUBLISH_DIR = ROOT / "web-online"
PUBLISH_DATA = PUBLISH_DIR / "data"
GATE_TOKEN = PUBLISH_DATA / "prepublish_gate.json"
GATE_MARKER = PUBLISH_DATA / "prepublish_gate_required"
GATE_ARTIFACT_PATHS = [
    "index.html", "favicon.svg", "server.js", "package.json",
    "lib", "routes", "data/seed.js", "assets", "products", "promo",
]

DEMO_ACCOUNTS = [("user", "USER"), ("shop", "MERCHANT"), ("admin", "ADMIN")]

# 测试残留扫描结果缓存：pre / post 两轮检查读同一份线上快照，避免重复登录与导出。
_RESIDUE_CACHE = {"loaded": False, "payload": None}


def load_test_residue():
    """调用 node 版扫描器（与 web-online/lib/test-residue.js 同一实现，避免两套口径）。

    数据源由环境变量提供：
      PREPUBLISH_ONLINE_BASE + PREPUBLISH_ONLINE_SHARECODE  → 线上 /api/system/export
      PREPUBLISH_ONLINE_STATE                              → 本地 state.json 快照
    退出码 3 表示未配置数据源（SKIP，不阻塞发布）。
    """
    if _RESIDUE_CACHE["loaded"]:
        return _RESIDUE_CACHE["payload"]
    script = ROOT / "scripts" / "check_test_residue.cjs"
    payload = None
    try:
        proc = subprocess.run(
            ["node", str(script)],
            capture_output=True, text=True, timeout=90,
            cwd=str(ROOT), env=os.environ.copy(),
        )
        text = (proc.stdout or "").strip()
        if text:
            payload = json.loads(text)
        elif proc.returncode == 3:
            payload = {"skipped": "未配置线上数据源"}
        else:
            payload = {"error": f"扫描无输出（exit={proc.returncode}）：{(proc.stderr or '')[:200]}"}
    except FileNotFoundError:
        payload = {"skipped": "未找到 node，无法执行测试残留扫描"}
    except subprocess.TimeoutExpired:
        payload = {"error": "测试残留扫描超时（90s）"}
    except json.JSONDecodeError as exc:
        payload = {"error": f"测试残留扫描输出无法解析：{exc}"}
    _RESIDUE_CACHE.update(loaded=True, payload=payload)
    return payload


def env_first(*names, default=None):
    for name in names:
        value = os.environ.get(name)
        if value:
            return value
    return default


def connect(db_conf):
    return pymysql.connect(
        host=db_conf["host"],
        port=db_conf["port"],
        user=db_conf["user"],
        password=db_conf["password"],
        database=db_conf["name"],
        charset="utf8mb4",
        autocommit=True,
        connect_timeout=5,
        read_timeout=10,
        write_timeout=30,
    )


def scalar(cur, sql):
    cur.execute(sql)
    row = cur.fetchone()
    if not row:
        return None
    return list(row.values())[0] if isinstance(row, dict) else row[0]


def rows(cur, sql):
    cur.execute(sql)
    return list(cur.fetchall())


def split_sql(text):
    """按 MySQL 语法切分语句，保留字符串/反引号/注释里的分号。"""
    statements, buf = [], []
    i, n = 0, len(text)
    quote = None
    line_comment = False
    block_comment = False
    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if line_comment:
            if ch == "\n":
                line_comment = False
                buf.append(ch)
        elif block_comment:
            if ch == "*" and nxt == "/":
                block_comment = False
                i += 2
                continue
        elif quote:
            buf.append(ch)
            if ch == quote:
                if quote in ("'", '"') and nxt == quote:
                    buf.append(nxt)
                    i += 2
                    continue
                quote = None
            elif ch == "\\" and quote in ("'", '"'):
                if nxt:
                    buf.append(nxt)
                i += 2
                continue
        else:
            if ch in ("'", '"', "`"):
                quote = ch
                buf.append(ch)
            elif ch == "-" and nxt == "-":
                line_comment = True
                i += 2
                continue
            elif ch == "#":
                line_comment = True
                i += 1
                continue
            elif ch == "/" and nxt == "*":
                block_comment = True
                i += 2
                continue
            elif ch == ";":
                stmt = "".join(buf).strip()
                if stmt:
                    statements.append(stmt)
                buf = []
                i += 1
                continue
            else:
                buf.append(ch)
        i += 1
    tail = "".join(buf).strip()
    if tail:
        statements.append(tail)
    return statements


def run_sql_file(conn, path):
    text = path.read_text(encoding="utf-8").lstrip("\ufeff")
    statements = split_sql(text)
    started = time.time()
    with conn.cursor() as cur:
        for idx, stmt in enumerate(statements, 1):
            try:
                cur.execute(stmt)
            except Exception as exc:
                raise RuntimeError(f"{path.name} 第 {idx} 条语句失败：{exc}\nSQL: {stmt[:200]}") from exc
    return len(statements), time.time() - started


def artifact_manifest():
    """发布产物清单：[{path, sha256}]，按路径排序。

    为什么不是只存一个聚合哈希：WorkBuddy 部署是 `tar -xzf` 解到旧 /workspace，不清理目录，
    历史构建产物（例如上一版 assets/index-XXXX.js）会残留。聚合哈希会把残留文件也算进去，
    导致云端永远算不出与本地一致的哈希、服务被闸门挡住起不来。改成逐文件清单后，
    “清单里的文件必须存在且内容一致”仍然能拦住产物被篡改/缺失，但不受解压残留影响。
    """
    files = []

    def add(abs_path, rel):
        if abs_path.is_dir():
            for name in sorted(os.listdir(abs_path)):
                add(abs_path / name, f"{rel}/{name}")
        elif abs_path.is_file():
            files.append({
                "path": rel,
                "sha256": hashlib.sha256(abs_path.read_bytes()).hexdigest(),
            })

    for rel in GATE_ARTIFACT_PATHS:
        target = PUBLISH_DIR / rel
        if target.exists():
            add(target, rel)
    files.sort(key=lambda item: item["path"])
    return files


def artifact_sha256(files=None):
    """聚合哈希：仅用于日志/排障展示，判定以逐文件清单为准。"""
    if files is None:
        files = artifact_manifest()
    digest = hashlib.sha256()
    for item in files:
        digest.update(item["path"].encode("utf-8"))
        digest.update(b"\0")
        digest.update(bytes.fromhex(item["sha256"]))
    return digest.hexdigest()


def invalidate_gate_token():
    """每次闸门开始先作废旧令牌；检查失败时不会留下可发布的旧凭证。"""
    if GATE_TOKEN.exists():
        GATE_TOKEN.unlink()
        return True
    return False


def emit_gate_token(db_conf, api_base, baseline_version, results, residue=None):
    if not PUBLISH_DIR.exists():
        return None
    PUBLISH_DATA.mkdir(parents=True, exist_ok=True)
    GATE_MARKER.write_text(
        "发布闸门标记：web-online/server.js 启动前必须校验 data/prepublish_gate.json。\n",
        encoding="utf-8",
    )
    now = datetime.datetime.now().astimezone()
    manifest = artifact_manifest()
    payload = {
        "result": "PASS",
        "checkedAt": now.isoformat(timespec="seconds"),
        "checkedAtMs": int(time.time() * 1000),
        "database": f"{db_conf['name']}@{db_conf['host']}:{db_conf['port']}",
        "apiBase": api_base,
        "baselineVersion": baseline_version,
        "checks": {
            "pass": sum(1 for r in results if r["status"] == "PASS"),
            "warn": sum(1 for r in results if r["status"] == "WARN"),
            "fail": sum(1 for r in results if r["status"] == "FAIL"),
            "total": len(results),
        },
        # 测试残留清单（发布决策依据）：规则、阈值、命中明细都在这里，不只看计数
        "testResidue": residue,
        "artifactSha256": artifact_sha256(manifest),
        "artifactFileCount": len(manifest),
        "artifactFiles": manifest,
        "artifactPaths": GATE_ARTIFACT_PATHS,
    }
    tmp = GATE_TOKEN.with_suffix(".tmp")
    tmp.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    os.replace(tmp, GATE_TOKEN)
    return GATE_TOKEN


def seckill_rows(cur):
    """复刻 SeckillReconcileServiceImpl 的两本账：额度账 + 流水账。"""
    sql = """
        SELECT a.id, a.title, a.initial_stock, a.seckill_stock,
               (SELECT COUNT(*) FROM seckill_order so WHERE so.activity_id = a.id) AS sold,
               (SELECT COALESCE(-SUM(sl.change_qty), 0)
                  FROM seckill_order so
                  JOIN `order` o ON o.id = so.order_id
                  JOIN stock_log sl ON sl.biz_no = o.order_no
                       AND sl.product_id = a.product_id
                       AND sl.biz_type IN ('ORDER_RESERVE', 'ORDER_CANCEL', 'REFUND_PARTIAL')
                 WHERE so.activity_id = a.id) AS stock_out
          FROM seckill_activity a
         WHERE a.start_time <= NOW()
           AND a.end_time >= DATE_SUB(NOW(), INTERVAL 7 DAY)
         ORDER BY a.id
    """
    out = []
    for row in rows(cur, sql):
        activity_id, title, initial, remaining, sold, stock_out = row
        sold = int(sold or 0)
        stock_out = int(stock_out or 0)
        remaining = int(remaining or 0)
        inferred = initial is None
        base = remaining + sold if inferred else int(initial)
        quota_diff = remaining - (base - sold)
        ledger_diff = sold - stock_out
        max_abs = max(abs(quota_diff), abs(ledger_diff))
        grade = "OK" if max_abs < 1 else ("WARN" if max_abs < 5 else "BLOCK")
        out.append({
            "activity_id": activity_id,
            "title": title,
            "initial_stock": base,
            "inferred": inferred,
            "sold": sold,
            "remaining": remaining,
            "stock_out": stock_out,
            "quota_diff": quota_diff,
            "ledger_diff": ledger_diff,
            "grade": grade,
        })
    return out


class Checker:
    def __init__(self, conn, baseline, api_base, demo_password, fail_on_test_residue=False):
        self.conn = conn
        self.cur = conn.cursor()
        self.baseline = baseline
        self.api_base = api_base.rstrip("/") if api_base else None
        self.demo_password = demo_password
        self.fail_on_test_residue = fail_on_test_residue
        self.residue = None
        self.results = []

    def add(self, category, name, status, actual=None, expected=None, message=""):
        self.results.append({
            "category": category,
            "name": name,
            "status": status,
            "actual": actual,
            "expected": expected,
            "message": message,
        })

    def run_counts(self):
        for key, spec in self.baseline["counts"].items():
            actual = scalar(self.cur, spec["sql"])
            lo, hi = spec["min"], spec["max"]
            ok = actual >= lo and (hi is None or actual <= hi)
            expected = f"[{lo}, {'+∞' if hi is None else hi}]（基线 {spec['baseline']}）"
            if ok:
                msg = f"实际 {actual}，允许 {expected}"
            else:
                msg = f"实际 {actual}，低于下限 {lo}，缺口 {lo - actual}"
            self.add("计数基线", key, "PASS" if ok else "FAIL", actual, expected, msg)

    def run_invariants(self):
        for key, spec in self.baseline["invariants"].items():
            if spec["sql"] == "computed-in-script" or key == "seckill_dq_bad_event":
                continue
            actual = scalar(self.cur, spec["sql"])
            ok = actual == spec["expected"]
            msg = f"实际 {actual}，要求 {spec['expected']}"
            self.add("一致性", key, "PASS" if ok else "FAIL", actual, spec["expected"], msg)

        reconcile = seckill_rows(self.cur)
        bad = [r for r in reconcile if r["grade"] != "OK"]
        if bad:
            detail = "；".join(
                f"#{r['activity_id']} {r['title']} 额度差={r['quota_diff']} 流水差={r['ledger_diff']}"
                for r in bad[:5]
            )
            self.add("一致性", "seckill_reconcile_bad", "FAIL", len(bad), 0,
                     f"{len(bad)}/{len(reconcile)} 个活动对账不 OK：{detail}")
        else:
            inferred = sum(1 for r in reconcile if r["inferred"])
            suffix = f"（{inferred} 个活动 initial_stock 为空，按剩余+成交推定）" if inferred else ""
            self.add("一致性", "seckill_reconcile_bad", "PASS", 0, 0,
                     f"{len(reconcile)} 个活动额度差与流水差全为 0{suffix}")

        dq_bad = scalar(self.cur, self.baseline["invariants"]["seckill_dq_bad_event"]["sql"])
        self.add("一致性", "seckill_dq_bad_event", "PASS" if dq_bad == 0 else "FAIL", dq_bad, 0,
                 f"未处理的秒杀对账 WARN/BLOCK 事件 {dq_bad} 条")

    def run_availability_data(self):
        acc = self.baseline["availability"]["demo_accounts"]
        found = rows(self.cur, "SELECT username, role, status FROM `user` WHERE username IN ('user','shop','admin')")
        mapping = {r[0]: (r[1], r[2]) for r in found}
        ok = all(
            name in mapping and mapping[name][0] == role and int(mapping[name][1]) == 1
            for name, role in DEMO_ACCOUNTS
        )
        actual = ", ".join(f"{n}={mapping.get(n, ('缺失', '-'))[0]}" for n, _ in DEMO_ACCOUNTS)
        self.add("演示数据", "demo_accounts", "PASS" if ok else "FAIL", actual,
                 "user/shop/admin 且角色 USER/MERCHANT/ADMIN、status=1",
                 "三组账号存在且角色正确" if ok else "账号缺失、角色错误或被停用")

        for key in ("sellable_products", "running_seckill", "claimable_coupon"):
            spec = self.baseline["availability"][key]
            actual = scalar(self.cur, spec["sql"])
            ok = actual >= spec["min"]
            expected = f"[{spec['min']}, {'+∞' if spec['max'] is None else spec['max']}]（基线 {spec['baseline']}）"
            self.add("演示数据", key, "PASS" if ok else "FAIL", actual, expected,
                     f"实际 {actual}，允许 {expected}")

    def _request_json(self, method, path, payload=None):
        url = f"{self.api_base}{path}"
        data = None
        headers = {"Accept": "application/json"}
        if payload is not None:
            data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            headers["Content-Type"] = "application/json; charset=utf-8"
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        with urllib.request.urlopen(req, timeout=6) as resp:
            return json.loads(resp.read().decode("utf-8"))

    def run_api(self):
        if not self.demo_password:
            self.add("演示可用性", "login", "FAIL", None, "DEMO_LOGIN_PASSWORD 已设置",
                     "未设置 DEMO_LOGIN_PASSWORD，无法验证三端登录；发布前必须校验登录")
            return
        if not self.api_base:
            self.add("演示可用性", "login", "FAIL", None, "已配置 API 地址",
                     "未配置 PREPUBLISH_API_BASE")
            return

        for username, expected_role in DEMO_ACCOUNTS:
            try:
                body = self._request_json("POST", "/api/auth/login",
                                          {"username": username, "password": self.demo_password})
                ok = body.get("code") == 200 and body.get("data", {}).get("user", {}).get("role") == expected_role
                actual = f"code={body.get('code')}, role={body.get('data', {}).get('user', {}).get('role')}"
                self.add("演示可用性", f"login_{username}", "PASS" if ok else "FAIL", actual,
                         f"code=200, role={expected_role}", "登录成功" if ok else "登录响应不符合预期")
            except Exception as exc:
                self.add("演示可用性", f"login_{username}", "FAIL", None, f"code=200, role={expected_role}",
                         f"登录请求失败：{exc}")

        try:
            body = self._request_json("GET", "/api/products?page=1&size=1")
            total = body.get("data", {}).get("total", 0)
            ok = body.get("code") == 200 and total and int(total) > 0
            self.add("演示可用性", "home_products_api", "PASS" if ok else "FAIL",
                     f"code={body.get('code')}, total={total}", "code=200, total>0",
                     "首页商品接口有数据" if ok else "首页商品接口无数据")
        except Exception as exc:
            self.add("演示可用性", "home_products_api", "FAIL", None, "code=200, total>0",
                     f"商品接口请求失败：{exc}")

    def run_test_residue(self):
        """测试订单 / 异常券堆积检查（口径见 web-online/lib/test-residue.js）。

        默认 WARN：清单写进闸门记录与令牌，由发布决策人决定是否清理；
        加 --fail-on-test-residue 时改为 FAIL，直接阻断发布。
        """
        payload = load_test_residue()
        self.residue = payload
        if not payload:
            self.add("测试残留", "source", "SKIP", None, "可读取线上快照", "扫描器无返回")
            return
        if payload.get("skipped"):
            self.add("测试残留", "source", "SKIP", None, "可读取线上快照", payload["skipped"])
            return
        if payload.get("error"):
            self.add("测试残留", "source", "FAIL", None, "可读取线上快照", payload["error"])
            return

        summary = payload.get("summary") or {}
        by_rule = summary.get("byRule") or {}
        hit_status = "FAIL" if self.fail_on_test_residue else "WARN"
        labels = {r["key"]: r for r in (payload.get("rules") or [])}
        for key, rule in labels.items():
            n = int(by_rule.get(key, 0) or 0)
            self.add("测试残留", key, "PASS" if n == 0 else hit_status, n, 0,
                     f"{rule.get('label')}（阈值 {rule.get('threshold')}）：命中 {n} 条")

        orders = payload.get("orders") or []
        coupons = payload.get("coupons") or []
        total = len(orders) + len(coupons)
        if total == 0:
            msg = "未发现明显测试特征的订单或异常券"
            self.add("测试残留", "summary", "PASS", 0, 0, msg)
            return
        sample_orders = "、".join(f"{o['orderNo']}({'+'.join(o['rules'])})" for o in orders[:3])
        sample_coupons = "、".join(f"#{c['id']}/u{c['userId']}({'+'.join(c['rules'])})" for c in coupons[:3])
        detail = []
        if sample_orders:
            detail.append(f"订单样例：{sample_orders}")
        if sample_coupons:
            detail.append(f"券样例：{sample_coupons}")
        msg = (f"命中 {len(orders)} 单（未结 {summary.get('activeOrderCount', 0)} / 已结 {summary.get('closedOrderCount', 0)}）、"
               f"{len(coupons)} 张券，涉及 {summary.get('affectedUsers', 0)} 个账号"
               + ("；" + "；".join(detail) if detail else "")
               + ("；已按 --fail-on-test-residue 阻断" if self.fail_on_test_residue else "；请决定是否清理"))
        self.add("测试残留", "summary", hit_status, total, 0, msg)

    def run_all(self):
        try:
            scalar(self.cur, "SELECT 1")
            self.add("连库", "connect", "PASS", "ok", "可连接",
                     f"{self.conn.db.decode() if isinstance(self.conn.db, bytes) else self.conn.db} 连接成功")
        except Exception as exc:
            self.add("连库", "connect", "FAIL", None, "可连接", f"连库失败：{exc}")
            return self.results
        self.run_counts()
        self.run_invariants()
        self.run_availability_data()
        self.run_api()
        self.run_test_residue()
        return self.results


def ensure_app_initialized(conn):
    """种子脚本依赖应用启动时建立的基础数据；空库直接报清楚，避免跑到一半才报 SQL 错误。"""
    with conn.cursor() as cur:
        products = scalar(cur, "SELECT COUNT(*) FROM product")
        batches = scalar(cur, "SELECT COUNT(*) FROM product_batch WHERE status = 1")
    if not products or not batches:
        raise RuntimeError(
            "目标库缺少应用初始化数据（product / product_batch 为空）："
            "先启动后端完成 DataInitializer / DemoDataInitializer，再执行恢复"
        )


def restore(conn):
    steps = []
    ensure_app_initialized(conn)

    n, secs = run_sql_file(conn, SEED_SQL)
    steps.append(("seed_demo_data.sql", f"{n} 条语句，{secs:.2f}s"))

    n, secs = run_sql_file(conn, SEED_FIX_SQL)
    steps.append(("migration_demo_seed_fix_20261107.sql", f"{n} 条语句，{secs:.2f}s"))

    with conn.cursor() as cur:
        # 1. 占位参与记录会虚增成交数，清掉后只剩真实关联订单
        cur.execute("DELETE FROM seckill_order WHERE order_id IS NULL")
        deleted = cur.rowcount

        # 2. 额度账回到「初始 = 剩余 + 成交」，保证额度差为 0
        cur.execute("""
            UPDATE seckill_activity a
            LEFT JOIN (
                SELECT activity_id, COUNT(*) AS sold FROM seckill_order GROUP BY activity_id
            ) s ON s.activity_id = a.id
            SET a.initial_stock = COALESCE(a.seckill_stock, 0) + COALESCE(s.sold, 0)
        """)
        activity_rows = cur.rowcount

        # 3. 库存账实一致：product.stock 与 ACTIVE 批次可用量合计对齐
        #    对齐会把「批次合计 > 商品库存」的商品库存抬上去；这一步必须同时补 PURCHASE_IN 流水，
        #    否则闸门自己又制造了一批无来源库存。先快照、再对齐、再按差额记账，同一事务内完成。
        gate_run_id = datetime.datetime.now().strftime("%Y%m%d%H%M%S%f")
        cur.execute("DROP TEMPORARY TABLE IF EXISTS tmp_gate_stock_before")
        cur.execute("""
            CREATE TEMPORARY TABLE tmp_gate_stock_before (
                product_id INT PRIMARY KEY, stock_before INT NOT NULL
            ) ENGINE=InnoDB
        """)
        cur.execute("INSERT INTO tmp_gate_stock_before SELECT id, COALESCE(stock, 0) FROM product")
        cur.execute("START TRANSACTION")
        cur.execute("""
            UPDATE product_batch b
            JOIN (
                SELECT p.id AS pid, p.stock - COALESCE(SUM(x.available_qty), 0) AS diff
                  FROM product p
                  LEFT JOIN product_batch x ON x.product_id = p.id AND x.status = 1
                 GROUP BY p.id, p.stock
            ) d ON d.pid = b.product_id
               SET b.available_qty = b.available_qty + d.diff,
                   b.quantity = b.quantity + d.diff
             WHERE d.diff > 0
               AND b.status = 1
               AND b.batch_no = CONCAT('PREPUB-', DATE_FORMAT(CURDATE(), '%Y%m%d'), '-', d.pid)
        """)
        batch_updated = cur.rowcount

        cur.execute("""
            INSERT INTO product_batch
                (merchant_id, product_id, batch_no, quantity, available_qty,
                 expires_at, unit_cost, status)
            SELECT p.merchant_id, p.id,
                   CONCAT('PREPUB-', DATE_FORMAT(CURDATE(), '%Y%m%d'), '-', p.id),
                   d.diff, d.diff,
                   COALESCE(p.expiry_date, DATE_ADD(CURDATE(), INTERVAL 30 DAY)),
                   p.cost_price, 1
              FROM product p
              JOIN (
                  SELECT p.id AS pid, p.stock - COALESCE(SUM(x.available_qty), 0) AS diff
                    FROM product p
                    LEFT JOIN product_batch x ON x.product_id = p.id AND x.status = 1
                   GROUP BY p.id, p.stock
              ) d ON d.pid = p.id
             WHERE d.diff > 0
               AND NOT EXISTS (
                   SELECT 1 FROM product_batch b2
                    WHERE b2.product_id = p.id
                      AND b2.batch_no = CONCAT('PREPUB-', DATE_FORMAT(CURDATE(), '%Y%m%d'), '-', p.id)
               )
        """)
        batch_inserted = cur.rowcount

        cur.execute("""
            UPDATE product p
            JOIN (
                SELECT product_id, SUM(available_qty) AS qty
                  FROM product_batch WHERE status = 1 GROUP BY product_id
            ) b ON b.product_id = p.id
               SET p.stock = b.qty
             WHERE p.stock < b.qty
        """)
        product_aligned = cur.rowcount

        # 3.1 为「库存向批次合计对齐」时抬高的部分补入库流水（before 取快照，after 取当前库存）
        cur.execute("""
            INSERT INTO stock_log
                (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
                 biz_type, biz_no, remark, reason_code, operator_id, created_at)
            SELECT p.merchant_id, p.id,
                   (SELECT b.id FROM product_batch b
                     WHERE b.product_id = p.id AND b.status = 1
                     ORDER BY b.expires_at DESC, b.id ASC LIMIT 1),
                   p.stock - s.stock_before, s.stock_before, p.stock,
                   'PURCHASE_IN', CONCAT('SEEDGATE-', %s, '-', p.id),
                   '发布前闸门补货（非真实采购）：库存向批次合计对齐时补记入库流水，保证库存=流水累计',
                   NULL, NULL, NOW()
              FROM product p
              JOIN tmp_gate_stock_before s ON s.product_id = p.id
             WHERE p.stock > s.stock_before
        """, (gate_run_id,))
        gate_logged = cur.rowcount
        cur.execute("COMMIT")
        cur.execute("DROP TEMPORARY TABLE IF EXISTS tmp_gate_stock_before")

        # 4. 券模板计数与券包实际条数对齐
        cur.execute("""
            UPDATE coupon_template t
               SET t.claimed_count = (SELECT COUNT(*) FROM user_coupon uc WHERE uc.template_id = t.id)
        """)
        coupon_rows = cur.rowcount

        # 5. 补写当天秒杀对账事件，事件中心可直接演示（唯一键保证同日同活动一条）
        reconcile = seckill_rows(cur)
        events = 0
        for r in reconcile:
            severity = "INFO" if r["grade"] == "OK" else r["grade"]
            detail = (
                f"投放{r['initial_stock']}；成交{r['sold']}；剩余{r['remaining']}"
                f"；流水出库{r['stock_out']}；额度差{r['quota_diff']}；流水差{r['ledger_diff']}"
                f"；总差异{r['quota_diff'] if abs(r['quota_diff']) >= abs(r['ledger_diff']) else r['ledger_diff']}"
                f"；活动「{r['title'] or ''}」"
            )
            cur.execute(
                """
                INSERT INTO data_quality_event
                    (domain, rule_code, severity, biz_key, detail, status, event_day, created_at)
                VALUES ('STOCK', 'SECKILL_STOCK_DIFF', %s, %s, %s, 'OPEN', CURDATE(), NOW())
                ON DUPLICATE KEY UPDATE severity = VALUES(severity), detail = VALUES(detail),
                                        status = 'OPEN'
                """,
                (severity, f"seckill-reconcile:{r['activity_id']}", detail),
            )
            events += 1

    steps.extend([
        ("清理占位秒杀参与记录", f"{deleted} 条"),
        ("重设秒杀投放基线", f"{activity_rows} 个活动"),
        ("补/增 PREPUB 批次（库存账实对齐）", f"更新 {batch_updated} 行 / 新增 {batch_inserted} 行"),
        ("商品库存向批次合计对齐", f"{product_aligned} 个商品"),
        ("库存对齐补记入库流水", f"{gate_logged} 条 PURCHASE_IN"),
        ("券模板 claimed_count 对齐", f"{coupon_rows} 个模板"),
        ("补写秒杀对账事件", f"{events} 条"),
    ])
    return steps


def print_results(title, results):
    print(f"\n{title}")
    print("-" * 78)
    for r in results:
        mark = {"PASS": "PASS", "FAIL": "FAIL", "SKIP": "SKIP", "WARN": "WARN"}[r["status"]]
        print(f"  [{mark}] {r['category']:<6} {r['name']:<28} {r['message']}")
    passed = sum(1 for r in results if r["status"] == "PASS")
    warned = sum(1 for r in results if r["status"] == "WARN")
    failed = sum(1 for r in results if r["status"] == "FAIL")
    extra = f" / WARN {warned}" if warned else ""
    print(f"  汇总：PASS {passed} / FAIL {failed}{extra} / 共 {len(results)}")


def write_log(log_dir, db_conf, api_base, pre, steps, post, overall, residue=None):
    log_dir.mkdir(parents=True, exist_ok=True)
    ts = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    payload = {
        "timestamp": datetime.datetime.now().astimezone().isoformat(timespec="seconds"),
        "database": f"{db_conf['name']}@{db_conf['host']}:{db_conf['port']}",
        "api_base": api_base,
        "result": overall,
        "pre_check": pre,
        "restore_steps": [{"step": s, "detail": d} for s, d in steps] if steps else None,
        "post_check": post,
        "test_residue": residue,
        "baseline_version": None,
    }
    json_path = log_dir / f"seed-gate-{ts}.json"
    json_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")

    lines = [
        f"发布前种子数据闸门 {payload['timestamp']}",
        f"数据库：{payload['database']}  API：{api_base}",
        f"结论：{overall}",
        "",
        "前置检查：",
    ]
    for r in pre:
        lines.append(f"  [{r['status']}] {r['category']} / {r['name']}：{r['message']}")
    if steps:
        lines += ["", "恢复动作："]
        for s, d in steps:
            lines.append(f"  - {s}：{d}")
        lines += ["", "恢复后复检："]
        for r in post:
            lines.append(f"  [{r['status']}] {r['category']} / {r['name']}：{r['message']}")
    if residue and not residue.get("skipped") and not residue.get("error"):
        orders = residue.get("orders") or []
        coupons = residue.get("coupons") or []
        lines += ["", f"测试残留清单：订单 {len(orders)} 条 / 券 {len(coupons)} 条（来源：{residue.get('source')}）"]
        for o in orders[:30]:
            lines.append(f"  - 订单 {o['orderNo']} 状态 {o['status']} 金额 {o['payAmount']} "
                         f"用户 {o['username'] or o['userId']} 规则 {'+'.join(o['rules'])}")
        for c in coupons[:30]:
            lines.append(f"  - 券 #{c['id']} 用户 {c['username'] or c['userId']} 模板 {c['templateId']}"
                         f"（{c['templateCode']}）券码 {c['couponCode']} 规则 {'+'.join(c['rules'])}")
    log_path = log_dir / f"seed-gate-{ts}.log"
    log_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return json_path, log_path


def main():
    parser = argparse.ArgumentParser(description="发布前种子数据闸门")
    parser.add_argument("--restore", action="store_true", help="检查不通过时按种子脚本恢复基线（幂等）")
    parser.add_argument("--baseline", default=str(DEFAULT_BASELINE), help="基线快照 JSON 路径")
    parser.add_argument("--log-dir", default=str(DEFAULT_LOG_DIR), help="检查留痕目录")
    parser.add_argument("--fail-on-test-residue", action="store_true",
                        help="测试残留命中时按失败处理并阻断发布（默认只告警并输出清单，由发布决策人决定是否清理）")
    args = parser.parse_args()

    # 先作废旧令牌：本轮任何一项不过，都不允许沿用上一次的 PASS 记录发布
    had_old_token = invalidate_gate_token()
    if had_old_token:
        print("[令牌] 已作废旧发布令牌，等待本轮检查结果")

    db_conf = {
        "host": env_first("DB_HOST", "MYSQL_HOST", default="localhost"),
        "port": int(env_first("DB_PORT", "MYSQL_PORT", default="3306")),
        "user": env_first("DB_USERNAME", "DB_USER", "MYSQL_USER", default="root"),
        "password": env_first("DB_PASSWORD", "DB_PASS", "MYSQL_PWD"),
        "name": env_first("DB_NAME", "MYSQL_DATABASE", default="fresh_ecommerce"),
    }
    if not db_conf["password"]:
        print("缺少数据库口令：请设置 DB_PASSWORD（或 DB_PASS / MYSQL_PWD），不要写进仓库。")
        return 2

    api_base = env_first("PREPUBLISH_API_BASE", "API_BASE", default="http://127.0.0.1:8081")
    demo_password = env_first("DEMO_LOGIN_PASSWORD", "DEMO_PASSWORD")

    baseline = json.loads(Path(args.baseline).read_text(encoding="utf-8"))

    now = datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    print("=" * 78)
    print(f"发布前种子数据闸门  {now}")
    print(f"数据库 {db_conf['name']}@{db_conf['host']}:{db_conf['port']}   API {api_base}")
    print("=" * 78)

    steps = []
    try:
        conn = connect(db_conf)
    except Exception as exc:
        print(f"连库失败：{exc}")
        return 2

    pre_checker = Checker(conn, baseline, api_base, demo_password, args.fail_on_test_residue)
    pre = pre_checker.run_all()
    print_results("前置检查", pre)

    need_restore = args.restore
    if need_restore and not any(r["status"] == "FAIL" for r in pre):
        print("\n[恢复] 前置检查已通过，仍按 --restore 执行一次幂等恢复（用于证明可重复执行）")
    if need_restore:
        print("\n[恢复] 开始按既有种子脚本恢复基线（幂等，可重复执行）")
        try:
            steps = restore(conn)
            for name, detail in steps:
                print(f"  OK  {name}：{detail}")
        except Exception as exc:
            print(f"  FAIL 恢复失败：{exc}")
            steps = steps + [("恢复失败", str(exc))]
            json_path, log_path = write_log(Path(args.log_dir), db_conf, api_base, pre, steps, pre, "BLOCKED")
            print("\n结论：BLOCKED（恢复失败，发布中止）")
            print(f"留痕：{json_path}")
            print(f"留痕：{log_path}")
            return 1
        print("\n[恢复] 完成，重新执行全量检查")
        post_checker = Checker(conn, baseline, api_base, demo_password, args.fail_on_test_residue)
        post = post_checker.run_all()
        print_results("恢复后复检", post)
    else:
        post = pre
        post_checker = pre_checker

    active = post
    passed = all(r["status"] in ("PASS", "SKIP", "WARN") for r in active) and all(
        name != "恢复失败" for name, _ in steps
    )
    warned = sum(1 for r in active if r["status"] == "WARN")
    overall = "PASS" if passed else "BLOCKED"
    residue = post_checker.residue
    json_path, log_path = write_log(Path(args.log_dir), db_conf, api_base, pre, steps, post, overall, residue)

    print("\n" + "=" * 78)
    print(f"结论：{overall} — {'允许进入发布动作' if passed else '不允许发布，先修复下列失败项'}")
    if warned:
        print(f"  注意：测试残留命中 {warned} 项（WARN，未阻断）；清单已写入闸门记录，请决定是否清理，"
              "如需强制阻断请加 --fail-on-test-residue")
    if not passed:
        for r in active:
            if r["status"] == "FAIL":
                print(f"  - {r['category']}/{r['name']}：{r['message']}")
    print(f"留痕：{json_path}")
    print(f"留痕：{log_path}")
    if passed:
        token = emit_gate_token(db_conf, api_base, baseline.get("version"), active, residue)
        if token:
            print(f"发布令牌：{token}（web-online 启动时会校验；失败或过期则拒绝起服务）")
        else:
            print("发布令牌：web-online 目录不存在，跳过（仅本地检查，不涉及发布）")
    else:
        print("发布令牌：未生成（检查未通过）")
    print("=" * 78)
    conn.close()
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
