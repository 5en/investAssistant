package com.example.investassistant.ui.macro

import java.util.Locale

/** 一条周期信号的判定结果 */
data class SignalCheck(
    val label: String,
    val detail: String,
    val triggered: Boolean,
    val score: Int
)

/** 某个地区（美国/中国）的周期定位结果 */
data class RegionScore(
    val region: MacroRegion,
    val totalScore: Int,
    val verdict: String,
    val advice: String,
    val checks: List<SignalCheck>
)

private const val DAY_MS = 24 * 60 * 60 * 1000L

/** 计算美国/中国的鱼头鱼尾周期得分；数据不足时返回 null */
fun scoreRegion(data: MacroData, region: MacroRegion): RegionScore? {
    val checks = when (region) {
        MacroRegion.US -> usChecks(data)
        MacroRegion.CN -> cnChecks(data)
    }
    if (checks.isEmpty()) return null
    val total = checks.filter { it.triggered }.sumOf { it.score }
    val (verdict, advice) = verdictOf(total)
    return RegionScore(region, total, verdict, advice, checks)
}

private fun MacroData.seriesOf(key: String): MacroSeries? = series.firstOrNull { it.key == key }

/** 取 months 个月之前的最近一个数据点（无则取首点） */
private fun List<MacroPoint>.pointMonthsAgo(months: Int): MacroPoint? {
    if (isEmpty()) return null
    val target = last().time - months * 30L * DAY_MS
    return lastOrNull { it.time <= target } ?: firstOrNull()
}

private fun pct(v: Float): String = String.format(Locale.US, "%.1f", v)
private fun pp(v: Float): String = String.format(Locale.US, "%+.1f", v)

private fun usChecks(data: MacroData): List<SignalCheck> {
    val checks = mutableListOf<SignalCheck>()

    // 1) 政策利率方向（近 6 个月）
    data.seriesOf("us_fed_rate")?.points?.takeIf { it.size >= 2 }?.let { pts ->
        val latest = pts.last()
        val ago6 = pts.pointMonthsAgo(6)
        if (ago6 != null) {
            val delta = latest.value - ago6.value
            checks += SignalCheck(
                label = "降息周期（近 6 月降 ≥ 25bp）",
                detail = "近 6 月 ${pp(delta)}pp，当前 ${String.format(Locale.US, "%.2f", latest.value)}%",
                triggered = delta <= -0.25f,
                score = 2
            )
            checks += SignalCheck(
                label = "加息周期（近 6 月升 ≥ 25bp）",
                detail = "近 6 月 ${pp(delta)}pp",
                triggered = delta >= 0.25f,
                score = -2
            )
        }
    }

    // 2) PMI 位置与方向
    data.seriesOf("us_pmi")?.points?.takeIf { it.size >= 2 }?.let { pts ->
        val latest = pts.last().value
        val rising = pts.last().value > pts[pts.size - 2].value
        checks += SignalCheck(
            label = "PMI 收缩回升（<50 且环比上行）",
            detail = "当前 ${pct(latest)}，环比${if (rising) "回升" else "回落"}",
            triggered = latest < 50f && rising,
            score = 2
        )
        checks += SignalCheck(
            label = "PMI 扩张回落（>50 且环比下行）",
            detail = "当前 ${pct(latest)}，环比${if (rising) "回升" else "回落"}",
            triggered = latest > 50f && !rising,
            score = -2
        )
    }

    // 3) 失业率：萨姆规则 + 高位企稳
    data.seriesOf("us_unemployment")?.points?.takeIf { it.size >= 16 }?.let { pts ->
        val ma3 = mutableListOf<Float>()
        for (i in 2 until pts.size) {
            ma3.add((pts[i].value + pts[i - 1].value + pts[i - 2].value) / 3f)
        }
        val latestMa = ma3.last()
        val window = ma3.dropLast(3).takeLast(12)
        if (window.isNotEmpty()) {
            val rise = latestMa - window.min()
            checks += SignalCheck(
                label = "萨姆规则衰退预警（3 月均值较低点 +0.5pp）",
                detail = "较 12 月低点 ${pp(rise)}pp",
                triggered = rise >= 0.5f,
                score = -2
            )
        }
        val latest = pts.last()
        val recentMax = pts.filter { it.time >= latest.time - 365 * DAY_MS }.maxOf { it.value }
        checks += SignalCheck(
            label = "失业率高位企稳（自高点回落 ≥ 0.3pp）",
            detail = "当前 ${pct(latest.value)}%，近一年高点 ${pct(recentMax)}%",
            triggered = recentMax - latest.value >= 0.3f,
            score = 1
        )
    }

    // 4) 通胀约束
    data.seriesOf("us_cpi")?.points?.lastOrNull()?.let { latest ->
        checks += SignalCheck(
            label = "通胀高位（CPI 同比 > 3%）",
            detail = "最新 CPI 同比 ${pct(latest.value)}%",
            triggered = latest.value > 3f,
            score = -1
        )
    }
    return checks
}

