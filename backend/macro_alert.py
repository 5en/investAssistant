#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
investAssistant 宏观周期转换提醒后端。

职责（详见 README 说明）：
1. 每天定时抓取与 App 相同的数据源（东方财富 datacenter、腾讯/新浪日线、国家统计局失业率）；
2. 移植 App 的评分逻辑：
   - 8 信号打分 -> 五档周期定位：参见 app/.../macro/MacroScore.kt
   - 鱼身三要素确认：参见 app/.../macro/MacroBodyConfirm.kt
   两份实现必须保持同步，修改规则时请同时更新 Kotlin 与 Python。
3. 状态机：候选阶段连续 3 天一致才确认切换（防抖动，用于存档/复盘），
   建议份数按预警首日执行；鱼身采用持有迟滞（2026-12-16 决策，V4-B）：
   三要素齐备进入鱼身，之后只要总分 ≥ +2 且三要素 ≥ 2/3 就继续持有，否则当日退出。
   确认后 4 周窗口内第 2 周复述一次、到期确认窗口结束；
4. 有值得通知的事件时通过 SMTP 发送邮件（QQ 邮箱授权码）。
5. 危机观察：沪深300 单日 ≤ -4% 或 3 日累计 ≤ -7% 时发【危机观察】邮件，
   只列读数与《危机应急手册》要点，不改评分 / 阶段 / 建议份数（2026-12-16 方案 A）；
   邮件附带自动获取的跌停家数（观察期内追踪本轮峰值）与两融余额日变动，取不到则降级提示手动确认。

运行模式：
  python backend/macro_alert.py              # 生产：抓取 -> 计算 -> 发信 -> 写状态
  python backend/macro_alert.py --dry-run    # 演练：只打印，不发信、不写状态
  python backend/macro_alert.py --test-email # 只发一封测试邮件，验证 SMTP 配置
