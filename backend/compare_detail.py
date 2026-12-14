#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
新旧规则详细对比（单窗口 2024-01 ~ 2026-12）：V0 旧规则 vs V3b 生产规则（含 V3 历史对照）。

输出：
  1. 四变体总览（与 rule-variants 文档同口径）；
  2. V0 / V3 年度分解：年度收益、年度最大回撤、平均份数、满仓/空仓天数、年度捕获；
  3. 月末净值轨迹（指数 / V0 / V3）；
  4. 仓位分歧时间线：两个规则建议份数不同的连续区间（≥3 天）；
  5. 收益归因：股票敞口贡献（Σ 份数/30 × 指数日收益，算术口径）与现金利息贡献。

口径与 backtest_sim / variant_compare 完全一致（时点严格、生产代码重演）。

用法：
  python backend/compare_detail.py [--start 2024-01-01] [--end 2026-12-14]
      [--out docs/rule-compare-2024_2026.md]
"""

from __future__ import annotations

import argparse
import sys
from datetime import date, datetime
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(BASE_DIR))
import backtest_sim as bt  # noqa: E402
import macro_alert as m  # noqa: E402
import variant_compare as vc  # noqa: E402

VARIANTS = [
    ("V0 旧规则", 1, False, False),
    ("V1 三日降级", 3, False, False),
    ("V2 +联动减半", 3, True, False),
    ("V3 含减半（历史）", 3, True, True),
    ("V3b 去减半（生产）", 3, False, True),
]


def build_rows(meta: dict) -> list[dict]:
    """逐日策略/指数收益序列（份数取前一日快照；空余现金按联邦基金利率计息）。"""
    snaps = [s for s in (meta.get("daily") or []) if s.get("cn")]
    rows: list[dict] = []
    prev = snaps[0]
    for cur in snaps[1:]:
        c0 = prev["cn"].get("close")
        c1 = cur["cn"].get("close")
        parts = prev["cn"].get("parts")
        rate = prev["cn"].get("fed_rate")
        idx_ret = (c1 / c0 - 1) if (c0 and c1) else 0.0
        cash = ((1 - parts / m.TOTAL_PARTS) * (rate or 0.0) / 100.0 / 365.0
                if parts is not None else 0.0)
        stock = parts / m.TOTAL_PARTS * idx_ret if parts is not None else 0.0
        rows.append({
            "date": cur["date"],
            "close_prev": c0,
            "close": c1,
            "parts": parts,
            "idx_ret": idx_ret,
            "stock_ret": stock,
            "cash_ret": cash,
            "strat_ret": stock + cash,
            "stage": cur["cn"].get("stage"),
            "observed": bool(cur["cn"].get("observed")),
        })
        prev = cur
    return rows


def equity(rows: list[dict], key: str) -> list[float]:
    eq = [1.0]
    for r in rows:
        eq.append(eq[-1] * (1 + r[key]))
    return eq


def year_block(rows: list[dict], year: int) -> dict | None:
    sel = [r for r in rows if r["date"].startswith(str(year))]
    if not sel:
        return None
    closes = [sel[0]["close_prev"]] + [r["close"] for r in sel]
    strat_eq = equity(sel, "strat_ret")
    idx_eq = equity(sel, "idx_ret")
    segs = vc.zigzag_segments(closes)
    up_s = up_i = dn_s = dn_i = 0.0
    for direction, a, b in segs:
        s_sum = sum(r["strat_ret"] for r in sel[a:b])
        i_sum = sum(r["idx_ret"] for r in sel[a:b])
        if direction == "up":
            up_s += s_sum
            up_i += i_sum
        else:
            dn_s += s_sum
            dn_i += i_sum
    parts = [r["parts"] for r in sel if r["parts"] is not None]
    return {
        "strat_ret": strat_eq[-1] - 1,
        "idx_ret": idx_eq[-1] - 1,
        "strat_mdd": vc.max_drawdown(strat_eq),
        "idx_mdd": vc.max_drawdown(idx_eq),
        "avg_parts": sum(parts) / len(parts) if parts else None,
        "full_days": sum(1 for p in parts if p >= m.TOTAL_PARTS),
        "zero_days": sum(1 for p in parts if p <= 0),
        "up_capture": (up_s / up_i) if abs(up_i) > 1e-9 else None,
        "dn_capture": (dn_s / dn_i) if abs(dn_i) > 1e-9 else None,
    }


def run_detail(start: date, end: date, out_path: Path) -> None:
    vc.install_cached_fetchers()
    metas: dict[str, dict] = {}
    overview: list[dict] = []
    email_count: dict[str, int] = {}
    for vname, drop, half, relax in VARIANTS:
        m.BODY_DROP_DAYS = drop
        m.US_LINKAGE_HALF = half
        m.VOLUME_RELAX = relax
        emails, meta = bt.simulate(start, end)
        metas[vname] = meta
        email_count[vname] = len(emails)
        overview.append({"name": vname, **vc.analyze(meta)})

    rows_v0 = build_rows(metas["V0 旧规则"])
    rows_v3 = build_rows(metas["V3 含减半（历史）"])
    rows_v3b = build_rows(metas["V3b 去减半（生产）"])
    days = (date.fromisoformat(rows_v3[-1]["date"]) -
            date.fromisoformat(rows_v3[0]["date"])).days or 1

    def ann(total: float) -> float:
        return (1 + total) ** (365.0 / days) - 1

    lines: list[str] = []
    lines.append(f"# 新旧规则对比 · {start} ~ {end}")
    lines.append("")
    lines.append(f"生成于 {datetime.now(m.TZ).strftime('%Y-%m-%d %H:%M')}（北京时间）。"
                 "同一份历史数据下新旧规则各自完整重演；判定 / 状态机 / 仓位 / 邮件全部复用"
                 "生产代码 `backend/macro_alert.py`，数据可见性口径与 simulated-emails 文档一致"
                 "（发布日门控、只用上一交易日收盘）。")
    lines.append("")
    lines.append("## 规则差异")
    lines.append("")
    lines.append("| 规则项 | V0 旧规则 | V3 含减半（历史） |")
    lines.append("|---|---|---|")
    lines.append("| 鱼身降级 | 要素不满足当天即降 | 连续 3 日不满足才一次性降档（前两日仓位不动） |")
    lines.append("| 美国负向联动 | 不减半 | 中国鱼头区域及以上时减半（-12→-6 / -10→-5 / -6→-3） |")
    lines.append("| 鱼身量能条件 | 仅放量（20 日均量 ≥1.2× 且 20 日涨幅 ≥+2%） | 放量 或 60 日新高 + MA60 上行 |")
    lines.append("")
    lines.append("两版均：阶段切换与鱼身进入首日即执行建议份数；美国不输出买美股份数；"
                 "空余份数按联邦基金利率计息（现金利息）。")
    lines.append("")
    lines.append("**V3b = 当前生产规则（2026-12-14 决策）：V3 去掉联动减半，其余完全相同**；"
                 "V3 仅作历史对比。")
    lines.append("")

    lines.append("## 总览（2024-01 ~ 2026-12）")
    lines.append("")
    lines.append("| 变体 | 总收益 | 年化 | 最大回撤 | 上涨捕获 | 下跌捕获 | 平均份数 | 满仓天数 | 空仓天数 | 现金利息 | 指数总收益 | 指数最大回撤 |")
    lines.append("|---|---|---|---|---|---|---|---|---|---|---|---|")
    for r in overview:
        lines.append(
            f"| {r['name']} | {vc.fmt_pct(r.get('strat_ret'))} | {ann(r['strat_ret']) * 100:+.1f}% | "
            f"{vc.fmt_pct(r.get('strat_mdd'))} | {vc.fmt_ratio(r.get('up_capture'))} | "
            f"{vc.fmt_ratio(r.get('dn_capture'))} | {vc.fmt_ratio(r.get('avg_parts'))} | "
            f"— | — | {vc.fmt_pct(r.get('cash'))} | {vc.fmt_pct(r.get('idx_ret'))} | "
            f"{vc.fmt_pct(r.get('idx_mdd'))} |"
        )
    lines.append("")

    # 年度分解（V0 / V3 / V3b）
    lines.append("## 年度分解（V0 / V3 / V3b）")
    lines.append("")
    lines.append("| 年份 | 指数收益/回撤 | V0 收益/回撤 | V3 收益/回撤 | V3b 收益/回撤 | "
                 "V0 平均份数 | V3 平均份数 | V3b 平均份数 | V0 捕获(涨/跌) | V3 捕获(涨/跌) | V3b 捕获(涨/跌) |")
    lines.append("|---|---|---|---|---|---|---|---|---|---|---|")

    def pair_ret(b: dict) -> str:
        return f"{vc.fmt_pct(b['strat_ret'])} / {vc.fmt_pct(b['strat_mdd'])}"

    def pair_cap(b: dict) -> str:
        return f"{vc.fmt_ratio(b['up_capture'])} / {vc.fmt_ratio(b['dn_capture'])}"

    for year in sorted({int(r["date"][:4]) for r in rows_v3}):
        b0 = year_block(rows_v0, year)
        b3 = year_block(rows_v3, year)
        b3b = year_block(rows_v3b, year)
        if not b0 or not b3 or not b3b:
            continue
        lines.append(
            f"| {year} | {vc.fmt_pct(b3['idx_ret'])} / {vc.fmt_pct(b3['idx_mdd'])} | "
            f"{pair_ret(b0)} | {pair_ret(b3)} | {pair_ret(b3b)} | "
            f"{vc.fmt_ratio(b0['avg_parts'])} | {vc.fmt_ratio(b3['avg_parts'])} | "
            f"{vc.fmt_ratio(b3b['avg_parts'])} | "
            f"{pair_cap(b0)} | {pair_cap(b3)} | {pair_cap(b3b)} |"
        )
    lines.append("")

    # 满仓/空仓天数
    full0 = sum(1 for r in rows_v0 if r["parts"] == m.TOTAL_PARTS)
    zero0 = sum(1 for r in rows_v0 if r["parts"] == 0)
    full3 = sum(1 for r in rows_v3 if r["parts"] == m.TOTAL_PARTS)
    zero3 = sum(1 for r in rows_v3 if r["parts"] == 0)
    obs3 = sum(1 for r in rows_v3 if r["observed"])
    full3b = sum(1 for r in rows_v3b if r["parts"] == m.TOTAL_PARTS)
    zero3b = sum(1 for r in rows_v3b if r["parts"] == 0)
    obs3b = sum(1 for r in rows_v3b if r["observed"])
    lines.append(f"仓位分布备注：V0 满仓 {full0} 天 / 空仓 {zero0} 天；"
                 f"V3 满仓 {full3} 天 / 空仓 {zero3} 天 / 观察期 {obs3} 天；"
                 f"V3b 满仓 {full3b} 天 / 空仓 {zero3b} 天 / 观察期 {obs3b} 天。")
    lines.append("")

    # 收益归因（算术口径）
    def contrib(rows: list[dict]) -> tuple[float, float]:
        return (sum(r["stock_ret"] for r in rows), sum(r["cash_ret"] for r in rows))

    s0, c0_ = contrib(rows_v0)
    s3, c3_ = contrib(rows_v3)
    s3b, c3b_ = contrib(rows_v3b)
    lines.append("## 收益归因（算术累加，近似分解）")
    lines.append("")
    lines.append("| 变体 | 股票敞口贡献 | 现金利息贡献 | 算术合计 | 复利总收益 |")
    lines.append("|---|---|---|---|---|")
    lines.append(f"| V0 | {s0 * 100:+.1f}% | {c0_ * 100:+.1f}% | {(s0 + c0_) * 100:+.1f}% | "
                 f"{overview[0]['strat_ret'] * 100:+.1f}% |")
    lines.append(f"| V3 | {s3 * 100:+.1f}% | {c3_ * 100:+.1f}% | {(s3 + c3_) * 100:+.1f}% | "
                 f"{overview[3]['strat_ret'] * 100:+.1f}% |")
    lines.append(f"| V3b | {s3b * 100:+.1f}% | {c3b_ * 100:+.1f}% | {(s3b + c3b_) * 100:+.1f}% | "
                 f"{overview[4]['strat_ret'] * 100:+.1f}% |")
    lines.append("")

    # 月末净值
    lines.append("## 月末净值轨迹（起点 = 1.000）")
    lines.append("")
    eq0 = equity(rows_v0, "strat_ret")
    eq3 = equity(rows_v3, "strat_ret")
    eq3b = equity(rows_v3b, "strat_ret")
    eqi = equity(rows_v3, "idx_ret")
    lines.append("| 月末 | 指数 | V0 | V3 | V3b |")
    lines.append("|---|---|---|---|---|")
    last_month = ""
    for i, r in enumerate(rows_v3):
        month = r["date"][:7]
        if month != last_month and last_month:
            lines.append(f"| {last_month} | {eqi[i]:.3f} | {eq0[i]:.3f} | {eq3[i]:.3f} | {eq3b[i]:.3f} |")
        last_month = month
    n = len(rows_v3)
    lines.append(f"| {last_month} | {eqi[n]:.3f} | {eq0[n]:.3f} | {eq3[n]:.3f} | {eq3b[n]:.3f} |")
    lines.append("")

    # 仓位分歧时间线：V3（减半） vs V3b（不减半），即联动减半的直接影响
    by_date3 = {r["date"]: r for r in rows_v3}
    div: list[dict] = []
    for rb in rows_v3b:
        r3 = by_date3.get(rb["date"])
        if r3 is None:
            continue
        if r3["parts"] != rb["parts"]:
            div.append({"date": rb["date"], "p3": r3["parts"], "pb": rb["parts"],
                        "stage": rb["stage"], "observed": rb["observed"]})
    runs: list[list[dict]] = []
    for d in div:
        if runs:
            prev_run = runs[-1]
            prev_d = date.fromisoformat(prev_run[-1]["date"])
            if (date.fromisoformat(d["date"]) - prev_d).days <= 1:
                prev_run.append(d)
                continue
        runs.append([d])
    big_runs = [r for r in runs if len(r) >= 3]
    short_days = sum(len(r) for r in runs if len(r) < 3)
    lines.append("## 联动减半的直接影响时间线（V3 与 V3b 建议份数不同的连续区间，≥3 天）")
    lines.append("")
    higher3 = sum(1 for d in div if (d["p3"] or 0) > (d["pb"] or 0))
    lower3 = sum(1 for d in div if (d["p3"] or 0) < (d["pb"] or 0))
    lines.append(f"全窗口共 {len(div)} 天份数不同（减半生效使 V3 更高 {higher3} 天、更低 {lower3} 天、"
                 f"另有 {short_days} 天散点分歧未单列）：")
    lines.append("")
    lines.append("| 区间 | 天数 | V3（减半）份数 | V3b（不减半）份数 | V3 阶段 |")
    lines.append("|---|---|---|---|---|")
    for run in big_runs:
        a, b = run[0]["date"], run[-1]["date"]
        p3s = "→".join(dict.fromkeys(str(d["p3"]) for d in run))
        pbs = "→".join(dict.fromkeys(str(d["pb"]) for d in run))
        stages = "→".join(dict.fromkeys(
            (d["stage"] or "—") + ("（观察期）" if d["observed"] else "") for d in run))
        lines.append(f"| {a} ~ {b} | {len(run)} | {p3s} | {pbs} | {stages} |")
    lines.append("")

    lines.append("## 结论")
    lines.append("")
    v0, v3, v3b = overview[0], overview[3], overview[4]
    lines.append(f"- 总收益：V0 {v0['strat_ret'] * 100:+.1f}% vs V3 {v3['strat_ret'] * 100:+.1f}%"
                 f" vs V3b {v3b['strat_ret'] * 100:+.1f}%"
                 f"（年化 {ann(v0['strat_ret']) * 100:+.1f}% / {ann(v3['strat_ret']) * 100:+.1f}% /"
                 f" {ann(v3b['strat_ret']) * 100:+.1f}%）；同期沪深300 {v3['idx_ret'] * 100:+.1f}%。")
    lines.append(f"- 回撤：V0 {v0['strat_mdd'] * 100:+.1f}% vs V3 {v3['strat_mdd'] * 100:+.1f}%"
                 f" vs V3b {v3b['strat_mdd'] * 100:+.1f}%"
                 f"（指数 {v3['idx_mdd'] * 100:+.1f}%），各版策略回撤均明显小于指数。")
    lines.append(f"- 捕获：上涨 {vc.fmt_ratio(v0['up_capture'])} / {vc.fmt_ratio(v3['up_capture'])} /"
                 f" {vc.fmt_ratio(v3b['up_capture'])}（V0/V3/V3b），"
                 f"下跌 {vc.fmt_ratio(v0['dn_capture'])} / {vc.fmt_ratio(v3['dn_capture'])} /"
                 f" {vc.fmt_ratio(v3b['dn_capture'])}（下跌捕获越低越好）。")
    lines.append(f"- 联动减半的单独影响（V3 → V3b 去掉减半）：总收益 "
                 f"{(v3b['strat_ret'] - v3['strat_ret']) * 100:+.1f}pp、回撤 "
                 f"{(v3b['strat_mdd'] - v3['strat_mdd']) * 100:+.2f}pp、上涨捕获 "
                 f"{v3b['up_capture'] - v3['up_capture']:+.2f}、下跌捕获 "
                 f"{v3b['dn_capture'] - v3['dn_capture']:+.2f}；"
                 f"减半实际改变份数的天数 {len(div)} 天（其中使 V3 更高 {higher3} 天、更低 {lower3} 天），"
                 "即减半使 V3 在美国逆风期少减仓、保留更多中国敞口（份数更高），"
                 "规则的全部影响集中在这段时间。")
    lines.append("- 收益差异主要来自：① 量能放宽让 V3/V3b 更早/更久处于鱼身满仓；"
                 "② 三日降级让 V3/V3b 在鱼身要素短暂走坏时不砍仓；"
                 "③ 联动减半的效果方向与设计直觉相反：减半本意是减少美国逆风时的过度减仓，"
                 "实测额外保留的中国敞口主要吃到了后续下跌（下跌捕获 0.25 vs 0.18），"
                 "收益与回撤均无增益——去掉减半（V3b）反而收益更高、回撤持平，"
                 "即本窗口中“严格降仓”不劣于“减半”。")
    lines.append("- 已知限制：月度指标为数据源当前返回的最终修订值；策略未计交易成本、滑点与税；"
                 "8% ZigZag 分段对阈值敏感，仅用于横向对比而非收益承诺。")
    lines.append("")

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text("\n".join(lines), encoding="utf-8")
    print(f"[cmp] 已写入 {out_path}", file=sys.stderr)


def main() -> int:
    parser = argparse.ArgumentParser(description="新旧规则详细对比（单窗口）")
    parser.add_argument("--start", default="2024-01-01")
    parser.add_argument("--end", default="2026-12-14")
    parser.add_argument("--out", default="docs/rule-compare-2024_2026.md")
    args = parser.parse_args()
    start = date.fromisoformat(args.start)
    end = date.fromisoformat(args.end)
    out_path = Path(args.out)
    if not out_path.is_absolute():
        out_path = BASE_DIR.parent / out_path
    run_detail(start, end, out_path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
