package com.example.investassistant.ui.macro

/**
 * 「历史统计 · 系统可靠性」页面数据模型。
 *
 * 严格回测部分字段与 backend/export_reliability.py 导出的 assets/macro_history.json 一一对应；
 * 实盘跟踪部分对应 backend/live_track.json（由定时任务每日写入，App 运行时拉取）。
 * 口径：策略信号/阶段/建议份数按沪深300 + 宏观规则计算，只切换买入指数；
 * 策略日收益 = 前一日建议份数/30 × 所选指数当日涨跌，不含利息、股息、交易成本。
 */
data class ReliabilityData(
    val generatedAt: String? = null,
    val ruleVersion: String? = null,
    val start: String? = null,
    val end: String? = null,
    val days: Int = 0,
    /** 四个可切换指数各一套严格回测结果（沪深300 / 中证500 / 中证1000 / 科创100） */
    val indices: List<IndexBacktest>? = null
)

/** 单个指数的严格回测结果（每天按前一日建议份数持有该指数） */
data class IndexBacktest(
    val code: String = "",
    val name: String = "",
    val start: String? = null,
    val end: String? = null,
    val days: Int = 0,
    val overall: ReliabilitySummary? = null,
    val windows: List<ReliabilityWindow>? = null,
    val yearly: List<YearlyReturn>? = null,
    val daily: List<HistoryDailyPoint>? = null,
    val events: List<ChangeEvent>? = null,
    val reliability: ReliabilityStats? = null
)

/** 区间汇总指标（全期为 overall，分窗口见 ReliabilityWindow.summary） */
data class ReliabilitySummary(
    val stratRet: Double? = null,
    val idxRet: Double? = null,
    val excess: Double? = null,
    val annualized: Double? = null,
    val stratMdd: Double? = null,
    val idxMdd: Double? = null,
    val avgParts: Double? = null,
    val changes: Int? = null,
    val emptyRatio: Double? = null,
    val days: Int? = null
)

data class ReliabilityWindow(
    val id: String? = null,
    val label: String? = null,
    val start: String? = null,
    val end: String? = null,
    val summary: ReliabilitySummary? = null
)

data class YearlyReturn(
    val year: Int = 0,
    val stratRet: Double? = null,
    val idxRet: Double? = null
)

/** 逐日快照（d=日期，nav=策略净值，bench=所选指数净值，parts=建议份数，stage=阶段） */
data class HistoryDailyPoint(
    val d: String = "",
    val nav: Double = 1.0,
    val bench: Double = 1.0,
    val parts: Int = 0,
    val stage: String = ""
)

/** 调仓事件（按相邻快照建议份数变化识别；idx20/idx60 为之后 20/60 个交易日所选指数涨跌） */
data class ChangeEvent(
    val d: String? = null,
    val from: Int = 0,
    val to: Int = 0,
    val dir: String? = null,
    val stage: String? = null,
    val idx20: Double? = null,
    val idx60: Double? = null,
    val notice: String? = null
)

data class ReliabilityStats(
    val stageForward: List<StageForward>? = null,
    val bodyConfirms: BodyConfirms? = null,
    val changeForward: List<ChangeForward>? = null
)

data class StageForward(
    val stage: String? = null,
    val days: Int = 0,
    val avg20: Double? = null,
    val avg60: Double? = null,
    val win60: Double? = null
)

data class BodyConfirms(
    val n: Int = 0,
    val avgIdx20: Double? = null,
    val avgIdx60: Double? = null,
    val winIdx20: Double? = null,
    val winIdx60: Double? = null,
    val avgStrat20: Double? = null,
    val avgStrat60: Double? = null,
    val winStrat20: Double? = null,
    val winStrat60: Double? = null,
    val events: List<BodyConfirmEvent>? = null
)

data class BodyConfirmEvent(
    val d: String? = null,
    val idx20: Double? = null,
    val idx60: Double? = null,
    val strat20: Double? = null,
    val strat60: Double? = null
)

data class ChangeForward(
    val dir: String? = null,
    val label: String? = null,
    val n: Int = 0,
    val avgIdx20: Double? = null,
    val avgIdx60: Double? = null,
    val winIdx20: Double? = null,
    val winIdx60: Double? = null
)

// ============ 实盘跟踪 ============

/** backend/live_track.json 原始结构（定时任务每个运行日追加一条记录） */
data class LiveTrackFile(
    val updatedAt: String? = null,
    val records: List<LiveRecord>? = null
)

/**
 * 实盘快照：date=决策日，parts=当日建议份数，stage=当日阶段，
 * close=决策时可用的沪深300 最新收盘（即上一交易日收盘，旧字段保留兼容）；
 * closes=四个指数同一时点可见收盘（hs300/zz500/zz1000/kc100，2026-12-17 起写入）；
 * holding=是否处于鱼身持有期（三要素未齐备但按迟滞规则继续持有鱼身）。
 */
data class LiveRecord(
    val date: String? = null,
    val parts: Int = 0,
    val stage: String? = null,
    val close: Double? = null,
    val closes: Map<String, Double>? = null,
    val score: Int? = null,
    val holding: Boolean = false,
    /** 旧字段（2026-12-16 前 3 日观察期规则），仅兼容历史记录 */
    val observed: Boolean = false
)

/** 实盘跟踪中单个指数的收益序列与汇总指标 */
data class LiveIndexSeries(
    /** 逐日净值点（复用 HistoryDailyPoint 画图；至少 2 条该指数收盘记录才有收益） */
    val daily: List<HistoryDailyPoint> = emptyList(),
    val stratRet: Double? = null,
    val idxRet: Double? = null,
    val excess: Double? = null,
    val stratMdd: Double? = null,
    val idxMdd: Double? = null,
    val avgParts: Double? = null,
    val changes: Int = 0,
    val firstDate: String? = null,
    val lastDate: String? = null
)

/** 实盘跟踪区展示状态（由 MacroHistoryRepository 根据 LiveTrackFile 计算） */
data class LiveTrackState(
    val error: String? = null,
    val fromCache: Boolean = false,
    val updatedAt: String? = null,
    val records: List<LiveRecord> = emptyList(),
    /** key = 指数 code（hs300/zz500/zz1000/kc100），各指数按同一套建议份数计算 */
    val indices: Map<String, LiveIndexSeries> = emptyMap(),
    val firstDate: String? = null,
    val lastDate: String? = null,
    val latestParts: Int? = null,
    val latestStage: String? = null,
    val latestHolding: Boolean = false,
    val latestObserved: Boolean = false
)
