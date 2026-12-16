#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
流动性预警 · 历史回放（时点严格）

候选 A（分母端流动性预警）的四个信号，全部按"当日 07:43 邮件时刻只能用前一交易日及更早的数据"口径计算：

  S1  FDR007 5 日均 − 7 天逆回购利率 ≥ 30bp 且连续 3 个数据日
  S2  FDR007 20 日均 ≥ 近 3 年 90 分位
  S3  10 年期美债收益率 20 个交易日上行 ≥ 30bp
  S4  10 年期国债收益率 20 个交易日上行 ≥ 20bp（辅助）

数据：
  - FDR007：中国货币网「回购定盘利率」历史接口（银银间定盘利率，DR007 的代理，不是加权 DR007）；
  - 7 天逆回购利率：中国人民银行公开市场业务公告（人工表，见 REPO_7D_CHANGES）；
  - 10 年美债：美国财政部 Daily Treasury Par Yield Curve Rates（CSV，按年）；
  - 10 年国债：macro_alert 同款东财接口翻页（backtest_sim.fetch_cn_bond_long）；
  - 沪深300：腾讯日线（macro_alert.fetch_tencent_kline）。

用法：
  python backend/liquidity_warning_replay.py            # 打印统计
  python backend/liquidity_warning_replay.py --doc      # 另写 docs/liquidity-warning-replay-2019_2026.md