private fun cnChecks(data: MacroData): List<SignalCheck> {
    val checks = mutableListOf<SignalCheck>()

    // 1) LPR 方向（近 6 个月）
    data.seriesOf("cn_lpr")?.points?.takeIf { it.size >= 2 }?.let { pts ->
        val latest = pts.last()
        val ago6 = pts.pointMonthsAgo(6)
        if (ago6 != null) {
            val delta = latest.value - ago6.value
            checks += SignalCheck(
                label = "LPR 下调（近 6 月 ≥ 10bp）",
                detail = "近 6 月 ${pp(delta * 100)}bp，1Y 当前 ${String.format(Locale.US, "%.2f", latest.value)}%",
                triggered = delta <= -0.10f,
                score = 2
            )
            checks += SignalCheck(
                label = "LPR 上调（近 6 月 ≥ 10bp）",
                detail = "近 6 月 ${pp(delta * 100)}bp",
                triggered = delta >= 0.10f,
                score = -2
            )
        }
    }

    // 2) 制造业 PMI 位置与方向
    data.seriesOf("cn_pmi_mfg")?.points?.takeIf { it.size >= 2 }?.let { pts ->
        val latest = pts.last().value
        val rising = pts.last().value > pts[pts.size - 2].value
        checks += SignalCheck(
            label = "PMI 收缩回升（<50 且环比上行）",
            detail = "当前 ${pct(latest)}，环比${if (rising) "回升" else "回落"}",
            triggered = latest < 50f && rising,
            score = 2
        )
        checks += SignalCheck(
            label = "PMI 扩张回落（>50 且环比下行）",
            detail = "当前 ${pct(latest)}，环比${if (rising) "回升" else "回落"}",
            triggered = latest > 50f && !rising,
            score = -2
        )
    }

    // 3) 流动性：M2 同比抬升
    data.seriesOf("cn_m2")?.points?.takeIf { it.size >= 2 }?.let { pts ->
        val latest = pts.last()
        val ago3 = pts.pointMonthsAgo(3)
        if (ago3 != null) {
            val delta = latest.value - ago3.value
            checks += SignalCheck(
                label = "流动性改善（M2 同比 3 月抬升 ≥ 0.3pp）",
                detail = "M2 同比 ${pct(latest.value)}%，较 3 月前 ${pp(delta)}pp",
                triggered = delta >= 0.3f,
                score = 1
            )
        }
    }

    // 4) 通胀约束
    data.seriesOf("cn_cpi")?.points?.lastOrNull()?.let { latest ->
        checks += SignalCheck(
            label = "通胀高位（CPI 同比 > 3%）",
            detail = "最新 CPI 同比 ${pct(latest.value)}%",
            triggered = latest.value > 3f,
            score = -1
        )
    }

    // 5) 就业（数据源可用时才出现，不可用时该条自动隐藏）
    data.seriesOf("cn_unemployment")?.points?.takeIf { it.size >= 2 }?.let { pts ->
        val latest = pts.last()
        val ago6 = pts.pointMonthsAgo(6)
        if (ago6 != null) {
            val delta = latest.value - ago6.value
            checks += SignalCheck(
                label = "就业改善（失业率近 6 月降 ≥ 0.2pp）",
                detail = "当前 ${pct(latest.value)}%，近 6 月 ${pp(delta)}pp",
                triggered = delta <= -0.2f,
                score = 1
            )
            checks += SignalCheck(
                label = "就业恶化（失业率近 6 月升 ≥ 0.3pp）",
                detail = "当前 ${pct(latest.value)}%，近 6 月 ${pp(delta)}pp",
                triggered = delta >= 0.3f,
                score = -1
            )
        }
    }
    return checks
}

private fun verdictOf(score: Int): Pair<String, String> = when {
    score >= 2 -> "鱼头区域" to "底部信号共振，宏观环境偏顺风：属于鱼头布局区，可考虑分批建仓，重点跟踪鱼身三要素是否齐备"
    score == 1 -> "偏鱼头" to "部分底部信号已出现：保持积极关注，分数升至 +2 进入鱼头区域后再提高参与度"
    score == 0 -> "中性" to "多空信号交织：以观望为主，等待分数或鱼身三要素给出明确方向"
    score == -1 -> "偏鱼尾" to "部分顶部信号已出现：注意控制仓位、避免追高，可逐步兑现浮盈"
    else -> "鱼尾风险区" to "景气见顶或紧缩压制，宏观环境偏逆风：以防御为主，耐心等待下一轮底部信号再布局"
}

