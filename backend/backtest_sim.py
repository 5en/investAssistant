#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
历史回测模拟器：用与生产完全相同的判定/状态机/邮件逻辑，逐日重演指定区间，
把"当时会发送的邮件"依次写入一个 Markdown 文档。

与生产的差异（详见生成文档的说明部分）：
1. 月度数据按近似发布滞后可见（LAG_DAYS）；
2. 每个模拟日只使用 07:43 前已公布的数据：资产日线取上一交易日收盘、
   LPR / 10Y 国债取前一日，严格无未来数据；
3. 邮件里的"生成时间"替换为模拟日 07:43（生产实际发送时刻）；
4. 模拟期间没有网络抓取失败，因此不会出现"数据源异常"邮件。

用法：
  python backend/backtest_sim.py --start 2024-06-01 --end 2025-06-30 \
      --out docs/simulated-emails-2024-06_2025-06.md
"""

from __future__ import annotations

import argparse
import re
import sys
from collections import Counter
from datetime import date, datetime, timedelta
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(BASE_DIR))
import macro_alert as m  # noqa: E402

# 数据发布滞后（天）：数据点时间戳 -> 市场可见时间。月度数据按惯例近似。
LAG_DAYS = {
    "cn_pmi_mfg": 29,   # 统计局制造业 PMI：当月最后一天公布（ts 为月初）
    "cn_cpi": 40,       # 次月 10 日左右
    "cn_m2": 42,        # 次月 12 日左右
    "cn_lpr": 0,        # 数据点即公布日（每月 20 日）
    "cn_bond_10y": 0,   # 日频
    "us_pmi": 31,       # ISM：次月第 1 个工作日
    "us_cpi": 40,       # 次月 10~13 日
    "us_unemployment": 35,  # 次月第 1 个周五
    "us_fed_rate": 20,  # FOMC 月中决议，月度行近似
}

DAY_MS = m.DAY_MS


def fetch_assets_long() -> dict:
    """回测专用：拉更长的 K 线（起点前需 ≥121 根历史供鱼身三要素计算）。"""
    assets: dict = {}
    trades = (m.fetch_tencent_kline(
        "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param=sh000300,day,,,1000,qfq", "sh000300")
        or m.fetch_em_kline("1.000300"))
    if trades:
        assets["cn"] = {"name": "沪深300", "points": trades}
    trades = (m.fetch_tencent_kline(
        "https://web.ifzq.gtimg.cn/appstock/app/usfqkline/get?param=usINX,day,,,1000,qfq", "usINX")
        or m.fetch_em_kline("100.SPX"))
    if trades:
        assets["us"] = {"name": "标普500", "points": trades}
    return assets


def start_of_day_ms(d: date) -> int:
    return int(datetime(d.year, d.month, d.day, 0, 0, tzinfo=m.TZ).timestamp() * 1000)


def visible_series(raw: dict, asof: date) -> dict:
    """按发布滞后严格截断：只返回 as of 当日 07:43 发送时刻已经"公布"的数据点。
    数据点时间戳 + 滞后 < 当日 0 点（相当于 07:43 前已可见）。"""
    cut_ms = start_of_day_ms(asof)
    out: dict = {}
    for key, pts in raw.items():
        lag_ms = LAG_DAYS.get(key, 0) * DAY_MS
        cut = [p for p in pts if p[0] + lag_ms < cut_ms]
        if cut:
            out[key] = cut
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


def simulate(start: date, end: date) -> list[dict]:
    """逐日重演；返回按时间排序的邮件列表。"""
    print("[sim] 拉取历史数据…", file=sys.stderr)
    cn_series, cn_failed = m.fetch_cn_series()
    us_series, us_failed = m.fetch_us_series()
    raw_series = {**cn_series, **us_series}
    assets = fetch_assets_long()
    print(f"[sim] CN 序列 {list(cn_series)}，US 序列 {list(us_series)}，"
          f"资产 {list(assets)}；缺失：{cn_failed + us_failed}", file=sys.stderr)

    state: dict = {"version": 1, "regions": {}}
    regions_state = state["regions"]
    history: list = []
    emails: list[dict] = []

    day = start
    total = (end - start).days + 1
    done = 0
    while day <= end:
        series = visible_series(raw_series, day)
        today_assets = visible_assets(assets, day)
        alerts: list[dict] = []
        results: dict[str, dict] = {}
        for key, label in m.REGIONS:
            r = regions_state.setdefault(key, {})
            result = m.compute_region(key, series, today_assets, r.get("confirmed"))
            if result is None:
                continue
            results[key] = result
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
    return emails


def render(start: date, end: date, emails: list[dict], out_path: Path) -> None:
    kind_counts = Counter(k for e in emails for k in e["kinds"])
    events = [e for e in emails if e["kinds"] != ["定期报告"]]
    reports = [e for e in emails if e["kinds"] == ["定期报告"]]

    lines: list[str] = []
    lines.append(f"# investAssistant 宏观周期邮件 · 历史回测模拟（{start} ~ {end}）")
    lines.append("")
    lines.append(f"生成于 {datetime.now(m.TZ).strftime('%Y-%m-%d %H:%M')}（北京时间），"
                 f"共模拟 **{len(emails)} 封**邮件（事件邮件 {len(events)} 封 + 定期报告 {len(reports)} 封）。")
    lines.append("")
    lines.append("## 模拟口径说明")
    lines.append("")
    lines.append("- 判定、状态机（3 天确认 / 4 周复述窗口 / 鱼身三要素 / 走弱预警 / 强信号）、"
                 "邮件排版均直接调用生产代码 `backend/macro_alert.py`，未做任何手工调整；")
    lines.append("- 假设系统从起点日全新启动（第一封为\"监控启动\"基线邮件）；")
    lines.append("- 月度数据按近似发布滞后回放：PMI 当月月底、CPI/M2 次月 10~15 日、"
                 "美国失业率次月首个周五、FOMC 月中；LPR / 10Y 国债 / 日线为发布当日；")
    lines.append("- 每个自然日按生产主定时 07:43 重演：只使用该时刻已公布的数据——"
                 "资产日线取上一交易日收盘、10Y 国债/LPR 取前一日、月度数据按发布滞后，"
                 "严格无未来数据；周末沿用同一份数据推进确认计数；")
    cadence = "每两周（隔周周一）" if m.REPORT_CADENCE == "biweekly" else "每月（第一个周一）"
    lines.append(f"- 固定状态报告节奏：{cadence}，报告周内首个成功日发送（生产常量 REPORT_CADENCE）；")
    lines.append("- 邮件\"生成时间\"统一改写为模拟日 07:43（生产主触发时刻）；")
    limits: list[str] = []
    if start < date(2025, 1, 21):
        limits.append("东财 10Y 国债表当前仅回溯至 2025-01，"
                      "2024 年时段中国\"宽松启动\"仅由 LPR 判定")
    limits.append("统计局失业率接口本次不可用，中国\"就业改善/恶化\"两条信号全程缺失")
    lines.append("- 已知数据限制：" + "；".join(limits) + "。")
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
    parser = argparse.ArgumentParser(description="宏观周期邮件历史回测模拟器")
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

    emails = simulate(start, end)
    if not emails:
        print("[sim] 区间内没有任何邮件，请检查日期与数据", file=sys.stderr)
        return 1
    render(start, end, emails, out_path)

    print("\n===== 事件邮件清单 =====")
    for i, e in enumerate(emails, 1):
        if e["kinds"] != ["定期报告"]:
            print(f"{e['date']}  {e['subject']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
