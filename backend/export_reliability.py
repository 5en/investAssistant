#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
历史统计导出（App「历史统计 · 系统可靠性」页面数据源）。

用现行生产规则（V4-B 鱼身持有迟滞 + A 联动放宽等确认）对 2019-10 起的历史数据做一次「时点严格」连续重演，
导出逐日净值、分窗口 / 年度 / 全期指标、调仓事件明细、可靠性统计，
写入 app/src/main/assets/macro_history.json（打包进 APK，离线可看）。

口径（与页面脚注一致）：
- 数据与信号严格沿用 backtest_sim.simulate（只用当日 07:43 已经可见的数据，
  与模拟邮件 / 规则变体回测同一套生产函数）；策略信号、阶段与建议份数仍按
  沪深300 + 宏观规则计算，**只切换买入/持有指数的涨跌**（四指数各自一套净值）；
- 策略日收益 = 前一日建议份数/30 × 所选指数当日涨跌；
  **不含现金利息、不含股息、不含交易成本与滑点**（与 docs/rule-variants-v4-hold.md
  的 B 方案数值口径一致，但本页为连续重演、不重置分段基准）；
- 指数：沪深300 / 中证500 / 中证1000 从 2019-10-01 起；科创100（000698）
  2023-08-07 才发布，严格回测从其发布次一快照 2023-08-08 起（不使用发布前倒推数据）；
- 分窗口（2019-10~2020-12 / 2021-01~2023-12 / 2024-01~至今）是对同一连续每日序列的展示切分，
  指数数据起点晚于窗口起点的按实际起点显示（如科创100 的 2023-08~2023-12）；
- 调仓事件 = 相邻快照建议份数发生变化的日期；事件后 20/60 日涨跌从该快照的
  收盘价起算（按所选指数）；「各阶段后 N 日」按阶段快照日统计（样本重叠，仅作参考）。

用法：
  python backend/export_reliability.py
  python backend/export_reliability.py --end 2026-12-15
  python backend/export_reliability.py --out app/src/main/assets/macro_history.json
