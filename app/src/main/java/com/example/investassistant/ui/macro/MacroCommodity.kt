package com.example.investassistant.ui.macro

import java.util.Locale

/**
 * 大宗商品袖套判定（与后端 compute_commodities 同步，改动需双向更新）。
 *
 * 独立于 A 股 30 份袖套单独核算：单品种上限 10 份；
 * 环境 -> 环境参考份数：强顺风 9 / 顺风 6 / 中性 3 / 逆风 1（区间 8~10 / 5~7 / 2~4 / 0~2 内微调）。
 *
 * V1 只使用现有中美宏观信号推导（不新增行情源）：
 * 金/银：降息周期与实际利率（联邦基金利率-CPI）下行顺风；加息/实际利率上行逆风；
 *        萨姆规则触发对金偏顺风（避险），银叠加美国 PMI 方向（工业属性）。
 * 铜：美国 PMI 收缩回升、中国 M2 抬升、降息顺风；PMI 扩张回落、萨姆预警、加息逆风。
 *
 * 2026-12-21 严格回放（docs/commodity-sleeve-backtest.md）：V1 未过可靠性门槛——金/银有正超额
 * （跑赢恒定 3 份与同均仓固定、三段为正）但回撤不更浅，铜无超额；份数仅作「环境参考」、不是建议仓位。
 * 规则未改；若要改规则，Kotlin 与后端 compute_commodities 需双向同步。
 */
const val COMMODITY_SLEEVE_PARTS = 30
const val COMMODITY_CAP_PARTS = 10

/** 单个大宗品种的外部环境与份数建议 */
data class CommodityAdvice(
    val key: String,
    val name: String,
    val env: String,
    val score: Int,
    val parts: Int,
    val cap: Int,
    val reasons: List<String>
)

private const val DAY_MS = 24 * 60 * 60 * 1000L

private val commodityEnvParts =
    mapOf("强顺风" to 9, "顺风" to 6, "中性" to 3, "逆风" to 1)

private fun envOfScore(score: Int): String = when {
    score >= 3 -> "强顺风"
    score >= 1 -> "顺风"
    score >= -1 -> "中性"
    else -> "逆风"
}

/** 严格取 months 个月前最近的一个点；历史不足返回 null（不做首点回退） */
private fun List<MacroPoint>.strictMonthsAgo(months: Int): MacroPoint? {
    if (isEmpty()) return null
    val target = last().time - months * 30L * DAY_MS
    return lastOrNull { it.time <= target }
}

private fun fmt2(v: Float): String = String.format(Locale.US, "%.1f", v)
private fun fmtSigned2(v: Float): String = String.format(Locale.US, "%+.2f", v)
private fun fmtSigned1(v: Float): String = String.format(Locale.US, "%+.1f", v)

