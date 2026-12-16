#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
历史统计导出（App「历史统计 · 系统可靠性」页面数据源）。

用现行生产规则（V4-B 鱼身持有迟滞）对 2019-10 起的历史数据做一次「时点严格」连续重演，
导出逐日净值、分窗口 / 年度 / 全期指标、调仓事件明细、可靠性统计，
写入 app/src/main/assets/macro_history.json（打包进 APK，离线可看）。

口径（与页面脚注一致）：
- 数据与信号严格沿用 backtest_sim.simulate（只用当日 07:43 已经可见的数据，
  与模拟邮件 / 规则变体回测同一套生产函数）；
- 策略日收益 = 前一日建议份数/30 × 沪深300 当日涨跌；
  **不含现金利息、不含股息、不含交易成本与滑点**（与 docs/rule-variants-v4-hold.md
  的 B 方案数值口径一致，但本页为连续重演、不重置分段基准）；
- 回测区间从 2019-10-01 连续重演至运行当日；
- 分窗口（2019-10~2020-12 / 2021-01~2023-12 / 2024-01~至今）只是对同一条连续
  每日序列的展示切分；
- 调仓事件 = 相邻快照建议份数发生变化的日期；事件后 20/60 日涨跌从该快照的
  收盘价起算；「各阶段后 N 日」按阶段快照日统计（样本重叠，仅作参考）。

用法：
  python backend/export_reliability.py
  python backend/export_reliability.py --end 2026-12-15
  python backend/export_reliability.py --out app/src/main/assets/macro_history.json
