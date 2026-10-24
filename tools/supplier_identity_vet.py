#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""供应商主体一致性核验（离线工具，零模型调用、零网络）。

把「我方台账侧」与「对方证照侧」的主体四要素（名称 / 法定代表人 / 开户行 /
统一社会信用代码）做归一化比对，输出 PASS / CONFLICT / UNKNOWN / MISSING_FIELD。
判定口径与《供应商主体一致性核验》技能契约一致：
  - 只对两侧都出现、且都能归一化出非空值的字段下结论；
  - PASS 要求四要素两侧齐全且逐条相等；只比到部分要素 → MISSING_FIELD；
    两侧无任何可判字段 → UNKNOWN；两者一律转人工，不静默放行；
  - 扫描件 / 图片 / OCR 残留行（命中扫描特征）计入「未解析」，不参与判定。

台账推荐直接从供应商档案导出（四要素已在 supplier 表内，2026-10-24 实测可用）：

  mysql -h127.0.0.1 -uroot -p123456 --default-character-set=utf8mb4 -N -B fresh_ecommerce \\
    -e "select id, name, legal_representative, bank_name, credit_code from supplier;" \\
    | tr '\\t' ',' > ledger.csv

  `-N -B` 出的是制表符分隔纯数据（无表头时按 id/名称/法定代表人/开户行/信用代码 列序解析）；
  不要用 `-t`，那是带边框的表格排版，引擎读不出行；`--default-character-set=utf8mb4` 保证中文以
  UTF-8 落到文件里（Windows 客户端默认 GBK，引擎也能读，但导出侧统一编码更稳）。

用法：
  python tools/supplier_identity_vet.py --ledger ledger.csv --cert 证照录入.txt
  python tools/supplier_identity_vet.py --pair --cert 单家.txt        # 两侧都用「侧:键=值」行
  python tools/supplier_identity_vet.py --ledger ledger.csv --cert 证照录入.txt --out-dir out
  python tools/supplier_identity_vet.py \\
    --ledger tools/examples/supplier/台账导出_样例.csv \\
    --cert tools/examples/supplier/证照录入_样例.txt                    # 随包样例，覆盖四种结论