/** 总资金分 30 份时，各阶段建议持仓份数：鱼身确认前上限 5 成，仅鱼身（三要素齐备）给满仓 */
fun suggestedPositionParts(stage: String): Int? = when (stage) {
    "鱼尾风险区" -> 0
    "偏鱼尾" -> 3
    "中性" -> 9
    "偏鱼头" -> 12
    "鱼头区域" -> 15
    "鱼身" -> 30
    else -> null
}

/**
 * 鱼身持有迟滞（与后端 BODY_HOLD_MIN_SCORE 同步，2026-12-16 决策 V4-B）：
 * 进入鱼身后，总分 ≥ +2 且三要素 ≥ 2/3 继续持有鱼身，否则退出并按 8 信号分数回落。
 */
const val BODY_HOLD_MIN_SCORE = 2

/**
 * 推进鱼身持有状态（与后端 compute_region 同步）：
 * - 三要素 3/3 齐备 → 进入/维持鱼身；
 * - 已持有鱼身且总分 ≥ +2、三要素 ≥ 2/3 → 继续持有；
 * - 否则退出鱼身。
 * @param prevHolding 上一交易日的鱼身持有状态（由本地持久化提供）
 */
fun nextBodyHolding(prevHolding: Boolean, totalCount: Int, confirmedCount: Int, score: Int): Boolean {
    if (totalCount <= 0) return prevHolding
    if (confirmedCount == totalCount) return true
    return prevHolding && score >= BODY_HOLD_MIN_SCORE && confirmedCount >= totalCount - 1
}

// 跨市场联动（仅美国 -> 中国；只影响建议仓位，不改评分/阶段）：
// 按美国档位分档：鱼身 +12、鱼头区域 +6、偏鱼头 0、中性 -6、偏鱼尾 -10、鱼尾风险区 -12；
// 对中国所有阶段生效（含鱼身）；
// 2026-12-14 决策：取消“中国鱼头区域及以上时负向扣减减半”，负向扣减对全部中国阶段一致
// （与后端 US_LINKAGE_HALF=False 同步，见 docs/rule-variants-2019_2026.md）；
// 中美同处鱼头区域时美国进入 6 成共振档（18/30）；
// 中国非鱼身阶段默认封顶 18/30，任一方鱼身三要素达 2/3（鱼身预警）时放宽至 8 成（24/30）。
const val CROSS_BODY_BONUS_PARTS = 12
const val CROSS_HEAD_BONUS_PARTS = 6
const val CROSS_NEUTRAL_CUT_PARTS = -6
const val CROSS_WEAK_CUT_PARTS = -10
const val CROSS_TAIL_CUT_PARTS = -12
const val DUAL_HEAD_POSITION_PARTS = 18
const val BODY_NEAR_POSITION_PARTS = 24

/** 美国档位 -> 中国建议仓位联动份数（与后端 cross_delta_for 同步；负向扣减不减半） */
fun crossDeltaFor(usStage: String?): Int = when (usStage) {
    "鱼身" -> CROSS_BODY_BONUS_PARTS
    "鱼头区域" -> CROSS_HEAD_BONUS_PARTS
    "中性" -> CROSS_NEUTRAL_CUT_PARTS
    "偏鱼尾" -> CROSS_WEAK_CUT_PARTS
    "鱼尾风险区" -> CROSS_TAIL_CUT_PARTS
    else -> 0
}

/** 与后端 CONFIRM_DAYS 同步：候选阶段连续一致天数（2026-12-21 候选 A「联动放宽等确认」） */
const val LINKAGE_CONFIRM_DAYS = 3

/**
 * 跨市场联动当日使用的美国档位（与后端 linkage_us_stage 同步，2026-12-21 候选 A「联动放宽等确认」）：
 * - 美国档位转好（联动 Δ 变大 → 中国份数上调）时，连续 3 天确认前仍用已确认档位；
 *   若今日是候选连续第 3 天（今日推进后即确认），确认当天起用最新档位；
 * - 美国档位转差（Δ 变小或不变）当日即用最新档位——只推迟加仓、从不推迟减仓。
 */
fun linkageUsStage(
    usLatest: String,
    confirmed: String,
    candidate: String?,
    candidateCount: Int
): String {
    if (usLatest == confirmed) return usLatest
    if (crossDeltaFor(usLatest) <= crossDeltaFor(confirmed)) return usLatest
    if (candidate == usLatest && candidateCount + 1 >= LINKAGE_CONFIRM_DAYS) return usLatest
    return confirmed
}
