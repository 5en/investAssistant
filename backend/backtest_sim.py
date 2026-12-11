#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
历史回测模拟器（时点严格版）：用与生产完全相同的判定/状态机/邮件逻辑，逐日重演指定区间，
把"当时会发送的邮件"依次写入一个 Markdown 文档。

时点严格口径：
1. 每个自然日按生产主定时 07:43 重演，只使用该时刻已公布的数据；
2. 月度数据按发布日回放（发布日当天 07:43 不可见，次日起可见）：
   - 美国 CPI / 失业率 / ISM：直接使用数据源自带的 PUBLISH_DATE；
   - 中国 PMI：数据月最后一天 09:00 发布；
   - 中国 CPI / M2：按下方逐月发布日历；
   - 中国 LPR：公布日次日（09:15 公布）；
3. 美国联邦基金利率：优先 FRED DFEDTARU 日频（目标区间上限，按生效日当日可见）；
   FRED 不可达时退回东财 FOMC 决议行（PUBLISH_DATE 门控，晚一天可见，2020-03-03
   紧急降息并入 03-16 行，保守偏晚）；
4. 10Y 国债：东财 RPTA_WEB_TREASURYYIELD 翻页合并（回测专用，生产只取第 1 页），
   取前一日数据；
5. 资产日线：沪深 300 取腾讯 2000 根（备源东财 beg=2018），标普 500 取东财 beg=2018，
   只使用上一交易日收盘；
6. 模拟期间无网络抓取失败，不产生"数据源异常"邮件。

已知限制（生成文档中会再次声明）：
- 月度数值为数据源当前返回的最终修订值，不是发布当日快照；
- 国家统计局城镇调查失业率接口不可用，中国"就业改善/恶化"两条信号缺失；
- 美国发布日来自东财 PUBLISH_DATE；中国 CPI/M2 发布日为历史公告人工整理。

用法：
  python backend/backtest_sim.py --start 2019-10-01 --end 2020-12-31 \
      --out docs/simulated-emails-2019-10_2020-12.md
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter
from datetime import date, datetime, timedelta
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(BASE_DIR))
import macro_alert as m  # noqa: E402

DAY_MS = m.DAY_MS

# 早于该月的数据点在模拟起点前均已公布，直接可见
STRICT_FROM = date(2019, 9, 1)

# 中国 CPI / M2 发布日历：数据月 -> 公布日（公布日当天 07:43 不可见，次日 07:43 可见）
CN_RELEASES: dict[str, dict[tuple[int, int], date]] = {
    "cn_cpi": {
        (2019, 9): date(2019, 10, 15),
        (2019, 10): date(2019, 11, 9),
        (2019, 11): date(2019, 12, 10),
        (2019, 12): date(2020, 1, 9),
        (2020, 1): date(2020, 2, 10),
        (2020, 2): date(2020, 3, 10),
        (2020, 3): date(2020, 4, 10),
        (2020, 4): date(2020, 5, 12),
        (2020, 5): date(2020, 6, 10),
        (2020, 6): date(2020, 7, 9),
        (2020, 7): date(2020, 8, 10),
        (2020, 8): date(2020, 9, 9),
        (2020, 9): date(2020, 10, 15),
        (2020, 10): date(2020, 11, 10),
        (2020, 11): date(2020, 12, 9),
    },
    "cn_m2": {
        (2019, 9): date(2019, 10, 15),
        (2019, 10): date(2019, 11, 11),
        (2019, 11): date(2019, 12, 10),
        (2019, 12): date(2020, 1, 16),
        (2020, 1): date(2020, 2, 20),
        (2020, 2): date(2020, 3, 11),
        (2020, 3): date(2020, 4, 10),
        (2020, 4): date(2020, 5, 11),
        (2020, 5): date(2020, 6, 10),
        (2020, 6): date(2020, 7, 10),
        (2020, 7): date(2020, 8, 11),
        (2020, 8): date(2020, 9, 11),
        (2020, 9): date(2020, 10, 14),
        (2020, 10): date(2020, 11, 11),
        (2020, 11): date(2020, 12, 9),
    },
}

