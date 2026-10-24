#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生鲜冻品多供应商报价横向预审（离线工具，零模型调用、零网络）。

输入是若干份**文本层**报价表（CSV / TSV / Markdown 竖线表），列头认中文与英文别名。
产出四部分：横向对照表 / 清洗台账 / 异常清单 / 不可比与不可解析（转人工）清单，
末行 VERDICT 只说「机器面无异常」或「存在待人工项」——选哪家供应商、是否下单归人。

判据与阈值唯一事实源是同目录的 quote_rules_config.json（改口径=改配置不改代码）：
  Q11 同品项跨供应商单价离散（同口径子组内 max/min 超阈值；跨口径只转人工不硬比）
  Q13 同一份报价单内同供应商同品项单价不一致
  Q14 起订量缺失 / 起订量高于报价量 / 报价量非起订量整倍
  Q15 表头声明了却没填的格占比（字段完整度低于阈值）
  Q16 同一物料写成多种名称（归一键相同、原始写法不同），info 留痕交人工确认
  Q17 同品项跨供应商交期离散（max/min 超阈值）
治理纪律（fail-closed）：规则缺失、threshold 为 null 且判定需要阈值、或 confirmed=false
时，一律只记 UNKNOWN 转人工，绝不硬判。

用法：
  python tools/quote_precheck.py --input-dir 报价目录
  python tools/quote_precheck.py a.csv b.csv --out-dir dist/quote-precheck
  python tools/quote_precheck.py --input-dir 报价目录 --json
  python tools/quote_precheck.py --input-dir tools/examples/quotes   # 随包样例，覆盖六条判据