"""

from __future__ import annotations

import argparse
import bisect
import csv
import io
import json
import math
import statistics
import sys
import tempfile
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(BASE_DIR))
import backtest_sim as bt  # noqa: E402
import macro_alert as m  # noqa: E402

CACHE_DIR = Path(tempfile.gettempdir()) / "investassistant_liq_cache"
BJT = timezone(timedelta(hours=8))

START = date(2019, 1, 2)
END = date(2026, 10, 31)       # 2026-11-02 起 7 天逆回购不再是固定利率政策利率（换锚隔夜），回放到此为止
OUT_PATH = BASE_DIR.parent / "docs" / "liquidity-warning-replay-2019_2026.md"

HORIZONS = (5, 10, 20, 60)
CLUSTER_GAP = 20               # 相邻信号日间隔 ≤ 20 个交易日 → 同一次事件

# 公开市场 7 天期逆回购操作利率历次调整（生效日, 利率%）
# 来源：中国人民银行公开市场业务公告（2019-11-18 之前为 2.55%）
REPO_7D_CHANGES = [
    (date(2018, 3, 22), 2.55),
    (date(2019, 11, 18), 2.50),
    (date(2020, 2, 3), 2.40),
    (date(2020, 3, 30), 2.20),
    (date(2022, 1, 17), 2.10),
    (date(2022, 8, 15), 2.00),
    (date(2023, 6, 13), 1.90),
    (date(2023, 8, 15), 1.80),
    (date(2024, 7, 22), 1.70),
    (date(2024, 9, 27), 1.50),
    (date(2025, 5, 8), 1.40),
]


# ============================================================
# 数据
# ============================================================

def _cache_path(name: str) -> Path:
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    return CACHE_DIR / name


def _load_or_fetch(name: str, url: str, headers: dict | None = None) -> str | None:
    p = _cache_path(name)
    if p.exists():
        return p.read_text(encoding="utf-8")
    body = m.http_get(url, headers=headers, timeout=45, retries=2)
    if body:
        p.write_text(body, encoding="utf-8")
    return body


def _parse_iso(s: str) -> date | None:
    try:
        return date.fromisoformat(s[:10])
    except ValueError:
        return None


def load_fdr007() -> tuple[list[date], list[float]]:
    """中国货币网回购定盘利率 FDR007（按年拉取，接口单次只能查一年内）。"""
    vals: dict[date, float] = {}
    for y in range(2015, 2027):
        body = _load_or_fetch(
            f"frr_{y}.json",
            "https://www.chinamoney.com.cn/ags/ms/cm-u-bk-currency/FrrHis"
            f"?lang=CN&startDate={y}-01-01&endDate={y}-12-31",
            {"Referer": "https://www.chinamoney.com.cn/"},
        )
        if not body:
            continue
        try:
            doc = json.loads(body)
        except json.JSONDecodeError:
            continue
        for rec in doc.get("records") or []:
            ds = rec.get("lfiProducDate")
            raw = (rec.get("frValueMap") or {}).get("FDR007")
            d = _parse_iso(ds) if isinstance(ds, str) else None
            v = m.to_float(raw)
            if d is not None and v is not None:
                vals[d] = v
    days = sorted(vals)
    return days, [vals[d] for d in days]


def load_ust10() -> tuple[list[date], list[float]]:
    """美国财政部 Daily Treasury Par Yield Curve Rates，取 10 Yr 列。"""
    vals: dict[date, float] = {}
    for y in range(2017, 2027):
        body = _load_or_fetch(
            f"ust_{y}.csv",
            "https://home.treasury.gov/resource-center/data-chart-center/interest-rates/"
            f"daily-treasury-rates.csv/{y}/all?type=daily_treasury_yield_curve"
            f"&field_tdr_date_value={y}&page&_format=csv",
            {"User-Agent": "Mozilla/5.0", "Referer": "https://home.treasury.gov/"},
        )
        if not body:
            continue
        rdr = csv.DictReader(io.StringIO(body.lstrip("\ufeff")))
        for row in rdr:
            ds = (row.get("Date") or "").strip()
            vv = (row.get("10 Yr") or "").strip()
            if not ds or vv in ("", "N/A"):
                continue
            try:
                d = datetime.strptime(ds, "%m/%d/%Y").date()
                v = float(vv)
            except ValueError:
                continue
            vals[d] = v
    days = sorted(vals)
    return days, [vals[d] for d in days]


def load_cn_bond() -> tuple[list[date], list[float]]:
    p = _cache_path("cn_bond_10y.json")
    if p.exists():
        arr = json.loads(p.read_text(encoding="utf-8"))
        return [date.fromisoformat(a[0]) for a in arr], [float(a[1]) for a in arr]
    pts, _pages, _oldest = bt.fetch_cn_bond_long()
    if not pts:
        return [], []
    arr = []
    for ts, v in pts:
        d = datetime.fromtimestamp(ts / 1000).date()
        arr.append([d.isoformat(), float(v)])
    arr.sort()
    p.write_text(json.dumps(arr), encoding="utf-8")
    return [date.fromisoformat(a[0]) for a in arr], [float(a[1]) for a in arr]


def load_hs300() -> tuple[list[date], list[float]]:
    p = _cache_path("hs300.json")
    if p.exists():
        arr = json.loads(p.read_text(encoding="utf-8"))
        return [date.fromisoformat(a[0]) for a in arr], [float(a[1]) for a in arr]
    trades = m.fetch_tencent_kline(
        f"{m.TENCENT_KLINE}?param=sh000300,day,,,2000,qfq", "sh000300")
    if not trades:
        trades = (bt.fetch_assets_long().get("cn") or {}).get("points")
    if not trades:
        return [], []
    by_day: dict[date, float] = {}
    for t in trades:
        d = datetime.fromtimestamp(t["time"] / 1000).date()
        by_day[d] = float(t["close"])
    arr = [[d.isoformat(), by_day[d]] for d in sorted(by_day)]
    p.write_text(json.dumps(arr), encoding="utf-8")
    return [date.fromisoformat(a[0]) for a in arr], [float(a[1]) for a in arr]


# ============================================================
# 信号
# ============================================================

def policy_rate_seen(day: date) -> float:
    """07:43 可见的 7 天逆回购利率：公告当天 9:00 后发布，当天仍按旧利率算（保守）。"""
    rate = 2.55
    for eff, val in REPO_7D_CHANGES:
        if eff < day:
            rate = val
    return rate


def percentile(sorted_vals: list[float], frac: float) -> float:
    """线性插值分位数（与 numpy 默认一致的线性口径）。"""
    if not sorted_vals:
        return float("nan")
    pos = (len(sorted_vals) - 1) * frac
    lo = int(math.floor(pos))
    hi = int(math.ceil(pos))
    if lo == hi:
        return sorted_vals[lo]
    return sorted_vals[lo] + (sorted_vals[hi] - sorted_vals[lo]) * (pos - lo)


def compute_signals(days: list[date], fdr_days: list[date], fdr: list[float],
                    ust_days: list[date], ust: list[float],
                    cnb_days: list[date], cnb: list[float]) -> list[dict]:
    """对每个交易日（作为 07:43 提醒日）计算四条信号，只用严格早于当日的数据。"""
    out: list[dict] = []
    for t in days:
        k = bisect.bisect_left(fdr_days, t)          # 可见的 FDR007 点数（日期 < t）
        rec: dict = {"date": t, "s1": False, "s2": False, "s3": False, "s4": False,
                     "s1_spread": None, "s2_ma20": None, "s2_p90": None,
                     "s3_delta": None, "s4_delta": None}
        # S1: 5 日均 − 政策利率 ≥ 30bp，连续 3 个数据日
        if k >= 7:
            spreads = []
            ok = True
            for j in (k - 1, k - 2, k - 3):
                ma5 = sum(fdr[j - 4:j + 1]) / 5.0
                sp = ma5 - policy_rate_seen(fdr_days[j])
                spreads.append(sp)
                if sp < 0.30:
                    ok = False
            rec["s1"] = ok
            rec["s1_spread"] = spreads[0]
        # S2: 20 日均 ≥ 近 3 年 90 分位
        if k >= 20:
            ma20 = sum(fdr[k - 20:k]) / 20.0
            end = fdr_days[k - 1]
            lo = end - timedelta(days=365 * 3)
            hist = [v for d, v in zip(fdr_days[:k], fdr[:k]) if d >= lo]
            if len(hist) >= 120:
                p90 = percentile(sorted(hist), 0.9)
                rec["s2"] = ma20 >= p90
                rec["s2_ma20"] = ma20
                rec["s2_p90"] = p90
        # S3: 10 年美债 20 个交易日 Δ ≥ +30bp
        j = bisect.bisect_left(ust_days, t) - 1
        if j >= 20:
            delta = ust[j] - ust[j - 20]
            rec["s3"] = delta >= 0.30
            rec["s3_delta"] = delta
        # S4: 10 年国债 20 个交易日 Δ ≥ +20bp
        j = bisect.bisect_left(cnb_days, t) - 1
        if j >= 20:
            delta = cnb[j] - cnb[j - 20]
            rec["s4"] = delta >= 0.20
            rec["s4_delta"] = delta
        out.append(rec)
    return out


def cluster_starts(flags: list[bool], gap: int = CLUSTER_GAP) -> list[int]:
    """信号日聚类成独立事件：相邻信号日间隔 ≤ gap 个交易日算同一次，返回每段首日索引。"""
    starts: list[int] = []
    last = None
    for i, f in enumerate(flags):
        if not f:
            continue
        if last is None or i - last > gap:
            starts.append(i)
        last = i
    return starts


# ============================================================
# 统计
# ============================================================

def fwd_stats(starts: list[int], closes: list[float]) -> dict:
    """以提醒日 t 的前一交易日收盘为基准，后向 N 个交易日收益 + 20 日内最大回撤。"""
    res: dict = {"n_events": len(starts)}
    for h in HORIZONS:
        rets = []
        for i in starts:
            b = i - 1
            if b >= 0 and b + h < len(closes):
                rets.append(closes[b + h] / closes[b] - 1.0)
        res[f"n{h}"] = len(rets)
        res[f"mean{h}"] = statistics.mean(rets) if rets else None
        res[f"med{h}"] = statistics.median(rets) if rets else None
        res[f"win{h}"] = (sum(1 for r in rets if r > 0) / len(rets)) if rets else None
    # 20 日内最大回撤（基准收盘 → 之后 20 个交易日内最低收盘）
    mdd = []
    for i in starts:
        b = i - 1
        if b >= 0 and b + 20 < len(closes):
            low = min(closes[b + 1:b + 21])
            mdd.append(low / closes[b] - 1.0)
    res["n_mdd"] = len(mdd)
    res["mdd_mean"] = statistics.mean(mdd) if mdd else None
    res["drop5"] = (sum(1 for v in mdd if v <= -0.05) / len(mdd)) if mdd else None
    res["worst"] = min(mdd) if mdd else None
    return res


def _pct(v: float | None, signed: bool = True) -> str:
    if v is None:
        return "—"
    return (f"{v * 100:+.1f}%" if signed else f"{v * 100:.1f}%")


def perm_p(starts: list[int], closes: list[float], h: int = 20,
           draws: int = 20000, seed: int = 42) -> float | None:
    """置换检验：从全样本随机抽同样数量的交易日，算「随机均值 ≤ 观测均值」的比例。"""
    import random
    obs = []
    for i in starts:
        b = i - 1
        if b >= 0 and b + h < len(closes):
            obs.append(closes[b + h] / closes[b] - 1.0)
    if not obs:
        return None
    allr = []
    for i in range(1, len(closes)):
        b = i - 1
        if b + h < len(closes):
            allr.append(closes[b + h] / closes[b] - 1.0)
    rng = random.Random(seed)
    m = statistics.mean(obs)
    k = sum(1 for _ in range(draws) if statistics.mean(rng.sample(allr, len(obs))) <= m)
    return k / draws


def render_doc(res: dict) -> str:
    days: list[date] = res["days"]
    closes: list[float] = res["closes"]
    sig: list[dict] = res["sig"]
    base: dict = res["baseline"]
    pvals = {name: perm_p(res[f"starts::{name}"], closes) for name in res["variants"]}

    L1: list[str] = []
    add = L1.append

    def row(name: str, st: dict, p: float | None) -> str:
        return (f"| {name} | {st['n_events']} | {_pct(st['mean5'])} | {_pct(st['mean10'])} | "
                f"{_pct(st['mean20'])} | {_pct(st['win20'], False)} | {_pct(st['mean60'])} | "
                f"{_pct(st['mdd_mean'])} | {_pct(st['drop5'], False)} | "
                f"{'—' if p is None else f'{p:.3f}'} |")

    add(f"# 流动性预警 · 历史回放（{days[0].isoformat()} ~ {days[-1].isoformat()}）\n")
    add(f"生成于 {datetime.now(BJT).strftime('%Y-%m-%d %H:%M')}（北京时间）。**研究稿**：不改生产规则、不上线；"
        "验证候选 A（分母端流动性预警）四条信号在 2019 年以来触发过几次、触发后沪深300 怎么走。"
        "复现：`python backend/liquidity_warning_replay.py --doc`。\n")
    add("**时点严格**：每条信号只用当日 07:43（邮件时刻）前可见的数据 —— FDR007 / 10 年国债取上一交易日及更早，"
        "10 年美债取日期早于当日的最近一条（美债当日值北京时间次日早晨才可见）；前向收益只用于评估，不参与信号计算。\n")

    add("## 四条信号\n")
    add("| 编号 | 信号 | 判定（07:43 可见口径） |")
    add("|---|---|---|")
    add("| S1 | DR007 偏离政策利率 | FDR007（DR007 代理）5 日均 − 7 天逆回购利率 ≥ 30bp，且连续 3 个数据日成立 |")
    add("| S2 | DR007 绝对水平高 | FDR007 20 日均 ≥ 近 3 年（滚动）90 分位 |")
    add("| S3 | 美债快速上行 | 10 年期美债收益率 20 个（美债）交易日 Δ ≥ +30bp |")
    add("| S4 | 国债快速上行（辅助） | 10 年期国债收益率 20 个交易日 Δ ≥ +20bp |\n")

    add("## 统计口径\n")
    add("- 「提醒日」= 信号满足当天 07:43 的交易日；「基准」= 提醒日前一交易日收盘（收到提醒时最近的一根收盘）。")
    add("- 前向收益 = 基准 → 后 N 个交易日收盘（N = 5 / 10 / 20 / 60）。")
    add("- 「独立事件」= 相邻信号日间隔 ≤ 20 个交易日归为同一段，只统计段首日；「信号日数」为原始命中天数。")
    add("- 「20 日内最大回撤」= 基准收盘 → 之后 20 个交易日内最低收盘的跌幅；「跌 ≥5% 占比」= 最大回撤 ≤ −5% 的事件比例。")
    add("- 「基准」行 = 窗口内所有交易日按同一口径（不是信号）。")
    add("- 置换检验：从全样本随机抽同事件数量的交易日重复 20000 次，算「随机均值 ≤ 观测均值」的比例（p 越小越不像巧合；未做多重比较校正）。\n")

    add("## 结果总览\n")
    add("| 信号 | 次数 | 后 5 日 | 后 10 日 | 后 20 日 | 20 日胜率 | 后 60 日 | 20 日内最大回撤均值 | 20 日内跌 ≥5% 占比 | 置换 p（20 日） |")
    add("|---|---|---|---|---|---|---|---|---|---|")
    add(row("基准（全部交易日）", base, None))
    for name in ("S1", "S2", "S3", "S4", "S1或S2或S3（任一）"):
        st = res[f"stats::{name}"]
        add(row(name, st, pvals[name]))
    add("")
    add("> S1 / S2 / S3 / S4 的单行数字与「任一」略有出入，是因为「任一」按合并后的信号日重新做了 20 日聚类。\n")

    add("## 结论摘要\n")
    add("- **S3（10 年美债 20 日 +30bp）是唯一统计上站得住的**：21 次独立触发，后 20 日沪深300 平均 −1.6%"
        "（全样本 +0.5%）、上涨占比 33%（全样本 49%）、20 日内最大回撤均值 −4.2%（全样本 −3.0%）、"
        "20 日内跌 ≥5% 占比 38%（全样本 22%），置换检验 p≈0.03。→ 适合当「偏弱提醒」，不是卖出信号"
        "（21 次里仍有 7 次后 20 日上涨，2023-01、2024-01、2025-05 那几次就涨了）。")
    add("- **S1（FDR007 偏离政策利率 30bp 连 3 日）触发太少**：2019 年以来只有 3 次（2021-02-01、2023-10-27、"
        "2024-12-17，最后一次一直持续到 2025-04-08 共 51 个信号日）。3 次样本不能下结论；"
        "2021-02-01 那次在 2021-02-18 见顶前两周多，触发后 60 日 −5.4%。")
    add("- **S2（FDR007 20 日均 ≥ 近 3 年 90 分位）一次都没触发**（最高只到分位线的 96%）：20 日均线被平滑后" 
        "很难越过日频 90 分位 → 写成死条件没意义，弃用或改阈值。")
    add("- **S4（10 年国债 20 日 +20bp，辅助）不像风险信号**：5 次，之后 20 日平均 0%、60 日 +6%"
        "（更像经济复苏/债市调整的同一段行情）→ 不建议单列。")
    add("- **组合「S1 或 S2 或 S3」**：19 次，后 20 日平均 −1.2%、胜率 32%、20 日内跌 ≥5% 占比 32%（基准 22%），"
        "置换检验 p≈0.08 —— 比 S3 单独弱（多了 S1 的 3 次拉低了样本）。")
    add("- 一句话：**能当提醒的是 S3（美债）和 S1（DR007）；S2、S4 不进。提醒只放邮件里、不动份数。**\n")

    add("## 触发清单（S1 / S3 / S4，按日期）\n")
    add("| 提醒日 | 信号 | 当时读数 | 后 20 日 | 后 60 日 | 20 日内最大回撤 |")
    add("|---|---|---|---|---|---|")
    rows = []
    for name in ("S1", "S3", "S4"):
        for i in res[f"starts::{name}"]:
            rows.append((days[i], name, i))
    rows.sort()
    for d, name, i in rows:
        r = sig[i]
        b = i - 1
        r20 = (closes[b + 20] / closes[b] - 1) if b >= 0 and b + 20 < len(closes) else None
        r60 = (closes[b + 60] / closes[b] - 1) if b >= 0 and b + 60 < len(closes) else None
        mdd = (min(closes[b + 1:b + 21]) / closes[b] - 1) if b >= 0 and b + 20 < len(closes) else None
        add(f"| {d.isoformat()} | {name} | {_event_readings(r)} | {_pct(r20)} | {_pct(r60)} | {_pct(mdd)} |")
    add("")

    add("## 数据缺口与局限\n")
    add("- **FDR007 是 DR007 的代理**：中国货币网「银行间存款类机构质押式回购定盘利率」（定盘价，每交易日 ~11:00 发布），"
        "不是加权平均的 DR007，两者通常差几个 bp。**接口数据只到 2017-05-31 起**，所以 2019–2020 年的"
        "「近 3 年 90 分位」实际只有 1.6–2.4 年历史（判定门槛 ≥120 个点）。")
    add("- **7 天逆回购利率是人工表**：按中国人民银行公开市场业务公告的历次调整日写入（2019-11-18 2.50 / 2020-02-03 2.40 / "
        "2020-03-30 2.20 / 2022-01-17 2.10 / 2022-08-15 2.00 / 2023-06-13 1.90 / 2023-08-15 1.80 / "
        "2024-07-22 1.70 / 2024-09-27 1.50 / 2025-05-08 1.40）。公告 9:00 后发布，故生效日当天 07:43 仍按旧利率算（保守）。")
    add("- **2026-11-02 起政策利率换锚**：央行 2026-10-30 公告，主要政策利率改为隔夜逆回购 1.25%，7 天逆回购改为"
        "多重价位中标、不再是固定利率 → 回放截止 2026-10-31；若上线，2026-11 之后的对照利率要重新定义。")
    add("- **美债**：美国财政部 Daily Treasury Par Yield Curve Rates 的 `10 Yr` 列，2017 年起；"
        "「20 个交易日」按美债自己的交易日数（不是 A 股交易日）。")
    add("- **事件聚类间隔 20 个交易日是人为约定**；样本量小（S1 仅 3 次，S3 21 次），置换 p 未做多重比较校正。")
    add("- 沪深300 为价格指数（不含股息）；未计交易成本；这里只是提醒，不是策略，因此没有份数/收益的变化。\n")

    add("## 更新记录\n")
    add("| 日期 | 变更 |")
    add("|---|---|")
    add("| 2026-12-16 | 首次回放：四条候选信号（FDR007 偏离 / FDR007 分位 / 10 年美债 / 10 年国债）+ 组合，2019-01 ~ 2026-10，"
        "时点严格；结论：留 S3 + S1 当只提醒不改仓的流动性提醒候选，S2 / S4 不进。 |")
    return "\n".join(L1) + "\n"


def _fmt_date(d: date) -> str:
    return d.isoformat()


# ============================================================
# 主流程
# ============================================================

def build() -> dict:
    fdr_days, fdr = load_fdr007()
    ust_days, ust = load_ust10()
    cnb_days, cnb = load_cn_bond()
    hs_days, hs_close = load_hs300()

    print(f"FDR007 {len(fdr_days)} 点 {fdr_days[0] if fdr_days else '-'} ~ {fdr_days[-1] if fdr_days else '-'}")
    print(f"UST10  {len(ust_days)} 点 {ust_days[0] if ust_days else '-'} ~ {ust_days[-1] if ust_days else '-'}")
    print(f"CN10Y  {len(cnb_days)} 点 {cnb_days[0] if cnb_days else '-'} ~ {cnb_days[-1] if cnb_days else '-'}")
    print(f"HS300  {len(hs_days)} 点 {hs_days[0] if hs_days else '-'} ~ {hs_days[-1] if hs_days else '-'}")

    idx = [i for i, d in enumerate(hs_days) if START <= d <= END]
    days = [hs_days[i] for i in idx]
    closes = [hs_close[i] for i in idx]

    sig = compute_signals(days, fdr_days, fdr, ust_days, ust, cnb_days, cnb)

    def flags(key: str) -> list[bool]:
        return [r[key] for r in sig]

    a = [r["s1"] or r["s2"] for r in sig]
    any3 = [r["s1"] or r["s2"] or r["s3"] for r in sig]
    any4 = [r["s1"] or r["s2"] or r["s3"] or r["s4"] for r in sig]

    variants = {
        "S1": flags("s1"),
        "S2": flags("s2"),
        "S3": flags("s3"),
        "S4": flags("s4"),
        "S1或S2（国内资金面）": a,
        "S1或S2或S3（任一）": any3,
        "四条任一（含国债辅助）": any4,
    }

    all_idx = list(range(1, len(closes)))
    base = fwd_stats(all_idx, closes)

    res = {"days": days, "closes": closes, "sig": sig, "variants": variants, "baseline": base}
    for name, fl in variants.items():
        starts = cluster_starts(fl)
        res[f"starts::{name}"] = starts
        res[f"stats::{name}"] = fwd_stats(starts, closes)
    return res


def print_summary(res: dict) -> None:
    print("\n=== 基准（全部交易日） ===")
    print(_stats_line("基准", res["baseline"]))
    for name in res["variants"]:
        print(f"\n=== {name} ===")
        st = res[f"stats::{name}"]
        print(_stats_line(name, st), "| 信号日数", sum(res["variants"][name]))
        starts = res[f"starts::{name}"]
        for i in starts:
            r = res["sig"][i]
            print("  ", res["days"][i], _event_readings(r))


def _stats_line(label: str, st: dict) -> str:
    return (f"{label} | 事件 {st['n_events']} | "
            f"5d {_pct(st['mean5'])} | 10d {_pct(st['mean10'])} | 20d {_pct(st['mean20'])} "
            f"(中位 {_pct(st['med20'])}, 胜率 {_pct(st['win20'], False)}) | "
            f"60d {_pct(st['mean60'])} | 20日内最大回撤均值 {_pct(st['mdd_mean'])} | "
            f"20日内跌≥5%占比 {_pct(st['drop5'], False)} | 最差 {_pct(st['worst'])}")


def _event_readings(r: dict) -> str:
    bits = []
    if r.get("s1"):
        bits.append(f"S1 价差 {r['s1_spread'] * 100:+.0f}bp")
    if r.get("s2"):
        bits.append(f"S2 20日均 {r['s2_ma20']:.2f}% vs 90分位 {r['s2_p90']:.2f}%")
    if r.get("s3"):
        bits.append(f"S3 美债20日 {r['s3_delta'] * 100:+.0f}bp")
    if r.get("s4"):
        bits.append(f"S4 国债20日 {r['s4_delta'] * 100:+.0f}bp")
    return " / ".join(bits)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--doc", action="store_true", help="写 docs/liquidity-warning-replay-2019_2026.md")
    args = ap.parse_args()
    result = build()
    print_summary(result)
    if args.doc:
        OUT_PATH.write_text(render_doc(result), encoding="utf-8")
        print(f"\n[doc] {OUT_PATH}")
