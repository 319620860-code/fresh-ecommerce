#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""两个离线引擎（供应商主体一致性核验 / 生鲜冻品报价预审）的确定性单测。

跑法（仓库根）：
  python -m unittest discover -s tools -p "test_*.py" -v
CI 里同一条命令；这些用例不调模型、不联网、不读写业务库，只吃 fixtures 与临时目录。
"""
from __future__ import annotations

import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
if str(TOOLS) not in sys.path:
    sys.path.insert(0, str(TOOLS))

import quote_precheck as qp            # noqa: E402
import supplier_identity_vet as sv     # noqa: E402

QUOTES = TOOLS / "examples" / "quotes"
SUPPLIERS = TOOLS / "examples" / "supplier"


def silent(fn, argv):
    """跑 CLI 入口，但不把它的 stdout/stderr 灌进测试日志。"""
    with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
        return fn(argv)


def rec(item, supplier, price, **kw):
    """按被测规则的最小必要字段造报价行；其余口径字段可覆盖。"""
    return qp.QuoteRecord(
        supplier=qp.normalize_item(supplier),
        item=qp.normalize_item(item),
        unit_price=price,
        qty=kw.get("qty"),
        moq=kw.get("moq"),
        package_unit=kw.get("unit", "箱"),
        currency=kw.get("currency", "CNY"),
        tax_basis=kw.get("tax", "含税"),
        valid_until=kw.get("valid", ""),
        lead_time=kw.get("lead", 0.0),
        source_file=kw.get("file", "x.csv"),
        row_no=kw.get("row", 2),
        raw_item=item,
    )


def rule_cfg(name):
    cfg = json.loads((TOOLS / "quote_rules_config.json").read_text(encoding="utf-8"))
    return cfg[name]


class EncodingGuardTests(unittest.TestCase):
    """现场导出的文件常是 Windows GBK；读错编码比出来的每一条都是垃圾。"""

    def test_gbk_ledger_export_is_readable(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "ledger_gbk.csv"
            p.write_bytes("9,甲公司,张三,中国银行福州鼓楼支行,91350100M00012X34K\n".encode("gbk"))
            rows = sv.read_ledger_export(p)
            self.assertEqual(rows["9"]["name"], "甲公司")
            self.assertEqual(rows["9"]["bank"], "中国银行福州鼓楼支行")

    def test_gbk_quote_file_is_readable(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "报价GBK.csv"
            p.write_bytes("品名,供应商,单价,数量,起订量\n冻鸡翅中,A供应商,118.00,100,50\n".encode("gbk"))
            facts = qp.load_file(p)
            self.assertEqual(facts.records[0].item, "冻鸡翅中")
            self.assertEqual(facts.records[0].supplier, "A供应商")

    def test_empty_inputs_are_refused_not_guessed(self):
        with tempfile.TemporaryDirectory() as td:
            empty = Path(td) / "empty.csv"
            empty.write_text("", encoding="utf-8")
            with self.assertRaises(SystemExit):
                sv.read_ledger_export(empty)
            with self.assertRaises(SystemExit):
                sv.run(SUPPLIERS / "台账导出_样例.csv", empty, False)


class CleaningTests(unittest.TestCase):
    def test_halfwidth_and_money(self):
        self.assertEqual(qp.to_halfwidth("１，３８０"), "1,380")
        self.assertEqual(qp.parse_money("1,380.00"), (1380.0, ""))
        self.assertEqual(qp.parse_money("￥118.00"), (118.0, "CNY"))
        self.assertEqual(qp.parse_money("US$ 20"), (20.0, "USD"))
        self.assertIsNone(qp.parse_money("12.5~13.0")[0], "区间价必须转人工，不能取一端")
        self.assertIsNone(qp.parse_money("面议")[0])

    def test_number_and_lead_and_validity(self):
        self.assertEqual(qp.parse_number("1,000"), 1000.0)
        self.assertIsNone(qp.parse_number(""))
        self.assertEqual(qp.parse_lead_days("48小时"), 2.0)
        self.assertEqual(qp.parse_lead_days("1周"), 7.0)
        self.assertEqual(qp.parse_lead_days("3天"), 3.0)
        self.assertEqual(qp.parse_lead_days("5"), 5.0)
        self.assertIsNone(qp.parse_lead_days("尽快发货"))
        self.assertEqual(qp.parse_valid_until("2026年11月30日"), "2026-11-30")
        self.assertEqual(qp.parse_valid_until("2026/11/30"), "2026-11-30")
        self.assertEqual(qp.parse_valid_until("长期有效"), "")

    def test_item_normalization_does_not_collide(self):
        self.assertEqual(rec("冻鸡翅中 500g*20", "A", 1).key(), rec("冻鸡翅中500G*20", "B", 1).key())
        self.assertNotEqual(rec("冻鸡翅中", "A", 1).key(), rec("冻鸡翅中1号", "A", 1).key(),
                            "只有标点/空白/大小写可消融，字符差异绝不碰撞")

    def test_header_aliases(self):
        self.assertEqual(qp.norm_header("单价"), "unit_price")
        self.assertEqual(qp.norm_header(" Price "), "unit_price")
        self.assertEqual(qp.norm_header("最低起订量"), "moq")
        self.assertEqual(qp.norm_header("交货周期"), "lead_time")
        self.assertEqual(qp.norm_header("备注"), "")

    def test_tax_basis(self):
        self.assertEqual(qp.tax_basis_of("含税"), "含税")
        self.assertEqual(qp.tax_basis_of("不含税"), "不含税")
        self.assertEqual(qp.tax_basis_of("是"), "含税")
        self.assertEqual(qp.tax_basis_of("否"), "不含税")
        self.assertEqual(qp.tax_basis_of(""), "")

    def test_delimiter_and_separator_rows(self):
        self.assertEqual(qp.detect_delimiter("a\tb\tc"), "\t")
        self.assertEqual(qp.detect_delimiter("| 品名 | 单价 |"), "|")
        self.assertEqual(qp.detect_delimiter("品名,单价"), ",")
        self.assertTrue(qp.is_separator_row(["---", ":--"]))
        self.assertFalse(qp.is_separator_row(["鸡翅", "118"]))

    def test_load_file_accepts_markdown_table(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "报价.md"
            p.write_text("| 品名 | 供应商 | 单价 | 起订量 |\n|---|---|---|---|\n"
                         "| 冻鸡翅中 | A供应商 | ￥118.00 | 50 |\n", encoding="utf-8")
            facts = qp.load_file(p)
            self.assertTrue(facts.header_found)
            self.assertEqual(facts.data_rows, 1, "分隔行不算数据行")
            self.assertEqual(facts.records[0].unit_price, 118.0)
            self.assertEqual(facts.records[0].currency, "CNY", "单价符号里的币种要落到口径字段")
            self.assertEqual(facts.records[0].moq, 50.0)

    def test_load_file_needs_a_price_header_row(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "notes.csv"
            p.write_text("备注,说明\n今天到货,新鲜\n", encoding="utf-8")
            facts = qp.load_file(p)
            self.assertFalse(facts.header_found)
            self.assertTrue(any("未识别到含「单价」的表头" in u for u in facts.unparsed))

    def test_load_file_drops_unparseable_price(self):
        facts = qp.load_file(QUOTES / "冻品报价_C.csv")
        self.assertTrue(facts.header_found)
        self.assertEqual(facts.data_rows, 2)
        self.assertEqual(facts.dropped_rows, 1)
        self.assertTrue(any("12.5~13.0" in u for u in facts.unparsed))
        self.assertIn("qty", facts.columns_missing, "表头未声明数量列要点名")

    def test_load_file_non_text_input_goes_to_manual(self):
        facts = qp.load_file(QUOTES / "证照扫描件.pdf")
        self.assertFalse(facts.header_found)
        self.assertEqual(facts.records, [])
        self.assertEqual(len(facts.unparsed), 1)


class QuoteRuleTests(unittest.TestCase):
    def test_q11_fires_inside_same_caliber(self):
        rows = [rec("鸡翅中", "A供应商", 118), rec("鸡翅中", "B供应商", 70)]
        findings, uncertain = qp.rule_q11(rows, rule_cfg("q11"))
        self.assertEqual([f["rule"] for f in findings], ["q11"])
        self.assertIn("1.69", findings[0]["message"])
        self.assertEqual(uncertain, [])

    def test_q11_below_threshold_and_single_price_are_silent(self):
        self.assertEqual(qp.rule_q11([rec("鸡翅中", "A", 100), rec("鸡翅中", "B", 140)],
                                     rule_cfg("q11"))[0], [])
        self.assertEqual(qp.rule_q11([rec("鸡翅中", "A", 100), rec("鸡翅中", "B", 90)],
                                     rule_cfg("q11"))[0], [], "1.11 倍不到 1.5 倍不得报异常")
        self.assertEqual(qp.rule_q11([rec("鸡翅中", "A", 100)], rule_cfg("q11"))[0], [])

    def test_q11_cross_caliber_never_compares_prices(self):
        rows = [rec("虾滑", "A", 100, unit="箱"), rec("虾滑", "B", 1, unit="袋")]
        findings, uncertain = qp.rule_q11(rows, rule_cfg("q11"))
        self.assertEqual(findings, [], "跨包装单位比价会造出假异常")
        self.assertTrue(any("不可比" in u["reason"] for u in uncertain))

    def test_q11_fail_closed_without_confirmed_rule(self):
        rows = [rec("鸡翅中", "A", 118), rec("鸡翅中", "B", 70)]
        for cfg in ({"confirmed": True, "threshold": None}, {"confirmed": False, "threshold": 1.5}):
            findings, uncertain = qp.rule_q11(rows, cfg)
            self.assertEqual(findings, [], "阈值缺失或未确认时禁止硬判")
            self.assertEqual(len(uncertain), 1)

    def test_q13_same_supplier_same_file_only(self):
        rows = [rec("牛腩块", "B供应商", 1380, file="b.csv", row=3),
                rec("牛腩块", "B供应商", 1420, file="b.csv", row=4)]
        findings, _ = qp.rule_q13(rows, rule_cfg("q13"))
        self.assertEqual(len(findings), 1)
        self.assertIn("1380、1420", findings[0]["message"])
        other = [rec("牛腩块", "A供应商", 1380, file="a.csv"), rec("牛腩块", "B供应商", 1420, file="b.csv")]
        self.assertEqual(qp.rule_q13(other, rule_cfg("q13"))[0], [], "跨供应商不是同单不一致")

    def test_q14_one_finding_per_row(self):
        findings, uncertain = qp.rule_q14([rec("牛腩块", "A", 1380, qty=30, moq=40)], rule_cfg("q14"))
        self.assertEqual([f["severity"] for f in findings], ["low"], "起订高于报价量时不再叠整倍数提示")
        findings, uncertain = qp.rule_q14([rec("牛腩块", "A", 1380, qty=50, moq=40)], rule_cfg("q14"))
        self.assertEqual([f["severity"] for f in findings], ["info"])
        findings, uncertain = qp.rule_q14([rec("虾滑", "A", 245, qty=20, moq=None)], rule_cfg("q14"))
        self.assertEqual(findings, [])
        self.assertEqual(len(uncertain), 1, "未报起订量必须转人工，不能当作无异常")

    def test_q14_is_multiple_immune_to_float_noise(self):
        self.assertNotEqual(0.3 % 0.1, 0.0, "浮点取余有噪声，整倍判定不能直接用它")
        self.assertTrue(qp._is_multiple(0.3, 0.1))
        self.assertTrue(qp._is_multiple(30, 10))
        self.assertFalse(qp._is_multiple(35, 10))
        self.assertTrue(qp._is_multiple(35, 0), "起订量为 0 视作不约束")

    def test_q15_completeness_only_punishes_declared_but_empty(self):
        f = qp.FileFacts(source_file="a.csv", header_found=True, data_rows=2,
                        cells_expected=8, cells_filled=4, columns_missing=("qty",))
        findings, uncertain = qp.rule_q15([f], rule_cfg("q15"))
        self.assertEqual(len(findings), 1)
        self.assertIn("50%", findings[0]["message"])
        self.assertEqual(len(uncertain), 1)
        ok = qp.FileFacts(source_file="b.csv", header_found=True, data_rows=2,
                          cells_expected=8, cells_filled=8)
        self.assertEqual(qp.rule_q15([ok], rule_cfg("q15"))[0], [])

    def test_q15_fail_closed(self):
        f = qp.FileFacts(source_file="a.csv", header_found=True, data_rows=1,
                         cells_expected=4, cells_filled=1)
        findings, uncertain = qp.rule_q15([f], {"confirmed": True, "threshold": None})
        self.assertEqual(findings, [])
        self.assertEqual(len(uncertain), 1)

    def test_q16_spelling_variants_are_recorded_not_hidden(self):
        rows = [rec("冻牛腩块 10kg", "A", 1380), rec("冻牛腩块10KG", "B", 1400)]
        findings, _ = qp.rule_q16(rows, rule_cfg("q16"))
        self.assertEqual(len(findings), 1)
        self.assertEqual(findings[0]["severity"], "info")
        self.assertIn("2 种写法", findings[0]["message"])
        self.assertEqual(qp.rule_q16([rec("冻牛腩块10kg", "A", 1), rec("冻虾滑", "A", 2)],
                                    rule_cfg("q16"))[0], [])

    def test_q17_lead_time_dispersion_and_missing(self):
        rows = [rec("鸡翅中", "A", 100, lead=2), rec("鸡翅中", "B", 100, lead=7)]
        findings, uncertain = qp.rule_q17(rows, rule_cfg("q17"))
        self.assertEqual(len(findings), 1)
        self.assertIn("3.5", findings[0]["message"])
        self.assertEqual(uncertain, [])
        rows = [rec("鸡翅中", "A", 100, lead=2), rec("鸡翅中", "B", 100, lead=5)]
        self.assertEqual(qp.rule_q17(rows, rule_cfg("q17"))[0], [], "2.5 倍不到阈值")
        rows = [rec("鸡翅中", "A", 100, lead=2), rec("鸡翅中", "B", 100, lead=0)]
        self.assertEqual(qp.rule_q17(rows, rule_cfg("q17"))[0], [])
        self.assertEqual(len(qp.rule_q17(rows, rule_cfg("q17"))[1]), 1, "交期只报一家要转人工")

    def test_verdict_boundaries(self):
        self.assertEqual(qp.compute_verdict([], []), "DONE")
        self.assertEqual(qp.compute_verdict([{"severity": "info"}], []), "DONE")
        self.assertEqual(qp.compute_verdict([{"severity": "low"}], []), "REVIEW_REQUIRED")
        self.assertEqual(qp.compute_verdict([], [{"reason": "x"}]), "REVIEW_REQUIRED")


class QuoteEndToEndTests(unittest.TestCase):
    def test_examples_produce_all_four_sections(self):
        with tempfile.TemporaryDirectory() as td:
            code = silent(qp.main, ["--input-dir", str(QUOTES), "--out-dir", td, "--json"])
            self.assertEqual(code, 0, "跑通即 0；REVIEW_REQUIRED 不是引擎失败")
            files = sorted(Path(td).iterdir())
            md = next(f for f in files if f.suffix == ".md")
            js = next(f for f in files if f.suffix == ".json")
            payload = json.loads(js.read_text(encoding="utf-8"))
            self.assertEqual(payload["state"], "REVIEW_REQUIRED")
            rules = {f["rule"] for f in payload["findings"]}
            self.assertEqual(rules, {"q11", "q13", "q14", "q15", "q16", "q17"},
                             "随包样例必须把六条判据全部踩到")
            text = md.read_text(encoding="utf-8")
            for section in ("横向对照表", "清洗台账", "异常清单", "转人工清单", "VERDICT"):
                self.assertIn(section, text)
            self.assertTrue(any("pdf" in str(u).lower() for ff in payload["file_facts"]
                                for u in ff["unparsed"]), "扫描件事必须出现在转人工留痕里")

    def test_missing_input_is_error_not_silent_pass(self):
        with tempfile.TemporaryDirectory() as td:
            with self.assertRaises(SystemExit):
                silent(qp.main, ["--input-dir", str(Path(td) / "nope")])
            self.assertEqual(silent(qp.main, ["--input-dir", td]), 1,
                             "空目录必须报错，不能出一份「无异常」报告")


class SupplierNormalizerTests(unittest.TestCase):
    def test_org_name(self):
        self.assertEqual(sv.normalize_org_name("冻鲜源（福建）食品有限公司"), "冻鲜源食品有限公司")
        self.assertEqual(sv.normalize_org_name("恒达冷链物流股份有限公司"),
                         sv.normalize_org_name("恒达冷链物流有限公司"))
        self.assertEqual(sv.normalize_org_name("绿原蔬菜专业合作社"), "绿原蔬菜专业合作社")
        self.assertNotEqual(sv.normalize_org_name("海昇水产有限公司"), "海昇水产有限公司第二分公司")

    def test_legal_name(self):
        self.assertEqual(sv.normalize_legal(" 王 秀兰 "), "王秀兰")
        self.assertEqual(sv.normalize_legal("无"), "")
        self.assertNotEqual(sv.normalize_legal("王秀兰"), sv.normalize_legal("王秀兰2"))

    def test_bank_prefix_and_company_wording_are_stripped_but_banks_stay_distinct(self):
        self.assertEqual(sv.normalize_bank("中国招商银行深圳分行"), sv.normalize_bank("招商银行深圳分行"))
        self.assertEqual(sv.normalize_bank("中国银行股份有限公司福州鼓楼支行"),
                         sv.normalize_bank("中国银行福州鼓楼支行"),
                         "证照写全称、台账写简称是同一开户行，不得误报冲突")
        self.assertNotEqual(sv.normalize_bank("中国银行福州鼓楼支行"),
                            sv.normalize_bank("招商银行福州鼓楼支行"), "剥「中国」不得把两家行并成一家")
        self.assertEqual(sv.normalize_bank("北京城市商业银行"), sv.normalize_bank("北京银行"))

    def test_uscc(self):
        self.assertEqual(sv.normalize_uscc(" 91350100m00012x34k "), "91350100M00012X34K")
        self.assertEqual(sv.normalize_uscc("９１３５０１００"), "91350100")

    def test_scan_lines_are_unparsed(self):
        for line in ("证照:[图片] 营业执照", "scan001.jpg", "扫描件 1页", "OCR 结果"):
            self.assertTrue(sv.looks_unparsed(line), line)
        self.assertFalse(sv.looks_unparsed("证照:名称=海昇水产有限公司"))


class SupplierParsingTests(unittest.TestCase):
    def test_parse_side_lines(self):
        sides, unresolved = sv.parse_side_lines(
            "供应商=S1\n台账:名称=甲公司 法人=张三\n证照:名称=甲公司 法定代表人=张三\n"
            "供应商=S2\nb:名称=乙公司\n乱七八糟\n证照:名称=  \n[图片] 扫描件")
        self.assertEqual(sides["ledger"]["S1"]["legal"], "张三")
        self.assertEqual(sides["cert"]["S1"]["name"], "甲公司")
        self.assertEqual(sides["cert"]["S2"]["name"], "乙公司", "侧别名 b 等同证照")
        self.assertEqual(len(unresolved), 2, "无冒号行与扫描行都进未解析，不参与判定")

    def test_read_ledger_export_with_header(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "ledger.csv"
            p.write_text("id,name,legal_representative,bank_name,credit_code\n"
                         "9,甲公司,张三,中国银行福州鼓楼支行,91350100M00012X34K\n", encoding="utf-8")
            rows = sv.read_ledger_export(p)
            self.assertEqual(rows["9"]["legal"], "张三")
            self.assertEqual(rows["9"]["uscc"], "91350100M00012X34K")

    def test_read_ledger_export_without_header_uses_column_order(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "ledger.csv"
            p.write_text("9,甲公司,张三,中国银行福州鼓楼支行,91350100M00012X34K\n", encoding="utf-8")
            rows = sv.read_ledger_export(p)
            self.assertEqual(rows["9"]["bank"], "中国银行福州鼓楼支行")


class SupplierVerdictTests(unittest.TestCase):
    FULL_LEDGER = {"name": "甲公司", "legal": "张三", "bank": "中国银行福州鼓楼支行",
                   "uscc": "91350100M00012X34K"}

    def test_pass_requires_all_four_elements(self):
        r = sv.compare(self.FULL_LEDGER, dict(self.FULL_LEDGER))
        self.assertEqual(r["verdict"], sv.PASS)
        self.assertFalse(r["needs_review"])

    def test_partial_elements_are_missing_field_not_pass(self):
        cert = {"name": "甲公司", "uscc": "91350100M00012X34K"}
        r = sv.compare(self.FULL_LEDGER, cert)
        self.assertEqual(r["verdict"], sv.MISSING_FIELD, "只比对两项就给「一致」是假保证")
        self.assertTrue(r["needs_review"])
        self.assertEqual(len(r["missing_fields"]), 2)

    def test_conflict_beats_missing_field(self):
        cert = dict(self.FULL_LEDGER, uscc="91350100M00012X34L")
        cert.pop("bank")
        self.assertEqual(sv.compare(self.FULL_LEDGER, cert)["verdict"], sv.CONFLICT)

    def test_no_common_field_is_unknown(self):
        r = sv.compare({"name": "甲公司"}, {"uscc": "91350100M00012X34K"})
        self.assertEqual(r["verdict"], sv.UNKNOWN)

    def test_missing_side_is_missing_field(self):
        r = sv.vet_pair(self.FULL_LEDGER, {})
        self.assertEqual(r["verdict"], sv.MISSING_FIELD)
        self.assertIn("证照", r["diffs"][0])
        self.assertEqual(sv.vet_pair({}, {})["verdict"], sv.MISSING_FIELD)

    def test_uscc_typo_last_digit_conflicts(self):
        cert = dict(self.FULL_LEDGER, uscc="91350100M00012X34L")
        r = sv.compare(self.FULL_LEDGER, cert)
        self.assertEqual(r["verdict"], sv.CONFLICT)
        self.assertIn("统一社会信用代码", r["diffs"][0])


class SupplierEndToEndTests(unittest.TestCase):
    def test_example_covers_every_verdict(self):
        results, unresolved = sv.run(SUPPLIERS / "台账导出_样例.csv",
                                     SUPPLIERS / "证照录入_样例.txt", False)
        self.assertEqual([r["verdict"] for r in results],
                         [sv.PASS, sv.PASS, sv.CONFLICT, sv.MISSING_FIELD, sv.MISSING_FIELD])
        self.assertEqual(len(unresolved), 1, "扫描行只进未解析清单")
        self.assertTrue(results[1]["diffs"] == [], "「中国招商银行」写法差异必须判为一致")

    def test_cli_writes_report_and_json(self):
        with tempfile.TemporaryDirectory() as td:
            code = silent(sv.main, ["--ledger", str(SUPPLIERS / "台账导出_样例.csv"),
                                    "--cert", str(SUPPLIERS / "证照录入_样例.txt"),
                                    "--out-dir", td, "--json"])
            self.assertEqual(code, 0)
            files = sorted(Path(td).iterdir())
            self.assertEqual(len(files), 2)
            payload = json.loads(next(f for f in files if f.suffix == ".json").read_text(encoding="utf-8"))
            self.assertEqual(payload["state"], "REVIEW_REQUIRED")
            self.assertEqual(payload["review_count"], 3)

    def test_pair_mode_single_subject(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "pair.txt"
            p.write_text("供应商=P1\n台账:名称=甲公司 法人=张三 开户行=招商银行深圳分行 统一社会信用代码=91350100M00012X34K\n"
                         "证照:名称=甲公司 法人=张三 开户行=中国招商银行深圳分行 统一社会信用代码=91350100M00012X34K\n",
                         encoding="utf-8")
            code = silent(sv.main, ["--pair", "--cert", str(p), "--out-dir", td, "--json"])
            self.assertEqual(code, 0)
            payload = json.loads(next(f for f in sorted(Path(td).iterdir())
                                      if f.suffix == ".json").read_text(encoding="utf-8"))
            self.assertEqual(payload["state"], "DONE")


if __name__ == "__main__":
    unittest.main(verbosity=2)