退出码：0=完成（含待人工）1=输入不可用2=参数错误
"""
from __future__ import annotations

import argparse
import csv
import io
import json
import re
import sys
import unicodedata
from dataclasses import dataclass, field
from datetime import date
from pathlib import Path

from encoding_io import read_text_auto

# ---------- 列头别名（现场方言可用 --aliases-config 只增不减） ----------
ALIASES = {
    "item": ["品名", "品项", "物料", "物料名称", "商品", "商品名称", "名称", "item", "sku", "product"],
    "supplier": ["供应商", "厂商", "商家", "供货商", "supplier", "vendor"],
    "unit_price": ["单价", "报价", "价格", "单价元", "单价(元)", "unit_price", "price"],
    "qty": ["数量", "报价数量", "报价量", "qty", "quantity"],
    "moq": ["起订量", "最低起订量", "最小起订量", "起订", "moq", "min_order"],
    "package_unit": ["单位", "包装单位", "规格单位", "包装", "unit", "package"],
    "currency": ["币种", "币别", "货币", "currency"],
    "tax_basis": ["含税", "含税口径", "税", "tax"],
    "valid_until": ["有效期", "报价有效期", "有效期至", "valid_until", "validity"],
    "lead_time": ["交期", "交货周期", "到货周期", "交付周期", "lead_time", "delivery"],
}

# 不可比口径必须先转人工，绝不跨口径比价
NON_COMPARABLE_FIELDS = ("currency", "tax_basis", "package_unit")

TEXT_SUFFIXES = {".csv", ".tsv", ".txt", ".md"}
UNPARSEABLE_SUFFIXES = {".pdf", ".xlsx", ".xls", ".docx", ".doc", ".png", ".jpg", ".jpeg", ".bmp", ".tif", ".tiff"}

RULES = ("q11", "q13", "q14", "q15", "q16", "q17")


@dataclass(frozen=True)
class QuoteRecord:
    supplier: str
    item: str
    unit_price: float | None
    qty: float | None
    moq: float | None
    package_unit: str
    currency: str
    tax_basis: str
    valid_until: str
    lead_time: float
    source_file: str
    row_no: int
    raw_item: str = ""

    def key(self) -> str:
        # 横向对照的归一键：连标点一起剥，否则「冻鸡翅中 500g*20 / 冻鸡翅中500G*20」
        # 会被拆成两组，价差判据（Q11/Q17）直接失效。标点差异由 Q16 单独留痕转人工确认。
        return strip_punct(self.item)


@dataclass
class FileFacts:
    """单文件清洗台账：识别到的列、解析的行、丢弃的行与完整度。"""
    source_file: str
    header_found: bool = False
    columns_found: tuple = ()
    columns_missing: tuple = ()
    data_rows: int = 0
    dropped_rows: int = 0
    cells_expected: int = 0
    cells_filled: int = 0
    records: list = field(default_factory=list)
    unparsed: list = field(default_factory=list)

    @property
    def completeness(self) -> float:
        return 1.0 if self.cells_expected == 0 else self.cells_filled / self.cells_expected


# ---------- 清洗归一（纯函数） ----------

def to_halfwidth(s: str) -> str:
    return unicodedata.normalize("NFKC", s or "").strip()


CURRENCY_SYMBOLS = {
    "¥": "CNY", "￥": "CNY", "元": "CNY", "人民币": "CNY", "cny": "CNY", "rmb": "CNY",
    "$": "USD", "usd": "USD", "美元": "USD", "€": "EUR", "eur": "EUR", "hk$": "HKD",
}


def parse_money(value: str) -> tuple[float | None, str]:
    """返回 (数值, 币种)。千分位、币种符号、区间串（12.5~13.0 取不可解析）。"""
    s = to_halfwidth(str(value or "")).lower()
    if not s:
        return None, ""
    currency = ""
    for sym, code in CURRENCY_SYMBOLS.items():
        if sym.lower() in s:
            currency = code
            s = s.replace(sym.lower(), "")
            break
    s = s.replace(",", "").replace("，", "").replace(" ", "")
    if re.search(r"[-~～至]", s):
        return None, currency  # 区间报价：口径不唯一，转人工
    m = re.search(r"\d+(?:\.\d+)?", s)
    if not m:
        return None, currency
    try:
        return float(m.group(0)), currency
    except ValueError:
        return None, currency


def parse_number(value: str) -> float | None:
    s = to_halfwidth(str(value or "")).replace(",", "").replace("，", "").replace(" ", "")
    if not s:
        return None
    m = re.search(r"\d+(?:\.\d+)?", s)
    return float(m.group(0)) if m else None


LEAD_UNITS = (("小时", 1 / 24), ("hour", 1 / 24), ("h", 1 / 24), ("天", 1.0), ("日", 1.0), ("day", 1.0),
              ("周", 7.0), ("星期", 7.0), ("week", 7.0), ("月", 30.0), ("month", 30.0))


def parse_lead_days(value: str) -> float | None:
    """交期归一为天；不可解析返回 None（记 UNKNOWN，不猜）。"""
    s = to_halfwidth(str(value or "")).lower()
    if not s:
        return None
    m = re.search(r"\d+(?:\.\d+)?", s)
    if not m:
        return None
    num = float(m.group(0))
    for unit, factor in LEAD_UNITS:
        if unit in s:
            return round(num * factor, 3)
    return num  # 纯数字按天理解（生鲜报价单常规）


DATE_PATTERNS = (
    re.compile(r"(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})"),
)


def parse_valid_until(value: str) -> str:
    """有效期归一为 ISO；解析不出来返回 ""（记入不可比，不臆造日期）。"""
    s = to_halfwidth(str(value or ""))
    for pat in DATE_PATTERNS:
        m = pat.search(s)
        if m:
            y, mo, d = (int(g) for g in m.groups())
            if 1 <= mo <= 12 and 1 <= d <= 31:
                return "%04d-%02d-%02d" % (y, mo, d)
    return ""


def normalize_item(name: str) -> str:
    """品项归一键：全半角、大写、空白收敛、标点剥离（Q16 靠它识别拆组）。"""
    s = to_halfwidth(name or "").upper()
    s = re.sub(r"\s+", " ", s).strip()
    return s


def strip_punct(name: str) -> str:
    return re.sub(r"[\s\-_/·．.，,、（）()【】\[\]]+", "", to_halfwidth(name or "")).upper()


def norm_header(cell: str) -> str:
    s = strip_punct(cell).lower()
    for canon, alts in ALIASES.items():
        for alt in alts:
            if strip_punct(alt).lower() == s:
                return canon
    return ""


def detect_delimiter(text: str) -> str:
    head = text.splitlines()[0] if text.splitlines() else ""
    if "\t" in head:
        return "\t"
    if "|" in head and head.count("|") >= 2:
        return "|"
    return ","


def split_row(line: str, delim: str) -> list[str]:
    if delim == "|":
        return [c.strip() for c in line.strip().strip("|").split("|")]
    return next(csv.reader([line], delimiter=delim))


def is_separator_row(cells: list[str]) -> bool:
    return bool(cells) and all(re.fullmatch(r"[:\-\s]*", c) for c in cells)


def load_file(path: Path) -> FileFacts:
    facts = FileFacts(source_file=path.name)
    if path.suffix.lower() in UNPARSEABLE_SUFFIXES:
        facts.unparsed.append("%s：%s 属非文本层/需第三方解析器，请先转 CSV/TSV/MD 后重交" % (path.name, path.suffix))
        return facts
    text = read_text_auto(path)
    if not text.strip():
        facts.unparsed.append("%s：空文件" % path.name)
        return facts
    delim = detect_delimiter(text)
    rows = [split_row(l, delim) for l in text.splitlines() if l.strip()]
    rows = [r for r in rows if any(c.strip() for c in r)]
    header_idx, cols = None, None
    for i, cells in enumerate(rows[:10]):
        mapped = [norm_header(c) for c in cells]
        hits = [c for c in mapped if c]
        if len(set(hits)) >= 2 and "unit_price" in hits:
            header_idx, cols = i, mapped
            break
    if cols is None:
        facts.unparsed.append("%s：未识别到含「单价」的表头行，整表转人工" % path.name)
        return facts
    facts.header_found = True
    facts.columns_found = tuple(sorted(set(c for c in cols if c)))
    facts.columns_missing = tuple(c for c in ("item", "supplier", "unit_price", "qty", "moq", "package_unit")
                                  if c not in facts.columns_found)
    declared = [c for c in cols if c]

    def cell_at(cells, canon):
        if canon not in cols:
            return ""
        i = cols.index(canon)
        return cells[i].strip() if i < len(cells) else ""

    for ri in range(header_idx + 1, len(rows)):
        cells = rows[ri]
        if is_separator_row(cells):
            continue
        facts.data_rows += 1
        raw_item = cell_at(cells, "item")
        price, cur_col = parse_money(cell_at(cells, "unit_price"))
        if not normalize_item(raw_item) or price is None or price <= 0:
            facts.dropped_rows += 1
            facts.unparsed.append(
                "%s 第%d行：品名缺失，或单价不可解析/非正数（原值「%s」）"
                % (path.name, ri + 1, cell_at(cells, "unit_price") or "空"))
            continue
        rec = QuoteRecord(
            supplier=normalize_item(cell_at(cells, "supplier")),
            item=normalize_item(raw_item),
            unit_price=price,
            qty=parse_number(cell_at(cells, "qty")),
            moq=parse_number(cell_at(cells, "moq")),
            package_unit=to_halfwidth(cell_at(cells, "package_unit")).upper(),
            currency=(to_halfwidth(cell_at(cells, "currency")).upper() or cur_col),
            tax_basis=tax_basis_of(cell_at(cells, "tax_basis")),
            valid_until=parse_valid_until(cell_at(cells, "valid_until")),
            lead_time=parse_lead_days(cell_at(cells, "lead_time")) or 0.0,
            source_file=path.name,
            row_no=ri + 1,
            raw_item=raw_item,
        )
        facts.cells_filled += sum(1 for c in declared if cell_at(cells, c))
        facts.records.append(rec)
    # 完整度口径：只惩罚「表头声明了却没填」的格 = 声明列数 × 数据行数
    facts.cells_expected = len(declared) * facts.data_rows
    return facts


TAX_IN = ("含税", "含", "是", "y", "true", "1", "价税合计")
TAX_OUT = ("未税", "不含", "裸价", "净价", "否", "n", "false", "0")


def tax_basis_of(value: str) -> str:
    s = to_halfwidth(str(value or "")).lower()
    if not s:
        return ""
    if any(k in s for k in TAX_OUT):
        return "不含税"
    if any(k in s for k in TAX_IN):
        return "含税"
    return s


# ---------- 判据（纯函数） ----------

def rule_q11(records: list[QuoteRecord], cfg: dict) -> tuple[list, list]:
    """同品项跨供应商单价离散：max/min > threshold。

    先按品项归一键分组；同品项内若币种/含税/包装单位口径不一致，
    只在**同口径子组**内比价差（跨口径比价会造出假异常），并记一条不可比 UNKNOWN。
    """
    findings, uncertain = [], []
    th = cfg.get("threshold")
    if not cfg.get("confirmed") or not th:
        return findings, [{"rule": "q11", "reason": "判据未确认或无阈值，按治理纪律只记账不硬判"}]
    for key, rs in sorted(_group(records, lambda r: r.key()).items()):
        if len(rs) < 2:
            continue
        bad = _mix_flags(rs)
        if bad:
            uncertain.append({"rule": "q11", "item": key,
                              "reason": "同品项存在口径差异，跨口径价差不可比，改在同口径子组内比较：" + bad,
                              "evidence": _ev(rs)})
        for sub in _group(rs, lambda r: (r.currency, r.tax_basis, r.package_unit)).values():
            prices = [r.unit_price for r in sub if r.unit_price]
            if len(prices) < 2 or min(prices) <= 0:
                continue
            ratio = max(prices) / min(prices)
            if ratio > th:
                unit = sub[0].package_unit or "未标单位"
                basis = sub[0].tax_basis or "未标含税"
                cur = sub[0].currency or "未标币种"
                findings.append({"rule": "q11", "severity": "medium", "item": key,
                                 "message": "同口径（%s／%s／%s）跨供应商价差 %.2f 倍，超阈值 %s"
                                            % (cur, basis, unit, ratio, th),
                                 "evidence": _ev(sub)})
    return findings, uncertain


def rule_q13(records: list[QuoteRecord], cfg: dict) -> tuple[list, list]:
    """同一份报价单内，同供应商同品项出现不同单价。"""
    if not cfg.get("confirmed"):
        return [], [{"rule": "q13", "reason": "判据未确认，只记账不硬判"}]
    findings = []
    buckets: dict = {}
    for r in records:
        buckets.setdefault((r.source_file, r.supplier, r.key()), []).append(r)
    for (f, sup, key), rs in sorted(buckets.items()):
        prices = sorted({round(r.unit_price, 4) for r in rs if r.unit_price})
        if len(prices) > 1:
            findings.append({"rule": "q13", "severity": "medium", "item": key,
                             "message": "同单内同品项单价不一致：%s（%s／%s）" % ("、".join(_fmt(p) for p in prices), f, sup),
                             "evidence": _ev(rs)})
    return findings, []


def rule_q14(records: list[QuoteRecord], cfg: dict) -> tuple[list, list]:
    """起订量：缺失 → UNKNOWN；起订 > 报价量、报价量非整倍 → 记账。"""
    if not cfg.get("confirmed"):
        return [], [{"rule": "q14", "reason": "判据未确认，只记账不硬判"}]
    findings, uncertain = [], []
    for r in records:
        if r.moq is None:
            uncertain.append({"rule": "q14", "item": r.key(),
                              "reason": "未报起订量，起订/包装异常无法判定", "evidence": _ev([r])})
            continue
        if r.qty is not None and r.moq > r.qty:
            findings.append({"rule": "q14", "severity": "low", "item": r.key(),
                             "message": "起订量 %s 高于报价数量 %s（%s／%s）"
                                        % (_fmt(r.moq), _fmt(r.qty), r.source_file, r.supplier),
                             "evidence": _ev([r])})
        elif r.moq > 0 and r.qty is not None and not _is_multiple(r.qty, r.moq):
            findings.append({"rule": "q14", "severity": "info", "item": r.key(),
                             "message": "报价数量 %s 非起订量 %s 的整倍数（%s／%s）"
                                        % (_fmt(r.qty), _fmt(r.moq), r.source_file, r.supplier),
                             "evidence": _ev([r])})
    return findings, uncertain


def _is_multiple(qty: float, moq: float) -> bool:
    """整倍判定用除法取整比较，避开浮点取余的精度噪声（0.3 % 0.1 那类）。"""
    if moq <= 0:
        return True
    ratio = qty / moq
    return abs(ratio - round(ratio)) < 1e-9


def rule_q15(facts: list[FileFacts], cfg: dict) -> tuple[list, list]:
    """字段完整度：表头声明了却没填的格占比低于阈值 → REVIEW 级。"""
    th = cfg.get("threshold")
    if not cfg.get("confirmed") or not th:
        return [], [{"rule": "q15", "reason": "判据未确认或无阈值，只记账不硬判"}]
    findings, uncertain = [], []
    for f in facts:
        if not f.header_found or f.data_rows == 0:
            continue
        if f.completeness < th:
            findings.append({"rule": "q15", "severity": "medium", "item": f.source_file,
                             "message": "字段完整度 %.0f%% 低于阈值 %.0f%%，未填列：%s"
                                        % (f.completeness * 100, th * 100, "、".join(f.columns_missing) or "无"),
                             "evidence": ["%s:表头" % f.source_file]})
        for c in f.columns_missing:
            uncertain.append({"rule": "q15", "item": f.source_file, "reason": "表头未声明列「%s」，该维度不参与判定" % c})
    return findings, uncertain


def rule_q16(records: list[QuoteRecord], cfg: dict) -> tuple[list, list]:
    """同物料写成多种名称：归一键相同、原始写法不同 → info 留痕，交人工确认确为同一物料。"""
    if not cfg.get("confirmed"):
        return [], [{"rule": "q16", "reason": "判据未确认，规则静默"}]
    findings = []
    buckets: dict = {}
    for r in records:
        buckets.setdefault(r.key(), set()).add(r.raw_item or r.item)
    for canon, raws in sorted(buckets.items()):
        if len(raws) > 1:
            findings.append({"rule": "q16", "severity": "info", "item": canon,
                             "message": "同一归一键下出现 %d 种写法，引擎已合并比较，请人工确认确为同一物料：%s"
                                        % (len(raws), "、".join(sorted(raws))),
                             "evidence": _ev([r for r in records if r.key() == canon])})
    return findings, []


def rule_q17(records: list[QuoteRecord], cfg: dict) -> tuple[list, list]:
    """同品项跨供应商交期离散：max/min > threshold（只对 >0 的交期比较）。"""
    th = cfg.get("threshold")
    if not cfg.get("confirmed") or not th:
        return [], [{"rule": "q17", "reason": "判据未确认或无阈值，只记账不硬判"}]
    findings, uncertain = [], []
    for key, rs in sorted(_group(records, lambda r: r.key()).items()):
        declared = [r for r in rs if r.lead_time and r.lead_time > 0]
        if len(rs) >= 2 and len(declared) < 2:
            uncertain.append({"rule": "q17", "item": key,
                              "reason": "交期缺失或不可解析（仅 %d/%d 家申报），无法横向比较" % (len(declared), len(rs)),
                              "evidence": _ev(rs)})
            continue
        if len(declared) < 2:
            continue
        vals = [r.lead_time for r in declared]
        if min(vals) > 0 and max(vals) / min(vals) > th:
            findings.append({"rule": "q17", "severity": "medium", "item": key,
                             "message": "同品项交期离散 %.1f 倍，超阈值 %s" % (max(vals) / min(vals), th),
                             "evidence": _ev(declared)})
    return findings, uncertain


def _group(records: list[QuoteRecord], key_fn) -> dict:
    out: dict = {}
    for r in records:
        out.setdefault(key_fn(r), []).append(r)
    return out


def _mix_flags(rs: list[QuoteRecord]) -> str:
    parts = []
    for f in NON_COMPARABLE_FIELDS:
        vals = {getattr(r, f, "") for r in rs if getattr(r, f, "")}
        if len(vals) > 1:
            parts.append("%s 出现 %s 种取值" % (f, len(vals)))
    return "；".join(parts)


def _ev(rs: list[QuoteRecord]) -> list[str]:
    return sorted({"%s:%d" % (r.source_file, r.row_no) for r in rs})


def _fmt(v) -> str:
    return ("%g" % v) if isinstance(v, (int, float)) else str(v)


# ---------- 裁决 ----------

SEVERITY_RANK = {"critical": 3, "high": 2, "medium": 1, "low": 1, "info": 0}


def compute_verdict(findings: list, uncertain: list) -> str:
    """只有 info 级 finding 且无转人工项 → PASS；否则 REVIEW_REQUIRED。"""
    if any(SEVERITY_RANK.get(f["severity"], 0) >= 1 for f in findings) or uncertain:
        return "REVIEW_REQUIRED"
    return "DONE"


# ---------- 报告 ----------

def render_md(records: list[QuoteRecord], facts: list[FileFacts], findings: list,
              uncertain: list, verdict: str, inputs: list[str]) -> str:
    L = ["# 生鲜冻品报价预审报告", "",
         "- 预审日期：%s" % date.today().isoformat(),
         "- 输入：%s" % "、".join(inputs),
         "- 定位：横向拉平 + 异常预审。**选商与下单归人**，本报告不代拍板。", ""]

    L += ["## 一、横向对照表（按品项归一键）", ""]
    groups = _group(records, lambda r: r.key())
    for key in sorted(groups):
        rs = sorted(groups[key], key=lambda r: (r.unit_price or 0, r.supplier))
        raws = sorted({r.raw_item or r.item for r in rs})
        label = key if len(raws) == 1 else "%s（写法 %d 种，见 Q16）" % (key, len(raws))
        L += ["### %s" % label, "",
              "| 供应商 | 单价 | 数量 | 起订量 | 包装单位 | 币种 | 含税 | 交期(天) | 有效期 | 来源行 |",
              "|---|---|---|---|---|---|---|---|---|---|"]
        for r in rs:
            L.append("| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s:%d |" % (
                r.supplier or "—", _fmt(r.unit_price), _fmt(r.qty) if r.qty is not None else "—",
                _fmt(r.moq) if r.moq is not None else "—", r.package_unit or "—", r.currency or "—",
                r.tax_basis or "—", _fmt(r.lead_time) if r.lead_time else "—", r.valid_until or "—",
                r.source_file, r.row_no))
        mix = _mix_flags(rs)
        sub_lines = []
        for sub in _group(rs, lambda r: (r.currency, r.tax_basis, r.package_unit)).values():
            prices = [r.unit_price for r in sub if r.unit_price]
            if len(prices) >= 2 and min(prices) > 0:
                sub_lines.append("%s/%s/%s 共 %d 行，最低 %s / 最高 %s，价差 %.2f 倍" % (
                    sub[0].currency or "未标币种", sub[0].tax_basis or "未标含税",
                    sub[0].package_unit or "未标单位", len(sub), _fmt(min(prices)), _fmt(max(prices)),
                    max(prices) / min(prices)))
        if not mix:
            L += ["", "口径一致。%s" % ("；".join(sub_lines) if sub_lines else "有效单价不足两条，价差未计算")]
        else:
            L += ["", "口径不一致（%s）：跨口径不可比，不参与排序结论。" % mix]
            if sub_lines:
                L.append("已按同口径子组单独比较：%s。" % "；".join(sub_lines))
        L.append("")

    L += ["## 二、清洗台账", "", "| 文件 | 表头 | 数据行 | 丢弃行 | 声明列 | 未声明列 | 完整度 |",
          "|---|---|---|---|---|---|---|"]
    for f in facts:
        comp = "—" if (not f.header_found and not f.records) else "%.0f%%" % (f.completeness * 100)
        L.append("| %s | %s | %d | %d | %s | %s | %s |" % (
            f.source_file, "识别" if f.header_found else "未识别", f.data_rows, f.dropped_rows,
            "、".join(f.columns_found) or "—", "、".join(f.columns_missing) or "—", comp))
    L.append("")

    L += ["## 三、异常清单", ""]
    if findings:
        L += ["| 判据 | 级别 | 品项/文件 | 结论 | 证据 |", "|---|---|---|---|---|"]
        for x in findings:
            L.append("| %s | %s | %s | %s | %s |" % (
                x["rule"].upper(), x["severity"], x["item"], x["message"], ", ".join(x["evidence"])))
    else:
        L.append("- 机器面无异常。")
    L.append("")

    L += ["## 四、转人工清单（不可比 / 不可解析 / 缺字段）", ""]
    if uncertain:
        for u in uncertain:
            ev = ("（证据：%s）" % ", ".join(u["evidence"])) if u.get("evidence") else ""
            L.append("- %s｜%s：%s%s" % (u.get("rule", "-").upper(), u.get("item") or "文件级", u["reason"], ev))
    else:
        L.append("- 无")
    for f in facts:
        for line in f.unparsed:
            L.append("- UNCERTAIN｜%s" % line)
    L += ["", "---", "", "VERDICT：%s" % ("存在待人工项（REVIEW_REQUIRED）" if verdict == "REVIEW_REQUIRED"
                                          else "机器面无异常（DONE）——选商结论归人"), ""]
    return "\n".join(L)


def load_rules(path: Path | None) -> dict:
    if path and path.exists():
        return json.loads(path.read_text(encoding="utf-8"))
    for cand in (Path(__file__).with_name("quote_rules_config.json"), Path("tools/quote_rules_config.json")):
        if cand.exists():
            return json.loads(cand.read_text(encoding="utf-8"))
    raise SystemExit("缺少判据配置 quote_rules_config.json：没有阈值事实源就不出判定")


def merge_aliases(path: Path | None) -> None:
    """现场方言只增不减：新别名并入，不改已有映射。"""
    if not path or not path.exists():
        return
    extra = json.loads(path.read_text(encoding="utf-8"))
    for canon, alts in extra.items():
        if canon in ALIASES:
            ALIASES[canon] = list(dict.fromkeys(ALIASES[canon] + [str(a) for a in alts]))


def collect_inputs(args) -> list[Path]:
    files: list[Path] = []
    if args.input_dir:
        if not args.input_dir.is_dir():
            raise SystemExit("输入目录不存在：%s" % args.input_dir)
        files = sorted(p for p in args.input_dir.iterdir() if p.is_file())
    files += [p for p in args.files if p.is_file()]
    return files


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="生鲜冻品多供应商报价横向预审（离线确定性引擎）")
    ap.add_argument("files", nargs="*", type=Path, help="报价文件（CSV/TSV/MD）")
    ap.add_argument("--input-dir", type=Path, help="报价文件目录")
    ap.add_argument("--rules-config", type=Path, help="判据阈值配置，默认 tools/quote_rules_config.json")
    ap.add_argument("--aliases-config", type=Path, help="列头别名扩展（现场方言，只增不减）")
    ap.add_argument("--out-dir", type=Path, default=Path("dist/quote-precheck"))
    ap.add_argument("--json", action="store_true")
    args = ap.parse_args(argv)

    merge_aliases(args.aliases_config)
    files = collect_inputs(args)
    if not files:
        print("没有可读输入：--input-dir 或文件参数至少给一个", file=sys.stderr)
        return 1

    facts = [load_file(p) for p in files]
    records = [r for f in facts for r in f.records]
    if not records:
        print("所有输入都读不出报价行，见转人工清单", file=sys.stderr)

    cfg = load_rules(args.rules_config)
    findings: list = []
    uncertain: list = []
    for rid in RULES:
        rule_cfg = cfg.get(rid, {})
        if rid == "q15":
            f, u = rule_q15(facts, rule_cfg)
        else:
            f, u = {"q11": rule_q11, "q13": rule_q13, "q14": rule_q14,
                    "q16": rule_q16, "q17": rule_q17}[rid](records, rule_cfg)
        findings += f
        uncertain += u

    verdict = compute_verdict(findings, uncertain)
    payload = {
        "scenario": "fresh-frozen-quote-precheck",
        "generated_at": date.today().isoformat(),
        "inputs": [p.name for p in files],
        "rules_version": cfg.get("rules_config_version", ""),
        "records": [{**r.__dict__} for r in records],
        "file_facts": [{"source_file": f.source_file, "header_found": f.header_found,
                        "columns_found": list(f.columns_found), "columns_missing": list(f.columns_missing),
                        "data_rows": f.data_rows, "dropped_rows": f.dropped_rows,
                        "completeness": round(f.completeness, 4), "unparsed": f.unparsed} for f in facts],
        "findings": findings,
        "uncertain": uncertain,
        "state": verdict,
    }
    args.out_dir.mkdir(parents=True, exist_ok=True)
    stem = "quote-precheck-%s" % date.today().isoformat()
    (args.out_dir / (stem + ".md")).write_text(
        render_md(records, facts, findings, uncertain, verdict, [p.name for p in files]), encoding="utf-8")
    (args.out_dir / (stem + ".json")).write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    if args.json:
        print(json.dumps({**payload, "report_file": str(args.out_dir / (stem + ".md")),
                          "findings_file": str(args.out_dir / (stem + ".json"))}, ensure_ascii=False))
    else:
        print("报价 %d 行 / 文件 %d 个；异常 %d 条；转人工 %d 条"
              % (len(records), len(files), len(findings), len(uncertain)))
        for x in findings:
            print("  [%s/%s] %s：%s" % (x["rule"].upper(), x["severity"], x["item"], x["message"]))
        print("报告：%s" % (args.out_dir / (stem + ".md")))
        print("VERDICT：%s" % verdict)
    return 0


if __name__ == "__main__":
    sys.exit(main())