# 每日更新、按"前一日"可见的序列
DAILY_KEYS = {"cn_lpr", "cn_bond_10y"}

US_INDICATORS = (
    ("us_pmi", "美国 ISM PMI", "EMG00002790"),
    ("us_unemployment", "美国 失业率", "EMG00001039"),
    ("us_cpi", "美国 CPI", "EMG00000733"),
    ("us_fed_rate", "美国 联邦基金利率", "EMG00342250"),
)


def start_of_day_ms(d: date) -> int:
    return int(datetime(d.year, d.month, d.day, 0, 0, tzinfo=m.TZ).timestamp() * 1000)


def data_month_of(ts: int) -> date:
    return datetime.fromtimestamp(ts / 1000, m.TZ).date().replace(day=1)


def last_day_of_month(d: date) -> date:
    return (d.replace(day=28) + timedelta(days=4)).replace(day=1) - timedelta(days=1)


def next_month(d: date) -> date:
    return (d.replace(day=28) + timedelta(days=4)).replace(day=1)


def us_first_business_day(year: int, month: int) -> date:
    """美国当月第一个工作日（ISM 发布日；只处理窗口内会遇到的元旦假日）。"""
    d = date(year, month, 1)
    while (d.weekday() >= 5
           or (d.month == 1 and d.day == 1)
           or (d.month == 7 and d.day == 4)
           or (d.month == 12 and d.day == 25)):
        d += timedelta(days=1)
    return d


def scheduled_release(key: str, dm: date) -> date | None:
    """无 PUBLISH_DATE 的月度序列：返回发布日；None 表示起点前、恒可见。"""
    if dm < STRICT_FROM:
        return None
    if key == "cn_pmi_mfg":
        return last_day_of_month(dm)
    if key == "us_pmi":
        nxt = next_month(dm)
        return us_first_business_day(nxt.year, nxt.month)
    cal = CN_RELEASES.get(key)
    if cal:
        rel = cal.get((dm.year, dm.month))
        if rel:
            return rel
    # 保守兜底：未知月份宁可晚 60 天，绝不提前
    return last_day_of_month(dm) + timedelta(days=60)


# ============================================================
# 数据抓取（回测专用）
# ============================================================

def fetch_cn_bond_long() -> tuple[list[tuple[int, float]] | None, int, str]:
    """翻页合并 10Y 国债收益率（生产只取第 1 页，仅回溯到 2025-01）。"""
    rows: list[dict] = []
    pages = 0
    oldest = ""
    for page in range(1, 8):
        url = (f"{m.DATACENTER}?reportName=RPTA_WEB_TREASURYYIELD&columns=ALL"
               f"&pageNumber={page}&pageSize=500"
               f"&sortColumns=SOLAR_DATE&sortTypes=-1")
        batch = m.parse_rows(m.http_get(url))
        if not batch:
            break
        pages += 1
        rows.extend(batch)
        oldest = str(batch[-1].get("SOLAR_DATE") or "")[:10]
        if oldest and oldest < "2018-06-01":
            break
    dedup: dict[int, float] = {}
    for ts, val in m.points_from_rows(rows, "SOLAR_DATE", "EMM00166466"):
        dedup[ts] = val
    return (sorted(dedup.items()) or None), pages, oldest


def fetch_em_kline_since(secid: str, beg: str = "20180101") -> list[dict] | None:
    """回测专用东财日线：生产 fetch_em_kline 固定 beg=2023 且 lmt=800。"""
    url = (f"{m.EM_KLINE}?secid={secid}&fields1=f1,f2&fields2=f51,f53,f56"
           f"&klt=101&fqt=1&beg={beg}&end=20500101&lmt=3000")
    body = m.http_get(url)
    if not body:
        return None
    try:
        klines = ((json.loads(body).get("data") or {}).get("klines")) or []
        trades: list[dict] = []
        for line in klines:
            parts = str(line).split(",")
            if len(parts) < 3:
                continue
            ts = m.parse_day(parts[0])
            close = m.to_float(parts[1])
            if ts is None or close is None:
                continue
            trades.append({"time": ts, "close": close,
                           "volume": m.to_float(parts[2]) or 0.0})
        return trades if len(trades) >= 150 else None
    except Exception:
        return None


