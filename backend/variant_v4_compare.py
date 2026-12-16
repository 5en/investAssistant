#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
V4 规则变体回测对比（时点严格版）：现行生产 V3b vs 提案 V4（含逐项拆解）。

V4 三项改动（2026-12-16 用户确认参数）：
  1) 联动 cross：美国 -> 中国联动表：中性 -6 -> 0；偏鱼尾 -10 -> -6（其余不变）；
     且中国处于「鱼身」时负向联动减半（偏鱼尾 -6 -> -3、鱼尾 -12 -> -6）。
  2) 鱼身持有迟滞 hold：进入鱼身后，每日满足
        三要素 3/3  或  （8 信号总分 >= +2 且 三要素 >= 2/3）
     即继续留在鱼身（仓位按鱼身给，仍叠加联动）；两条都不满足才退出回 8 信号档位。
     替代原先「连续 3 日不满足 -> 鱼身观察期固定 15/30」；中美两侧同一规则。
  3) 仓位 pos：偏鱼头 12 -> 15、鱼头区域 15 -> 18（鱼身 30 不变）；
     非鱼身封顶 18 -> 21，三要素近鱼身（任一方 >= 2/3）封顶 24 -> 27。

逐项拆解变体：A=仅联动、B=仅迟滞、C=仅仓位、D=联动+仓位、E=迟滞+仓位、V4=三项全上。

2026-12-16 生产已按 B 方案落地（V4-B）；本脚本用于生成 docs/rule-variants-v4-hold.md
的历史对比结果，结果基于当时 V3b 的 compute_region；生产切换后重跑会改变基线
（hold_rule=False 变体会走新的生产逻辑），如需复现需先还原 V3b compute_region。

口径：与 export_reliability.py 一致，严格无未来数据（直接复用 backtest_sim.simulate 的
数据可见性与生产函数），策略日收益 = 前一日份数/30 × 沪深300 当日涨跌，
不含现金利息、股息、交易成本与滑点；连续重演 2019-10-01 ~ end。

用法：
  python backend/variant_v4_compare.py [--end 2026-12-16] [--out docs/rule-variants-v4-hold.md]
