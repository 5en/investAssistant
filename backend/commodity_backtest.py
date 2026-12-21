#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
大宗商品袖套（金/银/铜）严格回放：现行 V1 规则 vs 基准 vs 候选变体。

背景：V1 袖套（MacroCommodity.kt / macro_alert.compute_commodities）只用中美宏观信号、
不引入商品行情，从未回测。本脚本补上回测，回答两个问题：
  1) 现行 V1 规则是否可靠（跑不跑得赢"固定份数"和"一直中性 3 份"）；
  2) 候选改动（去实际利率代理 / 趋势过滤 / 波动率校准映射）是否比 V1 更好。

数据与口径（时点严格，无未来数据）：
- 价格：东财期货主连日线收盘（113.aum 沪金 / 113.agm 沪银 / 113.cum 沪铜），人民币口径。
  沪金自 2008-07-16、沪银自 2012-05-11（上市日）、沪铜自 1995-04-17；统一回放起点 2010-01-04
  （美国宏观序列起于 2008-01，留足 6 个月回看、16 期失业率与 200 日均线）。
- 宏观可见性：完全复用 backtest_sim.visible_series（US 按东财 PUBLISH_DATE、联邦利率 FRED
  DFEDTARU 按生效日、cn_m2 按保守发布日门控，起点前数据视为已公布）；同时执行
  backtest_sim.verify_strict 的时点严格性自检。
- 信号：每个交易日 d 的 07:43 用"d 当日可见"的宏观数据算份数（V1 直接调用生产函数
  m.compute_commodities），该份数赚取"下一交易日收盘 / 当日收盘 − 1"的涨跌；
  策略日收益 = 前一日份数 / 30 × 品种当日涨跌（不含利息、手续费、展期成本）。
- 基准：恒定 3 份（一直中性）、恒定均仓（= 该方案自身的平均份数，检验"择时是否真有超额"）、
  恒定 10 份（单品种上限）、买入持有 30/30。
- 候选变体（在 V1 分数基础上改，映射与门槛均为回放前设定，未按结果调参）：
  S1 去「实际利率（联邦利率−CPI）」两项（仅金/银；6 月变化 ±0.5pp 的 ±2 分）；
  S3 趋势过滤：前收 < 200 日均线时份数封顶 3 份（只砍不加）；
  M1 波动率校准映射：中性/顺风/强顺风的份数 × k，k = 0.18 / 60 日年化波动率，夹在 [0.5, 1.5]，
     四舍五入、封顶 10、保底 1；逆风固定 1 份不缩放；
  M1+S1+S3 三项组合。
- 验收标准（回放前登记）：
  ① 全期收益 > 同平均仓位固定份数，且最大回撤不差于它（差 ≤ 1pp）；
  ② 全期收益 > 恒定 3 份；
  ③ 三个子区间（2010–2014 / 2015–2019 / 2020–2026，白银从 2012-05 起）对"同平均仓位固定份数"
     的超额：≥ 2 段为正且没有一段 < −5pp；
  ④ （变体替代 V1 的门槛）全期收益 ≥ V1 且回撤不差于 V1（差 ≤ 1pp）。
  ①–③ 是"规则是否可靠"的门槛；④ 是"变体是否优于现行"的门槛。

用法：
  python backend/commodity_backtest.py [--end 2026-12-21] [--out docs/commodity-sleeve-backtest.md]
