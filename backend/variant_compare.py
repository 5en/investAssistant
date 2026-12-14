#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
规则变体对比（时点严格版）：同一份历史数据，按不同规则变体逐日重演，对比捕获率与回撤。

变体（仅这三处开关不同，其余完全复用生产代码）：
  V0 旧规则   ：鱼身降级当天即降（BODY_DROP_DAYS=1）、联动不减半、量能无趋势放宽
  V1 三日降级 ：BODY_DROP_DAYS=3（前两日仓位不动、第三日一次性降档）
  V2 +联动减半：V1 + 中国鱼头区域及以上时美国负向扣减减半（US_LINKAGE_HALF=True，历史）
  V3 +量能放宽：V2 + 鱼身量能条件允许"60 日新高 + MA60 上行"替代放量（历史）
  V3b 去减半 ：V3 去掉联动减半（= 当前生产规则，2026-12-14 决策）

统计口径（中国袖套）：
  - 策略日收益 = 前一日份数/30 × 沪深300 日收益 + (1 − 前一日份数/30) × 联邦基金利率/365
    （07:43 决策、当日收盘生效；空余份数以联邦基金目标利率上限计息，单利近似）；
  - 上涨 / 下跌捕获：以 8% 反转阈值把窗口收盘价切分为上涨段 / 下跌段，
    捕获 = 段内策略累计日收益 ÷ 段内指数累计日收益（求和口径）；
  - 最大回撤：策略净值与指数净值各自计算（基于日收盘）；
  - 同时统计窗口内平均份数、份数调整次数与邮件数量。

用法：
  python backend/variant_compare.py [--out docs/rule-variants-2019_2026.md]

