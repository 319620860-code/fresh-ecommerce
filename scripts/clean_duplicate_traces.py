# -*- coding: utf-8 -*-
"""
清洗物流轨迹中的重复节点（仅删重复，不动其他业务数据）。

适用场景：
  线上演示站曾因「半小时达自动拣货漏设 packed 标志」+ addTrace 零去重，
  导致单个订单出现多条「已打包」轨迹。本脚本对 state.json 做外科手术式清洗：
    - 按 (orderId, node) 去重，每个节点只保留最早一条（traceTime 升序的首条）；
    - 同步把订单标志补一致：存在「拣货中/已打包」轨迹则 pickingStarted=1；
      存在「已打包」轨迹则 packed=1（与后端幂等口径对齐，避免后续再被重复写入）。

仅修改 traces 与受影响订单的 pickingStarted/packed 两个字段，
绝不碰用户、商户、商品、订单金额等其他数据 —— 符合「只清这一个坏单」诉求。

用法：
  python clean_duplicate_traces.py <state.json> [--out <out.json>] [--dry-run]

  <state.json>  导出的全量状态（线上管理员 /api/system/export 的 body）
  --out         输出路径，缺省则原地覆盖输入文件
  --dry-run     只报告会删几条，不写文件
"""
import argparse
import json
import sys

# 一个订单里，这些物流节点理论上只应出现一次；出现多次即视为重复，仅保留最早一条。
SINGLE_NODES = {
    "已下单", "已支付", "已接单", "拣货中", "已打包",
    "已发货", "运输中", "派送中", "已签收", "已取消", "退款中",
}


def clean_state(state, dry_run=False):
    traces = state.get("traces", [])
    orders = {o.get("id"): o for o in state.get("orders", [])}

    # 按 orderId 分组
    by_order = {}
    for t in traces:
        by_order.setdefault(t.get("orderId"), []).append(t)

    removed = 0
    fixed_orders = 0
    for oid, lst in by_order.items():
        # 按 traceTime 升序，稳定保序
        lst.sort(key=lambda x: str(x.get("traceTime", "")))
        seen = {}
        keep = []
        for t in lst:
            node = t.get("node")
            if node in SINGLE_NODES:
                if node in seen:
                    removed += 1
                    continue  # 重复节点，丢弃
                seen[node] = True
            keep.append(t)

        if len(keep) != len(lst):
            # 写回该订单的轨迹（原地替换整段）
            # 注意：traces 是平铺数组，这里用 id 列表定位
            keep_ids = {id(t) for t in keep}
            # 用对象身份替换不便，改为构造新 traces 数组
            # 在循环外统一重建，这里仅标记
            by_order[oid] = ("__REBUILD__", keep)

        # 补订单标志
        o = orders.get(oid)
        if o is not None:
            has_picking = any(t.get("node") in ("拣货中", "已打包") for t in keep)
            has_packed = any(t.get("node") == "已打包" for t in keep)
            if has_picking and o.get("pickingStarted") != 1:
                o["pickingStarted"] = 1
                fixed_orders += 1
            if has_packed and o.get("packed") != 1:
                o["packed"] = 1
                fixed_orders += 1

    # 重建 traces 数组（去掉被丢弃的重复项）
    if any(isinstance(v, tuple) for v in by_order.values()):
        new_traces = []
        for t in traces:
            owner = by_order.get(t.get("orderId"))
            if isinstance(owner, tuple) and t not in owner[1]:
                continue
            new_traces.append(t)
        state["traces"] = new_traces

    if not dry_run:
        pass  # 调用方负责写盘
    return removed, fixed_orders


def main():
    ap = argparse.ArgumentParser(description="清洗物流轨迹重复节点")
    ap.add_argument("state", help="state.json 路径（导出全量）")
    ap.add_argument("--out", help="输出路径，缺省原地覆盖")
    ap.add_argument("--dry-run", action="store_true", help="只报告，不写盘")
    args = ap.parse_args()

    with open(args.state, "r", encoding="utf-8") as f:
        state = json.load(f)

    removed, fixed = clean_state(state, dry_run=args.dry_run)

    print(f"[clean] 重复轨迹节点待删除: {removed} 条")
    print(f"[clean] 订单标志待修正(pickingStarted/packed): {fixed} 单")

    if args.dry_run:
        print("[clean] --dry-run：未写盘")
        return

    out = args.out or args.state
    with open(out, "w", encoding="utf-8") as f:
        json.dump(state, f, ensure_ascii=False, indent=2)
    print(f"[clean] 已写出: {out}")


if __name__ == "__main__":
    main()