/** 计算金/银/铜的外部环境与份数建议（顺序固定：金、银、铜） */
fun computeCommodities(data: MacroData): List<CommodityAdvice> {
    fun pts(key: String): List<MacroPoint> =
        data.series.firstOrNull { it.key == key }?.points.orEmpty()

    val fed = pts("us_fed_rate")
    val cpi = pts("us_cpi")
    val pmi = pts("us_pmi")
    val unemp = pts("us_unemployment")
    val m2 = pts("cn_m2")

    val fedAgo = if (fed.size >= 2) fed.strictMonthsAgo(6) else null
    val fedDelta = if (fedAgo != null) fed.last().value - fedAgo.value else null
    val cpiNow = cpi.lastOrNull()?.value
    val cpiAgo = cpi.strictMonthsAgo(6)?.value
    val realDelta =
        if (fedAgo != null && cpiNow != null && cpiAgo != null)
            (fed.last().value - cpiNow) - (fedAgo.value - cpiAgo) else null

    val sam = run {
        if (unemp.size < 16) return@run false
        val ma3 = (2 until unemp.size).map {
            (unemp[it].value + unemp[it - 1].value + unemp[it - 2].value) / 3f
        }
        val window = ma3.dropLast(3).takeLast(12)
        window.isNotEmpty() && ma3.last() - window.min() >= 0.5f
    }

    val pmiLatest = pmi.lastOrNull()?.value
    val pmiRising = pmi.size >= 2 && pmi.last().value > pmi[pmi.size - 2].value
    val m2Delta = m2.strictMonthsAgo(3)?.let { m2.last().value - it.value }

    // ---- 黄金：降息周期与实际利率下行顺风，萨姆触发偏顺风 ----
    var goldScore = 0
    val goldReasons = mutableListOf<String>()
    if (fedDelta != null) {
        if (fedDelta <= -0.25f) {
            goldScore += 2
            goldReasons += "美联储近 6 月 ${fmtSigned2(fedDelta)}pp，降息周期"
        } else if (fedDelta >= 0.25f) {
            goldScore -= 2
            goldReasons += "美联储近 6 月 ${fmtSigned2(fedDelta)}pp，加息周期"
        }
    }
    if (realDelta != null) {
        if (realDelta <= -0.5f) {
            goldScore += 2
            goldReasons += "实际利率（联邦利率-CPI）近 6 月 ${fmtSigned2(realDelta)}pp，下行"
        } else if (realDelta >= 0.5f) {
            goldScore -= 2
            goldReasons += "实际利率（联邦利率-CPI）近 6 月 ${fmtSigned2(realDelta)}pp，上行"
        }
    }
    if (sam) {
        goldScore += 1
        goldReasons += "萨姆规则触发，避险需求偏顺风"
    }
    if (goldReasons.isEmpty()) goldReasons += "利率与实际利率变化不显著"

    // ---- 白银：跟随黄金，叠加美国 PMI 方向（工业属性） ----
    var silverScore = goldScore
    val silverReasons = goldReasons.toMutableList()
    if (pmiLatest != null) {
        if (pmiLatest < 50f && pmiRising) {
            silverScore += 1
            silverReasons += "美国 PMI ${fmt2(pmiLatest)} 收缩回升，工业属性顺风"
        } else if (pmiLatest > 50f && !pmiRising) {
            silverScore -= 1
            silverReasons += "美国 PMI ${fmt2(pmiLatest)} 扩张回落，工业属性逆风"
        }
    }

    // ---- 铜：PMI 方向 + 中国 M2 流动性 + 美联储方向 - 萨姆衰退预警 ----
    var copperScore = 0
    val copperReasons = mutableListOf<String>()
    if (pmiLatest != null) {
        if (pmiLatest < 50f && pmiRising) {
            copperScore += 2
            copperReasons += "美国 PMI ${fmt2(pmiLatest)} 收缩回升，需求见底"
        } else if (pmiLatest > 50f && !pmiRising) {
            copperScore -= 2
            copperReasons += "美国 PMI ${fmt2(pmiLatest)} 扩张回落，需求见顶"
        } else if (pmiRising) {
            copperScore += 1
            copperReasons += "美国 PMI ${fmt2(pmiLatest)} 环比上行，需求偏强"
        }
    }
    if (m2Delta != null) {
        if (m2Delta >= 0.3f) {
            copperScore += 2
            copperReasons += "中国 M2 同比 3 月 ${fmtSigned1(m2Delta)}pp，流动性改善"
        } else if (m2Delta <= -0.3f) {
            copperScore -= 2
            copperReasons += "中国 M2 同比 3 月 ${fmtSigned1(m2Delta)}pp，流动性收缩"
        }
    }
    if (fedDelta != null) {
        if (fedDelta <= -0.25f) {
            copperScore += 1
            copperReasons += "美联储降息，美元与融资成本偏顺风"
        } else if (fedDelta >= 0.25f) {
            copperScore -= 2
            copperReasons += "美联储加息，融资成本与需求逆风"
        }
    }
    if (sam) {
        copperScore -= 2
        copperReasons += "萨姆规则触发，衰退预期压制需求"
    }
    if (copperReasons.isEmpty()) copperReasons += "PMI、M2 与利率信号均不显著"

    fun advice(key: String, name: String, score: Int, reasons: List<String>): CommodityAdvice {
        val env = envOfScore(score)
        return CommodityAdvice(
            key = key,
            name = name,
            env = env,
            score = score,
            parts = commodityEnvParts.getValue(env),
            cap = COMMODITY_CAP_PARTS,
            reasons = reasons.take(3)
        )
    }

    return listOf(
        advice("gold", "黄金", goldScore, goldReasons),
        advice("silver", "白银", silverScore, silverReasons),
        advice("copper", "铜", copperScore, copperReasons)
    )
}
