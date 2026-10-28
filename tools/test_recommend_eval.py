#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""推荐离线评估（留一法 HR@K）的确定性单测。

跑法（仓库根）：
  python -m unittest discover -s tools -p "test_*.py"
CI 里同一条命令；不调模型、不联网、不读写业务库，只吃 fixtures 与临时目录。

期望值全部手工推算。fixtures 里刻意做出「协同过滤 0 命中、热度基线 5 命中」这种反直觉
数字——它证明这套判据真能报出「线上算法跑输基线」，而不是无论喂什么都给个高分。
"""
from __future__ import annotations

import contextlib
import hashlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
if str(TOOLS) not in sys.path:
    sys.path.insert(0, str(TOOLS))

import recommend_eval as rc  # noqa: E402

SAMPLE = TOOLS / "examples" / "recommend" / "interactions_sample.csv"
HEADER = "用户ID,商品ID,行为类型,行为时间\n"


def spec(user, item, event, time):
    return (user, item, event, time)


def csv_text(specs, header=HEADER, sep=","):
    return header + "".join(sep.join(s) + "\n" for s in specs)


def rows(specs):
    """明细 → (user, item, event, time, seq)，seq 与解析器的数据行序一致（从 0 起）。"""
    return [(u, i, e, t, n) for n, (u, i, e, t) in enumerate(specs)]


def silent_main(argv):
    """跑 CLI 入口，吞掉报告 stdout，返回 stdout 文本。"""
    with contextlib.redirect_stdout(io.StringIO()) as out, contextlib.redirect_stderr(io.StringIO()):
        code = rc.main(argv)
    return code, out.getvalue()


def triple(user, first, second, third):
    """同一用户三次交互，时间严格递增（第三次即留一法目标）。"""
    return [spec(user, first, "CLICK", "2026-10-01 01:00:00"),
            spec(user, second, "CLICK", "2026-10-01 02:00:00"),
            spec(user, third, "ORDER", "2026-10-01 03:00:00")]


# 7 用户 × 3 交互。目标：u1/u2→3，u3→4，u4/u5→9，u6/u7→5（商品 5 从不出现在任何训练行里）。
Z2 = (triple("u1", "1", "2", "3") + triple("u2", "1", "2", "3") + triple("u3", "1", "2", "4")
      + triple("u4", "3", "4", "9") + triple("u5", "3", "4", "9")
      + triple("u6", "9", "1", "5") + triple("u7", "9", "1", "5"))


class LoadInteractionsTests(unittest.TestCase):
    def test_中文表头与行为别名归一(self):
        text = csv_text([spec("u1", "101", "加购", "2026-10-01 01:00:00"),
                         spec("u1", "102", "支付", "2026-10-01 02:00:00"),
                         spec("u1", "103", "浏览", "2026-10-01 03:00:00")])
        got, stats = rc.load_interactions(text)
        self.assertEqual([(r[0], r[1], r[2]) for r in got],
                         [("u1", "101", "CART"), ("u1", "102", "ORDER"), ("u1", "103", "CLICK")])
        self.assertEqual((stats["total_rows"], stats["usable_rows"], stats["ignored_rows"]), (3, 3, 0))

    def test_识别线上表的英文列名(self):
        """EXPORT_SQL 导出的列名必须原样能吃进来，否则取数与评估两头对不上。"""
        text = "user_id,product_id,behavior_type,created_at\n7,101,ORDER,2026-10-01 01:00:00\n"
        got, stats = rc.load_interactions(text)
        self.assertEqual(got, [("7", "101", "ORDER", "2026-10-01 01:00:00", 0)])
        self.assertEqual(stats["ignored_rows"], 0)

    def test_白名单外的行为只计数不入库(self):
        text = csv_text([spec("u1", "101", "点击", "2026-10-01 01:00:00"),
                         spec("u1", "102", "收藏", "2026-10-01 02:00:00")])
        got, stats = rc.load_interactions(text)
        self.assertEqual(len(got), 1)
        self.assertEqual(stats["ignored_rows"], 1)
        self.assertEqual(stats["ignored_reasons"]["行为不在白名单"], 1)

    def test_制表符导出与逗号导出等价(self):
        """`mysql --batch` 给的是 TSV；判据是两种分隔符解析结果完全一致。"""
        specs = [spec("u1", "101", "点击", "2026-10-01 01:00:00"),
                 spec("u2", "102", "下单", "2026-10-01 02:00:00")]
        comma, _ = rc.load_interactions(csv_text(specs))
        tab, _ = rc.load_interactions(csv_text(specs, header=HEADER.replace(",", "\t"), sep="\t"))
        self.assertEqual(comma, tab)
        self.assertEqual(len(comma), 2)

    def test_缺列与坏行分别计数(self):
        text = HEADER + "u1,,点击,2026-10-01 01:00:00\nu1,101,点击\n"
        got, stats = rc.load_interactions(text)
        self.assertEqual(got, [])
        self.assertEqual(stats["total_rows"], 2)
        self.assertEqual(stats["ignored_reasons"]["缺 user 或 item"], 1)
        self.assertEqual(stats["ignored_reasons"]["列数不足"], 1)

    def test_空文件与缺user列都判不可用(self):
        for text, reason in [("", "空文件"), ("页面,标题\n1,2\n", "缺少 user/item 列")]:
            got, stats = rc.load_interactions(text)
            self.assertEqual(got, [], text)
            self.assertIn(reason, stats["ignored_reasons"])

    def test_没有行为列时按浏览计(self):
        text = "用户ID,商品ID,行为时间\nu1,101,2026-10-01 01:00:00\n"
        got, stats = rc.load_interactions(text)
        self.assertEqual(got, [("u1", "101", "CLICK", "2026-10-01 01:00:00", 0)])
        self.assertEqual(stats["usable_rows"], 1)


class LeaveOneOutTests(unittest.TestCase):
    def test_目标是最后一个新出现的商品(self):
        # a,b,a,c → 首次出现顺序 [a,b,c]，目标 c，训练集为 c 之前的 a,b,a
        cases, skipped = rc.leave_one_out(rows([spec("u", "a", "点击", "2026-10-01 01:00:00"),
                                                spec("u", "b", "点击", "2026-10-01 02:00:00"),
                                                spec("u", "a", "点击", "2026-10-01 03:00:00"),
                                                spec("u", "c", "下单", "2026-10-01 04:00:00")]))
        self.assertEqual(skipped, 0)
        self.assertEqual(len(cases), 1)
        self.assertEqual(cases[0]["target"], "c")
        self.assertEqual(cases[0]["seen"], {"a", "b"})
        self.assertEqual([r[1] for r in cases[0]["train_rows"]], ["a", "b", "a"])

    def test_留出之后的重复行为不回灌训练集(self):
        """a,b,c,b：若把 c 之后那条 b 留在训练集，c 会被算进已见集合、被候选池排除，该用户永远不可能命中。"""
        cases, _ = rc.leave_one_out(rows([spec("u", "a", "点击", "2026-10-01 01:00:00"),
                                         spec("u", "b", "点击", "2026-10-01 02:00:00"),
                                         spec("u", "c", "下单", "2026-10-01 03:00:00"),
                                         spec("u", "b", "点击", "2026-10-01 04:00:00")]))
        self.assertEqual(cases[0]["target"], "c")
        self.assertNotIn("c", cases[0]["seen"])
        self.assertEqual([r[1] for r in cases[0]["train_rows"]], ["a", "b"])

    def test_乱序输入先按时间排序再留一(self):
        shuffled = rows([spec("u", "c", "下单", "2026-10-01 03:00:00"),
                         spec("u", "a", "点击", "2026-10-01 01:00:00"),
                         spec("u", "b", "点击", "2026-10-01 02:00:00")])
        cases, _ = rc.leave_one_out(shuffled)
        self.assertEqual(cases[0]["target"], "c")

    def test_只有一个商品的用户计入冷启动(self):
        cases, skipped = rc.leave_one_out(rows(Z2 + [spec("u8", "1", "点击", "2026-10-01 09:00:00")]))
        self.assertEqual(len(cases), 7)
        self.assertEqual(skipped, 1)
        self.assertNotIn("u8", [c["user"] for c in cases])


class ScoringTests(unittest.TestCase):
    def test_协同过滤按邻居对未见商品的交互次数计分(self):
        item_users = {"A": {"u1", "u2"}, "B": {"u1", "u3"}}
        user_train_items = {"u1": ["A", "B"], "u2": ["A", "C", "C"], "u3": ["B", "D"]}
        got = rc.cf_scores("u1", {"A", "B"}, item_users, user_train_items)
        self.assertEqual(dict(got), {"C": 2, "D": 1})   # 邻居 u2 两次 C、u3 一次 D；已见的 A/B 不入候选

    def test_协同过滤无邻居时候选为空(self):
        self.assertEqual(dict(rc.cf_scores("u1", {"A"}, {"A": {"u1"}}, {"u1": ["A"]})), {})

    def test_热度基线排除已交互商品(self):
        self.assertEqual(rc.popularity_scores({"a"}, {"a": 9, "b": 3, "c": 1}), {"b": 3, "c": 1})

    def test_并列按商品ID升序(self):
        self.assertEqual(rc.stable_rank({"9": 2, "3": 2, "4": 2}, 5), ["3", "4", "9"])
        self.assertEqual(rc.stable_rank({"b": 5, "a": 5}, 2), ["a", "b"])

    def test_数字ID与编码ID混排不报错(self):
        scores = {it: 1 for it in ("P10", "9", "P2", "100")}
        self.assertEqual(rc.stable_rank(scores, 4), ["9", "100", "P10", "P2"])

    def test_截断长度不超过候选数(self):
        self.assertEqual(rc.stable_rank({"x": 1, "y": 2}, 10), ["y", "x"])

    def test_随机基线与字典插入顺序无关且跨进程可复现(self):
        """内置 hash() 每进程加盐，会把同一份数据打出不同结果；md5 打乱才谈得上「可复现基线」。"""
        scores = {str(i): 0 for i in range(20)}
        a = rc.stable_rank(scores, 5, salt=rc.DEFAULT_SEED)
        b = rc.stable_rank({k: 0 for k in reversed(list(scores))}, 5, salt=rc.DEFAULT_SEED)
        self.assertEqual(a, b)
        self.assertEqual(a, ["1", "14", "10", "11", "16"])
        expected = sorted(scores, key=lambda it: hashlib.md5(f"{rc.DEFAULT_SEED}:{it}".encode("utf-8")).hexdigest())[:5]
        self.assertEqual(a, expected)
        self.assertNotEqual(a, rc.stable_rank(scores, 5, salt="other-seed"))

    def test_随机基线不看分数(self):
        """热度基线靠分数排，随机基线只认种子——否则两个基线退化成同一个。"""
        self.assertEqual(rc.stable_rank({"a": 1, "b": 2, "c": 99}, 3, salt=rc.DEFAULT_SEED),
                         rc.stable_rank({"a": 99, "b": 0, "c": 0}, 3, salt=rc.DEFAULT_SEED))
        self.assertEqual(rc.stable_rank({"hot": 99, "cold": 0}, 1), ["hot"])


class EvaluateTests(unittest.TestCase):
    def test_Z2样例的手算指标(self):
        """K=5：池内 5 个商品，每个用户未见候选只有 3 个，热度/随机必含目标；协同过滤在这份数据上一路选错。"""
        payload = rc.evaluate(rows(Z2), topk=(5,))
        self.assertEqual(payload["users_evaluated"], 7)
        self.assertEqual(payload["users_skipped_cold_start"], 0)
        self.assertEqual(payload["interactions_usable"], 21)
        self.assertEqual(payload["item_pool"], 5)
        m = payload["metrics"]
        self.assertEqual((m["cf"]["hits@5"], m["popularity"]["hits@5"], m["random"]["hits@5"]), (0, 5, 5))
        self.assertEqual((m["cf"]["hr@5"], m["popularity"]["hr@5"]), (0.0, 0.7143))
        self.assertEqual(m["cf"]["empty_candidates"], 2)      # u4/u5 的邻居只交互过已见商品
        self.assertEqual(m["popularity"]["empty_candidates"], 0)

    def test_K为1时热度基线吃并列规则(self):
        """u1/u2 的候选 {3,4,9} 同为 2 次，并列取 ID 最小的 3 才命中；u3 目标 4 落在其后 → 不命中。"""
        payload = rc.evaluate(rows(Z2), topk=(1,))
        self.assertEqual(payload["metrics"]["popularity"]["hits@1"], 2)
        self.assertEqual(payload["metrics"]["cf"]["hits@1"], 0)

    def test_多个K共用一次前向计算(self):
        payload = rc.evaluate(rows(Z2), topk=(1, 3, 5))
        self.assertEqual(payload["topk"], [1, 3, 5])
        self.assertEqual([payload["metrics"]["popularity"][f"hits@{k}"] for k in (1, 3, 5)], [2, 5, 5])

    def test_重复运行结果一致(self):
        first = rc.evaluate(rows(Z2), topk=(5, 10))
        second = rc.evaluate(rows(Z2), topk=(5, 10))
        self.assertEqual(json.dumps(first, sort_keys=True), json.dumps(second, sort_keys=True))

    def test_无合格用户时不除零(self):
        payload = rc.evaluate(rows([spec("u1", "a", "点击", "2026-10-01 01:00:00"),
                                    spec("u2", "b", "点击", "2026-10-01 01:00:00")]), topk=(5,))
        self.assertEqual(payload["users_evaluated"], 0)
        self.assertEqual(payload["users_skipped_cold_start"], 2)
        self.assertEqual(payload["metrics"]["cf"]["hr@5"], 0.0)

    def test_口径边界随载荷一起交付(self):
        """离线数字最容易被过度解读，caveats 必须跟着 JSON 走，不能只写在报告正文里。"""
        payload = rc.evaluate(rows(Z2), topk=(5,))
        self.assertEqual(len(payload["caveats"]), 3)
        self.assertTrue(any("limit" in c for c in payload["caveats"]))


class ReportTests(unittest.TestCase):
    def test_样例报告含判读行与三档模型(self):
        payload = rc.evaluate(rows(Z2), topk=(5,))
        stats = {"ignored_rows": 1, "ignored_reasons": {"行为不在白名单": 1}}
        text = rc.render_report(payload, stats, "fixtures/Z2.csv")
        self.assertIn("# 推荐离线评估报告（留一法 HR@K）", text)
        self.assertIn("协同过滤（线上同款）", text)
        self.assertIn("热度基线", text)
        self.assertIn("随机基线", text)
        self.assertIn("该参数不该上线", text)             # cf 0.00% < 热度 71.43%
        self.assertIn("行为不在白名单×1", text)
        self.assertEqual(text.count("- 线上 SQL 有 limit"), 1)

    def test_跑赢基线时判读换口径(self):
        payload = rc.evaluate(rows(Z2), topk=(5,))
        payload["metrics"]["cf"]["hr@5"] = 0.9
        text = rc.render_report(payload, {"ignored_rows": 0, "ignored_reasons": {}}, "x.csv")
        self.assertIn("协同过滤优于或持平热度基线", text)
        self.assertIn("忽略 0 条（无）", text)


class CliTests(unittest.TestCase):
    def test_样例跑出的指标被钉住(self):
        """这组数字同时是 CI 的判据：改动评估口径必然撞红。"""
        with tempfile.TemporaryDirectory() as td:
            code, out = silent_main(["--input", str(SAMPLE), "--out-dir", td, "--json"])
        self.assertEqual(code, 0)
        payload = json.loads(out)                              # --json 时 stdout 只有载荷，可直接重定向
        self.assertEqual(payload["users_evaluated"], 12)
        self.assertEqual(payload["users_skipped_cold_start"], 2)
        self.assertEqual(payload["interactions_usable"], 86)
        self.assertEqual(payload["item_pool"], 26)
        self.assertEqual(payload["input_stats"]["ignored_rows"], 1)
        m = payload["metrics"]
        self.assertEqual((m["cf"]["hr@5"], m["popularity"]["hr@5"], m["random"]["hr@5"]), (1.0, 0.6667, 0.25))
        self.assertLess(m["random"]["hr@5"], m["popularity"]["hr@5"])
        self.assertLess(m["popularity"]["hr@5"], m["cf"]["hr@5"])

    def test_不加json时打印人读报告(self):
        with tempfile.TemporaryDirectory() as td:
            code, out = silent_main(["--input", str(SAMPLE), "--out-dir", td])
        self.assertEqual(code, 0)
        self.assertIn("推荐离线评估报告", out)
        self.assertNotIn('"metrics"', out)

    def test_报告以utf8落盘(self):
        with tempfile.TemporaryDirectory() as td:
            code, _ = silent_main(["--input", str(SAMPLE), "--out-dir", td])
            path = Path(td) / "recommend_eval_report.md"
            self.assertEqual(code, 0)
            self.assertIn("留一法", path.read_text(encoding="utf-8"))

    def test_gbk导出文件可读(self):
        """现场导出的 CSV 常是 GBK；读成乱码会让所有用户退化成冷启动，必须显式覆盖。"""
        with tempfile.TemporaryDirectory() as td:
            src = Path(td) / "gbk.csv"
            src.write_bytes(csv_text(triple("u1", "1", "2", "3") + triple("u2", "1", "2", "3"))
                            .encode("gbk"))
            code, out = silent_main(["--input", str(src), "--out-dir", td, "--json"])
        self.assertEqual(code, 0)
        payload = json.loads(out)
        self.assertEqual(payload["users_evaluated"], 2)
        self.assertEqual(payload["metrics"]["cf"]["hr@5"], 0.0)   # 池内无 3 → 谁都命中不了，但不该报错

    def test_坏输入退出码1坏参数2(self):
        with tempfile.TemporaryDirectory() as td:
            missing = Path(td) / "nope.csv"
            empty = Path(td) / "empty.csv"
            empty.write_text("", encoding="utf-8")
            self.assertEqual(silent_main(["--input", str(missing), "--out-dir", td])[0], 1)
            self.assertEqual(silent_main(["--input", str(empty), "--out-dir", td])[0], 1)
            self.assertEqual(silent_main(["--input", str(SAMPLE), "--topk", "0", "--out-dir", td])[0], 2)
            self.assertEqual(silent_main(["--input", str(SAMPLE), "--topk", "abc", "--out-dir", td])[0], 2)
            self.assertEqual(silent_main(["--out-dir", td])[0], 2)

    def test_export_sql给出可直接导出的取数语句(self):
        code, out = silent_main(["--export-sql"])
        self.assertEqual(code, 0)
        self.assertIn("user_behavior", out)
        self.assertIn("behavior_type IN ('CLICK', 'CART', 'ORDER')", out)


if __name__ == "__main__":
    unittest.main(verbosity=2)