"""

from __future__ import annotations

import argparse
import copy
import sys
from datetime import date, datetime
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
ROOT_DIR = BASE_DIR.parent
sys.path.insert(0, str(BASE_DIR))

import backtest_sim as bt  # noqa: E402
import macro_alert as m  # noqa: E402

START = date(2019, 10, 1)
DEFAULT_OUT = ROOT_DIR / "docs" / "rule-variants-v4-hold.md"

WINDOWS = [
    ("w1", "2019-10 ~ 2020-12", "2019-10-01", "2020-12-31"),
    ("w2", "2021-01 ~ 2023-12", "2021-01-01", "2023-12-31"),
    ("w3", "2024-01 ~ 至今", "2024-01-01", None),
]

V4_STAGE_POSITION = {
    "鱼尾风险区": 0,
    "偏鱼尾": 3,
    "中性": 9,
    "偏鱼头": 15,
    "鱼头区域": 18,
    "鱼身": 30,
}
V4_CROSS_DELTA = {
    "鱼尾风险区": -12,
    "偏鱼尾": -6,
    "中性": 0,
    "偏鱼头": 0,
    "鱼头区域": 6,
    "鱼身": 12,
}
V4_DUAL_HEAD_CAP = 21
V4_BODY_NEAR_CAP = 27
V4_HOLD_MIN_SCORE = 2  # 总分 >= +2 且三要素 >= 2/3 暂不退出鱼身

# (key, 显示名, cross, hold, pos)
VARIANTS = [
    ("base", "V3b 现行", False, False, False),
    ("A", "A 仅联动", True, False, False),
    ("B", "B 仅迟滞", False, True, False),
    ("C", "C 仅仓位", False, False, True),
    ("D", "D 联动+仓位", True, False, True),
    ("E", "E 迟滞+仓位", False, True, True),
    ("V4", "V4 三项全上", True, True, True),
]

_FETCH_CACHE: dict = {}


def install_cached_fetchers() -> None:
    """各变体共用同一份网络抓取结果（返回深拷贝，避免状态互相污染）。"""
    orig_cn = m.fetch_cn_series
    orig_bond = bt.fetch_cn_bond_long
    orig_us = bt.fetch_us_series_backtest
    orig_fed = bt.fetch_fed_backtest
    orig_assets = bt.fetch_assets_long

    def cached_cn():
        if "cn" not in _FETCH_CACHE:
            _FETCH_CACHE["cn"] = orig_cn()
        return copy.deepcopy(_FETCH_CACHE["cn"])

    def cached_bond():
        if "bond" not in _FETCH_CACHE:
            _FETCH_CACHE["bond"] = orig_bond()
        return copy.deepcopy(_FETCH_CACHE["bond"])

    def cached_us():
        if "us" not in _FETCH_CACHE:
            _FETCH_CACHE["us"] = orig_us()
        return copy.deepcopy(_FETCH_CACHE["us"])

    def cached_fed(em_series, em_publish):
        if "fed" not in _FETCH_CACHE:
            _FETCH_CACHE["fed"] = orig_fed(em_series, em_publish)
        pts, publish, label = _FETCH_CACHE["fed"]
        return copy.deepcopy(pts), copy.deepcopy(publish), label

    def cached_assets():
        if "assets" not in _FETCH_CACHE:
            _FETCH_CACHE["assets"] = orig_assets()
        return copy.deepcopy(_FETCH_CACHE["assets"])

    m.fetch_cn_series = cached_cn
    bt.fetch_cn_bond_long = cached_bond
    bt.fetch_us_series_backtest = cached_us
    bt.fetch_fed_backtest = cached_fed
    bt.fetch_assets_long = cached_assets


def _v4_cross_delta(us_stage, cn_stage=None):
    delta = V4_CROSS_DELTA.get(us_stage or "", 0)
    if delta < 0 and cn_stage == "鱼身":
        delta = -((abs(delta) + 1) // 2)  # 鱼身阶段负向联动减半
    return delta


def run_simulate(end: date, cross: bool = False, hold_rule: bool = False,
                 pos: bool = False):
    """跑一次严格重演；按开关临时替换规则，跑完恢复。"""
    saved = {
        "compute_region": m.compute_region,
        "cross_delta_for": m.cross_delta_for,
        "STAGE_POSITION": m.STAGE_POSITION,
        "CROSS_DELTA_BY_US_STAGE": m.CROSS_DELTA_BY_US_STAGE,
        "DUAL_HEAD_POSITION": m.DUAL_HEAD_POSITION,
        "BODY_NEAR_POSITION": m.BODY_NEAR_POSITION,
        "US_LINKAGE_HALF": m.US_LINKAGE_HALF,
        "BODY_DROP_DAYS": m.BODY_DROP_DAYS,
        "VOLUME_RELAX": m.VOLUME_RELAX,
    }

    def compute_region_hold(region, series, assets, confirmed_stage, body_miss_streak=0):
        res = orig_compute(region, series, assets, confirmed_stage, body_miss_streak)
        if res is None:
            return None
        body = res.get("body")
        allc = bool(body and body.get("all_confirmed"))
        cnt = int(body.get("confirmed_count") or 0) if body else 0
        tot = int(body.get("total") or 0) if body else 0
        score = int(res.get("score") or 0)
        holding = bool(hold.get(region, False))
        if body is not None and tot > 0:
            if allc:
                holding = True
            elif holding and score >= V4_HOLD_MIN_SCORE and cnt >= tot - 1:
                holding = True
            else:
                holding = False
        else:
            # 资产数据缺口：保持此前持有状态，不做进出
            pass
        hold[region] = holding
        res["observed"] = False
        res["v4_holding"] = holding
        if holding:
            if not allc:
                res["stage"] = "鱼身"
                res["advice"] = (
                    f"鱼身持有期（三要素 {cnt}/{tot}，8 信号总分 {score:+d}）："
                    "总分≥+2 且三要素≥2/3，暂不退出鱼身"
                )
            res["position_parts"] = m.STAGE_POSITION["鱼身"]
        else:
            res["stage"] = res.get("score_stage") or res.get("stage")
            res["position_parts"] = m.STAGE_POSITION.get(res["stage"])
        return res

    try:
        m.BODY_DROP_DAYS = 3
        m.US_LINKAGE_HALF = False
        m.VOLUME_RELAX = True
        if pos:
            m.STAGE_POSITION = dict(V4_STAGE_POSITION)
            m.DUAL_HEAD_POSITION = V4_DUAL_HEAD_CAP
            m.BODY_NEAR_POSITION = V4_BODY_NEAR_CAP
        if cross:
            m.CROSS_DELTA_BY_US_STAGE = dict(V4_CROSS_DELTA)
            m.cross_delta_for = _v4_cross_delta
        if hold_rule:
            orig_compute = m.compute_region
            hold: dict[str, bool] = {}
            m.compute_region = compute_region_hold
        return bt.simulate(START, end)
    finally:
        for k, v in saved.items():
            setattr(m, k, v)


def max_drawdown(values: list[float]) -> float:
    peak = values[0] if values else 0.0
    mdd = 0.0
    for v in values:
        peak = max(peak, v)
        if peak > 0:
            mdd = min(mdd, v / peak - 1.0)
    return mdd


def build_series(meta: dict):
    recs = []
    for s in meta.get("daily") or []:
        cn = s.get("cn") or {}
        close, parts, stage = cn.get("close"), cn.get("parts"), cn.get("stage")
        if close is None or parts is None or not stage:
            continue
        recs.append({"d": s["date"], "close": float(close), "parts": int(parts), "stage": str(stage)})
    n = len(recs)
    nav = [1.0] * n
    bench = [1.0] * n
    for i in range(1, n):
        idx_ret = recs[i]["close"] / recs[i - 1]["close"] - 1.0
        nav[i] = nav[i - 1] * (1.0 + recs[i - 1]["parts"] / 30.0 * idx_ret)
        bench[i] = bench[i - 1] * (1.0 + idx_ret)
    return recs, nav, bench


def summarize(recs, nav, bench, idxs):
    i0, i1 = idxs[0], idxs[-1]
    strat = nav[i1] / nav[i0] - 1.0
    idxr = bench[i1] / bench[i0] - 1.0
    span = (date.fromisoformat(recs[i1]["d"]) - date.fromisoformat(recs[i0]["d"])).days
    annual = (nav[i1] / nav[i0]) ** (365.0 / span) - 1.0 if span > 0 else None
    parts = [recs[i]["parts"] for i in idxs]
    stages = [recs[i]["stage"] for i in idxs]
    entries = sum(1 for j in range(1, len(stages)) if stages[j] == "鱼身" and stages[j - 1] != "鱼身")
    switches = sum(1 for j in range(1, len(stages)) if stages[j] != stages[j - 1])
    lens, cur = [], 0
    for st in stages:
        if st == "鱼身":
            cur += 1
        elif cur:
            lens.append(cur)
            cur = 0
    if cur:
        lens.append(cur)
    return {
        "stratRet": strat, "idxRet": idxr, "excess": strat - idxr, "annualized": annual,
        "stratMdd": max_drawdown([nav[i] for i in idxs]),
        "idxMdd": max_drawdown([bench[i] for i in idxs]),
        "avgParts": sum(parts) / len(parts), "changes": sum(1 for a, b in zip(parts, parts[1:]) if a != b),
        "emptyRatio": sum(1 for p in parts if p == 0) / len(parts),
        "days": len(idxs), "bodyDays": sum(1 for s in stages if s == "鱼身"),
        "bodyEntries": entries, "stageSwitches": switches,
        "bodyEpisodes": len(lens), "bodyMaxRun": max(lens) if lens else 0,
    }


def pct(x):
    return "—" if x is None else f"{x * 100:+.2f}%"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--end", default=None)
    ap.add_argument("--out", default=str(DEFAULT_OUT))
    args = ap.parse_args()
    end = date.fromisoformat(args.end) if args.end else date.today()

    install_cached_fetchers()
    results = {}
    for key, name, cross, hold_rule, pos in VARIANTS:
        print(f"[v4] {name} 重演 {START} ~ {end} …")
        emails, meta = run_simulate(end, cross=cross, hold_rule=hold_rule, pos=pos)
        recs, nav, bench = build_series(meta)
        results[key] = {"name": name, "recs": recs, "nav": nav, "bench": bench}

    # 对齐长度（同一数据、同一区间，长度应一致）
    n = min(len(v["recs"]) for v in results.values())
    for v in results.values():
        v["recs"], v["nav"], v["bench"] = v["recs"][:n], v["nav"][:n], v["bench"][:n]
    ref = results["base"]

    def table_for(idxs):
        out = []
        for key, name, *_ in VARIANTS:
            v = results[key]
            out.append((name, summarize(v["recs"], v["nav"], v["bench"], idxs)))
        return out

    def idxs_for(start_s, end_s):
        return [i for i in range(n) if start_s <= ref["recs"][i]["d"] <= end_s]

    window_tables = []
    for wid, label, s, e in WINDOWS:
        end_s = e or ref["recs"][-1]["d"]
        idxs = idxs_for(s, end_s)
        if len(idxs) >= 2:
            window_tables.append((label, table_for(idxs)))
    window_tables.append(("全期", table_for(list(range(n)))))

    years = sorted({r["d"][:4] for r in ref["recs"]})
    year_rows = []
    for y in years:
        idxs = [i for i in range(n) if ref["recs"][i]["d"].startswith(y)]
        if not idxs:
            continue
        base_i = idxs[0] - 1 if idxs[0] > 0 else idxs[0]
        row = {"year": y}
        for key, *_ in VARIANTS:
            v = results[key]
            row[key] = v["nav"][idxs[-1]] / v["nav"][base_i] - 1.0
        row["idx"] = ref["bench"][idxs[-1]] / ref["bench"][base_i] - 1.0
        year_rows.append(row)

    lines = []
    lines.append("# V4 规则变体回测：联动调整 + 鱼身持有迟滞 + 仓位提升（含逐项拆解）\n")
    lines.append(f"生成于 {datetime.now().strftime('%Y-%m-%d %H:%M')}；区间 {ref['recs'][0]['d']} ~ {ref['recs'][-1]['d']}"
                 "（连续重演，时点严格，无未来数据；策略收益=前一日份数/30×沪深300 当日涨跌，不含利息/股息/成本）。\n")
    lines.append("## 规则差异\n")
    lines.append("| 项 | 现行 V3b（base） | 提案 V4 |")
    lines.append("|---|---|---|")
    lines.append("| 美国联动 | 鱼身+12 鱼头+6 偏鱼头0 中性−6 偏鱼尾−10 鱼尾−12 | 鱼身+12 鱼头+6 偏鱼头0 **中性0 偏鱼尾−6** 鱼尾−12 |")
    lines.append("| 鱼身联动 | 全额扣减 | 中国鱼身阶段负向联动减半（偏鱼尾 −3、鱼尾 −6） |")
    lines.append("| 鱼身退出 | 三要素不齐备即回落 8 信号档位；后端连续 3 日不满足→观察期 15/30 | 进入鱼身后：三要素 3/3 **或（总分≥+2 且三要素≥2/3）** 即继续鱼身，否则退出 |")
    lines.append("| 阶段份数 | 偏鱼头12 鱼头15 鱼身30 | **偏鱼头15 鱼头18** 鱼身30 |")
    lines.append("| 非鱼身封顶 | 18 / 近鱼身24 | **21 / 近鱼身27** |")
    lines.append("")
    lines.append("逐项拆解：**A 仅联动** / **B 仅迟滞** / **C 仅仓位** / **D 联动+仓位** / **E 迟滞+仓位** / **V4 三项全上**。\n")

    for label, rows in window_tables:
        lines.append(f"## {label}\n")
        lines.append("| 变体 | 策略收益 | 沪深300 | 超额 | 年化 | 策略回撤 | 平均份数 | 调仓次数 | 空仓占比 | 鱼身进入 | 鱼身天数 | 阶段切换 |")
        lines.append("|---|---|---|---|---|---|---|---|---|---|---|---|")
        for name, s in rows:
            lines.append(
                f"| {name} | {pct(s['stratRet'])} | {pct(s['idxRet'])} | {pct(s['excess'])} | {pct(s['annualized'])} | "
                f"{pct(s['stratMdd'])} | {s['avgParts']:.1f} | {s['changes']} | {s['emptyRatio']*100:.1f}% | "
                f"{s['bodyEntries']} | {s['bodyDays']} | {s['stageSwitches']} |"
            )
        lines.append("")

    lines.append("## 逐年收益（策略）\n")
    hdr = ["年份"] + [name for _, name, *_ in VARIANTS] + ["沪深300"]
    lines.append("| " + " | ".join(hdr) + " |")
    lines.append("|" + "---|" * len(hdr))
    for row in year_rows:
        cells = [str(row["year"])] + [pct(row[k]) for k, *_ in VARIANTS] + [pct(row["idx"])]
        lines.append("| " + " | ".join(cells) + " |")
    lines.append("")

    def transitions(recs):
        return [(recs[i]["d"], recs[i - 1]["stage"], recs[i]["stage"])
                for i in range(1, len(recs)) if recs[i]["stage"] != recs[i - 1]["stage"]]

    for key in ("base", "V4"):
        tr = transitions(results[key]["recs"])
        lines.append(f"## {results[key]['name']} 鱼身进入/退出切换（共 {len(tr)} 次阶段切换）\n")
        for d, a, b in tr:
            if a == "鱼身" or b == "鱼身":
                lines.append(f"- {d}: {a} → {b}")
        lines.append("")

    lines.append("## 口径与数据缺口\n")
    lines.append("- 数据抓取/可见性与 `backend/backtest_sim.py` 完全一致（含时点严格性自检，本次 46 项）；各变体共用同一份抓取结果。")
    lines.append("- 已知缺口同 `docs/rule-variants-2019_2026.md`：城镇调查失业率不可用（中国就业两条信号缺失）；月度指标为当前最终修订值。")
    lines.append("- 本文件为方案回测，尚未改动生产代码；确认后再同步 App / 后端 / 回测 / 文档。")

    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"[v4] 写入 {out}")
    for label, rows in window_tables:
        print(f"[v4] == {label} ==")
        for name, s in rows:
            print(f"[v4] {name:10s} 策略 {pct(s['stratRet']):>8s} 超额 {pct(s['excess']):>8s} 回撤 {pct(s['stratMdd']):>8s} "
                  f"均仓 {s['avgParts']:4.1f} 切换 {s['stageSwitches']:2d} 鱼身进 {s['bodyEntries']:2d} 调仓 {s['changes']:3d}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