def fetch_assets_long() -> dict:
    """回测专用：拉更长的 K 线（起点前需 ≥121 根历史供鱼身三要素计算）。"""
    assets: dict = {}
    trades = (m.fetch_tencent_kline(
        f"{m.TENCENT_KLINE}?param=sh000300,day,,,2000,qfq", "sh000300")
        or fetch_em_kline_since("1.000300"))
    if trades:
        assets["cn"] = {"name": "沪深300", "points": trades}
    trades = (m.fetch_tencent_kline(
        f"{m.TENCENT_US_KLINE}?param=usINX,day,,,2000,qfq", "usINX")
        or fetch_em_kline_since("100.SPX"))
    if trades:
        assets["us"] = {"name": "标普500", "points": trades}
    return assets


def fetch_us_series_backtest() -> tuple[dict, dict, list[str]]:
    """美国指标：同时保留 PUBLISH_DATE（发布日），供可见性门控。"""
    series: dict[str, list] = {}
    publish: dict[str, dict[int, int]] = {}
    failed: list[str] = []
    for key, label, indicator_id in US_INDICATORS:
        rows = m.parse_rows(m.http_get(m.datacenter_url(
            "RPT_ECONOMICVALUE_USANEW", page_size=500,
            filter_expr=f'(INDICATOR_ID="{indicator_id}")',
        )))
        pts = m.points_from_rows(rows, "REPORT_DATE", "VALUE")
        if pts:
            series[key] = pts
        else:
            failed.append(label)
        pub: dict[int, int] = {}
        for row in rows or []:
            ts = m.parse_dt(row.get("REPORT_DATE"))
            pub_ts = m.parse_day(row.get("PUBLISH_DATE"))
            if ts is not None and pub_ts is not None:
                pub[ts] = pub_ts
        if pub:
            publish[key] = pub
    return series, publish, failed


def fetch_fred_daily(series_id: str) -> list[tuple[int, float]] | None:
    body = m.http_get(f"https://fred.stlouisfed.org/graph/fredgraph.csv?id={series_id}",
                      timeout=25, retries=0)
    if not body:
        return None
    pts: list[tuple[int, float]] = []
    for line in body.replace("\r", "").splitlines()[1:]:
        parts = line.split(",")
        if len(parts) < 2 or parts[1].strip() in ("", "."):
            continue
        ts = m.parse_day(parts[0].strip())
        val = m.to_float(parts[1].strip())
        if ts is not None and val is not None:
            pts.append((ts, val))
    return pts or None


def fetch_fed_backtest(em_series: dict, em_publish: dict) -> tuple[list | None, dict, str]:
    """优先 FRED 日频；不可达时退回东财 FOMC 决议行（PUBLISH_DATE 门控）。"""
    pts = fetch_fred_daily("DFEDTARU")
    if pts:
        return pts, {}, "FRED DFEDTARU 日频（目标区间上限），按生效日当日 07:43 可见"
    pts = em_series.get("us_fed_rate")
    pub = em_publish.get("us_fed_rate")
    if pts and pub:
        return pts, {"us_fed_rate": pub}, (
            "东财 FOMC 决议行（PUBLISH_DATE 门控，生效日次日 07:43 可见；"
            "2020-03-03 紧急降息并入 03-16 行，保守偏晚）")
    return None, {}, ""


# ============================================================
# 可见性
# ============================================================