"""

from __future__ import annotations

import argparse
import json
import sys
from datetime import date, datetime
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
ROOT_DIR = BASE_DIR.parent
sys.path.insert(0, str(BASE_DIR))

import backtest_sim as bt  # noqa: E402
import macro_alert as m  # noqa: E402

START = date(2019, 10, 1)
DEFAULT_OUT = ROOT_DIR / "app" / "src" / "main" / "assets" / "macro_history.json"

# (id, 展示名, 起, 止；止为 None 表示到数据最新日)
WINDOWS = [
    ("w1", "2019-10 ~ 2020-12", "2019-10-01", "2020-12-31"),
    ("w2", "2021-01 ~ 2023-12", "2021-01-01", "2023-12-31"),
    ("w3", "2024-01 ~ 至今", "2024-01-01", None),
]
STAGES = ["鱼头区域", "偏鱼头", "中性", "偏鱼尾", "鱼尾风险区", "鱼身"]
# 调仓事件里不当作「原因提示」的例行邮件类型
ROUTINE_KINDS = {"定期报告", "窗口复述", "窗口结束", "监控启动"}


def _r(v, nd: int = 4):
    if v is None:
        return None
    return round(float(v), nd)


def _mean(xs):
    return sum(xs) / len(xs) if xs else None


def _win(xs):
    """胜率：正面（>0）的占比"""
    return (sum(1 for x in xs if x > 0) / len(xs)) if xs else None


def max_drawdown(values: list[float]) -> float:
    peak = values[0] if values else 0.0
    mdd = 0.0
    for v in values:
        peak = max(peak, v)
        if peak > 0:
            mdd = min(mdd, v / peak - 1.0)
    return mdd


def summarize(recs: list[dict], nav: list[float], bench: list[float],
              idxs: list[int]) -> dict:
    """对连续切片 idxs 汇总指标（净值从切片首点归一）。"""
    i0, i1 = idxs[0], idxs[-1]
    strat_ret = nav[i1] / nav[i0] - 1.0
    idx_ret = bench[i1] / bench[i0] - 1.0
    span_days = (date.fromisoformat(recs[i1]["d"]) - date.fromisoformat(recs[i0]["d"])).days
    annualized = None
    if span_days > 0 and nav[i0] > 0:
        annualized = (nav[i1] / nav[i0]) ** (365.0 / span_days) - 1.0
    parts = [recs[i]["parts"] for i in idxs]
    changes = sum(1 for a, b in zip(parts, parts[1:]) if a != b)
    return {
        "stratRet": _r(strat_ret),
        "idxRet": _r(idx_ret),
        "excess": _r(strat_ret - idx_ret),
        "annualized": _r(annualized),
        "stratMdd": _r(max_drawdown([nav[i] for i in idxs])),
        "idxMdd": _r(max_drawdown([bench[i] for i in idxs])),
        "avgParts": _r(_mean(parts), 2),
        "changes": changes,
        "emptyRatio": _r(sum(1 for p in parts if p == 0) / len(parts)),
        "days": len(idxs),
    }


def build_data(end: date) -> dict:
    # 生产规则（V4-B 鱼身持有迟滞）显式锁定，避免受历史变体开关影响
    m.BODY_HOLD_MIN_SCORE = 2
    m.US_LINKAGE_HALF = False
    m.VOLUME_RELAX = True

    print(f"[export] 严格回测重演 {START} ~ {end}（拉取数据 + 逐日重演）…", file=sys.stderr)
    emails, meta = bt.simulate(START, end)
    daily = meta.get("daily") or []

    # 只取有中国快照（收盘价 + 建议份数 + 阶段）的交易日
    recs: list[dict] = []
    for s in daily:
        cn = s.get("cn") or {}
        close = cn.get("close")
        parts = cn.get("parts")
        stage = cn.get("stage")
        if close is None or parts is None or not stage:
            continue
        recs.append({
            "d": s["date"],
            "close": float(close),
            "parts": int(parts),
            "stage": str(stage),
        })
    n = len(recs)
    if n < 60:
        raise SystemExit(f"回测快照太少（{n}），放弃导出")

    # 逐日净值：nav[i]/bench[i] 为第 i 个快照时点（当日 07:43）的净值。
    # 第 i 段（i-1 → i）的指数涨跌 = close[i]/close[i-1] − 1，按 parts[i-1] 的仓位持有。
    nav = [1.0] * n
    bench = [1.0] * n
    for i in range(1, n):
        prev = recs[i - 1]
        cur = recs[i]
        idx_ret = cur["close"] / prev["close"] - 1.0 if prev["close"] > 0 else 0.0
        nav[i] = nav[i - 1] * (1.0 + prev["parts"] / m.TOTAL_PARTS * idx_ret)
        bench[i] = bench[i - 1] * (1.0 + idx_ret)

    close = [r["close"] for r in recs]
    parts_list = [r["parts"] for r in recs]

    # 邮件类型（仅用于调仓事件的「当日通知」提示）
    email_kinds: dict[str, list[str]] = {}
    for e in emails:
        d = e.get("date")
        if isinstance(d, date):
            email_kinds[d.isoformat()] = list(e.get("kinds") or [])

    # 调仓事件：相邻快照份数变化
    events: list[dict] = []
    for i in range(1, n):
        if parts_list[i] == parts_list[i - 1]:
            continue
        kinds = [k for k in email_kinds.get(recs[i]["d"], []) if k not in ROUTINE_KINDS]
        events.append({
            "d": recs[i]["d"],
            "from": parts_list[i - 1],
            "to": parts_list[i],
            "dir": "add" if parts_list[i] > parts_list[i - 1] else "cut",
            "stage": recs[i]["stage"],
            "idx20": _r(close[i + 20] / close[i] - 1.0) if i + 20 < n else None,
            "idx60": _r(close[i + 60] / close[i] - 1.0) if i + 60 < n else None,
            "notice": "、".join(kinds) if kinds else None,
        })

    # 可靠性统计 ①：各阶段快照后 20 / 60 个交易日的沪深300 表现
    stage_forward: list[dict] = []
    for st in STAGES:
        idxs = [i for i in range(n) if recs[i]["stage"] == st]
        f20 = [close[i + 20] / close[i] - 1.0 for i in idxs if i + 20 < n]
        f60 = [close[i + 60] / close[i] - 1.0 for i in idxs if i + 60 < n]
        stage_forward.append({
            "stage": st,
            "days": len(idxs),
            "avg20": _r(_mean(f20)),
            "avg60": _r(_mean(f60)),
            "win60": _r(_win(f60)),
        })

    # 可靠性统计 ②：鱼身确认（阶段首次进入「鱼身」）后 N 日 指数 / 策略表现
    body_events: list[dict] = []
    for i in range(1, n):
        if recs[i]["stage"] == "鱼身" and recs[i - 1]["stage"] != "鱼身":
            body_events.append({
                "d": recs[i]["d"],
                "idx20": _r(close[i + 20] / close[i] - 1.0) if i + 20 < n else None,
                "idx60": _r(close[i + 60] / close[i] - 1.0) if i + 60 < n else None,
                "strat20": _r(nav[i + 20] / nav[i] - 1.0) if i + 20 < n else None,
                "strat60": _r(nav[i + 60] / nav[i] - 1.0) if i + 60 < n else None,
            })
    bc_idx20 = [e["idx20"] for e in body_events if e["idx20"] is not None]
    bc_idx60 = [e["idx60"] for e in body_events if e["idx60"] is not None]
    bc_st20 = [e["strat20"] for e in body_events if e["strat20"] is not None]
    bc_st60 = [e["strat60"] for e in body_events if e["strat60"] is not None]
    body_confirms = {
        "n": len(body_events),
        "avgIdx20": _r(_mean(bc_idx20)),
        "avgIdx60": _r(_mean(bc_idx60)),
        "winIdx20": _r(_win(bc_idx20)),
        "winIdx60": _r(_win(bc_idx60)),
        "avgStrat20": _r(_mean(bc_st20)),
        "avgStrat60": _r(_mean(bc_st60)),
        "winStrat20": _r(_win(bc_st20)),
        "winStrat60": _r(_win(bc_st60)),
        "events": body_events,
    }

    # 可靠性统计 ③：加仓 / 减仓后 20 / 60 个交易日沪深300 表现
    change_forward: list[dict] = []
    for direction, label in (("add", "加仓"), ("cut", "减仓")):
        subset = [e for e in events if e["dir"] == direction]
        v20 = [e["idx20"] for e in subset if e["idx20"] is not None]
        v60 = [e["idx60"] for e in subset if e["idx60"] is not None]
        change_forward.append({
            "dir": direction,
            "label": label,
            "n": len(subset),
            "avgIdx20": _r(_mean(v20)),
            "avgIdx60": _r(_mean(v60)),
            "winIdx20": _r(_win(v20)),
            "winIdx60": _r(_win(v60)),
        })

    # 分窗口 + 全期
    windows_out: list[dict] = []
    for wid, label, start_s, end_s in WINDOWS:
        end_str = end_s or recs[-1]["d"]
        idxs = [i for i in range(n) if start_s <= recs[i]["d"] <= end_str]
        if len(idxs) < 2:
            continue
        windows_out.append({
            "id": wid,
            "label": label,
            "start": start_s,
            "end": end_str,
            "summary": summarize(recs, nav, bench, idxs),
        })
    overall = summarize(recs, nav, bench, list(range(n)))

    # 年度收益（基准取上一年最后一个快照，含当年首个交易日涨跌）
    years = sorted({recs[i]["d"][:4] for i in range(n)})
    yearly: list[dict] = []
    for y in years:
        idxs = [i for i in range(n) if recs[i]["d"].startswith(y)]
        if not idxs:
            continue
        base = idxs[0] - 1 if idxs[0] > 0 else idxs[0]
        yearly.append({
            "year": int(y),
            "stratRet": _r(nav[idxs[-1]] / nav[base] - 1.0),
            "idxRet": _r(bench[idxs[-1]] / bench[base] - 1.0),
        })

    daily_out = [
        {
            "d": recs[i]["d"],
            "nav": round(nav[i], 6),
            "bench": round(bench[i], 6),
            "parts": parts_list[i],
            "stage": recs[i]["stage"],
        }
        for i in range(n)
    ]

    return {
        "generatedAt": datetime.now(m.TZ).strftime("%Y-%m-%d %H:%M"),
        "ruleVersion": "V4-B（鱼身持有迟滞：三要素3/3 或 总分≥+2且三要素≥2/3）",
        "benchmark": "沪深300",
        "start": recs[0]["d"],
        "end": recs[-1]["d"],
        "days": n,
        "overall": overall,
        "windows": windows_out,
        "yearly": yearly,
        "daily": daily_out,
        "events": events,
        "reliability": {
            "stageForward": stage_forward,
            "bodyConfirms": body_confirms,
            "changeForward": change_forward,
        },
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="导出历史统计 JSON（严格回测，无现金利息/股息/成本）")
    parser.add_argument("--out", default=str(DEFAULT_OUT), help="输出 JSON 路径")
    parser.add_argument("--end", default=None, help="回测截止日 YYYY-MM-DD（默认今天）")
    args = parser.parse_args()

    end = date.fromisoformat(args.end) if args.end else date.today()
    data = build_data(end)

    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")

    o = data["overall"]
    print(f"[export] 写入 {out}（{out.stat().st_size / 1024:.0f} KB，{data['days']} 个快照，截至 {data['end']}）",
          file=sys.stderr)
    print(f"[export] 全期：策略 {o['stratRet']:.1%} / 沪深300 {o['idxRet']:.1%} / "
          f"超额 {o['excess']:+.1%} / 策略最大回撤 {o['stratMdd']:.1%} / "
          f"平均仓位 {o['avgParts']:.1f} 份 / 调仓 {o['changes']} 次")
    for w in data["windows"]:
        s = w["summary"]
        print(f"[export] {w['label']}：策略 {s['stratRet']:+.1%} / 指数 {s['idxRet']:+.1%} / "
              f"回撤 {s['stratMdd']:.1%} vs {s['idxMdd']:.1%}")
    bc = data["reliability"]["bodyConfirms"]
    print(f"[export] 鱼身确认 {bc['n']} 次；调仓事件 {len(data['events'])} 条")
    return 0


if __name__ == "__main__":
    sys.exit(main())