"""

from __future__ import annotations

import argparse
import json
import math
import statistics
import sys
from datetime import date, datetime
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
ROOT_DIR = BASE_DIR.parent
sys.path.insert(0, str(BASE_DIR))

import backtest_sim as bt  # noqa: E402
import macro_alert as m  # noqa: E402

START = date(2010, 1, 4)
DEFAULT_OUT = ROOT_DIR / "docs" / "commodity-sleeve-backtest.md"
KLINE_URL = "https://push2his.eastmoney.com/api/qt/stock/kline/get"
COMMODITIES = [
    ("gold", "黄金", "沪金主连", "113.aum"),
    ("silver", "白银", "沪银主连", "113.agm"),
    ("copper", "铜", "沪铜主连", "113.cum"),
]
WINDOWS = [
    ("w1 2010–2014", "2010-01-04", "2014-12-31"),
    ("w2 2015–2019", "2015-01-01", "2019-12-31"),
    ("w3 2020–2026", "2020-01-01", None),
]
VARIANTS = [
    ("V1", "V1 现行规则"),
    ("S1", "S1 去实际利率代理"),
    ("S3", "S3 趋势过滤（<200日线封顶3份）"),
    ("M1", "M1 波动率校准映射"),
    ("COMBO", "M1+S1+S3 组合"),
]
FWD = 60
M1_REF_VOL = 0.18
M1_K_MIN, M1_K_MAX = 0.5, 1.5
S3_CAP = 3


# ============================================================
# 数据抓取
# ============================================================

def fetch_kline(secid: str) -> list[tuple[str, float]]:
    """东财期货主连日线（date, close），全历史。"""
    url = (f"{KLINE_URL}?secid={secid}&klt=101&fqt=0&beg=19900101&end=20500101"
           "&fields1=f1,f2&fields2=f51,f53")
    body = m.http_get(url, timeout=30, retries=2)
    if not body:
        raise RuntimeError(f"东财期货 K 线抓取失败：{secid}")
    data = (json.loads(body).get("data") or {})
    out: list[tuple[str, float]] = []
    for line in data.get("klines") or []:
        parts = str(line).split(",")
        if len(parts) < 2:
            continue
        c = m.to_float(parts[1])
        if parts[0] and c is not None:
            out.append((parts[0], c))
    if len(out) < 500:
        raise RuntimeError(f"东财期货 K 线数据不足：{secid}（{len(out)} 根）")
    return out


def fetch_macro() -> tuple[dict, dict, str, list[str]]:
    """复用 backtest_sim 的严格口径数据：中美序列 + 发布日 + FRED 联邦利率。"""
    cn_series, cn_failed = m.fetch_cn_series()
    bond_pts, _, _ = bt.fetch_cn_bond_long()
    if bond_pts:
        cn_series["cn_bond_10y"] = bond_pts
    us_series, us_publish, us_failed = bt.fetch_us_series_backtest()
    fed_pts, fed_publish, fed_label = bt.fetch_fed_backtest(us_series, us_publish)
    if fed_pts:
        us_series["us_fed_rate"] = fed_pts
        us_publish.pop("us_fed_rate", None)
        us_publish.update(fed_publish)  # FRED 为空 dict；东财兜底注入 PUBLISH_DATE 门控
    else:
        us_failed.append("美国 联邦基金利率")
    raw = {**cn_series, **us_series}
    return raw, us_publish, fed_label, cn_failed + us_failed


# ============================================================
# 信号拆解（与 compute_commodities 逐项一致，回放时逐日断言相等）
# ============================================================

def signal_breakdown(series: dict[str, list]) -> dict[str, list[tuple[str, int]]]:
    fed = series.get("us_fed_rate") or []
    cpi = series.get("us_cpi") or []
    pmi = series.get("us_pmi") or []
    unemp = series.get("us_unemployment") or []
    m2 = series.get("cn_m2") or []

    fed_ago = m.point_months_ago_strict(fed, 6) if len(fed) >= 2 else None
    fed_delta = fed[-1][1] - fed_ago[1] if fed_ago else None
    cpi_now = cpi[-1][1] if cpi else None
    cpi_ago = None
    if cpi:
        ago = m.point_months_ago_strict(cpi, 6)
        if ago:
            cpi_ago = ago[1]
    real_delta = None
    if fed_ago and cpi_now is not None and cpi_ago is not None:
        real_delta = (fed[-1][1] - cpi_now) - (fed_ago[1] - cpi_ago)

    sam = False
    if len(unemp) >= 16:
        ma3 = [(unemp[i][1] + unemp[i - 1][1] + unemp[i - 2][1]) / 3
               for i in range(2, len(unemp))]
        window = ma3[:-3][-12:]
        if window:
            sam = ma3[-1] - min(window) >= 0.5

    pmi_latest = pmi[-1][1] if pmi else None
    pmi_rising = len(pmi) >= 2 and pmi[-1][1] > pmi[-2][1]
    m2_delta = None
    if m2:
        ago = m.point_months_ago_strict(m2, 3)
        if ago:
            m2_delta = m2[-1][1] - ago[1]

    gold: list[tuple[str, int]] = []
    if fed_delta is not None:
        if fed_delta <= -0.25:
            gold.append(("gold_fed", 2))
        elif fed_delta >= 0.25:
            gold.append(("gold_fed", -2))
    if real_delta is not None:
        if real_delta <= -0.5:
            gold.append(("gold_real", 2))
        elif real_delta >= 0.5:
            gold.append(("gold_real", -2))
    if sam:
        gold.append(("gold_sahm", 1))

    silver = list(gold)
    if pmi_latest is not None:
        if pmi_latest < 50 and pmi_rising:
            silver.append(("silver_pmi", 1))
        elif pmi_latest > 50 and not pmi_rising:
            silver.append(("silver_pmi", -1))

    copper: list[tuple[str, int]] = []
    if pmi_latest is not None:
        if pmi_latest < 50 and pmi_rising:
            copper.append(("copper_pmi", 2))
        elif pmi_latest > 50 and not pmi_rising:
            copper.append(("copper_pmi", -2))
        elif pmi_rising:
            copper.append(("copper_pmi", 1))
    if m2_delta is not None:
        if m2_delta >= 0.3:
            copper.append(("copper_m2", 2))
        elif m2_delta <= -0.3:
            copper.append(("copper_m2", -2))
    if fed_delta is not None:
        if fed_delta <= -0.25:
            copper.append(("copper_fed", 1))
        elif fed_delta >= 0.25:
            copper.append(("copper_fed", -2))
    if sam:
        copper.append(("copper_sahm", -2))

    return {"gold": gold, "silver": silver, "copper": copper}


SIGNAL_LABELS = {
    ("gold", "gold_fed"): "美联储 6 月 ±25bp",
    ("gold", "gold_real"): "实际利率代理 6 月 ±0.5pp",
    ("gold", "gold_sahm"): "萨姆规则触发",
    ("silver", "silver_pmi"): "美国 PMI 方向 ±1",
    ("copper", "copper_pmi"): "美国 PMI 方向 ±2/+1",
    ("copper", "copper_m2"): "中国 M2 3 月 ±0.3pp",
    ("copper", "copper_fed"): "美联储 6 月 ±25bp",
    ("copper", "copper_sahm"): "萨姆规则触发",
}


# ============================================================
# 回放：逐日可见性 + 生产函数 + 信号拆解
# ============================================================

def replay_signals(raw: dict, publish: dict, start: date, end: date):
    """返回 (days, per_day)：per_day[day_iso][key] = {score, env, parts, sigs}。"""
    days = sorted({d for s in KLINE.values() for d, _ in s
                   if start.isoformat() <= d <= end.isoformat()})
    per_day: dict[str, dict] = {}
    for ds in days:
        d = date.fromisoformat(ds)
        vis = bt.visible_series(raw, d, publish)
        adv = m.compute_commodities(vis)
        sigs = signal_breakdown(vis)
        row: dict[str, dict] = {}
        for a in adv:
            k = a["key"]
            s = sum(x[1] for x in sigs[k])
            if s != a["score"]:
                raise RuntimeError(f"信号拆解与生产不一致：{ds} {k} {s} != {a['score']}")
            if a["parts"] != m.COMMODITY_ENV_PARTS[a["env"]]:
                raise RuntimeError(f"份数映射与生产不一致：{ds} {k} {a['parts']}")
            row[k] = {"score": a["score"], "env": a["env"], "parts": a["parts"], "sigs": sigs[k]}
        per_day[ds] = row
    return days, per_day


def prep_features(kl: list[tuple[str, float]]):
    """按品种交易日序列计算：i 日 07:43 可见的 60 日年化波动与前收是否 < 200 日均线。"""
    closes = [c for _, c in kl]
    n = len(closes)
    vol: list[float | None] = [None] * n
    below: list[bool | None] = [None] * n
    for i in range(n):
        if i >= 61:
            rs = [math.log(closes[j] / closes[j - 1]) for j in range(i - 60, i)]
            vol[i] = statistics.stdev(rs) * math.sqrt(252)
        if i >= 200:
            ma = sum(closes[i - 200:i]) / 200.0
            below[i] = closes[i - 1] < ma
    return vol, below


def variant_parts(variant: str, key: str, base: dict, vol: float | None,
                  below: bool | None) -> int:
    """在 V1 当日结果上生成变体份数。"""
    if variant == "V1":
        return base["parts"]
    score = base["score"]
    if variant in ("S1", "COMBO") and key in ("gold", "silver"):
        score -= sum(d for nm, d in base["sigs"] if nm == "gold_real")
    env = m._env_of_score(score)
    parts = m.COMMODITY_ENV_PARTS[env]
    if variant in ("M1", "COMBO") and env != "逆风":
        k = 1.0 if not vol else min(M1_K_MAX, max(M1_K_MIN, M1_REF_VOL / vol))
        parts = max(1, min(m.COMMODITY_CAP, int(round(parts * k))))
    if variant in ("S3", "COMBO") and below:
        parts = min(parts, S3_CAP)
    return parts


FEAT: dict[str, tuple[list, list]] = {}


def build_arrays(key: str, variant: str):
    """返回该品种的交易日序列 [ds...]、收盘、每日持有份数（信号在 i-1 日、赚 i 日涨跌）。"""
    kl = KLINE[key]
    vol, below = FEAT[key]
    parts_sig: list[int] = []
    for i, (ds, _c) in enumerate(kl):
        base = per_day[ds][key]
        parts_sig.append(variant_parts(variant, key, base, vol[i], below[i]))
    # i 日收益由 i-1 日 07:43 的份数赚取
    held = [parts_sig[0]] + parts_sig[:-1]
    return [d for d, _ in kl], [c for _, c in kl], held, parts_sig


def nav_from_parts(closes: list[float], parts: list[float]) -> list[float]:
    n = len(closes)
    nav = [1.0] * n
    for i in range(1, n):
        ret = closes[i] / closes[i - 1] - 1.0
        nav[i] = nav[i - 1] * (1.0 + parts[i] / 30.0 * ret)
    return nav


def max_drawdown(values: list[float]) -> float:
    peak = values[0] if values else 0.0
    mdd = 0.0
    for v in values:
        peak = max(peak, v)
        if peak > 0:
            mdd = min(mdd, v / peak - 1.0)
    return mdd


def slice_metrics(dates: list[str], closes: list[float], parts_for_nav: list[float],
                  i0: int, i1: int) -> dict:
    cl = closes[i0:i1 + 1]
    pt = parts_for_nav[i0:i1 + 1]
    nav = nav_from_parts(cl, pt)
    span_days = (date.fromisoformat(dates[i1]) - date.fromisoformat(dates[i0])).days
    ann = (nav[-1] ** (365.0 / span_days) - 1.0) if span_days > 0 and nav[-1] > 0 else None
    return {
        "ret": nav[-1] - 1.0, "mdd": max_drawdown(nav), "ann": ann,
        "avgParts": sum(pt[1:]) / max(1, len(pt) - 1) if len(pt) > 1 else pt[0],
        "changes": sum(1 for a, b in zip(pt, pt[1:]) if a != b),
        "days": len(cl), "nav": nav,
    }


def window_bounds(dates: list[str], s: str, e: str | None):
    idx = [i for i, d in enumerate(dates) if d >= s and (e is None or d <= e)]
    return (idx[0], idx[-1]) if len(idx) >= 2 else None


def const_metrics(dates, closes, i0, i1, c_parts: float) -> dict:
    cl = closes[i0:i1 + 1]
    nav = nav_from_parts(cl, [c_parts] * len(cl))
    return {"ret": nav[-1] - 1.0, "mdd": max_drawdown(nav)}


def pct(x):
    return "—" if x is None else f"{x * 100:+.2f}%"


def verdict(variant: str, dates, closes, held, v1_full, w_frames) -> dict:
    """按预先登记的四条标准判定。held 为持有份数序列（与 closes 对齐）。"""
    i0, i1 = 0, len(dates) - 1
    full = slice_metrics(dates, closes, held, i0, i1)
    avg = full["avgParts"]
    c_avg_full = const_metrics(dates, closes, i0, i1, avg)
    c3_full = const_metrics(dates, closes, i0, i1, 3.0)
    c1 = full["ret"] > c_avg_full["ret"] and full["mdd"] >= c_avg_full["mdd"] - 0.01
    c2 = full["ret"] > c3_full["ret"]
    ex = []
    for (_wl, s, e) in w_frames:
        b = window_bounds(dates, s, e)
        if not b:
            continue
        a0, a1 = b
        wm = slice_metrics(dates, closes, held, a0, a1)
        wc = const_metrics(dates, closes, a0, a1, wm["avgParts"])
        ex.append((s[:4] + "–" + (e or dates[-1])[:4], wm["ret"] - wc["ret"]))
    pos = sum(1 for _, x in ex if x > 0)
    worst = min((x for _, x in ex), default=0.0)
    c3 = pos >= 2 and worst >= -0.05
    c4 = (variant == "V1") or (full["ret"] >= v1_full["ret"] and full["mdd"] >= v1_full["mdd"] - 0.01)
    return {
        "full": full, "avgConst": c_avg_full, "const3": c3_full,
        "c1": c1, "c2": c2, "c3": c3, "c4": c4, "excess_windows": ex, "worst": worst,
        "c_avg_ret": c_avg_full["ret"], "c_avg_mdd": c_avg_full["mdd"],
    }


KLINE: dict[str, list[tuple[str, float]]] = {}
per_day: dict[str, dict] = {}


def main() -> int:
    global per_day
    ap = argparse.ArgumentParser()
    ap.add_argument("--end", default=None)
    ap.add_argument("--out", default=str(DEFAULT_OUT))
    args = ap.parse_args()
    end_s = args.end or date.today().isoformat()
    end = date.fromisoformat(end_s)

    print("[cmdty] 拉取价格与宏观数据…", file=sys.stderr)
    for key, _name, _cn, secid in COMMODITIES:
        kl_full = fetch_kline(secid)
        vol_full, below_full = prep_features(kl_full)  # 指标可用上市以来全历史
        i0 = next((i for i, (d, _c) in enumerate(kl_full) if d >= START.isoformat()), None)
        if i0 is None:
            raise RuntimeError(f"{key} 无 {START} 之后的数据")
        KLINE[key] = [(d, c) for d, c in kl_full[i0:] if d <= end_s]
        FEAT[key] = (vol_full[i0:i0 + len(KLINE[key])], below_full[i0:i0 + len(KLINE[key])])
        print(f"[cmdty] {key}: 全历史 {len(kl_full)} 根（{kl_full[0][0]} 起），回放 {len(KLINE[key])} 根 "
              f"{KLINE[key][0][0]} ~ {KLINE[key][-1][0]}", file=sys.stderr)
    raw, publish, fed_label, failed = fetch_macro()
    print(f"[cmdty] 宏观序列 {sorted(raw)}，缺失：{failed}；利率源：{fed_label}", file=sys.stderr)

    bt.STRICT_FROM = date(START.year, START.month - 1, 1) if START.month > 1 else date(START.year - 1, 12, 1)
    assets = bt.fetch_assets_long()
    strict_n, _ = bt.verify_strict(raw, publish, assets, START, end)
    print(f"[cmdty] 时点严格性自检通过（{strict_n} 项）", file=sys.stderr)

    days, per_day = replay_signals(raw, publish, START, end)
    print(f"[cmdty] 回放日 {len(days)} 个（{days[0]} ~ {days[-1]}）", file=sys.stderr)

    results: dict[str, dict[str, dict]] = {}
    arrays: dict[str, dict] = {}
    for key, _name, _cn, _secid in COMMODITIES:
        kl = KLINE[key]
        dates = [d for d, _ in kl]
        closes = [c for _, c in kl]
        arrays[key] = {"dates": dates, "closes": closes, "variants": {}}
        v1_full = None
        for vk, _vname in VARIANTS:
            d2, _c2, held, sig_parts = build_arrays(key, vk)
            assert d2 == dates
            arrays[key]["variants"][vk] = {"held": held, "sig_parts": sig_parts}
            if vk == "V1":
                v1_full = slice_metrics(dates, closes, held, 0, len(dates) - 1)
        results[key] = {}
        for vk, _vname in VARIANTS:
            held = arrays[key]["variants"][vk]["held"]
            results[key][vk] = verdict(vk, dates, closes, held, v1_full, WINDOWS)

    # ---------- 信号拆解统计 ----------
    sig_stats: dict[str, list[dict]] = {}
    for key, _name, _cn, _secid in COMMODITIES:
        kl = KLINE[key]
        dates = [d for d, _ in kl]
        closes = [c for _, c in kl]
        n = len(dates)
        sig_names = sorted({nm for ds in dates for nm, _ in per_day[ds][key]["sigs"]})
        rows = []
        for nm in sig_names:
            trig = [1 if any(x[0] == nm for x in per_day[dates[i]][key]["sigs"]) else 0
                    for i in range(n)]
            f20, f60, n20, n60, t20, t60 = [], [], [], [], [], []
            for i in range(n):
                j20, j60 = i + 20, min(i + FWD, n - 1)
                if j20 < n:
                    r20 = closes[j20] / closes[i] - 1.0
                    (f20 if trig[i] else n20).append(r20)
                if j60 > i:
                    r60 = closes[j60] / closes[i] - 1.0
                    (f60 if trig[i] else n60).append(r60)
            # 留一：去掉该信号后的全期收益/回撤
            parts_loo: list[int] = []
            for i, (ds, _c) in enumerate(kl):
                base = per_day[ds][key]
                score = base["score"] - sum(d for x, d in base["sigs"] if x == nm)
                parts_loo.append(m.COMMODITY_ENV_PARTS[m._env_of_score(score)])
            held_loo = [parts_loo[0]] + parts_loo[:-1]
            lm = slice_metrics(dates, closes, held_loo, 0, n - 1)
            rows.append({
                "name": SIGNAL_LABELS.get((key, nm), nm), "nm": nm,
                "trigDays": sum(trig), "days": n,
                "trig20": sum(f20) / len(f20) if f20 else None,
                "nontrig20": sum(n20) / len(n20) if n20 else None,
                "trig60": sum(f60) / len(f60) if f60 else None,
                "nontrig60": sum(n60) / len(n60) if n60 else None,
                "looRet": lm["ret"], "looMdd": lm["mdd"],
                "allRet": results[key]["V1"]["full"]["ret"],
                "allMdd": results[key]["V1"]["full"]["mdd"],
            })
        sig_stats[key] = rows

    # ---------- 生成文档 ----------
    names = {k: f"{name}（{cn}）" for k, name, cn, _ in COMMODITIES}
    lines: list[str] = []
    lines.append("# 大宗商品袖套（金/银/铜）严格回放：现行 V1 规则 vs 基准 vs 候选变体\n")
    lines.append(f"生成于 {datetime.now().strftime('%Y-%m-%d %H:%M')}；区间 {START.isoformat()} ~ {end_s}"
                 "（沪银自 2012-05-11 上市起）；时点严格、无未来数据；"
                 "策略日收益 = 前一日份数/30 × 品种当日涨跌（人民币期货主连收盘），不含利息、手续费、展期成本。\n")

    # ---------- 结论（由 results / sig_stats 直接生成，数字与下文表格同源） ----------
    g1, s1, c1r = results["gold"]["V1"], results["silver"]["V1"], results["copper"]["V1"]
    gm, sm, cm = results["gold"]["M1"], results["silver"]["M1"], results["copper"]["M1"]
    passed4 = [(k, vk) for k in ("gold", "silver", "copper")
               for vk in ("S1", "S3", "M1", "COMBO")
               if results[k][vk]["c1"] and results[k][vk]["c2"]
               and results[k][vk]["c3"] and results[k][vk]["c4"]]
    n_tests = 3 * (len(VARIANTS) - 1)
    nm_of = {"gold": "黄金", "silver": "白银", "copper": "铜"}
    sig_of = lambda k, nm: next(r for r in sig_stats[k] if r["nm"] == nm)  # noqa: E731

    def _pp(x: float) -> str:
        return f"{x * 100:+.2f}pp"

    def _win_ex(r: dict) -> str:
        return " / ".join(_pp(x) for _, x in r["excess_windows"])

    lines.append("## 结论（对照预登记标准）\n")
    lines.append("**1. 现行 V1 规则：三个品种均未过「可靠性门槛」。**")
    lines.append(f"- 黄金：全期 {pct(g1['full']['ret'])} vs 同均仓固定 {pct(g1['c_avg_ret'])}、恒定 3 份 {pct(g1['const3']['ret'])}，"
                 f"三段超额 {_win_ex(g1)}；最大回撤 {pct(g1['full']['mdd'])} 比同均仓固定 {pct(g1['c_avg_mdd'])} 深 "
                 f"{abs(g1['c_avg_mdd'] - g1['full']['mdd']) * 100:.1f}pp（>1pp）→ ②③ 过、① 未过。")
    lines.append(f"- 白银：全期 {pct(s1['full']['ret'])} vs 同均仓固定 {pct(s1['c_avg_ret'])}、恒定 3 份 {pct(s1['const3']['ret'])}，"
                 f"三段超额 {_win_ex(s1)}；最大回撤 {pct(s1['full']['mdd'])} 比同均仓固定 {pct(s1['c_avg_mdd'])} 深 "
                 f"{abs(s1['c_avg_mdd'] - s1['full']['mdd']) * 100:.1f}pp → ②③ 过、① 未过。")
    lines.append(f"- 铜：全期 {pct(c1r['full']['ret'])} vs 同均仓固定 {pct(c1r['c_avg_ret'])}、恒定 3 份 {pct(c1r['const3']['ret'])}，"
                 f"最大回撤 {pct(c1r['full']['mdd'])}（同均仓固定 {pct(c1r['c_avg_mdd'])}）→ ①② 均未过（规则无超额）。")
    cpmi, cm2, csahm = sig_of("copper", "copper_pmi"), sig_of("copper", "copper_m2"), sig_of("copper", "copper_sahm")
    lines.append("")
    lines.append("**2. 逐品种解读**：黄金/白银的宏观打分在 2010–2026 有正向择时信息（跑赢同均仓固定与恒定 3 份，三段子区间超额均为正），"
                 "但「顺风多拿、逆风少拿」没有换来更浅的回撤；铜的规则在样本内是负贡献——"
                 f"美国 PMI 信号触发后 60 日平均 {pct(cpmi['trig60'])}（未触发 {pct(cpmi['nontrig60'])}），"
                 f"去掉中国 M2 信号后全期 {pct(cm2['looRet'])}（V1 {pct(c1r['full']['ret'])}），"
                 f"去掉萨姆信号后 {pct(csahm['looRet'])}。")
    lines.append("")
    lines.append("**3. 候选变体**：逐品种四项全过者 = " + ("、".join(f"{nm_of[k]} {vk}" for k, vk in passed4) or "无") + "。"
                 + (f"黄金 M1 波动率校准映射四项全过（{pct(gm['full']['ret'])}、回撤 {pct(gm['full']['mdd'])}），"
                    if ("gold", "M1") in passed4 else "")
                 + f"但同一映射在白银（{pct(sm['full']['ret'])} vs V1 {pct(s1['full']['ret'])}）和铜（{pct(cm['full']['ret'])} vs {pct(c1r['full']['ret'])}）上更差；"
                 f"{n_tests} 个「变体×品种」检验中仅 {len(passed4)} 个过线，且需新增商品行情源，**不采纳**，生产规则维持 V1。")
    greal, sreal = sig_of("gold", "gold_real"), sig_of("silver", "gold_real")
    lines.append("")
    lines.append("**4. 关于「央行购金阶段实际利率框架失效」**：留一检验里实际利率代理信号在样本内为正贡献——"
                 f"去掉它后黄金全期 {pct(greal['looRet'])}（V1 {pct(g1['full']['ret'])}）、白银 {pct(sreal['looRet'])}（V1 {pct(s1['full']['ret'])}）。"
                 "但它是「联邦利率 − CPI」的政策利率代理、不是市场实际收益率（FRED DFII10 被拒 403，未能替代测试），"
                 "且样本内大级别央行购金周期只有一轮，无法证伪该担忧。")
    lines.append("")
    lines.append("**5. 落地**：生产规则不变（V1）；App 大宗卡片说明 / 提醒邮件 / `docs/macro-methodology.md` 2.6 将「建议份数」改为「环境参考份数」，"
                 "并注明「回测未过可靠性门槛，不是建议仓位」。\n")
    lines.append("## 回放设定（预先登记）\n")
    lines.append("| 方案 | 说明 |")
    lines.append("|---|---|")
    lines.append("| V1 现行规则 | 生产 `compute_commodities`：金/银=美联储 6 月 ±25bp ±2、实际利率代理（联邦利率−CPI）6 月 ±0.5pp ±2、萨姆 +1；银叠加美国 PMI 方向 ±1；铜=美国 PMI 方向 ±2/+1、中国 M2 3 月 ±0.3pp ±2、美联储 6 月 +1/−2、萨姆 −2 |")
    lines.append("| S1 去实际利率代理 | 仅金/银：去掉「实际利率（联邦利率−CPI）6 月变化 ±0.5pp 的 ±2 分」 |")
    lines.append(f"| S3 趋势过滤 | 前收 < 200 日均线时份数封顶 {S3_CAP} 份（只砍不加，三个品种） |")
    lines.append(f"| M1 波动率校准映射 | 中性/顺风/强顺风份数 × k，k = {M1_REF_VOL:.0%} / 60 日年化波动率，夹在 [{M1_K_MIN}, {M1_K_MAX}]，四舍五入、封顶 10、保底 1；逆风固定 1 份 |")
    lines.append("| M1+S1+S3 组合 | 三项同时 |")
    lines.append("| 基准 | 恒定 3 份（一直中性） / 恒定均仓（= 该方案自身全期平均份数，检验择时是否真有超额） / 恒定 10 份（上限） / 买入持有 30 份 |")
    lines.append("")
    lines.append("**验收标准（回放前登记）**：① 全期收益 > 同平均仓位固定份数且最大回撤不差于它（差 ≤ 1pp）；"
                 "② 全期收益 > 恒定 3 份；③ 三个子区间（2010–2014 / 2015–2019 / 2020–2026，白银从 2012-05 起）"
                 "对同平均仓位固定份数的超额 ≥ 2 段为正且无一段 < −5pp；④（变体）全期收益 ≥ V1 且回撤不差于 V1。"
                 "①–③ 是「规则是否可靠」门槛，④ 是「变体是否优于现行」门槛。\n")

    for key, name, cn, _ in COMMODITIES:
        dates = arrays[key]["dates"]
        closes = arrays[key]["closes"]
        lines.append(f"## {names[key]}：全期（{dates[0]} ~ {dates[-1]}，{len(dates)} 个交易日）\n")
        lines.append("| 方案 | 全期收益 | 年化 | 最大回撤 | 平均份数 | 调仓次数 | 同均仓固定收益 | 同均仓固定回撤 | 恒定3份收益 | 恒定10份收益 | 买入持有收益 | 买入持有回撤 |")
        lines.append("|---|---|---|---|---|---|---|---|---|---|---|---|")
        hold_closes = closes
        nav_h = nav_from_parts(hold_closes, [30.0] * len(hold_closes))
        nav_10 = nav_from_parts(hold_closes, [10.0] * len(hold_closes))
        nav_3 = nav_from_parts(hold_closes, [3.0] * len(hold_closes))
        for vk, vname in VARIANTS:
            r = results[key][vk]
            f = r["full"]
            lines.append(
                f"| {vname} | {pct(f['ret'])} | {pct(f['ann'])} | {pct(f['mdd'])} | {f['avgParts']:.1f} | {f['changes']} | "
                f"{pct(r['c_avg_ret'])} | {pct(r['c_avg_mdd'])} | {pct(r['const3']['ret'])} | "
                f"{nav_10[-1] - 1:+.2%} | {nav_h[-1] - 1:+.2%} | {pct(max_drawdown(nav_h))} |"
            )
        # 固定基准行（只列一次）
        lines.append(
            f"| 恒定 3 份 | {nav_3[-1] - 1:+.2%} | — | {pct(max_drawdown(nav_3))} | 3.0 | 0 | — | — | — | — | — | — |")
        lines.append(
            f"| 恒定 10 份 | {nav_10[-1] - 1:+.2%} | — | {pct(max_drawdown(nav_10))} | 10.0 | 0 | — | — | — | — | — | — |")
        lines.append(
            f"| 买入持有 30 份 | {nav_h[-1] - 1:+.2%} | — | {pct(max_drawdown(nav_h))} | 30.0 | 0 | — | — | — | — | — | — |")
        lines.append("")
        lines.append("验收：\n")
        lines.append("| 方案 | ① 跑赢同均仓+回撤 | ② 跑赢恒定3份 | ③ 三段稳健 | ④ 优于V1 | 结论 |")
        lines.append("|---|---|---|---|---|---|")
        for vk, vname in VARIANTS:
            r = results[key][vk]
            ok = r["c1"] and r["c2"] and r["c3"] and r["c4"]
            if vk == "V1":
                tag = "✅ 过 ①–③" if ok else "❌ 未过 ①–③"
                c4cell = "—（基准）"
            else:
                tag = "✅ 四项全过" if ok else "❌ 未全过"
                c4cell = "✅" if r["c4"] else "❌"
            lines.append(f"| {vname} | {'✅' if r['c1'] else '❌'} | {'✅' if r['c2'] else '❌'} | "
                         f"{'✅' if r['c3'] else '❌'} | {c4cell} | {tag} |")
        lines.append("")
        lines.append("> 「四项全过」只表示该品种逐项过线，袖套级是否采纳见文首结论。\n")
        # 窗口表（仅 V1）
        lines.append("### 分窗口（V1 现行规则 vs 同均仓固定 / 恒定 3 份 / 买入持有）\n")
        lines.append("| 窗口 | V1 收益 | V1 回撤 | V1 平均份数 | 同均仓固定收益 | 超额 | 恒定3份收益 | 买入持有收益 |")
        lines.append("|---|---|---|---|---|---|---|---|")
        for label, s, e in WINDOWS:
            b = window_bounds(dates, s, e or dates[-1])
            if not b:
                continue
            a0, a1 = b
            held = arrays[key]["variants"]["V1"]["held"]
            wm = slice_metrics(dates, closes, held, a0, a1)
            wc = const_metrics(dates, closes, a0, a1, wm["avgParts"])
            w3 = const_metrics(dates, closes, a0, a1, 3.0)
            wh_nav = nav_from_parts(closes[a0:a1 + 1], [30.0] * (a1 - a0 + 1))
            lines.append(
                f"| {label}（{dates[a0]}~{dates[a1]}） | {pct(wm['ret'])} | {pct(wm['mdd'])} | {wm['avgParts']:.1f} | "
                f"{pct(wc['ret'])} | {pct(wm['ret'] - wc['ret'])} | {pct(w3['ret'])} | {wh_nav[-1] - 1:+.2%} |"
            )
        lines.append("")
        # 逐年表
        lines.append("### 逐年（V1 收益 / V1 平均份数 / 恒定 3 份 / 买入持有）\n")
        lines.append("| 年份 | V1 | V1 平均份数 | 恒定 3 份 | 买入持有 |")
        lines.append("|---|---|---|---|---|")
        yrs = sorted({d[:4] for d in dates})
        held = arrays[key]["variants"]["V1"]["held"]
        for y in yrs:
            idx = [i for i, d in enumerate(dates) if d.startswith(y)]
            if len(idx) < 2:
                continue
            a0, a1 = idx[0], idx[-1]
            base = a0 - 1 if a0 > 0 else a0
            v1y = slice_metrics(dates, closes, held, base, a1)
            c3y = const_metrics(dates, closes, base, a1, 3.0)
            hy = nav_from_parts(closes[base:a1 + 1], [30.0] * (a1 - base + 1))
            lines.append(f"| {y} | {pct(v1y['ret'])} | {v1y['avgParts']:.1f} | {pct(c3y['ret'])} | {hy[-1] - 1:+.2%} |")
        lines.append("")

    # ---------- 信号拆解 ----------
    lines.append("## 信号拆解（全期，按品种）\n")
    lines.append("「触发后 20/60 日」= 该信号触发当日收盘起、之后 20/60 个交易日该品种涨跌均值；「未触发」为其余交易日。"
                 "「留一」= 仅去掉该信号（其余规则不变）后的全期收益/回撤（对比 V1 全期）。\n")
    for key, name, cn, _ in COMMODITIES:
        v1 = results[key]["V1"]["full"]
        lines.append(f"**{names[key]}**（V1 全期 {pct(v1['ret'])}，回撤 {pct(v1['mdd'])}）\n")
        lines.append("| 信号 | 触发天数（占比） | 触发后20日 | 未触发20日 | 触发后60日 | 未触发60日 | 留一收益 | 留一回撤 |")
        lines.append("|---|---|---|---|---|---|---|---|")
        for r in sig_stats[key]:
            lines.append(
                f"| {r['name']} | {r['trigDays']}（{r['trigDays'] / r['days'] * 100:.0f}%） | {pct(r['trig20'])} | {pct(r['nontrig20'])} | "
                f"{pct(r['trig60'])} | {pct(r['nontrig60'])} | {pct(r['looRet'])} | {pct(r['looMdd'])} |"
            )
        lines.append("")

    # ---------- 当前状态 ----------
    last_day = days[-1]
    lines.append(f"## 回放末日（{last_day}）生产输出（V1，直接调用 compute_commodities）\n")
    lines.append("| 品种 | 环境 | 分数 | 份数 | 触发信号 |")
    lines.append("|---|---|---|---|---|")
    for key, name, cn, _ in COMMODITIES:
        b = per_day[last_day][key]
        sigtxt = "；".join(f"{SIGNAL_LABELS.get((key, nm), nm)} {d:+d}" for nm, d in b["sigs"]) or "—"
        lines.append(f"| {name} | {b['env']} | {b['score']:+d} | {b['parts']} | {sigtxt} |")
    lines.append("")

    lines.append("## 口径与数据缺口\n")
    lines.append("- 价格：东财期货**主连**日线收盘（未复权），换月日会带入跳空，与真实可交易收益有偏差；未计手续费、保证金与展期成本。")
    lines.append("- 宏观：与 `backend/backtest_sim.py` 完全一致（US 用东财 PUBLISH_DATE、cn_m2 保守门控次月 20 日、其余同 backtest_sim 口径）；月度数值为当前最终修订值。")
    lines.append(f"- 联邦基金利率源（本次实际使用）：{fed_label or '缺失'}。FRED DFEDTARU 日频可用时按生效日当日 07:43 可见；不可达时退回东财 FOMC 决议行（PUBLISH_DATE 门控，比实际公布晚约 1 天，偏保守）。")
    lines.append("- 10 年期 TIPS 实际收益率（FRED DFII10）抓取被拒（HTTP 403），「用市场实际收益率替代政策利率−CPI 代理」这一变体未能回测。")
    lines.append("- 回放脚本 `backend/commodity_backtest.py` 若被采纳/引用，规则改动须同步 App `MacroCommodity.kt` 与后端 `macro_alert.compute_commodities`。")
    lines.append("")

    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"[cmdty] 写入 {out}")

    for key, name, cn, _ in COMMODITIES:
        print(f"[cmdty] == {name} ==")
        for vk, vname in VARIANTS:
            r = results[key][vk]
            f = r["full"]
            print(f"[cmdty] {vname:24s} 收益 {pct(f['ret']):>8s} 回撤 {pct(f['mdd']):>8s} 均份 {f['avgParts']:4.1f} "
                  f"同均仓 {pct(r['c_avg_ret']):>8s} 恒3 {pct(r['const3']['ret']):>8s} | "
                  f"①{'✅' if r['c1'] else '❌'} ②{'✅' if r['c2'] else '❌'} ③{'✅' if r['c3'] else '❌'} ④{'✅' if r['c4'] else '❌'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