"""

from __future__ import annotations

import argparse
import json
import os
import smtplib
import ssl
import sys
import time
import urllib.parse
import urllib.request
from datetime import date, datetime, timedelta
from email.header import Header
from email.mime.text import MIMEText
from email.utils import formataddr
from pathlib import Path

try:
    from zoneinfo import ZoneInfo

    TZ = ZoneInfo("Asia/Shanghai")
except Exception:  # 极少数环境缺少 tzdata
    from datetime import timezone

    TZ = timezone(timedelta(hours=8))

BASE_DIR = Path(__file__).resolve().parent
STATE_PATH = BASE_DIR / "state.json"
HISTORY_PATH = BASE_DIR / "history.json"
LIVE_TRACK_PATH = BASE_DIR / "live_track.json"  # 实盘跟踪逐日快照（App 历史统计页展示）
# 实盘跟踪页可切换的四个指数（信号/建议份数仍只看中国宏观 + 沪深300，只切换买入指数）
LIVE_INDEXES = (
    ("hs300", "沪深300", "sh000300", "1.000300"),
    ("zz500", "中证500", "sh000905", "1.000905"),
    ("zz1000", "中证1000", "sh000852", "1.000852"),
    ("kc100", "科创100", "sh000698", "1.000698"),
)

DATACENTER = "https://datacenter-web.eastmoney.com/api/data/v1/get"
EM_DTPOOL = "https://push2ex.eastmoney.com/getTopicDTPool"
TENCENT_KLINE = "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get"
TENCENT_US_KLINE = "https://web.ifzq.gtimg.cn/appstock/app/usfqkline/get"
SINA_KLINE = "https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData"
SINA_US_KLINE = ("https://stock.finance.sina.com.cn/usstock/api/jsonp_v2.php/"
                 "var%20_x=/US_MinKService.getDailyK")
EM_KLINE = "https://push2his.eastmoney.com/api/qt/stock/kline/get"
USER_AGENT = (
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
)

DAY_MS = 24 * 60 * 60 * 1000

REGIONS = (("cn", "中国"), ("us", "美国"))
CONFIRM_DAYS = 3  # 候选阶段连续一致天数（标签存档/确认邮件用；建议份数首日预警即执行；
# 2026-12-21 候选 A：美国档位转好时中国联动加仓等 3 天确认，确认当天起用新档位，见 linkage_us_stage）
BODY_HOLD_MIN_SCORE = 2  # 鱼身持有迟滞：已进入鱼身后总分 ≥ +2 且三要素 ≥ 2/3 即继续持有鱼身
# 旧 3 日降档/观察期常量已停用（2026-12-16 决策，采用 docs/rule-variants-v4-hold.md 的 B 方案）；
# 仅保留名称供历史回测脚本赋值，避免旧脚本 AttributeError。
BODY_WEAK_DAYS = 2
BODY_DROP_DAYS = 3
SCORE_EXTREME = 4  # 8 信号总分绝对值达到该值触发"强信号"共振提醒（提前指标，每段行情一次）
WINDOW_DAYS = 28  # 转换确认后的复述窗口
# 窗口内提醒阈值：(14, 28) = 第 14 天复述一次（简化版）+ 第 28 天窗口结束确认。
# 需要更密的节奏时可加回 (7, 14, 21, 28)
RESTATE_THRESHOLDS = (14, 28)
SOURCE_ALERT_DAYS = 3  # 数据源连续失败多少天后开始发"数据管道异常"提醒
SOURCE_REMIND_DAYS = 7  # 持续失败期间，两次提醒的最小间隔（天）
ASSET_STALE_DAYS = 12  # 资产日线末根 K 线超此自然日数视为失效（覆盖春节最长约 11 天空档）
ASSET_FAILED_LABELS = {"cn": "沪深300 日线", "us": "标普500 日线"}  # fetch_assets 失败项文案；冻结警示复用

# 固定状态报告节奏："biweekly" 每两周（隔周周一）| "monthly" 每月（当月第一个周一）。
# 报告在对应周的第一次成功运行时发送（周一被丢弃则顺延到本周下一成功日）。
REPORT_CADENCE = "monthly"
REPORT_ANCHOR = date(2026, 1, 5)  # 双周锚点（周一），据此决定哪一周发送报告

STAGE_BODY = "鱼身"

TOTAL_PARTS = 30  # 总资金拆分为 30 份
# 各阶段建议持仓份数：鱼身确认前上限 5 成（中美双鱼头共振上限 6 成；
# 任一方鱼身三要素达 2/3 时放宽至 8 成）；仅鱼身（三要素齐备或持有期）给满仓
STAGE_POSITION = {
    "鱼尾风险区": 0,
    "偏鱼尾": 3,
    "中性": 9,
    "偏鱼头": 12,
    "鱼头区域": 15,
    STAGE_BODY: 30,
}

# 跨市场联动（仅美国 -> 中国；只影响建议仓位，不改评分/阶段判定）：
# 按美国档位分档：鱼身 +12、鱼头区域 +6、偏鱼头 0、中性 -6、偏鱼尾 -10、鱼尾 -12；
# 2026-12-14 决策：取消“中国鱼头区域及以上时负向扣减减半”——
# 三段历史回测显示减半无回撤收益、反而拖累收益（见 docs/rule-variants-2019_2026.md），
# 负向扣减对全部中国阶段一致；对美国所有阶段生效（含鱼身），
# 仅实际调整仓位时在邮件中提示。
# 中美同处鱼头区域时美国进入 6 成共振档（18/30）；中国非鱼身阶段默认封顶 18/30，
# 中美任一方鱼身三要素达 2/3（鱼身预警）时放宽至 8 成（24/30）。
# 2026-12-21 采纳候选 A「联动放宽等确认」（docs/rule-variants-n2-linkage-pmi.md）：
# 美国档位转好（联动 Δ 变大 → 中国份数上调）时等 CONFIRM_DAYS 天确认，确认前仍用
# 已确认档位；美国档位转差（Δ 变小）当日即用最新档位——只推迟加仓、从不推迟减仓。
CROSS_DELTA_BY_US_STAGE = {
    "鱼尾风险区": -12,
    "偏鱼尾": -10,
    "中性": -6,
    "偏鱼头": 0,
    "鱼头区域": 6,
    STAGE_BODY: 12,
}
DUAL_HEAD_POSITION = 18
BODY_NEAR_POSITION = 24

# 大宗商品：独立 30 份袖套，单品种上限 10 份（金/银/铜互不挤占 A 股 30 份）
# 2026-12-21 严格回放（docs/commodity-sleeve-backtest.md）：V1 未过可靠性门槛（金/银正超额但回撤更深，
# 铜无超额）；份数仅作「环境参考」、不是建议仓位，规则未改。
COMMODITY_CAP = 10
COMMODITY_SLEEVE = 30
COMMODITY_ENV_PARTS = {"强顺风": 9, "顺风": 6, "中性": 3, "逆风": 1}

# 规则变体开关（生产默认开启；回测脚本可临时覆盖以做对比）
US_LINKAGE_HALF = False  # 生产已关闭（2026-12-14 决策）；开关仅为历史变体回测保留
VOLUME_RELAX = True  # 鱼身"放量上涨"允许用"60 日新高 + MA60 上行"替代

# 危机观察（只提醒、不改仓；2026-12-16 方案 A）：
# 沪深300 单日跌幅 ≤ CRISIS_DAY_DROP 或 3 个交易日累计跌幅 ≤ CRISIS_3D_DROP 时，
# 发一封只列实际读数与《危机应急手册》要点的提醒邮件；不改评分 / 阶段 / 建议份数。
CRISIS_DAY_DROP = -0.04  # 沪深300 单日涨跌 ≤ -4%
CRISIS_3D_DROP = -0.07  # 近 3 个交易日累计涨跌 ≤ -7%
CRISIS_REMIND_DAYS = 7  # 同一轮观察期内再次触发的最短复提醒间隔（自然日）
CRISIS_RESET_DAYS = 10  # 距最近一次触发满 N 个自然日且无新触发 → 观察期自动结束


# ============================================================
# 一、网络与解析工具
# ============================================================

def http_get(url: str, headers: dict | None = None, timeout: int = 15, retries: int = 2) -> str | None:
    """带重试的 GET，失败返回 None（与 App 的 httpGet 行为一致）。"""
    merged = {
        "User-Agent": USER_AGENT,
        "Referer": "https://data.eastmoney.com/",
        "Accept": "application/json, text/plain, */*",
    }
    if headers:
        merged.update(headers)
    for attempt in range(retries + 1):
        try:
            req = urllib.request.Request(url, headers=merged)
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                if 200 <= resp.status < 300:
                    return resp.read().decode("utf-8", errors="replace")
        except Exception as exc:  # noqa: BLE001 - 网络错误一律降级
            if attempt >= retries:
                print(f"[warn] GET 失败: {url[:120]} -> {exc}", file=sys.stderr)
            time.sleep(1 + attempt)
    return None


def datacenter_url(report_name: str, sort_column: str = "REPORT_DATE",
                   page_size: int = 500, filter_expr: str | None = None) -> str:
    qs = (
        f"?reportName={report_name}&columns=ALL&pageNumber=1&pageSize={page_size}"
        f"&sortColumns={sort_column}&sortTypes=-1"
    )
    if filter_expr:
        qs += "&filter=" + urllib.parse.quote(filter_expr, safe="")
    return DATACENTER + qs


def parse_rows(body: str | None) -> list[dict] | None:
    if not body:
        return None
    try:
        root = json.loads(body)
        if root.get("success") is not True:
            return None
        data = (root.get("result") or {}).get("data")
        return data if isinstance(data, list) else None
    except Exception:
        return None


def to_float(value) -> float | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def parse_dt(raw) -> int | None:
    """'2026-11-30 00:00:00' -> epoch millis"""
    if not isinstance(raw, str):
        return None
    try:
        return int(datetime.strptime(raw[:19], "%Y-%m-%d %H:%M:%S").timestamp() * 1000)
    except ValueError:
        try:
            return int(datetime.strptime(raw[:10], "%Y-%m-%d").timestamp() * 1000)
        except ValueError:
            return None


def parse_day(raw) -> int | None:
    if not isinstance(raw, str):
        return None
    try:
        return int(datetime.strptime(raw[:10], "%Y-%m-%d").timestamp() * 1000)
    except ValueError:
        return None


def parse_compact_month(raw: str) -> int | None:
    if isinstance(raw, str) and len(raw) == 6 and raw.isdigit():
        try:
            return int(datetime(int(raw[:4]), int(raw[4:6]), 1).timestamp() * 1000)
        except ValueError:
            return None
    return None


def points_from_rows(rows: list[dict] | None, date_field: str, value_field: str,
                     transform=None) -> list[tuple[int, float]]:
    if not rows:
        return []
    pts: list[tuple[int, float]] = []
    for row in rows:
        ts = parse_dt(row.get(date_field))
        val = to_float(row.get(value_field))
        if ts is None or val is None:
            continue
        if transform:
            val = transform(val)
        pts.append((ts, val))
    pts.sort(key=lambda p: p[0])
    return pts


# ============================================================
# 二、数据抓取（与 MacroRepository.kt 同源）
# ============================================================

def fetch_cn_series() -> tuple[dict[str, list], list[str]]:
    """中国指标：PMI(制造业)、CPI、M2、LPR、10Y 国债、城镇调查失业率（可选源）。

    PMI / CPI / M2 主源为东财 datacenter，失败时切换统计局备源；
    LPR / 10Y 国债暂无可靠备源（统计局不发布 LPR），维持东财单源。
    """
    series: dict[str, list] = {}
    failed: list[str] = []

    rows = parse_rows(http_get(datacenter_url("RPT_ECONOMY_PMI", page_size=300)))
    pts = points_from_rows(rows, "REPORT_DATE", "MAKE_INDEX")
    if not pts:
        pts = fetch_nbs_indicator("A0B01", ("制造业采购经理指数",)) or []
        if pts:
            print("[info] 中国 PMI 主源（东财）失败，已切换统计局备源", file=sys.stderr)
    if pts:
        series["cn_pmi_mfg"] = pts
    else:
        failed.append("中国 PMI")

    rows = parse_rows(http_get(datacenter_url("RPT_ECONOMY_CPI", page_size=300)))
    pts = points_from_rows(rows, "REPORT_DATE", "NATIONAL_SAME")
    if not pts:
        # 统计局口径为"上年同月=100"的指数，减 100 得同比%
        pts = fetch_nbs_indicator("A0101", ("全国居民消费价格指数", "上年同月"),
                                  transform=lambda v: v - 100) or []
        if pts:
            print("[info] 中国 CPI 主源（东财）失败，已切换统计局备源", file=sys.stderr)
    if pts:
        series["cn_cpi"] = pts
    else:
        failed.append("中国 CPI")

    rows = parse_rows(http_get(datacenter_url("RPT_ECONOMY_CURRENCY_SUPPLY", page_size=300)))
    pts = points_from_rows(rows, "REPORT_DATE", "BASIC_CURRENCY_SAME")
    if not pts:
        # 统计局 M2 同比增速（%）
        pts = fetch_nbs_indicator("A0D0", ("M2", "同比增长")) or []
        if pts:
            print("[info] 中国 M2 主源（东财）失败，已切换统计局备源", file=sys.stderr)
    if pts:
        series["cn_m2"] = pts
    else:
        failed.append("中国 M2")

    rows = parse_rows(http_get(datacenter_url("RPTA_WEB_RATE", sort_column="TRADE_DATE", page_size=500)))
    pts = points_from_rows(rows, "TRADE_DATE", "LPR1Y")
    if pts:
        series["cn_lpr"] = pts
    else:
        failed.append("中国 LPR")

    rows = parse_rows(http_get(datacenter_url("RPTA_WEB_TREASURYYIELD",
                                              sort_column="SOLAR_DATE", page_size=1600)))
    pts = points_from_rows(rows, "SOLAR_DATE", "EMM00166466")
    if pts:
        series["cn_bond_10y"] = pts
    else:
        failed.append("中国 10Y 国债")

    # 失业率为可选增强源，失败静默降级（与 App 一致）
    unemp = fetch_nbs_unemployment()
    if unemp:
        series["cn_unemployment"] = unemp

    return series, failed


def fetch_us_series() -> tuple[dict[str, list], list[str]]:
    """美国指标：ISM PMI、失业率、CPI、联邦基金目标利率（上限）。"""
    series: dict[str, list] = {}
    failed: list[str] = []

    indicators = (
        ("us_pmi", "美国 ISM PMI", "EMG00002790"),
        ("us_unemployment", "美国 失业率", "EMG00001039"),
        ("us_cpi", "美国 CPI", "EMG00000733"),
        ("us_fed_rate", "美国 联邦基金利率", "EMG00342250"),
    )
    for key, label, indicator_id in indicators:
        rows = parse_rows(http_get(datacenter_url(
            "RPT_ECONOMICVALUE_USANEW", page_size=500,
            filter_expr=f'(INDICATOR_ID="{indicator_id}")',
        )))
        pts = points_from_rows(rows, "REPORT_DATE", "VALUE")
        if pts:
            series[key] = pts
        else:
            failed.append(label)
    return series, failed


def nbs_query(valuecode: str) -> list[tuple[int, float, str]] | None:
    """国家统计局 easyquery 通用查询：返回 [(ts, value, 指标名)]。

    需要先取 Cookie；WAF/代理环境下可能失败，任何异常一律返回 None。
    """
    try:
        req = urllib.request.Request(
            "https://data.stats.gov.cn/easyquery.htm?cn=A01",
            headers={"User-Agent": USER_AGENT},
        )
        cookies: list[str] = []
        with urllib.request.urlopen(req, timeout=12) as resp:
            for header in resp.headers.get_all("Set-Cookie") or []:
                part = header.split(";")[0]
                if "=" in part:
                    cookies.append(part)
        if not cookies:
            return None
        dfwds = urllib.parse.quote(json.dumps([{"wdcode": "zb", "valuecode": valuecode}]), safe="")
        k1 = int(time.time() * 1000)
        url = (
            "https://data.stats.gov.cn/easyquery.htm?m=QueryData&dbcode=hgyd"
            "&rowcode=zb&colcode=sj&wds=%5B%5D&dfwds=" + dfwds + f"&k1={k1}"
        )
        body = http_get(url, headers={
            "Cookie": "; ".join(cookies),
            "Referer": "https://data.stats.gov.cn/easyquery.htm?cn=A01",
            "X-Requested-With": "XMLHttpRequest",
        })
        if not body:
            return None
        returndata = (json.loads(body) or {}).get("returndata") or {}

        zb_names: dict[str, str] = {}
        for wd in returndata.get("wdnodes") or []:
            if wd.get("wdcode") == "zb":
                for node in wd.get("nodes") or []:
                    zb_names[node.get("code")] = node.get("name") or ""

        rows: list[tuple[int, float, str]] = []
        for dn in returndata.get("datanodes") or []:
            code = dn.get("code") or ""
            parts = code.split("_sj.")
            if len(parts) != 2:
                continue
            zb_code = parts[0].removeprefix("zb.")
            ts = parse_compact_month(parts[1])
            value = to_float((dn.get("data") or {}).get("data"))
            if ts is None or value is None:
                continue
            rows.append((ts, value, zb_names.get(zb_code, "")))
        return rows or None
    except Exception:  # noqa: BLE001 - 数据源不可用一律降级
        return None


def fetch_nbs_indicator(valuecode: str, name_contains: tuple[str, ...],
                        transform=None, limit: int = 300) -> list[tuple[int, float]] | None:
    """按指标名过滤统计局序列（备源用）；失败返回 None。"""
    rows = nbs_query(valuecode)
    if not rows:
        return None
    pts: list[tuple[int, float]] = []
    for ts, value, name in rows:
        if not all(k in name for k in name_contains):
            continue
        pts.append((ts, transform(value) if transform else value))
    if not pts:
        return None
    pts.sort(key=lambda p: p[0])
    return pts[-limit:]


def fetch_nbs_unemployment() -> list[tuple[int, float]] | None:
    """国家统计局城镇调查失业率（复用 nbs_query；失败静默返回 None）。"""
    rows = nbs_query("A0203")
    if not rows:
        return None
    pts = sorted((ts, value) for ts, value, name in rows
                 if name.strip() == "全国城镇调查失业率")
    if not pts:
        return None
    return pts[-120:]


def _asset_trades(items: list, date_idx: int, close_idx: int, vol_idx: int) -> list[dict] | None:
    trades: list[dict] = []
    for item in items:
        if not isinstance(item, list) or len(item) <= max(date_idx, close_idx, vol_idx):
            continue
        ts = parse_day(item[date_idx])
        close = to_float(item[close_idx])
        if ts is None or close is None:
            continue
        vol = to_float(item[vol_idx]) or 0.0
        trades.append({"time": ts, "close": close, "volume": vol})
    return trades if len(trades) >= 150 else None


def fetch_tencent_kline(url: str, code: str) -> list[dict] | None:
    body = http_get(url)
    if not body:
        return None
    try:
        node = ((json.loads(body).get("data") or {}).get(code)) or {}
        arr = node.get("day") or node.get("qfqday") or []
        return _asset_trades(arr, 0, 2, 5)
    except Exception:
        return None


def fetch_sina_kline(symbol: str) -> list[dict] | None:
    body = http_get(f"{SINA_KLINE}?symbol={symbol}&scale=240&datalen=640")
    if not body:
        return None
    try:
        items = []
        for el in json.loads(body):
            items.append([el.get("day"), None, el.get("close"), None, None, el.get("volume")])
        return _asset_trades(items, 0, 2, 5)
    except Exception:
        return None


def fetch_em_kline(secid: str) -> list[dict] | None:
    url = (f"{EM_KLINE}?secid={secid}&fields1=f1,f2&fields2=f51,f53,f56"
           "&klt=101&fqt=1&beg=20230101&end=20500101&lmt=800")
    body = http_get(url)
    if not body:
        return None
    try:
        klines = ((json.loads(body).get("data") or {}).get("klines")) or []
        trades: list[dict] = []
        for line in klines:
            parts = str(line).split(",")
            if len(parts) < 3:
                continue
            ts = parse_day(parts[0])
            close = to_float(parts[1])
            if ts is None or close is None:
                continue
            trades.append({"time": ts, "close": close, "volume": to_float(parts[2]) or 0.0})
        return trades if len(trades) >= 150 else None
    except Exception:
        return None


def fetch_sina_us_kline(symbol: str = ".inx") -> list[dict] | None:
    """新浪美股指数日 K（JSONP）：标普500 第三源。字段 d/c/v → 日期/收盘/成交量。"""
    body = http_get(f"{SINA_US_KLINE}?symbol={symbol}")
    if not body:
        return None
    try:
        start = body.find("[")
        end = body.rfind("]")
        if start < 0 or end <= start:
            return None
        trades: list[dict] = []
        for el in json.loads(body[start:end + 1]):
            ts = parse_day(el.get("d"))
            close = to_float(el.get("c"))
            if ts is None or close is None:
                continue
            trades.append({"time": ts, "close": close, "volume": to_float(el.get("v")) or 0.0})
        return trades if len(trades) >= 150 else None
    except Exception:
        return None


def _fresh_trades(trades: list[dict] | None, today: date | None = None) -> list[dict] | None:
    """生产取数的新鲜度校验（2026-12-21 P0-3）：末根 K 线距今天超 ASSET_STALE_DAYS → 视为缺失。

    只看生产路径（fetch_assets / fetch_live_closes）；回测的历史分段抓取
    （backtest_sim 用 fetch_tencent_kline 拉指定年份区间）不经过这里。
    防的是"接口 200 但返回旧数据"——旧数据会被当正常数据算三要素，比取不到更隐蔽。
    """
    if not trades:
        return None
    latest = max(int(p["time"]) for p in trades)
    latest_day = datetime.fromtimestamp(latest / 1000, TZ).date()
    ref = today or datetime.now(TZ).date()
    if (ref - latest_day).days > ASSET_STALE_DAYS:
        print(f"[asset] 数据过期：末根 K 线 {latest_day.isoformat()} 距 {ref.isoformat()} "
              f"超过 {ASSET_STALE_DAYS} 天，按缺失处理", file=sys.stderr)
        return None
    return trades


def fetch_assets() -> tuple[dict[str, dict], list[str]]:
    """鱼身确认参考资产：沪深300（腾讯→新浪→东财）、标普500（腾讯→东财→新浪美股）。"""
    assets: dict[str, dict] = {}
    failed: list[str] = []

    trades = (_fresh_trades(fetch_tencent_kline(f"{TENCENT_KLINE}?param=sh000300,day,,,640,qfq", "sh000300"))
              or _fresh_trades(fetch_sina_kline("sh000300"))
              or _fresh_trades(fetch_em_kline("1.000300")))
    if trades:
        assets["cn"] = {"name": "沪深300", "points": trades}
    else:
        failed.append(ASSET_FAILED_LABELS["cn"])

    trades = (_fresh_trades(fetch_tencent_kline(f"{TENCENT_US_KLINE}?param=usINX,day,,,640,qfq", "usINX"))
              or _fresh_trades(fetch_em_kline("100.SPX"))
              or _fresh_trades(fetch_sina_us_kline(".inx")))
    if trades:
        assets["us"] = {"name": "标普500", "points": trades}
    else:
        failed.append(ASSET_FAILED_LABELS["us"])

    return assets, failed


# ============================================================
# 三、评分逻辑（移植自 MacroScore.kt / MacroBodyConfirm.kt，改动需双向同步）
# ============================================================

def point_months_ago(points: list[tuple[int, float]], months: int):
    """MacroScore.kt 的 pointMonthsAgo：找不到时回退首点。"""
    if not points:
        return None
    target = points[-1][0] - months * 30 * DAY_MS
    for ts, val in reversed(points):
        if ts <= target:
            return ts, val
    return points[0]


def point_months_ago_strict(points: list[tuple[int, float]], months: int):
    """MacroBodyConfirm.kt 的 pointMonthsAgoStrict：历史不足返回 None。"""
    if not points:
        return None
    target = points[-1][0] - months * 30 * DAY_MS
    for ts, val in reversed(points):
        if ts <= target:
            return ts, val
    return None


def us_checks(series: dict[str, list]) -> list[dict]:
    checks: list[dict] = []

    pts = series.get("us_fed_rate") or []
    if len(pts) >= 2:
        latest = pts[-1][1]
        ago6 = point_months_ago(pts, 6)
        if ago6:
            delta = latest - ago6[1]
            checks.append({
                "label": "降息周期（近 6 月降 ≥ 25bp）",
                "detail": f"近 6 月 {delta:+.2f}pp，当前 {latest:.2f}%",
                "triggered": delta <= -0.25, "score": 2,
            })
            checks.append({
                "label": "加息周期（近 6 月升 ≥ 25bp）",
                "detail": f"近 6 月 {delta:+.2f}pp",
                "triggered": delta >= 0.25, "score": -2,
            })

    pts = series.get("us_pmi") or []
    if len(pts) >= 2:
        latest = pts[-1][1]
        rising = pts[-1][1] > pts[-2][1]
        checks.append({
            "label": "PMI 收缩回升（<50 且环比上行）",
            "detail": f"当前 {latest:.1f}，环比{'回升' if rising else '回落'}",
            "triggered": latest < 50 and rising, "score": 2,
        })
        checks.append({
            "label": "PMI 扩张回落（>50 且环比下行）",
            "detail": f"当前 {latest:.1f}，环比{'回升' if rising else '回落'}",
            "triggered": latest > 50 and not rising, "score": -2,
        })

    pts = series.get("us_unemployment") or []
    if len(pts) >= 16:
        ma3 = [(pts[i][1] + pts[i - 1][1] + pts[i - 2][1]) / 3 for i in range(2, len(pts))]
        window = ma3[:-3][-12:]
        if window:
            rise = ma3[-1] - min(window)
            checks.append({
                "label": "萨姆规则衰退预警（3 月均值较低点 +0.5pp）",
                "detail": f"较 12 月低点 {rise:+.1f}pp",
                "triggered": rise >= 0.5, "score": -2,
            })
        latest_ts, latest_val = pts[-1]
        recent_max = max(v for ts, v in pts if ts >= latest_ts - 365 * DAY_MS)
        checks.append({
            "label": "失业率高位企稳（自高点回落 ≥ 0.3pp）",
            "detail": f"当前 {latest_val:.1f}%，近一年高点 {recent_max:.1f}%",
            "triggered": recent_max - latest_val >= 0.3, "score": 1,
        })

    pts = series.get("us_cpi") or []
    if pts:
        latest = pts[-1][1]
        checks.append({
            "label": "通胀高位（CPI 同比 > 3%）",
            "detail": f"最新 CPI 同比 {latest:.1f}%",
            "triggered": latest > 3, "score": -1,
        })
    return checks


def cn_checks(series: dict[str, list]) -> list[dict]:
    checks: list[dict] = []

    pts = series.get("cn_lpr") or []
    if len(pts) >= 2:
        latest = pts[-1][1]
        ago6 = point_months_ago(pts, 6)
        if ago6:
            delta = latest - ago6[1]
            checks.append({
                "label": "LPR 下调（近 6 月 ≥ 10bp）",
                "detail": f"近 6 月 {delta * 100:+.1f}bp，1Y 当前 {latest:.2f}%",
                "triggered": delta <= -0.10, "score": 2,
            })
            checks.append({
                "label": "LPR 上调（近 6 月 ≥ 10bp）",
                "detail": f"近 6 月 {delta * 100:+.1f}bp",
                "triggered": delta >= 0.10, "score": -2,
            })

    pts = series.get("cn_pmi_mfg") or []
    if len(pts) >= 2:
        latest = pts[-1][1]
        rising = pts[-1][1] > pts[-2][1]
        checks.append({
            "label": "PMI 收缩回升（<50 且环比上行）",
            "detail": f"当前 {latest:.1f}，环比{'回升' if rising else '回落'}",
            "triggered": latest < 50 and rising, "score": 2,
        })
        checks.append({
            "label": "PMI 扩张回落（>50 且环比下行）",
            "detail": f"当前 {latest:.1f}，环比{'回升' if rising else '回落'}",
            "triggered": latest > 50 and not rising, "score": -2,
        })

    pts = series.get("cn_m2") or []
    if len(pts) >= 2:
        latest = pts[-1][1]
        ago3 = point_months_ago(pts, 3)
        if ago3:
            delta = latest - ago3[1]
            checks.append({
                "label": "流动性改善（M2 同比 3 月抬升 ≥ 0.3pp）",
                "detail": f"M2 同比 {latest:.1f}%，较 3 月前 {delta:+.1f}pp",
                "triggered": delta >= 0.3, "score": 1,
            })

    pts = series.get("cn_cpi") or []
    if pts:
        latest = pts[-1][1]
        checks.append({
            "label": "通胀高位（CPI 同比 > 3%）",
            "detail": f"最新 CPI 同比 {latest:.1f}%",
            "triggered": latest > 3, "score": -1,
        })

    pts = series.get("cn_unemployment") or []
    if len(pts) >= 2:
        latest = pts[-1][1]
        ago6 = point_months_ago(pts, 6)
        if ago6:
            delta = latest - ago6[1]
            checks.append({
                "label": "就业改善（失业率近 6 月降 ≥ 0.2pp）",
                "detail": f"当前 {latest:.1f}%，近 6 月 {delta:+.1f}pp",
                "triggered": delta <= -0.2, "score": 1,
            })
            checks.append({
                "label": "就业恶化（失业率近 6 月升 ≥ 0.3pp）",
                "detail": f"当前 {latest:.1f}%，近 6 月 {delta:+.1f}pp",
                "triggered": delta >= 0.3, "score": -1,
            })
    return checks


def verdict_of(score: int) -> tuple[str, str]:
    if score >= 2:
        return "鱼头区域", "底部信号共振，宏观环境偏顺风：属于鱼头布局区，可考虑分批建仓，重点跟踪鱼身三要素是否齐备"
    if score == 1:
        return "偏鱼头", "部分底部信号已出现：保持积极关注，分数升至 +2 进入鱼头区域后再提高参与度"
    if score == 0:
        return "中性", "多空信号交织：以观望为主，等待分数或鱼身三要素给出明确方向"
    if score == -1:
        return "偏鱼尾", "部分顶部信号已出现：注意控制仓位、避免追高，可逐步兑现浮盈"
    return "鱼尾风险区", "景气见顶或紧缩压制，宏观环境偏逆风：以防御为主，耐心等待下一轮底部信号再布局"


def parts_text(parts: int) -> str:
    """份数文案：24/30 份（约 8 成）。"""
    if parts >= TOTAL_PARTS:
        return f"{parts}/{TOTAL_PARTS} 份（满仓）"
    if parts == 0:
        return f"0/{TOTAL_PARTS} 份（空仓）"
    return f"{parts}/{TOTAL_PARTS} 份（约 {parts * 10 // TOTAL_PARTS} 成）"


def position_text(stage: str) -> str | None:
    """阶段基础建议持仓文案；未知阶段返回 None。"""
    parts = STAGE_POSITION.get(stage)
    if parts is None:
        return None
    return parts_text(parts)


def effective_parts(result: dict) -> int | None:
    """建议份数 = 阶段基础份数 + 跨市场联动（仅中国、仅建议、不改评分）。
    非鱼身阶段默认封顶 18/30；任一方鱼身三要素达 2/3 时放宽至 24/30。
    美国不再输出股票购买份数（仅作外部环境输入）。"""
    if result.get("region") == "us":
        return None
    parts = result.get("position_parts")
    if parts is None:
        return None
    parts += int(result.get("cross_delta") or 0)
    if result.get("stage") != STAGE_BODY:
        cap = int(result.get("position_cap") or DUAL_HEAD_POSITION)
        parts = min(parts, cap)
    return max(0, min(parts, TOTAL_PARTS))


def result_position_text(result: dict) -> str | None:
    """按判定结果给建议持仓文案（含美国联动调整）。"""
    parts = effective_parts(result)
    if parts is None:
        return None
    return parts_text(parts)


def position_line(result: dict) -> str | None:
    """邮件正文的持仓行；美国不输出买入份数（仅外部环境）。"""
    pos = result_position_text(result)
    if pos is None:
        return None
    return f"建议持仓：{pos}"


def cross_delta_for(us_stage: str | None, cn_stage: str | None = None) -> int:
    """美国当前档位 -> 中国建议仓位联动份数（只改建议，不改评分/阶段）。

    2026-12-14 起生产不再按中国阶段减半负向扣减（US_LINKAGE_HALF=False）；
    开关仅为历史变体回测保留。
    """
    delta = CROSS_DELTA_BY_US_STAGE.get(us_stage or "", 0)
    if US_LINKAGE_HALF and delta < 0 and cn_stage in ("鱼头区域", STAGE_BODY):
        delta = -((abs(delta) + 1) // 2)
    return delta


def linkage_us_stage(us_latest: str | None, us_state: dict | None,
                     cn_stage: str | None) -> str | None:
    """跨市场联动当日使用的美国档位（2026-12-21 候选 A「联动放宽等确认」）。

    us_state 为昨日收盘时的 state.regions['us']（中国先于美国处理，此时尚未推进今日状态）：
    - 美国档位转好（联动 Δ 变大 → 中国建议份数上调）时，连续 CONFIRM_DAYS 天确认前
      仍用已确认档位；若今天是候选连续第 CONFIRM_DAYS 天（今日状态推进后即确认），
      确认当天起改用最新档位；
    - 美国档位转差（Δ 变小或不变）当日即用最新档位——只推迟加仓、从不推迟减仓。
    """
    if us_latest is None:
        return None
    confirmed = (us_state or {}).get("confirmed")
    if not confirmed or us_latest == confirmed:
        return us_latest
    if cross_delta_for(us_latest, cn_stage) <= cross_delta_for(confirmed, cn_stage):
        return us_latest
    candidate = (us_state or {}).get("candidate")
    count = int((us_state or {}).get("candidate_count") or 0)
    if candidate == us_latest and count + 1 >= CONFIRM_DAYS:
        return us_latest
    return confirmed


def body_near_state(result: dict | None) -> bool:
    """鱼身三要素是否已达 2/3 及以上（含已确认鱼身）。"""
    body = (result or {}).get("body") or {}
    total = int(body.get("total") or 0)
    return total > 0 and int(body.get("confirmed_count") or 0) >= total - 1


def cross_note(result: dict) -> str | None:
    """跨市场联动提示：仅中国、且在联动使建议仓位实际变化时返回（美国 -> 中国）。"""
    delta = int(result.get("cross_delta") or 0)
    if delta == 0:
        return None
    base = result.get("position_parts")
    new = effective_parts(result)
    if base is None or new is None or new == base:
        return None
    us_stage = result.get("cross_us_stage")
    if delta > 0:
        dual_head = result["stage"] == "鱼头区域" and us_stage == "鱼头区域"
        reason = "中美双处鱼头，共振加仓" if dual_head else "外部顺风，加仓"
        action = "上调"
    else:
        halved = US_LINKAGE_HALF and result["stage"] in ("鱼头区域", STAGE_BODY)
        reason = "外部逆风，减仓（鱼头档扣减减半）" if halved else "外部逆风，减仓"
        action = "下调"
    return (f"联动：美国 {us_stage} → 中国仓位由 {base}/{TOTAL_PARTS} "
            f"{action}至 {new}/{TOTAL_PARTS}（{reason}）")


def apply_cross_positions(results: dict[str, dict],
                          regions_state: dict | None = None) -> None:
    """应用跨市场联动（美国 -> 中国，只改建议份数，不改评分/阶段）：
    - 按美国档位分档调整（含中国鱼身）：中性 -6、偏鱼尾 -10、鱼尾风险区 -12；
      美国鱼头 +6、美国鱼身 +12；
    - 中美同处鱼头区域：美国进入 6 成共振档；中国默认封顶 18，
      任一方鱼身三要素达 2/3 时放宽至 24；
    - 2026-12-21 候选 A：美国档位转好等确认（linkage_us_stage），
      regions_state 传入昨日状态（state["regions"]）；不传则直接用最新档位。"""
    cn = results.get("cn")
    us = results.get("us")
    if us is not None:
        us.pop("cross_delta", None)
        us.pop("cross_us_stage", None)
    if cn is None:
        return
    cn["position_cap"] = (BODY_NEAR_POSITION
                          if body_near_state(cn) or body_near_state(us)
                          else DUAL_HEAD_POSITION)
    if us is None:
        cn["cross_delta"] = 0
        cn["cross_us_stage"] = None
        return
    cn_stage = cn.get("stage")
    us_state = (regions_state or {}).get("us")
    us_stage = linkage_us_stage(us.get("stage"), us_state, cn_stage)
    cn["cross_us_stage"] = us_stage
    cn["cross_delta"] = cross_delta_for(us_stage, cn_stage)
    if cn_stage == "鱼头区域" and us_stage == "鱼头区域":
        us["position_parts"] = DUAL_HEAD_POSITION


# ---------- 鱼身三要素（MacroBodyConfirm.kt） ----------

def easing_check(series: dict[str, list], region: str) -> dict:
    label = "宽松启动（利率下行周期）"
    if region == "us":
        pts = series.get("us_fed_rate") or []
        if not pts:
            return {"label": label, "detail": "美联储利率数据不足", "confirmed": False}
        ago = point_months_ago_strict(pts, 6)
        if not ago:
            return {"label": label, "detail": "美联储利率历史不足 6 个月", "confirmed": False}
        latest = pts[-1][1]
        delta = latest - ago[1]
        return {
            "label": label,
            "detail": f"美联储利率近 6 月 {delta:+.2f}pp（当前 {latest:.2f}%）",
            "confirmed": delta <= -0.25,
        }

    lpr_delta = None
    pts = series.get("cn_lpr") or []
    if pts:
        ago = point_months_ago_strict(pts, 6)
        if ago:
            lpr_delta = pts[-1][1] - ago[1]
    bond_delta = None
    pts = series.get("cn_bond_10y") or []
    if pts:
        ago = point_months_ago_strict(pts, 6)
        if ago:
            bond_delta = pts[-1][1] - ago[1]
    if lpr_delta is None and bond_delta is None:
        return {"label": label, "detail": "利率数据不足", "confirmed": False}
    lpr_ok = lpr_delta is not None and lpr_delta <= -0.10
    bond_ok = bond_delta is not None and bond_delta <= -0.20
    detail = (
        "LPR 近 6 月 " + (f"{lpr_delta * 100:+.0f}bp" if lpr_delta is not None else "数据不足")
        + " · 10Y 国债近 6 月 " + (f"{bond_delta * 100:+.0f}bp" if bond_delta is not None else "数据不足")
    )
    return {"label": label, "detail": detail, "confirmed": lpr_ok or bond_ok}


def higher_low_check(pts: list[dict]) -> dict:
    label = "低点抬高（回调不破前低）"
    if len(pts) < 60:
        return {"label": label, "detail": "历史数据不足", "confirmed": False}

    window = 5
    swing_idx: list[int] = []
    for i in range(window, len(pts) - window):
        v = pts[i]["close"]
        is_low = True
        for j in range(i - window, i + window + 1):
            if j != i and pts[j]["close"] < v:
                is_low = False
                break
        if is_low:
            swing_idx.append(i)
    if len(swing_idx) < 2:
        return {"label": label, "detail": "未识别到足够的回调低点", "confirmed": False}

    last_idx = swing_idx[-1]
    prev_idx = None
    for i in reversed(swing_idx[:-1]):
        if last_idx - i >= 10:
            prev_idx = i
            break
    if prev_idx is None:
        return {"label": label, "detail": "回调低点间隔过近，无法确认", "confirmed": False}

    prev_low = pts[prev_idx]["close"]
    last_low = pts[last_idx]["close"]
    current = pts[-1]["close"]
    after = [p["close"] for p in pts[last_idx + 1:]]
    after_min = min(after) if after else None

    higher = last_low > prev_low * 1.001
    not_broken = after_min is None or after_min >= prev_low
    above_last = current >= last_low * 1.03
    detail = (
        f"低点 {prev_low:.0f} → {last_low:.0f}（{(last_low / prev_low - 1) * 100:+.1f}%），"
        f"现价较最新低点 {(current / last_low - 1) * 100:+.1f}%"
    )
    return {"label": label, "detail": detail, "confirmed": higher and not_broken and above_last}


def volume_up_check(pts: list[dict]) -> dict:
    label = "放量/趋势上涨（20 日量能或 60 日新高）"
    if len(pts) < 121:
        return {"label": label, "detail": "历史数据不足 120 日", "confirmed": False}

    vol20 = sum(p["volume"] for p in pts[-20:]) / 20
    vol120 = sum(p["volume"] for p in pts[-120:]) / 120
    ratio = vol20 / vol120 if vol120 > 0 else 0.0
    ret20 = pts[-1]["close"] / pts[-21]["close"] - 1
    closes = [p["close"] for p in pts]
    high60 = closes[-1] >= max(closes[-60:])
    ma60 = sum(closes[-60:]) / 60
    ma60_prev = sum(closes[-65:-5]) / 60
    ma60_up = ma60 > ma60_prev
    vol_ok = vol120 > 0 and ratio >= 1.2 and ret20 >= 0.02
    trend_ok = high60 and ma60_up
    ok = vol_ok or (VOLUME_RELAX and trend_ok)
    if vol_ok:
        mode = "放量上涨"
    elif VOLUME_RELAX and trend_ok:
        mode = "60 日新高 + MA60 上行"
    elif vol120 <= 0:
        mode = "成交量缺失，仅趋势判定"
    else:
        mode = "未满足"
    detail = (f"20 日均量 {ratio:.2f}× 120 日 · 20 日涨幅 {ret20 * 100:+.1f}% · "
              f"60 日新高{'是' if high60 else '否'}/MA60{'上行' if ma60_up else '下行'}（{mode}）")
    return {"label": label, "detail": detail, "confirmed": ok}


def body_confirm(series: dict[str, list], assets: dict[str, dict], region: str) -> dict | None:
    asset = assets.get(region)
    if not asset:
        return None
    checks = [
        easing_check(series, region),
        higher_low_check(asset["points"]),
        volume_up_check(asset["points"]),
    ]
    confirmed_count = sum(1 for c in checks if c["confirmed"])
    return {
        "asset": asset["name"],
        "checks": checks,
        "confirmed_count": confirmed_count,
        "total": len(checks),
        "all_confirmed": confirmed_count == len(checks),
    }


# ---------- 大宗商品（独立 30 份袖套，单品种上限 10 份） ----------

COMMODITY_NAMES = {"gold": "黄金", "silver": "白银", "copper": "铜"}


def _env_of_score(score: int) -> str:
    if score >= 3:
        return "强顺风"
    if score >= 1:
        return "顺风"
    if score >= -1:
        return "中性"
    return "逆风"


def compute_commodities(series: dict[str, list]) -> list[dict]:
    """大宗商品外部环境与份数建议（V1：只用现有中美宏观信号推导，不新增数据源）。

    金/银：降息周期与实际利率（联邦基金利率-CPI）下行顺风；加息/实际利率上行逆风；
           萨姆规则触发对金偏顺风（避险），银叠加 PMI 方向（工业属性）。
    铜：US PMI 收缩回升、中国 M2 抬升、降息顺风；PMI 扩张回落、萨姆预警、加息逆风。
    """
    fed = series.get("us_fed_rate") or []
    cpi = series.get("us_cpi") or []
    pmi = series.get("us_pmi") or []
    unemp = series.get("us_unemployment") or []
    m2 = series.get("cn_m2") or []

    fed_ago = point_months_ago_strict(fed, 6) if len(fed) >= 2 else None
    fed_delta = fed[-1][1] - fed_ago[1] if fed_ago else None
    cpi_now = cpi[-1][1] if cpi else None
    cpi_ago = None
    if cpi:
        ago = point_months_ago_strict(cpi, 6)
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
        ago = point_months_ago_strict(m2, 3)
        if ago:
            m2_delta = m2[-1][1] - ago[1]

    gold_score = 0
    gold_reasons: list[str] = []
    if fed_delta is not None:
        if fed_delta <= -0.25:
            gold_score += 2
            gold_reasons.append(f"美联储近 6 月 {fed_delta:+.2f}pp，降息周期")
        elif fed_delta >= 0.25:
            gold_score -= 2
            gold_reasons.append(f"美联储近 6 月 {fed_delta:+.2f}pp，加息周期")
    if real_delta is not None:
        if real_delta <= -0.5:
            gold_score += 2
            gold_reasons.append(f"实际利率（联邦利率-CPI）近 6 月 {real_delta:+.2f}pp，下行")
        elif real_delta >= 0.5:
            gold_score -= 2
            gold_reasons.append(f"实际利率（联邦利率-CPI）近 6 月 {real_delta:+.2f}pp，上行")
    if sam:
        gold_score += 1
        gold_reasons.append("萨姆规则触发，避险需求偏顺风")
    if not gold_reasons:
        gold_reasons.append("利率与实际利率变化不显著")

    silver_score = gold_score
    silver_reasons = list(gold_reasons)
    if pmi_latest is not None:
        if pmi_latest < 50 and pmi_rising:
            silver_score += 1
            silver_reasons.append(f"美国 PMI {pmi_latest:.1f} 收缩回升，工业属性顺风")
        elif pmi_latest > 50 and not pmi_rising:
            silver_score -= 1
            silver_reasons.append(f"美国 PMI {pmi_latest:.1f} 扩张回落，工业属性逆风")

    copper_score = 0
    copper_reasons: list[str] = []
    if pmi_latest is not None:
        if pmi_latest < 50 and pmi_rising:
            copper_score += 2
            copper_reasons.append(f"美国 PMI {pmi_latest:.1f} 收缩回升，需求见底")
        elif pmi_latest > 50 and not pmi_rising:
            copper_score -= 2
            copper_reasons.append(f"美国 PMI {pmi_latest:.1f} 扩张回落，需求见顶")
        elif pmi_rising:
            copper_score += 1
            copper_reasons.append(f"美国 PMI {pmi_latest:.1f} 环比上行，需求偏强")
    if m2_delta is not None:
        if m2_delta >= 0.3:
            copper_score += 2
            copper_reasons.append(f"中国 M2 同比 3 月 {m2_delta:+.1f}pp，流动性改善")
        elif m2_delta <= -0.3:
            copper_score -= 2
            copper_reasons.append(f"中国 M2 同比 3 月 {m2_delta:+.1f}pp，流动性收缩")
    if fed_delta is not None:
        if fed_delta <= -0.25:
            copper_score += 1
            copper_reasons.append("美联储降息，美元与融资成本偏顺风")
        elif fed_delta >= 0.25:
            copper_score -= 2
            copper_reasons.append("美联储加息，融资成本与需求逆风")
    if sam:
        copper_score -= 2
        copper_reasons.append("萨姆规则触发，衰退预期压制需求")
    if not copper_reasons:
        copper_reasons.append("PMI、M2 与利率信号均不显著")

    out: list[dict] = []
    for key, score, reasons in (
        ("gold", gold_score, gold_reasons),
        ("silver", silver_score, silver_reasons),
        ("copper", copper_score, copper_reasons),
    ):
        env = _env_of_score(score)
        out.append({
            "key": key,
            "name": COMMODITY_NAMES[key],
            "env": env,
            "score": score,
            "parts": COMMODITY_ENV_PARTS[env],
            "cap": COMMODITY_CAP,
            "reasons": reasons[:3],
        })
    return out


def compute_region(region: str, series: dict[str, list], assets: dict[str, dict],
                   confirmed_stage: str | None, body_miss_streak: int = 0,
                   body_holding: bool | None = None) -> dict | None:
    """计算某地区当前有效阶段；数据不足返回 None。

    鱼身持有迟滞（2026-12-16 决策，V4-B，见 docs/rule-variants-v4-hold.md）：
    - 三要素 3/3 齐备 → 进入/维持鱼身；
    - 已处于鱼身持有状态（body_holding=True）时，总分 ≥ +2 且三要素 ≥ 2/3 → 继续鱼身；
    - 否则退出鱼身，按 8 信号分数回落对应阶段。
    body_miss_streak / confirmed_stage 仅作旧调用签名兼容，不再参与降档判断；
    body_holding 为 None 时回退用 confirmed_stage == 鱼身 作为此前持有状态。
    """
    checks = us_checks(series) if region == "us" else cn_checks(series)
    if not checks:
        return None
    score = sum(c["score"] for c in checks if c["triggered"])
    score_stage, advice = verdict_of(score)
    body = body_confirm(series, assets, region)

    if body_holding is None:
        body_holding = confirmed_stage == STAGE_BODY
    prev_holding = bool(body_holding)
    if body is None:
        # 资产数据缺失：保持此前鱼身持有状态，不做进出
        holding = prev_holding
    elif body["all_confirmed"]:
        holding = True
    elif (prev_holding and score >= BODY_HOLD_MIN_SCORE
          and body["confirmed_count"] >= body["total"] - 1):
        holding = True
    else:
        holding = False

    if body and body["all_confirmed"]:
        stage = STAGE_BODY
        advice = ("鱼身主升确认：三要素齐备，属于历史上最值得持有的阶段；"
                  "后续紧盯量能与低点是否维持，任一要素走坏需重新评估")
    elif body is None and holding:
        stage = STAGE_BODY
        advice = ("鱼身持有期：资产数据暂缺，三要素今日未复核，维持此前鱼身判定"
                  "（冻结值，不会自动提示退出），待数据恢复后重新评估")
    elif holding:
        stage = STAGE_BODY
        advice = (f"鱼身持有期（三要素 {body['confirmed_count']}/{body['total']} 满足，"
                  f"8 信号总分 {score:+d}）：总分 ≥ +2 且三要素 ≥ 2/3，继续持有鱼身；"
                  "后续若不再满足则按当日 8 信号分数回落对应阶段")
    else:
        stage = score_stage

    if region == "us":
        advice = ("美国仅作外部环境输入：用于对中国指数仓位的联动判断"
                  "与大宗商品（金/银/铜）影响判断；美股建议长期持有，本策略不适用美股择时")

    return {
        "region": region,
        "stage": stage,
        "score": score,
        "score_stage": score_stage,
        "checks": checks,
        "body": body,
        "advice": advice,
        "observed": False,
        "body_holding": holding,
        "body_miss_streak": 0,
        "position_parts": STAGE_POSITION.get(stage),
    }


# ============================================================
# 四、状态机与邮件内容
# ============================================================

def divergence_lines(result: dict, indent: str = "") -> list[str]:
    """鱼身确认但 8 信号转负（≤ -1）：显式列出与量价确认相反的逆风项。"""
    body = result.get("body") or {}
    if not body.get("all_confirmed") or result.get("score", 0) > -1:
        return []
    headwinds = [c for c in result.get("checks") or []
                 if c["triggered"] and c["score"] < 0]
    lines = [
        f"{indent}⚠ 背离警示：鱼身确认但 8 信号总分 {result['score']:+d}"
        f"（{result['score_stage']}），宏观逆风与量价确认相反",
    ]
    if headwinds:
        detail = "；".join(f"{c['label']}：{c['detail']}" for c in headwinds)
        lines.append(f"{indent}  逆风项：{detail}")
    lines.append(
        f"{indent}  阶段与鱼身资格维持不变（仓位上限于 {TOTAL_PARTS}/30；"
        f"若受美国联动影响，实际建议持仓见下方说明）；逆风期不宜追高，紧盯三要素，"
        "一旦总分跌破 +2 或三要素低于 2/3 即退出鱼身"
    )
    return lines


def format_check_line(c: dict, indent: str = "  ") -> str:
    """8 信号单行；触发项在行尾附贡献分（+2 分 / -1 分），未触发项不计分。"""
    mark = "[触发]" if c["triggered"] else "[未触发]"
    score_text = f"（{c['score']:+d} 分）" if c["triggered"] else ""
    return f"{indent}{mark} {c['label']}：{c['detail']}{score_text}"


def format_result_lines(result: dict) -> list[str]:
    frozen = result.get("body") is None and result.get("stage") == STAGE_BODY
    head = f"当前判定：{result['stage']}（总分 {result['score']:+d}"
    if frozen:
        head += "，资产数据暂缺·鱼身冻结"
    lines = [head + "）"]
    for c in result["checks"]:
        if c["triggered"]:
            lines.append(format_check_line(c))
    body = result.get("body")
    if body:
        lines.append(f"鱼身三要素（{body['asset']}）：满足 {body['confirmed_count']}/{body['total']}")
        for c in body["checks"]:
            mark = "[满足]" if c["confirmed"] else "[未满足]"
            lines.append(f"  {mark} {c['label']}：{c['detail']}")
        # 与 App 宏观页的背离警示对齐：鱼身确认但 8 信号总分 ≤ -1
        if body["all_confirmed"]:
            lines.extend(divergence_lines(result))
    elif frozen:
        lines.append("鱼身三要素：资产数据缺失，今日未复核（维持此前鱼身判定，待数据恢复后重新评估）")
    else:
        lines.append("鱼身三要素：资产数据缺失，未计算")
    lines.append(f"建议：{result['advice']}")
    if result.get("region") == "us":
        lines.append("美股：建议长期持有，本策略不适用美股择时（美国档位仅作外部环境输入）")
    line = position_line(result)
    if line:
        lines.append(line)
    note = cross_note(result)
    if note:
        lines.append(note)
    return lines


def add_alert(alerts: list, region_key: str, short: str, kind: str,
              headline: str, lines: list[str]) -> None:
    alerts.append({
        "region_key": region_key,
        "short": short,
        "kind": kind,
        "headline": headline,
        "lines": lines,
    })


def process_region(region_key: str, label: str, result: dict, r: dict,
                   today: date, alerts: list, history: list) -> None:
    """按天推进单个地区的状态机；r 为 state['regions'][region_key]。"""
    if r.get("last_run_date") == today.isoformat():
        print(f"[{label}] 今日已处理过，跳过")
        return
    prev_score = r.get("latest_score")
    r["last_run_date"] = today.isoformat()
    r["latest_stage"] = result["stage"]
    r["latest_score"] = result["score"]
    # 鱼身持有状态（供次日 compute_region 判断迟滞退出）
    r["body_holding"] = bool(result.get("body_holding"))

    stage = result["stage"]
    score = result["score"]
    confirmed = r.get("confirmed")

    # 首次运行：建立基线，不发转换邮件，只发一封"监控已启动"
    if not confirmed:
        r.update({
            "confirmed": stage,
            "confirmed_since": today.isoformat(),
            "confirmed_score": score,
            "candidate": None,
            "candidate_count": 0,
            "candidate_since": None,
            "warning_for": None,
            "window_until": None,
            "window_week_sent": 0,
        })
        # 基线当天不补发强信号提醒，记录当前极端状态即可
        r["score_extreme_sign"] = extreme_sign_of(score) or None
        history.append({
            "date": today.isoformat(), "region": region_key,
            "from": None, "to": stage, "score": score, "event": "baseline",
        })
        add_alert(
            alerts, region_key,
            short=f"{label}已开始监控（{stage}）",
            kind="监控启动",
            headline=f"{label}当前阶段：{stage}",
            lines=format_result_lines(result) + [
                "这是后端第一次运行，已记录基线；之后阶段变化时会按 预警 -> 确认 -> 窗口复述 -> 窗口结束 的节奏提醒你。",
            ],
        )
        body_near_warning(region_key, label, result, r, today, alerts)
        frozen_warning(region_key, label, result, r, today, alerts)
        return

    confirmed_since = date.fromisoformat(r["confirmed_since"])
    window_until = date.fromisoformat(r["window_until"]) if r.get("window_until") else None
    transition_today = False

    if stage == confirmed:
        r["candidate"] = None
        r["candidate_count"] = 0
        r["candidate_since"] = None
        r["warning_for"] = None

        # 窗口内提醒（按阈值推进，错过一天也能补发）：中点复述 1 次 + 到期窗口结束
        if window_until and today > window_until:
            r["window_until"] = None  # 窗口已过期（如长期未运行），清理
        elif window_until:
            sent = int(r.get("window_week_sent") or 0)
            days = (today - confirmed_since).days
            while sent < len(RESTATE_THRESHOLDS) and days >= RESTATE_THRESHOLDS[sent]:
                pos = position_line(result)
                note = cross_note(result)
                if sent == len(RESTATE_THRESHOLDS) - 1:
                    add_alert(
                        alerts, region_key,
                        short=f"{label} {stage}（第4周）",
                        kind="窗口结束",
                        headline=f"{label}转换窗口结束：仍处于 {stage}",
                        lines=[
                            f"自 {r['confirmed_since']} 确认转换，当前仍为 {stage}"
                            f"（最新总分 {score:+d}）。",
                            f"建议：{result['advice']}",
                            *([pos] if pos else []),
                            *([note] if note else []),
                            "窗口期结束后不再重复提醒；下一次提醒取决于阶段是否再次变化。",
                        ],
                    )
                else:
                    # 中点复述只报阶段 / 总分 / 持仓，不再罗列信号明细
                    weeks = RESTATE_THRESHOLDS[sent] // 7
                    add_alert(
                        alerts, region_key,
                        short=f"{label} {stage}（转换已 {weeks} 周）",
                        kind="窗口复述",
                        headline=f"{label}仍处于 {stage}（转换已 {weeks} 周）",
                        lines=[
                            f"自 {r['confirmed_since']} 确认转换，最新总分 {score:+d}"
                            + (f"，{pos}" if pos else "") + "。",
                            *([note] if note else []),
                            f"窗口至 {window_until.isoformat()} 结束；期间阶段若变化会另行提醒。",
                        ],
                    )
                sent += 1
            r["window_week_sent"] = sent
            if days > WINDOW_DAYS:
                r["window_until"] = None
    else:
        # 候选阶段推进
        if r.get("candidate") == stage:
            r["candidate_count"] = int(r.get("candidate_count") or 0) + 1
        else:
            r["candidate"] = stage
            r["candidate_count"] = 1
            r["candidate_since"] = today.isoformat()
            r["warning_for"] = None

        # 首次出现候选：发预警（每个候选周期只发一次）
        if r.get("warning_for") != stage:
            r["warning_for"] = stage
            add_alert(
                alerts, region_key,
                short=f"{label}预警 {confirmed}→{stage}",
                kind="转换预警",
                headline=f"{label}可能切换：{confirmed} → {stage}",
                lines=format_result_lines(result) + [
                    "动作口径：预警首日即按新阶段建议份数执行（上方的建议持仓已生效）；"
                    f"若候选在 {CONFIRM_DAYS} 天内撤回，次日恢复原确认档位。",
                    f"状态需连续 {CONFIRM_DAYS} 天保持一致才会正式确认（用于存档与复盘）；"
                    f"今天是第 {r['candidate_count']}/{CONFIRM_DAYS} 天。",
                ],
            )

        # 连续确认 -> 正式切换并开启窗口
        if int(r.get("candidate_count") or 0) >= CONFIRM_DAYS:
            old = confirmed
            until = today + timedelta(days=WINDOW_DAYS)
            r.update({
                "confirmed": stage,
                "confirmed_since": today.isoformat(),
                "confirmed_score": score,
                "candidate": None,
                "candidate_count": 0,
                "candidate_since": None,
                "warning_for": None,
                "window_until": until.isoformat(),
                "window_week_sent": 0,
            })
            history.append({
                "date": today.isoformat(), "region": region_key,
                "from": old, "to": stage, "score": score, "event": "confirm",
            })
            transition_today = True
            # 确认邮件按切换后的阶段展示（建议份数在预警首日已按新阶段执行）
            confirm_result = result
            # 中国侧：确认邮件按切换后的阶段重新计算美国联动（只改建议仓位）
            if region_key == "cn":
                us_stage = result.get("cross_us_stage")
                confirm_result["cross_us_stage"] = us_stage
                confirm_result["cross_delta"] = cross_delta_for(us_stage, stage)
            add_alert(
                alerts, region_key,
                short=f"{label}转换 {old}→{stage}",
                kind="转换确认",
                headline=f"{label}转换确认：{old} → {stage}",
                lines=format_result_lines(confirm_result) + [
                    f"已连续 {CONFIRM_DAYS} 天确认，转换窗口开启：2 周后复述一次，"
                    f"窗口到期时确认结束（至 {until.isoformat()}）。",
                ],
            )

    # 鱼身三要素 2/3 预警（与阶段预警独立，每 7 天最多一次）
    if not transition_today:
        body_near_warning(region_key, label, result, r, today, alerts)

    # 8 信号极端共振（±SCORE_EXTREME）-> 强信号提醒（提前指标，每段行情只发一次）
    score_extreme_warning(region_key, label, result, r, today, alerts, prev_score)

    # 资产数据缺失且仍在鱼身持有 -> 当日冻结警示（同一轮连续冻结只在首日发）
    frozen_warning(region_key, label, result, r, today, alerts)


def extreme_sign_of(score) -> int:
    """+1 / -1 表示得分处于正向 / 负向极端，0 表示未达阈值。"""
    if not isinstance(score, int):
        return 0
    if score >= SCORE_EXTREME:
        return 1
    if score <= -SCORE_EXTREME:
        return -1
    return 0


def score_extreme_warning(region_key: str, label: str, result: dict, r: dict,
                          today: date, alerts: list, prev_score) -> None:
    """8 信号总分达到 ±SCORE_EXTREME 时提醒：多信号共振属提前指标。

    与阶段状态机独立：阶段转换提醒仍按 预警→确认→复述 的节奏；
    本提醒处理"阶段不变、但强度继续强化"的场景（如已鱼头区域 +2 → +5）。
    同一段极端行情（符号不变）只发一次，回落至阈值内即重置，再次冲上会再提醒。
    """
    score = result["score"]
    sign = extreme_sign_of(score)
    if sign == 0:
        r["score_extreme_sign"] = None
        r["score_extreme_since"] = None
        return
    if "score_extreme_sign" not in r:
        # 功能上线后的首次运行：按上次分数推断是否已在同一段行情内，避免补发历史提醒
        r["score_extreme_sign"] = extreme_sign_of(prev_score) or None
    if r.get("score_extreme_sign") == sign:
        return
    r["score_extreme_sign"] = sign
    r["score_extreme_since"] = today.isoformat()

    direction = "正向" if sign > 0 else "负向"
    lines = [f"当前判定：{result['stage']}（总分 {score:+d}）"]
    for c in result["checks"]:
        if c["triggered"]:
            lines.append(format_check_line(c))
    body = result.get("body")
    if body:
        lines.append(f"鱼身三要素（{body['asset']}）：满足 {body['confirmed_count']}/{body['total']}")
    if sign > 0:
        lines.append("强信号含义：多项底部信号共振，属提前指标——周期大概率处在 "
                     "中性 → 偏鱼头 → 鱼头区域 的推进通道中，下一步观察鱼身三要素能否齐备"
                     "（齐备后走鱼身确认流程）。")
    else:
        lines.append("强信号含义：多项顶部信号共振，属提前指标——周期大概率处在 "
                     "偏鱼尾 → 鱼尾风险区 的下行通道中，需警惕提前进入防守状态。")
    lines.append("建议：强信号是提前量而非确认，持仓纪律不变——仍按当前阶段上限执行，"
                 "不因共振提前重仓或清仓；阶段预警首日即按新阶段份数执行。")
    line = position_line(result)
    if line:
        lines.append(line)
    note = cross_note(result)
    if note:
        lines.append(note)
    add_alert(
        alerts, region_key,
        short=f"{label}强信号 {direction}共振（{score:+d}）",
        kind="强信号",
        headline=f"{label}强信号预警：总分 {score:+d}，"
                 f"{'底部' if sign > 0 else '顶部'}信号共振",
        lines=lines,
    )


def body_near_warning(region_key: str, label: str, result: dict, r: dict,
                      today: date, alerts: list) -> None:
    body = result.get("body")
    if not body or body["all_confirmed"]:
        return
    if r.get("confirmed") == STAGE_BODY or result["stage"] == STAGE_BODY:
        return
    if body["confirmed_count"] != body["total"] - 1:
        return
    last = r.get("body_near_last")
    if last and (today - date.fromisoformat(last)).days < 7:
        return
    r["body_near_last"] = today.isoformat()
    lines = [f"鱼身三要素（{body['asset']}）：满足 {body['confirmed_count']}/{body['total']}"]
    for c in body["checks"]:
        mark = "[满足]" if c["confirmed"] else "[未满足]"
        lines.append(f"  {mark} {c['label']}：{c['detail']}")
    missing = "、".join(c["label"] for c in body["checks"] if not c["confirmed"])
    lines.append(f"距鱼身只差 1 项：「{missing}」")
    lines.append("建议：紧盯该项的周度变化；三项齐备当天即按鱼身满仓执行；"
                 "进入鱼身后，总分 ≥ +2 且三要素 ≥ 2/3 将继续持有鱼身（不满足则按分数回落），"
                 "状态连续 3 天一致仅用于存档与确认提醒。")
    pos = result_position_text(result)
    if pos:
        lines.append(f"当前阶段（{result['stage']}）建议持仓：{pos}")
    note = cross_note(result)
    if note:
        lines.append(note)
    add_alert(
        alerts, region_key,
        short=f"{label}鱼身预警 2/3",
        kind="鱼身预警",
        headline=f"{label}鱼身预警：三要素已满足 2/3",
        lines=lines,
    )


def frozen_warning(region_key: str, label: str, result: dict, r: dict,
                   today: date, alerts: list) -> None:
    """鱼身冻结警示（2026-12-21 方案 P0-1）：资产数据缺失导致鱼身冻结时当日即报。

    触发：该地区 body 为 None（资产日线缺失）且仍判鱼身（维持此前持有状态）。
    同一轮连续冻结只在首日提醒一次（r["frozen_since"]）；恢复后清零，再次冻结重新提醒。
    不改任何判定 / 建议份数；长期缺失由「数据管道异常」按原节奏复述。
    """
    frozen = result.get("body") is None and result.get("stage") == STAGE_BODY
    if not frozen:
        r["frozen_since"] = None
        return
    if r.get("frozen_since"):
        return
    r["frozen_since"] = today.isoformat()

    score = result["score"]
    parts = effective_parts(result)
    lines = [f"今日{ASSET_FAILED_LABELS.get(region_key, '参考资产日线')}抓取失败，鱼身三要素今日未复核。"]
    if parts is not None:
        lines.append(
            f"系统按冻结规则维持此前鱼身判定：当前显示的「{result['stage']}」与「建议 {parts}/{TOTAL_PARTS} 份」"
            "是缺失前的维持值（冻结值），不是今天复核后的结论。")
    else:
        lines.append(
            f"系统按冻结规则维持此前鱼身判定：当前显示的「{result['stage']}」"
            "是缺失前的维持值（冻结值），不是今天复核后的结论。")
    lines.append(f"8 信号今日仍可计算：总分 {score:+d}（{result.get('score_stage') or ''}）。")
    for c in result.get("checks") or []:
        if c.get("triggered"):
            lines.append(format_check_line(c))
    if region_key == "cn":
        lines.append("危机观察今日同步暂停：它和鱼身三要素用的是同一份沪深300日线，急跌提醒今天也会缺失。")
        if parts is not None and parts >= 24:
            lines.append(
                "若你确认市场正在急跌：按《危机应急手册》第 1 步（当前 24~30/30），"
                "首日先降到 ≤ 15/30；强平链继续扩散再降到 ≤ 9/30（第 0 步先判类型）。")
    lines.append("数据恢复后次日自动重新复核并按正常规则判定；连续缺失期间「数据管道异常」仍按原节奏提醒。"
                 "请手动确认行情。")
    add_alert(
        alerts, region_key,
        short=f"{label}鱼身冻结（资产数据缺失）",
        kind="鱼身冻结",
        headline=f"{label}鱼身冻结：资产数据缺失，三要素今日未复核（维持此前鱼身，非今日复核结论）",
        lines=lines,
    )


def update_source_health(state: dict, failed: list, today: date, alerts: list) -> None:
    """数据源连续失败跟踪：连续 ≥SOURCE_ALERT_DAYS 天失败时发"数据管道异常"提醒，
    持续失败期间每 SOURCE_REMIND_DAYS 天复提醒一次；全部恢复正常后计数清零。"""
    health = state.setdefault("source_health", {})
    if health.get("last_date") != today.isoformat():
        health["last_date"] = today.isoformat()
        if failed:
            health["streak"] = int(health.get("streak") or 0) + 1
            health["failed"] = sorted(set(failed))
        else:
            health["streak"] = 0
            health["failed"] = []
            health["last_alert_date"] = None

    streak = int(health.get("streak") or 0)
    if streak < SOURCE_ALERT_DAYS:
        return
    last_alert = health.get("last_alert_date")
    if last_alert and (today - date.fromisoformat(last_alert)).days < SOURCE_REMIND_DAYS:
        return

    health["last_alert_date"] = today.isoformat()
    sources = "、".join(health.get("failed") or sorted(set(failed)))
    add_alert(
        alerts, "source",
        short=f"数据管道异常（连续{streak}天）",
        kind="数据异常",
        headline=f"数据管道异常：已连续 {streak} 天抓取失败",
        lines=[
            f"失败源：{sources}",
            "影响：相关信号当日被跳过，判定分数会向中性偏移；"
            "资产日线失败时鱼身三要素无法复核——已持有鱼身的地区按冻结规则维持缺失前判定"
            "（不会自动提示退出，冻结首日另有【鱼身冻结】提醒）。",
            f"持续失败期间每 {SOURCE_REMIND_DAYS} 天提醒一次，恢复后自动停止；"
            "连续多日失败请检查抓取接口（数据源改版或限流）。",
            "建议：异常期间判定可靠性下降，不宜仅凭当日结论操作；"
            "恢复后自动回到正常节奏。",
        ],
    )


def is_report_week(monday: date) -> bool:
    """按 REPORT_CADENCE 判断某个周一所在周是否为固定报告周。"""
    if REPORT_CADENCE == "monthly":
        return monday.day <= 7  # 当月第一个周一
    return ((monday - REPORT_ANCHOR).days // 7) % 2 == 0


def periodic_report(state: dict, results: dict, history: list,
                    today: date, alerts: list) -> None:
    """固定节奏心跳报告（默认每两周，可切每月）：报告周内第一次成功运行时发送
    （通常是周一早上），周一被 GitHub 丢弃则顺延到本周下一成功日，确保必达。"""
    week_start = today - timedelta(days=today.weekday())
    if not is_report_week(week_start):
        return
    last = state.get("last_report_week") or state.get("last_weekly_report")
    if last == week_start.isoformat():
        return
    state["last_report_week"] = week_start.isoformat()
    state.pop("last_weekly_report", None)
    try:
        period_start = date.fromisoformat(last) if last else week_start
    except ValueError:
        period_start = week_start

    regions_state = state.get("regions") or {}
    lines: list[str] = []
    for key, label in REGIONS:
        res = results.get(key)
        r = regions_state.get(key) or {}
        display = "美国（外部环境）" if key == "us" else label
        if not res:
            lines.append("")
            lines.append(f"■ {display}：本次数据不足，未能计算")
            continue
        body = res.get("body")
        frozen = body is None and res.get("stage") == STAGE_BODY
        head = f"■ {display}：{res['stage']}（总分 {res['score']:+d}）"
        if frozen:
            head += "｜资产数据暂缺·鱼身冻结（三要素未复核）"
        lines.append("")
        lines.append(head)
        prev_score = r.get("week_score")
        if isinstance(prev_score, int):
            lines.append(f"  总分环比：{prev_score:+d} → {res['score']:+d}"
                         f"（{res['score'] - prev_score:+d}）")
        for c in res.get("checks") or []:
            lines.append(format_check_line(c))
        if body:
            lines.append(f"  鱼身三要素（{body['asset']}）：满足"
                         f" {body['confirmed_count']}/{body['total']}")
            for c in body["checks"]:
                mark = "[满足]" if c["confirmed"] else "[未满足]"
                lines.append(f"    {mark} {c['label']}：{c['detail']}")
            # 与 App 对齐：鱼身确认但 8 信号总分 ≤ -1 时提示背离并列出逆风项
            if body["all_confirmed"]:
                lines.extend(divergence_lines(res, indent="  "))
        elif frozen:
            lines.append("  鱼身三要素：资产数据缺失，今日未复核（鱼身判定冻结在缺失前状态，不会自动提示退出）")
        else:
            lines.append("  鱼身三要素：资产数据缺失，未计算")
        prev_body = r.get("week_body")
        if isinstance(prev_body, int):
            cur_txt = (f"{body['confirmed_count']}/{body['total']}" if body
                       else ("冻结未复核" if frozen else "本次未计算"))
            lines.append(f"  三要素环比：{prev_body}/3 → {cur_txt}")
        state_line = f"  已确认阶段：{r.get('confirmed')}（自 {r.get('confirmed_since')}）"
        if r.get("window_until"):
            state_line += f"，转换窗口至 {r['window_until']}"
        lines.append(state_line)
        if r.get("candidate") and int(r.get("candidate_count") or 0) > 0:
            lines.append(f"  进行中候选：{r['candidate']}"
                         f"（{r['candidate_count']}/{CONFIRM_DAYS} 天）")
        line = position_line(res)
        if line:
            if frozen:
                line += "（冻结值，非今日复核）"
            lines.append(f"  {line}")
        note = cross_note(res)
        if note:
            lines.append(f"  {note}")
        lines.append(f"  建议：{res['advice']}")
        # 存快照，供下期报告做环比
        r["week_score"] = res["score"]
        r["week_body"] = body["confirmed_count"] if body else None

    comms = results.get("commodities") or []
    if comms:
        lines.append("")
        lines.append(f"■ 大宗商品（独立 {COMMODITY_SLEEVE} 份袖套，单品种上限 {COMMODITY_CAP} 份；"
                     "回测未过可靠性门槛，份数为环境参考、不是建议仓位）")
        for c in comms:
            lines.append(f"  {c['name']}：{c['env']}（{c['score']:+d} 分）· "
                         f"环境参考 {c['parts']}/{COMMODITY_CAP} 份；理由：{'；'.join(c['reasons'])}")
        lines.append("  美股：建议长期持有，本策略不适用美股择时（美国档位仅作外部环境输入）。")

    names = {"cn": "中国", "us": "美国"}
    recent_confirms = [h for h in history if h.get("event") == "confirm"][-5:]
    if recent_confirms:
        lines.append("")
        lines.append(f"最近 {len(recent_confirms)} 次转换：")
        for h in reversed(recent_confirms):
            score_note = f"（{h['score']:+d} 分）" if isinstance(h.get("score"), int) else ""
            lines.append(f"  {h.get('date')} {names.get(h.get('region'), h.get('region'))}："
                         f"{h.get('from')} → {h.get('to')}{score_note}")

    period_events = [
        h for h in history
        if h.get("event") == "confirm" and str(h.get("date", "")) >= period_start.isoformat()
    ]
    if period_events:
        lines.append("")
        lines.append("自上期报告以来确认的转换：" if last else "本期已确认的转换：")
        for h in period_events:
            lines.append(f"  {names.get(h.get('region'), h.get('region'))}："
                         f"{h.get('from')} → {h.get('to')}（{h.get('date')}）")

    health = state.get("source_health") or {}
    streak = int(health.get("streak") or 0)
    lines.append("")
    if streak > 0:
        lines.append(f"数据源状态：连续 {streak} 天部分失败"
                     f"（{'、'.join(health.get('failed') or [])}）")
    else:
        lines.append("数据源状态：全部正常")
    if REPORT_CADENCE == "biweekly":
        cadence_txt = "每两周（隔周周一）"
        miss_txt = "若连续两周未收到"
        report_label = "半月"
    else:
        cadence_txt = "每月（第一个周一）"
        miss_txt = "若整月未收到"
        report_label = "每月"
    lines.append(f"本邮件{cadence_txt}发送一次，用于确认定时任务正常运行；"
                 f"{miss_txt}，请检查 GitHub Actions 运行记录。")

    add_alert(
        alerts, "system",
        short=f"{report_label}定期报告（{week_start.strftime('%m-%d')} 周）",
        kind="定期报告",
        headline=f"{report_label}定期报告：{week_start.isoformat()} 起状态确认",
        lines=lines,
    )


def fetch_limit_down_count(data_date: date) -> int | None:
    """东财跌停池：返回 data_date 当日 A 股跌停家数（data.tc），失败返回 None。

    注意：该接口仅支持近期交易日（约最近 1 个月），更早日期会返回 0，
    不能用于长历史回测；实盘/观察期使用最近交易日日期可正常取到。
    """
    qs = ("?ut=7eea3edcaed734bea9cbfc24409ed989&dpt=wz.ztzt&Pageindex=0"
          f"&pagesize=500&sort=fund:asc&date={data_date.strftime('%Y%m%d')}")
    raw = http_get(EM_DTPOOL + qs)
    if not raw:
        return None
    try:
        data = (json.loads(raw) or {}).get("data") or {}
        tc = data.get("tc")
        if tc is None:
            return None
        return int(tc)
    except (TypeError, ValueError):
        return None


def fetch_margin_change(ref_date: date) -> dict | None:
    """东财两融余额（RPTA_RZRQ_LSHJ）：取 <= ref_date 的最新一日及前一日。

    返回 {date, total(两融余额, 亿), delta(两融余额较前一日, 亿), rzjme(融资净买入, 亿)}；
    数据不足或接口失败返回 None。交易所两融数据通常收盘后晚间发布，可能滞后一个交易日。
    """
    qs = ("?reportName=RPTA_RZRQ_LSHJ&columns=DIM_DATE,RZYE,RQYE,RZJME"
          "&pageNumber=1&pageSize=10&sortColumns=DIM_DATE&sortTypes=-1&source=WEB&client=WEB")
    raw = http_get(DATACENTER + qs)
    if not raw:
        return None
    try:
        rows = ((json.loads(raw) or {}).get("result") or {}).get("data") or []
    except (TypeError, ValueError):
        return None
    parsed = []
    for row in rows:
        try:
            d = date.fromisoformat(str(row.get("DIM_DATE") or "")[:10])
            rzye = float(row.get("RZYE") or 0)
            rqye = float(row.get("RQYE") or 0)
            rzjme = float(row.get("RZJME")) if row.get("RZJME") is not None else None
        except (TypeError, ValueError):
            continue
        parsed.append((d, rzye + rqye, rzjme))
    parsed = [p for p in parsed if p[0] <= ref_date]
    if not parsed:
        return None
    latest = parsed[0]
    delta = (latest[1] - parsed[1][1]) / 1e8 if len(parsed) >= 2 else None
    return {
        "date": latest[0].isoformat(),
        "total": latest[1] / 1e8,
        "delta": delta,
        "rzjme": (latest[2] / 1e8) if latest[2] is not None else None,
    }


def clear_crisis_limit_down(cw: dict) -> None:
    cw["limit_down_latest"] = None
    cw["limit_down_latest_date"] = None
    cw["limit_down_peak"] = None
    cw["limit_down_peak_date"] = None


def update_crisis_limit_down(cw: dict, data_date: date) -> None:
    """观察期内记录每日跌停家数并维护本轮峰值（取不到时至多不更新）。"""
    count = fetch_limit_down_count(data_date)
    if count is None:
        print(f"[crisis] 跌停家数获取失败（{data_date.isoformat()}）")
        return
    ds = data_date.isoformat()
    cw["limit_down_latest"] = count
    cw["limit_down_latest_date"] = ds
    prev_peak = cw.get("limit_down_peak")
    if prev_peak is None or count > int(prev_peak):
        cw["limit_down_peak"] = count
        cw["limit_down_peak_date"] = ds


def crisis_metrics(assets: dict) -> dict | None:
    """沪深300 危机读数：最新收盘、单日 / 3 日累计涨跌、成交量 vs 前 20 日均量。

    资产数据不足（< 4 根）或最新收盘缺失返回 None。
    """
    points = ((assets.get("cn") or {}).get("points")) or []
    if len(points) < 4:
        return None
    last = to_float(points[-1].get("close"))
    prev = to_float(points[-2].get("close"))
    base3 = to_float(points[-4].get("close"))
    if last is None or prev is None or base3 is None or prev <= 0 or base3 <= 0:
        return None
    vol_ratio = None
    if len(points) >= 21:
        prev_vols = [to_float(p.get("volume")) for p in points[-21:-1]]
        prev_vols = [v for v in prev_vols if v is not None and v > 0]
        last_vol = to_float(points[-1].get("volume"))
        if prev_vols and last_vol is not None:
            avg = sum(prev_vols) / len(prev_vols)
            if avg > 0:
                vol_ratio = last_vol / avg
    try:
        data_date = datetime.fromtimestamp(int(points[-1]["time"]) / 1000, TZ).date()
    except (KeyError, TypeError, ValueError, OSError):
        return None
    return {
        "data_date": data_date,
        "close": last,
        "r1": last / prev - 1,
        "r3": last / base3 - 1,
        "vol_ratio": vol_ratio,
    }


def crisis_watch(state: dict, results: dict, assets: dict, alerts: list) -> None:
    """危机观察提醒（只提醒、不改仓；2026-12-16 方案 A，只从 main() 调用）。

    用沪深300 最新日线判断：单日涨跌 ≤ CRISIS_DAY_DROP 或 3 个交易日累计涨跌
    ≤ CRISIS_3D_DROP 时，发一封【危机观察】邮件，列出实际读数、当前系统建议与
    《危机应急手册》要点；不改评分 / 阶段 / 建议份数，也不写 history。
    邮件附带自动获取的读数：跌停家数（观察期内每日记录并追踪本轮峰值）与
    两融余额日变动（取 <= 数据日的最新披露）；抓取失败时降级为提示手动确认。

    幂等与节奏：同一根日线只评估一次（last_checked_date，覆盖周末 / 双定时重跑）；
    观察期内再次触发距上次提醒不足 CRISIS_REMIND_DAYS 天不发信；
    距最近一次触发满 CRISIS_RESET_DAYS 天无新触发则自动结束观察期（不发解除邮件）。
    """
    cw = state.setdefault("crisis_watch", {})
    metrics = crisis_metrics(assets)
    if metrics is None:
        print("[crisis] 沪深300 日线不足，跳过危机观察")
        return
    data_date: date = metrics["data_date"]
    checked = cw.get("last_checked_date")
    if checked and data_date <= date.fromisoformat(checked):
        return
    cw["last_checked_date"] = data_date.isoformat()

    r1, r3 = metrics["r1"], metrics["r3"]
    triggered = r1 <= CRISIS_DAY_DROP or r3 <= CRISIS_3D_DROP
    if not triggered:
        if cw.get("active") and cw.get("last_trigger_date"):
            days = (data_date - date.fromisoformat(cw["last_trigger_date"])).days
            if days >= CRISIS_RESET_DAYS:
                cw["active"] = False
                cw["since"] = None
                clear_crisis_limit_down(cw)
                print(f"[crisis] 距最近一次触发已 {days} 天无新触发，观察期结束")
            else:
                # 观察期内每日记录跌停家数并更新本轮峰值
                update_crisis_limit_down(cw, data_date)
        return

    was_active = bool(cw.get("active")) and bool(cw.get("since"))
    if not was_active:
        clear_crisis_limit_down(cw)
        cw["since"] = data_date.isoformat()
    cw["active"] = True
    cw["last_trigger_date"] = data_date.isoformat()
    update_crisis_limit_down(cw, data_date)

    last_alert = cw.get("last_alert_date")
    if last_alert and (data_date - date.fromisoformat(last_alert)).days < CRISIS_REMIND_DAYS:
        print(f"[crisis] 触发（单日 {r1:+.2%} / 3日 {r3:+.2%}），距上次提醒不足 "
              f"{CRISIS_REMIND_DAYS} 天，本轮不重复发信")
        return
    cw["last_alert_date"] = data_date.isoformat()

    cn = results.get("cn") or {}
    parts = effective_parts(cn) if cn else None
    stage = cn.get("stage") or "未知"
    score = cn.get("score")
    score_txt = f"（总分 {score:+d}）" if isinstance(score, int) else ""
    pos_txt = f"{parts}/{TOTAL_PARTS} 份" if parts is not None else "未知"
    vol_txt = (f"成交量为前 20 日均量的 {metrics['vol_ratio']:.1f} 倍"
               if metrics.get("vol_ratio") is not None else "成交量：量能数据不足")
    triggers = []
    if r1 <= CRISIS_DAY_DROP:
        triggers.append(f"单日 {r1:+.2%}")
    if r3 <= CRISIS_3D_DROP:
        triggers.append(f"3 日累计 {r3:+.2%}")
    trigger_txt = "、".join(triggers)
    round_txt = (f"本轮观察期自 {cw['since']} 开始，本次是再次触发复提醒"
                 if was_active else f"本轮观察期自 {cw['since']} 开始，本次为首日提醒")

    ld_latest = cw.get("limit_down_latest")
    if ld_latest is not None:
        peak = cw.get("limit_down_peak")
        peak_txt = (f"，本轮峰值 {peak} 家（{cw.get('limit_down_peak_date')}）"
                    if peak is not None else "")
        limit_line = (f"跌停家数：{ld_latest} 家（{cw.get('limit_down_latest_date') or data_date.isoformat()}）"
                      f"{peak_txt}")
    else:
        limit_line = "跌停家数：获取失败，请手动确认"
    margin = fetch_margin_change(data_date)
    if margin:
        delta = margin.get("delta")
        delta_txt = f"较前一交易日 {delta:+.1f} 亿" if delta is not None else "较前一交易日变动暂缺"
        rz = margin.get("rzjme")
        rz_txt = f"，融资净买入 {rz:+.1f} 亿" if rz is not None else ""
        margin_line = f"两融余额：{margin['total']:.1f} 亿，{delta_txt}{rz_txt}（{margin['date']}）"
    else:
        margin_line = "两融余额日变动：获取失败，请手动确认（App 宏观页有「融资余额」数据卡）"

    lines = [
        f"触发读数（沪深300，{data_date.isoformat()} 收盘）：收盘 {metrics['close']:.2f}，"
        f"{trigger_txt}；{vol_txt}。",
        f"只提醒、不改仓：系统评分、阶段与建议份数均未变化，当前仍为{stage}{score_txt}，"
        f"建议 {pos_txt}（联动规则照旧执行）。",
        "",
        "危机相关读数（自动获取）：",
        f"· {limit_line}",
        f"· {margin_line}",
        "",
        "《危机应急手册》四步（详见 docs/macro-methodology.md）：",
        "第 0 步 判类型（三问）：",
        "  ① 是不是被迫卖（杠杆强平 / 基金赎回 / 质押爆仓）？",
        "  ② 是一次性外部冲击，还是会持续的政策 / 基本面冲击？",
        "  ③ 政策端有没有开始动作（汇金、监管表态、平准基金）？",
        "第 1 步 减多少：",
        "  · 当前 ≤ 9/30（3 成及以下）：不动，等第 3 步回补信号；",
        "  · 当前 12~18/30（4~6 成）：确认是流动性危机 → 降到 ≤ 9/30；",
        "  · 当前 24~30/30（8 成~满仓）：首日先降到 ≤ 15/30；强平链继续扩散再降到 ≤ 9/30。",
        "第 2 步 怎么卖：",
        "  · 先卖流动性差 / 受强平链波及的（小微盘、高融资占比、高波动题材），宽基 ETF 最后卖；",
        "  · 早盘集合竞价或开盘半小时分 2~3 笔，别在跌停板排队卖；",
        "  · 不用杠杆、不借钱补仓。",
        "第 3 步 何时回补（四条满足两条）：",
        "  · 国家级救市动作（汇金 / 平准基金 / 监管表态）；",
        "  · 跌停家数自峰值明显回落；",
        "  · 大盘 5 个交易日不创新低；",
        "  · 系统阶段回到鱼头区域以上，或重新确认鱼身。回补节奏：每次约 1/3，分三次。",
        "",
        "仍需手动确认的读数（后端取不到）：汇金 / 监管表态等政策动作。",
        f"建议：先按第 0 步判断类型，再对照第 1 步看当前 {pos_txt} 对应的档位；"
        "系统本身不改仓，要不要动、动多少由你决定。",
        f"观察期：{round_txt}；期间再次触发每 {CRISIS_REMIND_DAYS} 天最多复提醒一次，"
        f"距最近一次触发满 {CRISIS_RESET_DAYS} 天无新触发自动结束，不另发解除邮件。",
    ]
    add_alert(
        alerts, "system",
        short=f"危机观察：沪深300 {trigger_txt}",
        kind="危机观察",
        headline=f"沪深300 {data_date.isoformat()} 收盘 {trigger_txt}（只提醒、不改仓）",
        lines=lines,
    )
    print(f"[crisis] 触发危机观察：{trigger_txt}，已加入本次提醒")


KIND_TAG = {
    "转换确认": "周期转换确认",
    "转换预警": "周期转换预警",
    "危机观察": "危机观察",
    "鱼身冻结": "鱼身冻结警示",
    "监控启动": "监控启动",
    "窗口复述": "窗口复述",
    "窗口结束": "转换窗口结束",
    "鱼身预警": "鱼身临界预警",
    "强信号": "强信号预警",
    "数据异常": "数据源异常",
    "定期报告": "定期报告",
}
# 一封邮件含多类提醒时，取优先级最高的类型作为主题标签
KIND_PRIORITY = ("转换确认", "转换预警", "危机观察", "鱼身冻结", "数据异常", "强信号",
                 "鱼身预警", "窗口结束", "窗口复述", "定期报告", "监控启动")


def build_email(alerts: list, results: dict[str, dict], failed: list[str]) -> tuple[str, str]:
    stamp = datetime.now(TZ).strftime("%Y-%m-%d %H:%M")

    # 主题：【投资助手·用途标签】本次各提醒摘要
    kinds = {a["kind"] for a in alerts}
    primary = next((k for k in KIND_PRIORITY if k in kinds), alerts[0]["kind"])
    tag = KIND_TAG.get(primary, primary)
    subject = f"[投资助手·{tag}] " + "；".join(a["short"] for a in alerts)

    snapshot: list[str] = []
    for key, label in REGIONS:
        res = results.get(key)
        if not res:
            continue
        body = res.get("body")
        frozen = body is None and res.get("stage") == STAGE_BODY
        if body:
            body_note = f"，鱼身三要素 {body['confirmed_count']}/{body['total']}"
        elif frozen:
            body_note = "，资产数据暂缺·鱼身冻结·三要素未复核"
        else:
            body_note = ""
        if key == "us":
            snapshot.append(f"美国（外部环境）：{res['stage']}"
                            f"（总分 {res['score']:+d}{body_note}；美股长期持有）")
            continue
        parts = effective_parts(res)
        pos_note = f"，建议 {parts}/{TOTAL_PARTS} 份" if parts is not None else ""
        if frozen and pos_note:
            pos_note += "（冻结值）"
        snapshot.append(f"{label}：{res['stage']}（总分 {res['score']:+d}{body_note}{pos_note}）")

    # ① 本次要点（主要信息在前）
    lines = [
        "投资助手 · 宏观周期提醒",
        f"生成时间：{stamp}（北京时间）",
        "",
        "========== 本次要点 ==========",
    ]
    for alert in alerts:
        lines.append(f"· {alert['short']}")
    if snapshot:
        lines.append("· 当前阶段：" + "；".join(s.replace("：", " ", 1) for s in snapshot))
    comms = results.get("commodities") or []
    if comms:
        lines.append("· 大宗商品（环境参考，非建议仓位）：" + "；".join(
            f"{c['name']} {c['env']} {c['parts']}/{COMMODITY_CAP} 份" for c in comms))
    # 跨市场联动只在发生实际调整时提示（美国 -> 中国）
    for key, _ in REGIONS:
        res = results.get(key)
        note = cross_note(res) if res else None
        if note:
            lines.append(f"· {note}")

    # ② 详细内容（分割线之后）
    lines.append("")
    lines.append("========== 详细内容 ==========")
    for alert in alerts:
        lines.append("")
        lines.append(f"【{alert['kind']}】{alert['headline']}")
        lines.extend(alert["lines"])

    # ③ 仅在有数据源异常时提示（监控快照、机制说明等重复信息不再出现）
    if failed:
        lines.append("")
        lines.append("本次数据源异常：" + "、".join(sorted(set(failed))))

    return subject[:120], "\n".join(lines)


def send_email(subject: str, body_text: str) -> None:
    host = (os.environ.get("SMTP_HOST") or "smtp.qq.com").strip()
    port = int(os.environ.get("SMTP_PORT") or "465")
    user = (os.environ.get("SMTP_USER") or "").strip()
    password = os.environ.get("SMTP_PASS") or ""
    mail_to = (os.environ.get("MAIL_TO") or user).strip()
    mail_from = (os.environ.get("MAIL_FROM") or user).strip()
    sender_name = os.environ.get("MAIL_NAME") or "investAssistant 周期提醒"

    if not user or not password or not mail_to:
        raise RuntimeError("缺少 SMTP_USER / SMTP_PASS / MAIL_TO 环境变量，无法发送邮件")

    msg = MIMEText(body_text, "plain", "utf-8")
    msg["Subject"] = Header(subject, "utf-8")
    msg["From"] = formataddr((str(Header(sender_name, "utf-8")), mail_from))
    msg["To"] = mail_to

    if port == 465:
        server = smtplib.SMTP_SSL(host, port, timeout=30, context=ssl.create_default_context())
    else:
        server = smtplib.SMTP(host, port, timeout=30)
        server.starttls(context=ssl.create_default_context())
    try:
        server.login(user, password)
        server.sendmail(mail_from, [mail_to], msg.as_string())
    finally:
        try:
            server.quit()
        except Exception:
            pass
    print(f"[mail] 已发送: {subject} -> {mail_to}")


# ============================================================
# 五、入口
# ============================================================

def load_json(path: Path, default):
    try:
        with open(path, "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return default


def save_json(path: Path, data) -> None:
    with open(path, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
        f.write("\n")


def visible_asset_close(points: list[dict], day: date) -> float | None:
    """严格时点：决策日 07:43 只能看到此前（< 当日 0 点）的最新收盘。"""
    cut = int(datetime(day.year, day.month, day.day, tzinfo=TZ).timestamp() * 1000)
    for p in reversed(points or []):
        if p.get("time", 0) < cut and p.get("close"):
            return float(p["close"])
    return None


def fetch_live_closes(assets: dict, today: date) -> dict[str, float]:
    """四个指数在决策日 07:43 可见的收盘（hs300 复用已拉取的日线，其余补拉腾讯/东财）。"""
    out: dict[str, float] = {}
    for code, name, tx, secid in LIVE_INDEXES:
        if code == "hs300":
            pts = ((assets.get("cn") or {}).get("points")) or []
        else:
            pts = _fresh_trades(fetch_tencent_kline(f"{TENCENT_KLINE}?param={tx},day,,,640,qfq", tx))
            if not pts:
                pts = _fresh_trades(fetch_em_kline(secid))
        c = visible_asset_close(pts or [], today)
        if c is not None:
            out[code] = round(c, 2)
        else:
            print(f"[live] {name} 收盘获取失败，本日该指数不写入", file=sys.stderr)
    return out


def update_live_track(results: dict, assets: dict, today: date) -> None:
    """实盘跟踪快照（供 App「历史统计」实盘跟踪区展示，独立于回测）。

    每个运行日写一条：date=决策日、parts=当日建议份数（含联动）、
    stage=当日阶段、close=决策时可用的沪深300最新收盘（严格取决策日前一交易日收盘）、
    closes=四个指数（hs300/zz500/zz1000/kc100）同一时点的可见收盘，
    holding=是否处于鱼身持有期（三要素未齐备但按迟滞规则继续持有）。
    App 端按相邻快照计算：区间指数涨跌 = close[i]/close[i-1] − 1，
    区间策略收益 = 前一条快照的 parts/30 × 区间指数涨跌（不含利息/股息/成本）。
    同日重跑覆盖当日记录（幂等）。
    """
    cn = results.get("cn") or {}
    parts = effective_parts(cn)
    points = ((assets.get("cn") or {}).get("points")) or []
    close = visible_asset_close(points, today)
    if parts is None or not cn.get("stage") or close is None:
        print("[live] 中国结果或沪深300收盘缺失，跳过实盘快照", file=sys.stderr)
        return
    closes = fetch_live_closes(assets, today)
    closes.setdefault("hs300", round(float(close), 2))
    data = load_json(LIVE_TRACK_PATH, {"updatedAt": None, "records": []})
    records = [r for r in (data.get("records") or []) if r.get("date") != today.isoformat()]
    records.append({
        "date": today.isoformat(),
        "parts": int(parts),
        "stage": cn.get("stage"),
        "close": round(float(close), 2),
        "closes": closes,
        "score": cn.get("score"),
        "holding": bool(cn.get("body_holding")),
    })
    records.sort(key=lambda r: r.get("date") or "")
    save_json(LIVE_TRACK_PATH, {
        "updatedAt": datetime.now(TZ).isoformat(timespec="seconds"),
        "records": records,
    })
    print(f"[live] 实盘快照 {today.isoformat()}：{cn.get('stage')} {parts}/30 份，"
          f"沪深300基准 {close}，四指数收盘 {closes}")


def run_test_email() -> int:
    now = datetime.now(TZ).strftime("%Y-%m-%d %H:%M")
    subject = "[投资助手] 邮件通道测试"
    body = (
        "如果你收到这封邮件，说明 GitHub Actions -> QQ 邮箱的 SMTP 通道配置正确。\n\n"
        f"发送时间：{now}（北京时间）\n"
        "收到后无需任何操作，等待每日 07:43（兜底 20:43）的周期监控即可。"
    )
    send_email(subject, body)
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="investAssistant 宏观周期提醒后端")
    parser.add_argument("--dry-run", action="store_true",
                        help="只抓取和计算，打印邮件内容；不发信、不写状态")
    parser.add_argument("--test-email", action="store_true",
                        help="发送一封测试邮件后退出")
    args = parser.parse_args()

    if args.test_email:
        return run_test_email()

    now = datetime.now(TZ)
    today = now.date()
    print(f"[run] {now.strftime('%Y-%m-%d %H:%M')}（北京时间） dry_run={args.dry_run}")

    state = load_json(STATE_PATH, {"version": 1, "regions": {}})
    history = load_json(HISTORY_PATH, [])
    regions_state = state.setdefault("regions", {})
    # 双定时兜底下，同日第二次运行若无事发生则不写状态（避免只改时间戳的空提交）
    state_snap = json.dumps({k: v for k, v in state.items() if k != "updated_at"},
                            sort_keys=True, ensure_ascii=False)
    history_snap = json.dumps(history, sort_keys=True, ensure_ascii=False)

    cn_series, cn_failed = fetch_cn_series()
    us_series, us_failed = fetch_us_series()
    series = {**cn_series, **us_series}
    assets, asset_failed = fetch_assets()
    failed = cn_failed + us_failed + asset_failed
    if failed:
        print(f"[warn] 数据源异常: {failed}", file=sys.stderr)

    results: dict[str, dict] = {}
    alerts: list[dict] = []
    for key, label in REGIONS:
        r = regions_state.setdefault(key, {})
        prev_holding = r.get("body_holding")
        if prev_holding is None:
            prev_holding = r.get("confirmed") == STAGE_BODY
        result = compute_region(key, series, assets, r.get("confirmed"),
                                int(r.get("body_miss_streak") or 0), bool(prev_holding))
        if result is None:
            print(f"[{label}] 评分数据不足，本次跳过（不修改状态）", file=sys.stderr)
            continue
        results[key] = result
        body = result.get("body")
        body_str = f"{body['confirmed_count']}/{body['total']}" if body else "无资产数据"
        print(f"[{label}] stage={result['stage']} score={result['score']:+d} body={body_str}")
    # 先算两地区结果，再应用跨市场联动（仅建议仓位；传昨日状态，候选 A 美国档位转好等确认），最后推进各区域状态机
    apply_cross_positions(results, regions_state)
    results["commodities"] = compute_commodities(series)
    for key, label in REGIONS:
        result = results.get(key)
        if result is None:
            continue
        r = regions_state.setdefault(key, {})
        process_region(key, label, result, r, today, alerts, history)

    update_source_health(state, failed, today, alerts)
    periodic_report(state, results, history, today, alerts)

    if not any(k in results for k in ("cn", "us")):
        print("[error] 中美评分均无法计算，视为本次运行失败", file=sys.stderr)
        return 1

    # 危机观察（只提醒、不改仓）：只从 main() 调用，回测脚本不经过
    crisis_watch(state, results, assets, alerts)

    history = history[-300:]
    state["version"] = 1
    state["updated_at"] = now.isoformat(timespec="seconds")

    if alerts:
        subject, body = build_email(alerts, results, failed)
        print("----- 邮件预览 -----")
        print(subject)
        print(body)
        print("-------------------")
        if not args.dry_run:
            send_email(subject, body)
    else:
        print("[run] 今日无需要提醒的事件")

    if args.dry_run:
        print("[run] dry-run 结束：未写状态、未发邮件")
        return 0

    new_state_snap = json.dumps({k: v for k, v in state.items() if k != "updated_at"},
                                sort_keys=True, ensure_ascii=False)
    new_history_snap = json.dumps(history, sort_keys=True, ensure_ascii=False)
    if new_state_snap == state_snap and new_history_snap == history_snap:
        print("[run] 状态无变化（今日已处理过），跳过写入")
        return 0

    update_live_track(results, assets, today)
    save_json(STATE_PATH, state)
    save_json(HISTORY_PATH, history)
    print("[run] 状态已写入")
    return 0


if __name__ == "__main__":
    sys.exit(main())