退出码：0=完成（含待人工复核）1=输入不可用2=参数错误
"""
from __future__ import annotations

import argparse
import csv
import io
import json
import re
import sys
import unicodedata
from datetime import date
from pathlib import Path

from encoding_io import read_text_auto

FIELD_LABELS = {
    "name": "名称",
    "legal": "法定代表人",
    "bank": "开户行",
    "uscc": "统一社会信用代码",
}

ENTITY_FIELDS = {
    "名称": "name",
    "名称2": "name",
    "供应商名称": "name",
    "法定代表人": "legal",
    "法人": "legal",
    "开户行": "bank",
    "银行": "bank",
    "统一社会信用代码": "uscc",
    "信用代码": "uscc",
    "社会信用代码": "uscc",
    "代码": "uscc",
}

SIDE_ALIASES = {
    "台账": "ledger",
    "我方": "ledger",
    "a": "ledger",
    "证照": "cert",
    "对方": "cert",
    "执照": "cert",
    "b": "cert",
}

# 台账导出表的列名别名 → 字段 id
LEDGER_COLUMNS = {
    "id": "id", "供应商id": "id", "供应商编号": "id",
    "name": "name", "名称": "name", "供应商名称": "name",
    "legal_representative": "legal", "legalrepresentative": "legal",
    "法定代表人": "legal", "法人": "legal",
    "bank_name": "bank", "bankname": "bank", "开户行": "bank", "银行": "bank",
    "credit_code": "uscc", "creditcode": "uscc",
    "统一社会信用代码": "uscc", "信用代码": "uscc",
}

# 疑似扫描件 / 图片 / 手写残留：命中即不参与判定，原样进人工清单
SCAN_HINTS = (
    "image", "png", "jpg", "jpeg", "bmp", "tif", "tiff", "scan", "扫描",
    "[图片", "[扫描", "不可解析", "ocr",
)

PASS = "PASS"
CONFLICT = "CONFLICT"
UNKNOWN = "UNKNOWN"
MISSING_FIELD = "MISSING_FIELD"

_EMPTY = {"", "-", "/", "null", "none", "无", "—"}


def _norm_space(s: str) -> str:
    return re.sub(r"[\s\u3000]+", "", s)


def normalize_org_name(name: str) -> str:
    """组织名指纹：全半角、小写、去空白与标点、去括号注释、治理词缀归一。"""
    s = unicodedata.normalize("NFKC", name or "").strip().lower()
    if s in _EMPTY:
        return ""
    s = _norm_space(s)
    s = re.sub(r"[，,、.;；:：]", "", s)
    s = re.sub(r"\([^)]*\)", "", s)
    s = re.sub(r"(?<=[\u4e00-\u9fa5])股份(?:有限)?公司", "有限公司", s)
    s = re.sub(r"(?<=[\u4e00-\u9fa5])集团有限公司?", "有限公司", s)
    s = re.sub(r"(?<=[\u4e00-\u9fa5])有限(?:责任)?公司", "有限公司", s)
    return s


def normalize_legal(name: str) -> str:
    """法定代表人：全半角、小写、去空白。姓名不同即冲突，不做近似匹配。"""
    s = unicodedata.normalize("NFKC", name or "").strip().lower()
    return "" if s in _EMPTY else _norm_space(s)


def normalize_bank(bank: str) -> str:
    """开户行：全半角、小写、去空白；「中国」前缀、公司措辞、商业银行措辞弱化后再比。

    比技能契约多剥两层，都是证照与台账的真实写法差异，不剥会误报主体冲突：
      「中国招商银行深圳分行」/「招商银行深圳分行」
      「中国银行股份有限公司福州鼓楼支行」/「中国银行福州鼓楼支行」
    「中国银行…」剥完只剩「银行…」，与「招商银行…」仍不相等，不会误判为一致。
    """
    s = unicodedata.normalize("NFKC", bank or "").strip().lower()
    if s in _EMPTY:
        return ""
    s = _norm_space(s)
    s = re.sub(r"(?:股份有限公司|有限责任公司|有限公司)", "", s)
    s = re.sub(r"(城市商业银行|商业银行)", "银行", s)
    s = re.sub(r"^中国(?=[\u4e00-\u9fa5]*(?:银行|支行|分行))", "", s)
    s = re.sub(r"(?:中国)?(?=(?:银行|支行|分行))", "", s)
    return s


def normalize_uscc(uscc: str) -> str:
    """统一社会信用代码：全半角、大写、去空白。"""
    s = unicodedata.normalize("NFKC", uscc or "").strip().upper()
    return _norm_space(s)


NORMALIZERS = {
    "name": normalize_org_name,
    "legal": normalize_legal,
    "bank": normalize_bank,
    "uscc": normalize_uscc,
}


def looks_unparsed(line: str) -> bool:
    low = line.lower()
    return any(h in low for h in SCAN_HINTS)


def _split_pairs(body: str) -> list[tuple[str, str]]:
    """`键=值` 串切分：键不含空格/等号，值可到下一个 `键=` 或行尾。"""
    keys = list(re.finditer(r"[^=\s]+=", body))
    out = []
    for i, m in enumerate(keys):
        key = m.group(0)[:-1]
        end = keys[i + 1].start() if i + 1 < len(keys) else len(body)
        val = body[m.end():end].strip()
        if key and val:
            out.append((key, val))
    return out


def parse_side_lines(text: str) -> tuple[dict, list[str]]:
    """解析「侧:键=值」文本。

    返回 ({侧: {供应商id, 字段id: 原始值}}, [未解析行])。
    未给 `供应商=` 时所有行归入 id 为空串的单一主体。
    """
    sides: dict = {"ledger": {}, "cert": {}}
    unresolved: list[str] = []
    current_id = ""
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if looks_unparsed(line):
            unresolved.append(line)
            continue
        m = re.match(r"^(供应商|供应商id|主体)\s*=\s*(.+)$", unicodedata.normalize("NFKC", line))
        if m:
            current_id = m.group(2).strip()
            continue
        parts = line.split(":", 1)
        if len(parts) != 2:
            unresolved.append(line)
            continue
        side_label = unicodedata.normalize("NFKC", parts[0]).strip().lower()
        side = SIDE_ALIASES.get(side_label)
        if side is None:
            unresolved.append(line)
            continue
        for key, val in _split_pairs(parts[1]):
            fid = ENTITY_FIELDS.get(unicodedata.normalize("NFKC", key).strip())
            if fid is None:
                continue
            v = unicodedata.normalize("NFKC", val).strip()
            if not v:
                continue
            bucket = sides[side].setdefault(current_id, {"id": current_id})
            bucket.setdefault(fid, v)
    return sides, unresolved


def read_ledger_export(path: Path) -> dict:
    """读台账导出（CSV / TSV）→ {id: {id, name, legal, bank, uscc}}。

    有表头按表头别名定位列；无表头按导出固定列序（id, 名称, 法定代表人, 开户行, 信用代码）。
    """
    text = read_text_auto(path)
    if not text.strip():
        raise SystemExit("台账导出为空文件：%s（引擎不猜台账内容）" % path)
    lines = text.splitlines()
    rows_iter = list(csv.reader(io.StringIO(text), delimiter="\t" if "\t" in lines[0] else ","))
    header = None
    out: dict = {}
    for rec in rows_iter:
        if not rec or not any(c.strip() for c in rec):
            continue
        cells = [unicodedata.normalize("NFKC", c).strip() for c in rec]
        lowered = [c.lower() for c in cells]
        if header is None and any(c in LEDGER_COLUMNS for c in lowered):
            header = [LEDGER_COLUMNS.get(c) for c in lowered]
            continue
        cols = header if header and len(header) == len(cells) else _default_header(len(cells))
        row: dict = {"id": ""}
        for fid, val in zip(cols, cells):
            if fid is None or not val:
                continue
            row[fid] = val
        if any(k in row for k in ("name", "legal", "bank", "uscc")):
            out[str(row.get("id", ""))] = row
    return out


def _default_header(width: int) -> list:
    """无表头时按导出的固定列序：id, 名称, 法定代表人, 开户行, 信用代码。"""
    order = ["id", "name", "legal", "bank", "uscc"]
    return order[:width] + [None] * max(0, width - len(order))


def compare(ledger: dict, cert: dict) -> dict:
    """单主体核验：只对两侧都非空且可归一化的字段下结论。

    PASS 要求四要素在两侧都录到且全部一致——只比对了两三项就给「一致」
    是假保证，缺哪一侧一律 MISSING_FIELD 转人工补录。
    """
    diffs: list[str] = []
    judged: list[str] = []
    for fid, nrm in NORMALIZERS.items():
        va = nrm(ledger.get(fid, ""))
        vb = nrm(cert.get(fid, ""))
        if not va or not vb:
            continue
        judged.append(fid)
        if va != vb:
            diffs.append("%s：台账「%s」≠ 证照「%s」" % (FIELD_LABELS[fid], ledger[fid], cert[fid]))
    ledger_only = [fid for fid in NORMALIZERS if ledger.get(fid) and not cert.get(fid)]
    cert_only = [fid for fid in NORMALIZERS if cert.get(fid) and not ledger.get(fid)]
    both_empty = [fid for fid in NORMALIZERS if not ledger.get(fid) and not cert.get(fid)]
    missing = (["%s（仅台账侧）" % FIELD_LABELS[f] for f in ledger_only]
               + ["%s（仅证照侧）" % FIELD_LABELS[f] for f in cert_only]
               + ["%s（两侧均未录）" % FIELD_LABELS[f] for f in both_empty])
    if not judged:
        verdict = UNKNOWN
        if not diffs:
            diffs.append("两侧无任何可判定字段（缺字段或无法解析）")
    elif diffs:
        verdict = CONFLICT
    elif missing:
        verdict = MISSING_FIELD
        diffs.append("四要素未全部比对，缺：" + "、".join(missing))
    else:
        verdict = PASS
    return {
        "verdict": verdict,
        "diffs": diffs,
        "judged_fields": judged,
        "ledger_only_fields": ledger_only,
        "cert_only_fields": cert_only,
        "missing_fields": missing,
        "needs_review": verdict != PASS,
    }


def vet_pair(ledger: dict, cert: dict) -> dict:
    """含缺侧保护的入口：任一侧为空 → MISSING_FIELD，绝不给「看起来一致」。"""
    if not ledger or not cert:
        missing = "证照" if ledger else "台账"
        return {
            "verdict": MISSING_FIELD,
            "diffs": ["只收到单侧信息，缺「%s」侧，无法比对" % missing],
            "judged_fields": [],
            "ledger_only_fields": sorted(k for k in ledger if k in NORMALIZERS),
            "cert_only_fields": sorted(k for k in cert if k in NORMALIZERS),
            "missing_fields": ["整侧缺失：%s" % missing],
            "needs_review": True,
        }
    return compare(ledger, cert)


def run(ledger_path: Path | None, cert_path: Path, pair_mode: bool) -> tuple[list, list]:
    """返回 (逐主体结论, 未解析行)。"""
    cert_text = read_text_auto(cert_path)
    if not cert_text.strip():
        raise SystemExit("证照侧文件为空：%s（缺侧不判，引擎不猜测证照内容）" % cert_path)
    sides, unresolved = parse_side_lines(cert_text)
    cert_rows = sides["cert"]
    ledger_rows: dict = {}

    if pair_mode:
        ledger_rows = {k: v for k, v in sides["ledger"].items()}
        if not ledger_rows:
            raise SystemExit("配对模式要求 cert 文件里同时给出「台账:…」与「证照:…」两侧行")
    elif ledger_path:
        ledger_rows = read_ledger_export(ledger_path)
        # 文本里若也写了台账侧，行式台账并入文件台账（同 id 以文件为准）
        for k, v in sides["ledger"].items():
            ledger_rows.setdefault(k or "", v)
    else:
        raise SystemExit("必须提供 --ledger 台账导出，或用 --pair 让两侧写在同一个文件里")

    ids = sorted(set(ledger_rows) | set(cert_rows), key=lambda x: (x == "", x))
    out = []
    for sid in ids:
        out.append({"supplier_id": sid, **vet_pair(ledger_rows.get(sid, {}), cert_rows.get(sid, {}))})
    return out, unresolved


def render_md(results: list, unresolved: list[str], ledger_name: str, cert_name: str) -> str:
    lines = [
        "# 供应商主体一致性核验报告",
        "",
        "- 核验日期：%s" % date.today().isoformat(),
        "- 台账侧：%s" % ledger_name,
        "- 证照侧：%s" % cert_name,
        "- 结论口径：PASS 要求四要素两侧都录到且逐条归一后相等；只比对部分要素给 MISSING_FIELD，"
        "无任何可判字段给 UNKNOWN，扫描件/图片行不进判定、只进未解析清单",
        "",
        "| 供应商 | 结论 | 已判定字段 | 差异 / 转人工原因 |",
        "|---|---|---|---|",
    ]
    for r in results:
        fields = "、".join(FIELD_LABELS[f] for f in r["judged_fields"]) or "—"
        reason = "；".join(r["diffs"]) if r["diffs"] else "一致"
        lines.append("| %s | %s | %s | %s |" % (r["supplier_id"] or "（未编号）", r["verdict"], fields, reason))
    review = [r for r in results if r["needs_review"]]
    lines += [
        "",
        "## 待人工清单",
        "",
    ]
    if review:
        for r in review:
            lines.append("- %s：%s" % (r["supplier_id"] or "（未编号）", "；".join(r["diffs"])))
            lines += ["  - 缺录：%s" % m for m in r.get("missing_fields", [])]
    else:
        lines.append("- 无")
    lines += ["", "## 未解析（扫描件 / 图片 / 无法识别的行）", ""]
    lines += ["- " + u for u in unresolved] if unresolved else ["- 无"]
    verdicts = {r["verdict"] for r in results}
    lines += [
        "",
        "---",
        "",
        "VERDICT：%s（待人工 %d / %d 个主体）" % (
            "全部一致" if verdicts == {PASS} else "存在冲突或待人工项",
            len(review), len(results)),
    ]
    return "\n".join(lines) + "\n"


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="供应商主体一致性核验（离线确定性引擎）")
    ap.add_argument("--ledger", type=Path, help="台账侧导出文件（CSV/TSV，含表头）")
    ap.add_argument("--cert", type=Path, required=True, help="证照侧文本（侧:键=值 行）")
    ap.add_argument("--pair", action="store_true", help="两侧都写在 --cert 文件里（单主体快速核验）")
    ap.add_argument("--out-dir", type=Path, default=None, help="报告输出目录，默认 dist/supplier-vet")
    ap.add_argument("--json", action="store_true", help="stdout 只输出严格 JSON")
    args = ap.parse_args(argv)

    if not args.cert.exists():
        print("证照侧文件不存在：%s" % args.cert, file=sys.stderr)
        return 1
    if args.ledger and not args.ledger.exists():
        print("台账侧文件不存在：%s" % args.ledger, file=sys.stderr)
        return 1

    results, unresolved = run(args.ledger, args.cert, args.pair)
    out_dir = args.out_dir or Path("dist/supplier-vet")
    out_dir.mkdir(parents=True, exist_ok=True)
    md_path = out_dir / ("supplier-vet-%s.md" % date.today().isoformat())
    js_path = out_dir / ("supplier-vet-%s.json" % date.today().isoformat())
    payload = {
        "scenario": "supplier_identity_vet",
        "generated_at": date.today().isoformat(),
        "ledger": str(args.ledger) if args.ledger else "(inline pair)",
        "cert": str(args.cert),
        "results": results,
        "unresolved": unresolved,
        "review_count": sum(1 for r in results if r["needs_review"]),
        "state": "REVIEW_REQUIRED" if any(r["needs_review"] for r in results) or unresolved else "DONE",
    }
    md_path.write_text(render_md(results, unresolved, payload["ledger"], str(args.cert)), encoding="utf-8")
    js_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    if args.json:
        print(json.dumps(payload, ensure_ascii=False))
    else:
        for r in results:
            print("%-10s %s %s" % (r["verdict"], r["supplier_id"] or "（未编号）", "；".join(r["diffs"])))
        print("报告：%s" % md_path)
        print("结论：%s" % payload["state"])
    return 0


if __name__ == "__main__":
    sys.exit(main())