def visible_series(raw: dict, asof: date, publish: dict) -> dict:
    """只返回 as of 当日 07:43 发送时刻已经公布的数据点。"""
    cut_ms = start_of_day_ms(asof)
    out: dict = {}
    for key, pts in raw.items():
        pub_map = publish.get(key) or {}
        is_fred = key == "us_fed_rate" and not pub_map
        kept: list[tuple[int, float]] = []
        for ts, val in pts:
            if is_fred:
                # DFEDTARU 为生效日：FOMC 公布均早于当日 07:43
                ok = datetime.fromtimestamp(ts / 1000, m.TZ).date() <= asof
            elif pub_map and pub_map.get(ts) is not None:
                # 发布日当天 07:43 不可见，次日起可见
                ok = pub_map[ts] < cut_ms
            elif key in DAILY_KEYS:
                ok = ts < cut_ms
            else:
                rel = scheduled_release(key, data_month_of(ts))
                ok = rel is None or rel < asof
            if ok:
                kept.append((ts, val))
        if kept:
            out[key] = kept
    return out


def visible_assets(assets: dict, asof: date) -> dict:
    """资产日线严格取"上一交易日收盘"：07:43 开盘前看不到当日收盘。"""
    cut_ms = start_of_day_ms(asof)
    out: dict = {}
    for key, asset in assets.items():
        pts = [p for p in asset["points"] if p["time"] < cut_ms]
        if pts:
            out[key] = {"name": asset["name"], "points": pts}
    return out


# ============================================================
# 严格性自检：任何一项失败都不允许生成文档
# ============================================================

def verify_strict(raw: dict, publish: dict, assets: dict) -> int:
    def latest_month(key: str, day: date) -> date | None:
        pts = visible_series(raw, day, publish).get(key) or []
        return data_month_of(pts[-1][0]) if pts else None

    cases = [
        ("2020-04 美国失业率 05-08 07:43 不可见",
         latest_month("us_unemployment", date(2020, 5, 8)) == date(2020, 3, 1)),
        ("2020-04 美国失业率 05-09 07:43 可见",
         latest_month("us_unemployment", date(2020, 5, 9)) == date(2020, 4, 1)),
        ("2020-01 美国 CPI 02-13 07:43 不可见",
         latest_month("us_cpi", date(2020, 2, 13)) == date(2019, 12, 1)),
        ("2020-01 美国 CPI 02-14 07:43 可见",
         latest_month("us_cpi", date(2020, 2, 14)) == date(2020, 1, 1)),
        ("2020-01 美国 ISM 02-03 07:43 不可见",
         latest_month("us_pmi", date(2020, 2, 3)) == date(2019, 12, 1)),
        ("2020-01 美国 ISM 02-04 07:43 可见",
         latest_month("us_pmi", date(2020, 2, 4)) == date(2020, 1, 1)),
        ("2020-01 中国 PMI 01-31 07:43 不可见",
         latest_month("cn_pmi_mfg", date(2020, 1, 31)) == date(2019, 12, 1)),
        ("2020-01 中国 PMI 02-01 07:43 可见",
         latest_month("cn_pmi_mfg", date(2020, 2, 1)) == date(2020, 1, 1)),
        ("2020-01 中国 M2 02-20 07:43 不可见",
         latest_month("cn_m2", date(2020, 2, 20)) == date(2019, 12, 1)),
        ("2020-01 中国 M2 02-21 07:43 可见",
         latest_month("cn_m2", date(2020, 2, 21)) == date(2020, 1, 1)),
    ]

    fed_before = visible_series(raw, date(2019, 10, 30), publish).get("us_fed_rate") or []
    fed_after = visible_series(raw, date(2019, 11, 1), publish).get("us_fed_rate") or []
    cases.append(("2019-10 降息 10-30 07:43 不可见",
                  bool(fed_before) and abs(fed_before[-1][1] - 2.00) < 1e-6))
    cases.append(("2019-10 降息 11-01 07:43 已可见",
                  bool(fed_after) and abs(fed_after[-1][1] - 1.75) < 1e-6))

    bond = visible_series(raw, date(2019, 10, 1), publish).get("cn_bond_10y") or []
    cases.append(("10Y 国债 10-01 只到 09-30",
                  bool(bond) and datetime.fromtimestamp(bond[-1][0] / 1000, m.TZ).date()
                  == date(2019, 9, 30)))
    cn_asset = (visible_assets(assets, date(2019, 10, 1)).get("cn") or {}).get("points") or []
    cases.append(("沪深300 10-01 只到 09-30 收盘",
                  bool(cn_asset) and datetime.fromtimestamp(cn_asset[-1]["time"] / 1000, m.TZ)
                  .date() == date(2019, 9, 30)))

    failed = [name for name, ok in cases if not ok]
    if failed:
        raise RuntimeError("严格性自检失败：" + "；".join(failed))
    print(f"[sim] 时点严格性自检通过（{len(cases)} 项）", file=sys.stderr)
    return len(cases)