"""

from __future__ import annotations

import argparse
import bisect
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
# 指数配置：(code, 展示名, 腾讯代码, 东财 secid, 最早可用日期)
# 科创100（000698）2023-08-07 才发布：不使用东财此前倒推填充的数据。
INDEX_CONFIG = [
    ("hs300", "沪深300", "sh000300", "1.000300", None),
    ("zz500", "中证500", "sh000905", "1.000905", None),
    ("zz1000", "中证1000", "sh000852", "1.000852", None),
    ("kc100", "科创100", "sh000698", "1.000698", date(2023, 8, 7)),
]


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


# ============================================================
# 多指数：拉取 / 可见收盘 / 单指数结果
# ============================================================

def fetch_index_klines() -> dict[str, list[dict]]:
    """拉取四个指数的长日线（腾讯前复权 2000 根，失败回退东财；科创100 截到发布日之后）。"""
    out: dict[str, list[dict]] = {}
    for code, name, tx, secid, min_day in INDEX_CONFIG:
        pts = m.fetch_tencent_kline(f"{m.TENCENT_KLINE}?param={tx},day,,,2000,qfq", tx)
        if not pts:
            beg = min_day.strftime("%Y%m%d") if min_day else "20180101"
            pts = bt.fetch_em_kline_since(secid, beg)
        if pts and min_day:
            cut = bt.start_of_day_ms(min_day)
            pts = [p for p in pts if p["time"] >= cut]
        if pts and len(pts) >= 150:
            out[code] = pts
        else:
            print(f"[export] 警告：{name} 日线获取失败/不足，跳过该指数", file=sys.stderr)
    return out


def visible_closes(pts: list[dict], dates: list[str]) -> list[float | None]:
    """严格时点：快照日 07:43 只能看到此前（< 当日 0 点）的最新收盘。"""
    times = [p["time"] for p in pts]
    out: list[float | None] = []
    for ds in dates:
        cut = bt.start_of_day_ms(date.fromisoformat(ds))
        j = bisect.bisect_left(times, cut) - 1
        out.append(float(pts[j]["close"]) if j >= 0 else None)
    return out


def build_index_payload(cfg: tuple, recs: list[dict], email_kinds: dict[str, list[str]],
                        closes: list[float | None]) -> dict | None:
    """单个指数：净值、分窗口、年度、调仓事件、可靠性统计（口径与旧单指数版一致）。"""
    code, name = cfg[0], cfg[1]
    first = next((i for i, c in enumerate(closes) if c is not None and c > 0), None)
    if first is None:
        return None
    # 起点之后某日缺收盘（正常不应发生）时沿用前值，保证序列连续
    for i in range(first + 1, len(closes)):
        if closes[i] is None or closes[i] <= 0:
            closes[i] = closes[i - 1]
    sub = recs[first:]
    cl = [float(c) for c in closes[first:]]
    n = len(sub)
    if n < 2:
        return None

    # 逐日净值：第 k 段（k-1 → k）的指数涨跌 = cl[k]/cl[k-1] − 1，按 parts[k-1] 的仓位持有。
    nav = [1.0] * n
    bench = [1.0] * n
    for k in range(1, n):
        prev = sub[k - 1]
        idx_ret = cl[k] / cl[k - 1] - 1.0 if cl[k - 1] > 0 else 0.0
        nav[k] = nav[k - 1] * (1.0 + prev["parts"] / m.TOTAL_PARTS * idx_ret)
        bench[k] = bench[k - 1] * (1.0 + idx_ret)
    parts_list = [r["parts"] for r in sub]

    # 调仓事件：相邻快照份数变化（含指数起点当日相对前一快照的变化）
    events: list[dict] = []
    for k in range(n):
        if k == 0:
            if first == 0 or parts_list[0] == recs[first - 1]["parts"]:
                continue
            prev_parts = recs[first - 1]["parts"]
        else:
            if parts_list[k] == parts_list[k - 1]:
                continue
            prev_parts = parts_list[k - 1]
        kinds = [x for x in email_kinds.get(sub[k]["d"], []) if x not in ROUTINE_KINDS]
        events.append({
            "d": sub[k]["d"],
            "from": prev_parts,
            "to": parts_list[k],
            "dir": "add" if parts_list[k] > prev_parts else "cut",
            "stage": sub[k]["stage"],
            "idx20": _r(cl[k + 20] / cl[k] - 1.0) if k + 20 < n else None,
            "idx60": _r(cl[k + 60] / cl[k] - 1.0) if k + 60 < n else None,
            "notice": "、".join(kinds) if kinds else None,
        })

    # 可靠性统计 ①：各阶段快照后 20 / 60 个交易日所选指数表现
    stage_forward: list[dict] = []
    for st in STAGES:
        idxs = [k for k in range(n) if sub[k]["stage"] == st]
        f20 = [cl[k + 20] / cl[k] - 1.0 for k in idxs if k + 20 < n]
        f60 = [cl[k + 60] / cl[k] - 1.0 for k in idxs if k + 60 < n]
        stage_forward.append({
            "stage": st,
            "days": len(idxs),
            "avg20": _r(_mean(f20)),
            "avg60": _r(_mean(f60)),
            "win60": _r(_win(f60)),
        })

    # 可靠性统计 ②：鱼身确认（阶段首次进入「鱼身」）后 N 日 所选指数 / 策略表现
    body_events: list[dict] = []
    for k in range(n):
        prev_stage = sub[k - 1]["stage"] if k > 0 else (
            recs[first - 1]["stage"] if first > 0 else None)
        if sub[k]["stage"] == "鱼身" and prev_stage is not None and prev_stage != "鱼身":
            body_events.append({
                "d": sub[k]["d"],
                "idx20": _r(cl[k + 20] / cl[k] - 1.0) if k + 20 < n else None,
                "idx60": _r(cl[k + 60] / cl[k] - 1.0) if k + 60 < n else None,
                "strat20": _r(nav[k + 20] / nav[k] - 1.0) if k + 20 < n else None,
                "strat60": _r(nav[k + 60] / nav[k] - 1.0) if k + 60 < n else None,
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

    # 可靠性统计 ③：加仓 / 减仓后 20 / 60 个交易日所选指数表现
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

    # 分窗口 + 全期（指数数据起点晚于窗口起点的按实际起点，如科创100 的 2023-08~2023-12）
    windows_out: list[dict] = []
    for wid, _label, start_s, end_s in WINDOWS:
        eff_start = max(start_s, sub[0]["d"])
        end_str = end_s or sub[-1]["d"]
        idxs = [k for k in range(n) if eff_start <= sub[k]["d"] <= end_str]
        if len(idxs) < 2:
            continue
        windows_out.append({
            "id": wid,
            "label": f"{eff_start[:7]} ~ {'至今' if end_s is None else end_str[:7]}",
            "start": eff_start,
            "end": end_str,
            "summary": summarize(sub, nav, bench, idxs),
        })
    overall = summarize(sub, nav, bench, list(range(n)))

    # 年度收益（基准取上一年最后一个快照，含当年首个交易日涨跌）
    years = sorted({sub[k]["d"][:4] for k in range(n)})
    yearly: list[dict] = []
    for y in years:
        idxs = [k for k in range(n) if sub[k]["d"].startswith(y)]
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
            "d": sub[k]["d"],
            "nav": round(nav[k], 6),
            "bench": round(bench[k], 6),
            "parts": parts_list[k],
            "stage": sub[k]["stage"],
        }
        for k in range(n)
    ]

    return {
        "code": code,
        "name": name,
        "start": sub[0]["d"],
        "end": sub[-1]["d"],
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


def build_data(end: date) -> dict:
    # 生产规则（V4-B 鱼身持有迟滞；A 联动放宽等确认内置于 apply_cross_positions）显式锁定，
    # 避免受历史变体开关影响
    m.BODY_HOLD_MIN_SCORE = 2
    m.US_LINKAGE_HALF = False
    m.VOLUME_RELAX = True

    print(f"[export] 严格回测重演 {START} ~ {end}（拉取数据 + 逐日重演）…", file=sys.stderr)
    emails, meta = bt.simulate(START, end)
    daily = meta.get("daily") or []

    # 只取有中国快照（建议份数 + 阶段）的交易日；四指数共用同一套信号/建议份数
    recs: list[dict] = []
    for s in daily:
        cn = s.get("cn") or {}
        parts = cn.get("parts")
        stage = cn.get("stage")
        if parts is None or not stage:
            continue
        recs.append({"d": s["date"], "parts": int(parts), "stage": str(stage)})
    n = len(recs)
    if n < 60:
        raise SystemExit(f"回测快照太少（{n}），放弃导出")

    # 邮件类型（仅用于调仓事件的「当日通知」提示）
    email_kinds: dict[str, list[str]] = {}
    for e in emails:
        d = e.get("date")
        if isinstance(d, date):
            email_kinds[d.isoformat()] = list(e.get("kinds") or [])

    klines = fetch_index_klines()
    dates = [r["d"] for r in recs]
    indices_out: list[dict] = []
    for cfg in INDEX_CONFIG:
        code, name = cfg[0], cfg[1]
        pts = klines.get(code)
        if not pts:
            print(f"[export] 警告：{name} 无可用日线，该指数未导出", file=sys.stderr)
            continue
        payload = build_index_payload(cfg, recs, email_kinds, visible_closes(pts, dates))
        if payload is None:
            print(f"[export] 警告：{name} 有效快照不足，该指数未导出", file=sys.stderr)
            continue
        indices_out.append(payload)
    if not indices_out:
        raise SystemExit("四个指数均无可用回测数据，放弃导出")

    return {
        "generatedAt": datetime.now(m.TZ).strftime("%Y-%m-%d %H:%M"),
        "ruleVersion": "V4-B + A（鱼身持有迟滞 + 联动放宽等确认：美国档位转好等 3 天确认）",
        "start": recs[0]["d"],
        "end": recs[-1]["d"],
        "days": n,
        "indices": indices_out,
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

    print(f"[export] 写入 {out}（{out.stat().st_size / 1024:.0f} KB，{data['days']} 个快照，截至 {data['end']}）",
          file=sys.stderr)
    for idx in data["indices"]:
        o = idx["overall"]
        print(f"[export] {idx['name']}（{idx['start']} ~ {idx['end']}，{idx['days']} 个快照）："
              f"策略 {o['stratRet']:+.1%} / 指数 {o['idxRet']:+.1%} / 超额 {o['excess']:+.1%} / "
              f"回撤 {o['stratMdd']:.1%} vs {o['idxMdd']:.1%} / 调仓 {o['changes']} 次")
        for w in idx["windows"]:
            s = w["summary"]
            print(f"[export]   {w['label']}：策略 {s['stratRet']:+.1%} / 指数 {s['idxRet']:+.1%} / "
                  f"回撤 {s['stratMdd']:.1%} vs {s['idxMdd']:.1%}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