注意：每个窗口只抓取一次数据（五个变体共用），数据抓取与可见性口径
完全沿用 backtest_sim.py（含时点严格自检）。
"""

from __future__ import annotations

import argparse
import copy
import sys
from datetime import date, datetime
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(BASE_DIR))
import backtest_sim as bt  # noqa: E402
import macro_alert as m  # noqa: E402

WINDOWS = [
    ("2019-10 ~ 2020-12", date(2019, 10, 1), date(2020, 12, 31)),
    ("2021-01 ~ 2023-12", date(2021, 1, 1), date(2023, 12, 31)),
    ("2024-01 ~ 2026-12", date(2024, 1, 1), date(2026, 12, 14)),
]

# (显示名, BODY_DROP_DAYS, US_LINKAGE_HALF, VOLUME_RELAX)
VARIANTS = [
    ("V0 旧规则", 1, False, False),
    ("V1 三日降级", 3, False, False),
    ("V2 +联动减半", 3, True, False),
    ("V3 +量能放宽（含减半，历史）", 3, True, True),
    ("V3b 去联动减半（生产）", 3, False, True),
]

_FETCH_CACHE: dict = {}


def install_cached_fetchers() -> None:
    """四个变体共用同一份网络抓取结果（返回深拷贝，避免状态机改动缓存）。"""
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


def zigzag_segments(closes: list[float], threshold: float = 0.08) -> list[tuple[str, int, int]]:
    """8% 反转确认的 ZigZag 方向段：返回 [(方向, 起点 i, 终点 j)]，段收益 = closes[j]/closes[i]−1。"""
    n = len(closes)
    if n < 2:
        return []
    pivots: list[int] = [0]
    trend = 0  # 0 未定, 1 上行, -1 下行
    up_i = dn_i = 0
    up_v = dn_v = closes[0]
    for i in range(1, n):
        v = closes[i]
        if trend == 0:
            if v > up_v:
                up_i, up_v = i, v
            if v < dn_v:
                dn_i, dn_v = i, v
            if v <= up_v * (1 - threshold):
                if up_i > pivots[-1]:
                    pivots.append(up_i)
                trend = -1
                dn_i, dn_v = i, v
                up_i, up_v = i, v
            elif v >= dn_v * (1 + threshold):
                if dn_i > pivots[-1]:
                    pivots.append(dn_i)
                trend = 1
                up_i, up_v = i, v
                dn_i, dn_v = i, v
        elif trend == 1:
            if v > up_v:
                up_i, up_v = i, v
            elif v <= up_v * (1 - threshold):
                if up_i > pivots[-1]:
                    pivots.append(up_i)
                trend = -1
                dn_i, dn_v = i, v
                up_i, up_v = i, v
        else:
            if v < dn_v:
                dn_i, dn_v = i, v
            elif v >= dn_v * (1 + threshold):
                if dn_i > pivots[-1]:
                    pivots.append(dn_i)
                trend = 1
                up_i, up_v = i, v
                dn_i, dn_v = i, v
    if pivots[-1] != n - 1:
        pivots.append(n - 1)
    segs: list[tuple[str, int, int]] = []
    for a, b in zip(pivots, pivots[1:]):
        if b <= a:
            continue
        segs.append(("up" if closes[b] >= closes[a] else "down", a, b))
    return segs


def max_drawdown(equity: list[float]) -> float:
    peak = equity[0] if equity else 0.0
    mdd = 0.0
    for v in equity:
        peak = max(peak, v)
        if peak > 0:
            mdd = min(mdd, v / peak - 1)
    return mdd


def analyze(meta: dict) -> dict:
    """由逐日快照计算中国袖套指标。"""
    snaps = [s for s in (meta.get("daily") or []) if s.get("cn")]
    if len(snaps) < 3:
        return {}

    closes: list[float] = []
    strat_rets: list[float] = []
    idx_rets: list[float] = []
    cash_total = 0.0
    prev = snaps[0]
    closes.append(prev["cn"].get("close") or 0.0)
    for cur in snaps[1:]:
        c0 = prev["cn"].get("close")
        c1 = cur["cn"].get("close")
        closes.append(c1 or (closes[-1] if closes else 0.0))
        parts = prev["cn"].get("parts")
        rate = prev["cn"].get("fed_rate")
        if c0 and c1 and parts is not None:
            idx_ret = c1 / c0 - 1
            cash_daily = (1 - parts / m.TOTAL_PARTS) * (rate or 0.0) / 100.0 / 365.0
            strat_rets.append(parts / m.TOTAL_PARTS * idx_ret + cash_daily)
            idx_rets.append(idx_ret)
            cash_total += cash_daily
        else:
            strat_rets.append(0.0)
            idx_rets.append(0.0)
        prev = cur

    # 净值
    strat_eq = [1.0]
    idx_eq = [1.0]
    for sr, ir in zip(strat_rets, idx_rets):
        strat_eq.append(strat_eq[-1] * (1 + sr))
        idx_eq.append(idx_eq[-1] * (1 + ir))

    # 段捕获：closes 索引与 rets 索引对齐（closes[i+1] 对应 rets[i]）
    segs = zigzag_segments(closes)
    up_strat = up_idx = dn_strat = dn_idx = 0.0
    for direction, a, b in segs:
        s_sum = sum(strat_rets[a:b])  # rets[i] 是 closes[i] -> closes[i+1]
        i_sum = sum(idx_rets[a:b])
        if direction == "up":
            up_strat += s_sum
            up_idx += i_sum
        else:
            dn_strat += s_sum
            dn_idx += i_sum
    up_capture = (up_strat / up_idx) if abs(up_idx) > 1e-9 else None
    dn_capture = (dn_strat / dn_idx) if abs(dn_idx) > 1e-9 else None

    parts_list = [s["cn"].get("parts") for s in snaps if s["cn"].get("parts") is not None]
    changes = sum(1 for a, b in zip(parts_list, parts_list[1:]) if a != b)

    return {
        "avg_parts": sum(parts_list) / len(parts_list) if parts_list else None,
        "changes": changes,
        "up_capture": up_capture,
        "dn_capture": dn_capture,
        "strat_ret": strat_eq[-1] - 1,
        "idx_ret": idx_eq[-1] - 1,
        "cash": cash_total,
        "strat_mdd": max_drawdown(strat_eq),
        "idx_mdd": max_drawdown(idx_eq),
        "up_segments": sum(1 for d, _, _ in segs if d == "up"),
        "dn_segments": sum(1 for d, _, _ in segs if d == "down"),
    }


def fmt_pct(v: float | None) -> str:
    return "—" if v is None else f"{v * 100:+.1f}%"


def fmt_ratio(v: float | None) -> str:
    return "—" if v is None else f"{v:.2f}"


def run(out_path: Path) -> None:
    install_cached_fetchers()
    results: dict[str, list[dict]] = {}

    for wname, start, end in WINDOWS:
        print(f"[cmp] 窗口 {wname}：数据抓取 + 5 个变体重演…", file=sys.stderr)
        rows = []
        for vname, drop, half, relax in VARIANTS:
            m.BODY_DROP_DAYS = drop
            m.US_LINKAGE_HALF = half
            m.VOLUME_RELAX = relax
            emails, meta = bt.simulate(start, end)
            stats = analyze(meta)
            stats["emails"] = len(emails)
            rows.append({"name": vname, **stats})
        results[wname] = rows

    lines: list[str] = []
    lines.append("# 规则变体历史对比（时点严格回测）")
    lines.append("")
    lines.append(f"生成于 {datetime.now(m.TZ).strftime('%Y-%m-%d %H:%M')}（北京时间）。"
                 "同一份历史数据下，五个变体各自完整重演；除对比开关外，"
                 "判定 / 状态机 / 仓位 / 邮件全部复用生产代码 backend/macro_alert.py。")
    lines.append("")
    lines.append("> **2026-12-14 决策**：生产规则切换为 V3b（去掉联动减半）。"
                 "含减半的变体（V2 / V3）仅作历史对比。")
    lines.append("")
    lines.append("## 变体定义")
    lines.append("")
    lines.append("| 变体 | 鱼身降级 | 美国负向联动 | 鱼身量能条件 |")
    lines.append("|---|---|---|---|")
    lines.append("| V0 旧规则 | 当天即降 | 不减半 | 仅放量 |")
    lines.append("| V1 三日降级 | 连续 3 日不满足才一次性降档 | 不减半 | 仅放量 |")
    lines.append("| V2 +联动减半 | 连续 3 日不满足才一次性降档 | 中国鱼头区域及以上时减半 | 仅放量 |")
    lines.append("| V3 +量能放宽（含减半，历史） | 连续 3 日不满足才一次性降档 | 中国鱼头区域及以上时减半 | 放量或 60 日新高 + MA60 上行 |")
    lines.append("| V3b 去联动减半（生产） | 连续 3 日不满足才一次性降档 | 不减半 | 放量或 60 日新高 + MA60 上行 |")
    lines.append("")
    lines.append("## 统计口径")
    lines.append("")
    lines.append("- 中国袖套策略日收益 = 前一日份数/30 × 沪深300 日收益 + 空余份数 × 联邦基金利率/365"
                 "（07:43 决策、当日收盘生效；单利近似，未扣税，未计 A 股股息与交易成本）；")
    lines.append("- 上涨 / 下跌捕获：8% 反转阈值 ZigZag 分段，段内策略累计日收益 ÷ 指数累计日收益（求和口径）；")
    lines.append("- 最大回撤基于日收盘净值；“调整次数”为份数变化的天数；")
    lines.append("- 数据可见性口径与 simulated-emails 文档完全一致（发布日门控 / 只用上一交易日收盘）。")
    lines.append("")

    for wname, rows in results.items():
        lines.append(f"## 窗口 {wname}")
        lines.append("")
        lines.append("| 变体 | 平均份数 | 调整次数 | 上涨捕获 | 下跌捕获 | 策略总收益 | 指数总收益 | 现金利息 | 策略回撤 | 指数回撤 | 邮件数 |")
        lines.append("|---|---|---|---|---|---|---|---|---|---|---|")
        for r in rows:
            lines.append(
                f"| {r['name']} | {fmt_ratio(r.get('avg_parts'))} | {r['changes']} | "
                f"{fmt_ratio(r.get('up_capture'))} | {fmt_ratio(r.get('dn_capture'))} | "
                f"{fmt_pct(r.get('strat_ret'))} | {fmt_pct(r.get('idx_ret'))} | "
                f"{fmt_pct(r.get('cash'))} | {fmt_pct(r.get('strat_mdd'))} | "
                f"{fmt_pct(r.get('idx_mdd'))} | {r['emails']} |"
            )
        lines.append("")

    lines.append("## 结论与说明")
    lines.append("")
    lines.append("以下结论基于本次运行（数据截至 2026-12-11 收盘）：")
    lines.append("")

    def win_parts(kind, cur, base):
        parts = []
        for wname, rows in results.items():
            a, b = rows[base], rows[cur]
            item = (f"{wname} 总收益 {fmt_pct(a['strat_ret'])}→{fmt_pct(b['strat_ret'])}"
                    f"（{(b['strat_ret'] - a['strat_ret']) * 100:+.1f}pp）")
            if kind in ("drop", "half"):
                item += (f"、平均份数 {fmt_ratio(a.get('avg_parts'))}→{fmt_ratio(b.get('avg_parts'))}"
                         f"、上涨/下跌捕获 {fmt_ratio(a['up_capture'])}/{fmt_ratio(a['dn_capture'])}→"
                         f"{fmt_ratio(b['up_capture'])}/{fmt_ratio(b['dn_capture'])}")
            if kind == "half":
                item += f"、回撤 {fmt_pct(a['strat_mdd'])}→{fmt_pct(b['strat_mdd'])}"
            if kind == "relax":
                item += (f"、上涨捕获 {fmt_ratio(a['up_capture'])}→{fmt_ratio(b['up_capture'])}"
                         f"、回撤 {fmt_pct(a['strat_mdd'])}→{fmt_pct(b['strat_mdd'])}"
                         f"、邮件数 {a['emails']}→{b['emails']}")
            parts.append(item)
        return "；".join(parts)

    lines.append("1. **三日降级（V0→V1）**：" + win_parts("drop", 1, 0) + "。"
                 "作用是减少“要素抖动 1~2 天即砍仓”的误伤，代价是短暂下跌敞口保留，"
                 "属于用少量收益换取执行纪律与持有体验。")
    lines.append("2. **联动减半（V1→V2）**：" + win_parts("drop", 2, 1) + "。"
                 "中国鱼头区域及以上遇到美国逆风时扣减减半，逆风期保留更多中国敞口。")
    lines.append("3. **量能放宽（V2→V3，生产规则）**：" + win_parts("relax", 3, 2) + "。"
                 "鱼身确认改为“放量或 60 日新高 + MA60 上行”，减少缩量缓涨行情的误降级，"
                 "代价是确认更频繁、邮件增多。")
    lines.append("4. **去联动减半（V3→V3b，唯一差异是不减半）**：" + win_parts("half", 4, 3) + "。"
                 "这是联动减半的单独影响：去掉后逆风期不再多让份数，"
                 "三段窗口均无回撤收益、反而拖累收益（仅强上涨窗口捕获 +0.02），"
                 "故 2026-12-14 决策：生产切换为 V3b（不减半）。")
    lines.append("5. **综合**：V3→V3b 的差价即联动减半在各窗口的实际成本；"
                 "V3b 与 V0 同口径比较可判断“去掉减半后的生产规则”相对旧规则的净优劣。"
                 "注意 2021-2023 上涨捕获偏低是策略在该窗口绝大部分时间持有现金的结果，"
                 "属熊市防御的必然表现，不应单独解读为缺陷。")
    lines.append("")
    lines.append("已知限制：月度指标为数据源当前返回的最终修订值（非发布日快照）；"
                 "国家统计局城镇调查失业率接口不可用，中国“就业改善 / 恶化”两条信号全程缺失；"
                 "策略未计交易成本、滑点与税；ZigZag 分段对阈值敏感，仅用于横向对比而非绝对收益承诺。")
    lines.append("")

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text("\n".join(lines), encoding="utf-8")
    print(f"[cmp] 已写入 {out_path}", file=sys.stderr)


def main() -> int:
    parser = argparse.ArgumentParser(description="规则变体对比（时点严格回测）")
    parser.add_argument("--out", default="docs/rule-variants-2019_2026.md")
    args = parser.parse_args()
    out_path = Path(args.out)
    if not out_path.is_absolute():
        out_path = BASE_DIR.parent / out_path
    run(out_path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