# ============================================================
# 主流程
# ============================================================

def simulate(start: date, end: date) -> tuple[list[dict], dict]:
    """逐日重演；返回按时间排序的邮件列表与数据来源元信息。"""
    print("[sim] 拉取历史数据…", file=sys.stderr)
    cn_series, cn_failed = m.fetch_cn_series()
    bond_pts, bond_pages, bond_oldest = fetch_cn_bond_long()
    if bond_pts:
        cn_series["cn_bond_10y"] = bond_pts
    us_series, us_publish, us_failed = fetch_us_series_backtest()
    fed_pts, fed_publish, fed_label = fetch_fed_backtest(us_series, us_publish)
    if fed_pts:
        us_series["us_fed_rate"] = fed_pts
        us_publish.pop("us_fed_rate", None)
        us_publish.update(fed_publish)
    else:
        us_failed.append("美国 联邦基金利率")
    raw_series = {**cn_series, **us_series}
    assets = fetch_assets_long()
    print(f"[sim] CN 序列 {list(cn_series)}，US 序列 {list(us_series)}，"
          f"资产 {list(assets)}；缺失：{cn_failed + us_failed}", file=sys.stderr)
    print(f"[sim] 利率源：{fed_label}；国债 {bond_pages} 页（回溯至 {bond_oldest}）",
          file=sys.stderr)

    selftest_cases = verify_strict(raw_series, us_publish, assets)
    meta = {
        "fed_source": fed_label,
        "bond_pages": bond_pages,
        "bond_oldest": bond_oldest,
        "selftest_cases": selftest_cases,
        "assets": {
            key: {
                "name": a["name"],
                "n": len(a["points"]),
                "first": datetime.fromtimestamp(a["points"][0]["time"] / 1000, m.TZ)
                .date().isoformat(),
            }
            for key, a in assets.items()
        },
    }

    state: dict = {"version": 1, "regions": {}}
    regions_state = state["regions"]
    history: list = []
    emails: list[dict] = []

    day = start
    total = (end - start).days + 1
    done = 0
    while day <= end:
        series = visible_series(raw_series, day, us_publish)
        today_assets = visible_assets(assets, day)
        alerts: list[dict] = []
        results: dict[str, dict] = {}
        for key, label in m.REGIONS:
            r = regions_state.setdefault(key, {})
            result = m.compute_region(key, series, today_assets, r.get("confirmed"))
            if result is None:
                continue
            results[key] = result
        m.apply_cross_positions(results)
        for key, label in m.REGIONS:
            result = results.get(key)
            if result is None:
                continue
            r = regions_state.setdefault(key, {})
            m.process_region(key, label, result, r, day, alerts, history)
        m.update_source_health(state, [], day, alerts)
        m.periodic_report(state, results, history, day, alerts)

        if alerts:
            subject, body = m.build_email(alerts, results, [])
            body = re.sub(r"^生成时间：.*$",
                          f"生成时间：{day.isoformat()} 07:43（北京时间）",
                          body, count=1, flags=re.M)
            emails.append({"date": day, "subject": subject, "body": body,
                           "kinds": [a["kind"] for a in alerts],
                           "shorts": [a["short"] for a in alerts]})

        done += 1
        if done % 60 == 0:
            print(f"[sim] 进度 {done}/{total}（{day}），已收集 {len(emails)} 封",
                  file=sys.stderr)
        day += timedelta(days=1)
    return emails, meta


def render(start: date, end: date, emails: list[dict], out_path: Path, meta: dict) -> None:
    kind_counts = Counter(k for e in emails for k in e["kinds"])
    report_mail = sum(1 for e in emails if "定期报告" in e["kinds"])
    cn_asset = meta["assets"].get("cn") or {}
    us_asset = meta["assets"].get("us") or {}

    lines: list[str] = []
    lines.append(f"# investAssistant 宏观周期邮件 · 历史回测模拟（{start} ~ {end}）")
    lines.append("")
    lines.append(f"生成于 {datetime.now(m.TZ).strftime('%Y-%m-%d %H:%M')}（北京时间），"
                 f"共模拟 **{len(emails)} 封**邮件（含定期报告 {report_mail} 封；"
                 f"同日多类型事件合并发送）。")
    lines.append("")
    lines.append("## 模拟口径说明")
    lines.append("")
    lines.append("- 判定、状态机（3 天确认 / 4 周复述窗口 / 鱼身三要素 / 走弱预警 / 强信号 / 仓位与中美联动）、"
                 "邮件排版均直接调用生产代码 `backend/macro_alert.py`，未做任何手工调整；")
    lines.append("- 假设系统从起点日全新启动（第一封为\"监控启动\"基线邮件）；")
    lines.append("- 月度数据按\"发布日\"回放，发布日当天 07:43 不可见，次日起可见："
                 "美国 CPI / 失业率 / ISM 直接使用数据源自带的 PUBLISH_DATE；"
                 "中国 PMI 为数据月最后一天 09:00 发布；中国 CPI / M2 按下文逐月发布日历；"
                 "中国 LPR 为公布日次日（09:15 公布）；")
    lines.append(f"- 美国联邦基金利率：{meta['fed_source']}；")
    lines.append(f"- 中国 10Y 国债：东财 RPTA_WEB_TREASURYYIELD 回测专用翻页合并"
                 f"（第 1~{meta['bond_pages']} 页，回溯至 {meta['bond_oldest']}；生产仅取第 1 页），"
                 f"取前一日数据；")
    lines.append(f"- 资产日线：沪深 300 {cn_asset.get('n', 0)} 根（首根 {cn_asset.get('first')}，"
                 f"腾讯→东财备源）/ 标普 500 {us_asset.get('n', 0)} 根"
                 f"（首根 {us_asset.get('first')}，东财 beg=2018），只使用上一交易日收盘；")
    lines.append("- 每个自然日按生产主定时 07:43 重演，周末沿用同一份数据推进确认计数；")
    lines.append(f"- 生成前执行 {meta['selftest_cases']} 项\"绝不提前可见\"自检"
                 f"（含 2020-04 失业率 05-09 才可见、2020-01 CPI 02-14 才可见、"
                 f"2019-10 降息 11-01 才可见等），全部通过；")
    cadence = "每两周（隔周周一）" if m.REPORT_CADENCE == "biweekly" else "每月（第一个周一）"
    lines.append(f"- 固定状态报告节奏：{cadence}，报告周内首个成功日发送（生产常量 REPORT_CADENCE）；")
    lines.append("- 邮件\"生成时间\"统一改写为模拟日 07:43（生产主触发时刻）；")
    limits: list[str] = []
    limits.append("月度指标为数据源当前返回的最终修订值，未还原发布当日快照"
                  "（例：2020-04 美国失业率当时首值 14.7%，现为 14.8%；"
                  "2020-05 首值 13.3%，现为 13.2%）")
    limits.append("国家统计局城镇调查失业率接口本次不可用，中国\"就业改善/恶化\"两条信号全程缺失")
    if "FRED" not in meta["fed_source"]:
        limits.append("FRED 本次不可达，美国利率退回东财 FOMC 决议行并晚一天可见；"
                      "2020-03-03 紧急降息（1.25%）并入 03-16 行，3 月上旬利率仍显示 1.75%（保守偏晚）")
    limits.append("美国发布日以东财 PUBLISH_DATE 为准（与历史公告核对一致）；"
                  "中国 CPI / M2 发布日为历史公告人工整理，未做在线二次核验")
    lines.append("- 已知数据限制：" + "；".join(limits) + "。")
    lines.append("")
    lines.append("### 中国 CPI / M2 发布日历（数据月 → 发布日）")
    lines.append("")
    lines.append("| 数据月 | CPI | M2 |")
    lines.append("|---|---|---|")
    for ym in sorted(CN_RELEASES["cn_cpi"]):
        cpi = CN_RELEASES["cn_cpi"].get(ym)
        m2 = CN_RELEASES["cn_m2"].get(ym)
        lines.append(f"| {ym[0]}-{ym[1]:02d} | {cpi or '—'} | {m2 or '—'} |")
    lines.append("")
    lines.append("**类型统计**：" + "；".join(f"{k} {v} 封" for k, v in kind_counts.most_common()))
    lines.append("")
    lines.append("## 邮件总览")
    lines.append("")
    lines.append("| # | 日期 | 类型 | 主题 |")
    lines.append("|---|---|---|---|")
    for i, e in enumerate(emails, 1):
        kinds = "、".join(dict.fromkeys(e["kinds"]))
        lines.append(f"| {i} | {e['date']} | {kinds} | {e['subject']} |")
    lines.append("")
    lines.append("## 邮件正文")
    lines.append("")

    for i, e in enumerate(emails, 1):
        is_report = e["kinds"] == ["定期报告"]
        kinds = "、".join(dict.fromkeys(e["kinds"]))
        block = [f"主题：{e['subject']}", "", e["body"]]
        if is_report:
            lines.append("<details>")
            lines.append(f"<summary>邮件 #{i} · {e['date']} · {e['subject']}</summary>")
            lines.append("")
            lines.append("```text")
            lines.extend(block)
            lines.append("```")
            lines.append("")
            lines.append("</details>")
            lines.append("")
        else:
            lines.append(f"### 邮件 #{i} · {e['date']} · {kinds}")
            lines.append("")
            lines.append("```text")
            lines.extend(block)
            lines.append("```")
            lines.append("")

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text("\n".join(lines), encoding="utf-8")
    print(f"[sim] 已写入 {out_path}：{len(emails)} 封邮件，"
          f"{len(lines)} 行，分类 {dict(kind_counts)}", file=sys.stderr)


def main() -> int:
    parser = argparse.ArgumentParser(description="宏观周期邮件历史回测模拟器（时点严格版）")
    parser.add_argument("--start", default="2024-06-01", help="起始日期 YYYY-MM-DD")
    parser.add_argument("--end", default="2025-06-30", help="结束日期 YYYY-MM-DD")
    parser.add_argument("--out", default="docs/simulated-emails-2024-06_2025-06.md",
                        help="输出 Markdown 路径（相对仓库根目录）")
    args = parser.parse_args()

    start = date.fromisoformat(args.start)
    end = date.fromisoformat(args.end)
    out_path = Path(args.out)
    if not out_path.is_absolute():
        out_path = BASE_DIR.parent / out_path

    emails, meta = simulate(start, end)
    if not emails:
        print("[sim] 区间内没有任何邮件，请检查日期与数据", file=sys.stderr)
        return 1
    render(start, end, emails, out_path, meta)

    print("\n===== 事件邮件清单 =====")
    for i, e in enumerate(emails, 1):
        if e["kinds"] != ["定期报告"]:
            print(f"{e['date']}  {e['subject']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
