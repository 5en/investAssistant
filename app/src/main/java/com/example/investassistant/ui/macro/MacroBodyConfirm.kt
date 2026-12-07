package com.example.investassistant.ui.macro

import java.util.Locale

/**
 * 鱼身（主升确认）判定：三要素同时满足即确认进入鱼身，为历史上最值得投资的阶段。
 *
 * ① 宽松启动：利率端已进入降息/下行周期（近 6 个月，一次标准降息即触发）
 *    美国：美联储利率 6 个月内降 ≥ 25bp
 *    中国：LPR 6 个月内降 ≥ 10bp，或 10Y 国债近 6 个月下行 ≥ 20bp
 * ② 低点抬高：最近两个摆动低点抬高、其后回调未跌破前低，且现价高于最新低点 ≥ 3%
 * ③ 放量上涨：近 20 日均量 ≥ 近 120 日均量 × 1.2，且近 20 日涨幅 ≥ +2%
 *
 * 参考资产：中国 = 沪深300，美国 = 标普500（日线收盘 + 成交量）。
 * 资产数据缺失时返回 null，由 UI 显示"资产数据不足"并回退到 8 信号分数结论。
 */
data class BodyConfirmCheck(
    val label: String,
    val detail: String,
    val confirmed: Boolean
)

data class BodyConfirm(
    val assetName: String,
    val checks: List<BodyConfirmCheck>
) {
    val confirmedCount: Int get() = checks.count { it.confirmed }
    val totalCount: Int get() = checks.size
    val allConfirmed: Boolean get() = confirmedCount == totalCount
}

private const val DAY_MS = 24 * 60 * 60 * 1000L

/** 计算某个地区的鱼身确认；参考资产缺失时返回 null */
fun confirmBodyPhase(data: MacroData, region: MacroRegion): BodyConfirm? {
    val asset = data.assets.firstOrNull { it.region == region } ?: return null
    val checks = listOf(
        easingCheck(data, region),
        higherLowCheck(asset),
        volumeUpCheck(asset)
    )
    return BodyConfirm(asset.name, checks)
}

// ============ ① 宽松启动 ============

private fun easingCheck(data: MacroData, region: MacroRegion): BodyConfirmCheck {
    val label = "宽松启动（利率下行周期）"
    return if (region == MacroRegion.US) {
        val pts = data.series.firstOrNull { it.key == "us_fed_rate" }?.points.orEmpty()
        val latest = pts.lastOrNull()
            ?: return BodyConfirmCheck(label, "美联储利率数据不足", false)
        val ago = pts.pointMonthsAgoStrict(6)
            ?: return BodyConfirmCheck(label, "美联储利率历史不足 6 个月", false)
        val delta = latest.value - ago.value
        BodyConfirmCheck(
            label,
            "美联储利率近 6 月 ${fmtSigned(delta, 2)}pp（当前 ${fmt(latest.value, 2)}%）",
            delta <= -0.25f
        )
    } else {
        val lprDelta = data.series.firstOrNull { it.key == "cn_lpr" }?.points
            ?.let { pts ->
                val latest = pts.lastOrNull() ?: return@let null
                val ago = pts.pointMonthsAgoStrict(6) ?: return@let null
                latest.value - ago.value
            }
        val bondDelta = data.series.firstOrNull { it.key == "cn_bond_10y" }?.points
            ?.let { pts ->
                val latest = pts.lastOrNull() ?: return@let null
                val ago = pts.pointMonthsAgoStrict(6) ?: return@let null
                latest.value - ago.value
            }
        if (lprDelta == null && bondDelta == null) {
            return BodyConfirmCheck(label, "利率数据不足", false)
        }
        val lprOk = lprDelta != null && lprDelta <= -0.10f
        val bondOk = bondDelta != null && bondDelta <= -0.20f
        val detail = buildString {
            append("LPR 近 6 月 ")
            append(if (lprDelta != null) "${fmtSigned(lprDelta * 100f, 0)}bp" else "数据不足")
            append(" · 10Y 国债近 6 月 ")
            append(if (bondDelta != null) "${fmtSigned(bondDelta * 100f, 0)}bp" else "数据不足")
        }
        BodyConfirmCheck(label, detail, lprOk || bondOk)
    }
}

/** 取 months 个月前最近的一个点；历史不足（找不到该时点之前的点）时返回 null，不做首点回退 */
private fun List<MacroPoint>.pointMonthsAgoStrict(months: Int): MacroPoint? {
    if (isEmpty()) return null
    val target = last().time - months * 30L * DAY_MS
    return lastOrNull { it.time <= target }
}

// ============ ② 低点抬高 ============

private fun higherLowCheck(asset: AssetTrend): BodyConfirmCheck {
    val label = "低点抬高（回调不破前低）"
    val pts = asset.points
    if (pts.size < 60) return BodyConfirmCheck(label, "历史数据不足", false)

    // 摆动低点：左右各 5 个交易日的局部最低收盘价
    val window = 5
    val swingIdx = mutableListOf<Int>()
    for (i in window until pts.size - window) {
        val v = pts[i].close
        var isLow = true
        for (j in i - window..i + window) {
            if (j != i && pts[j].close < v) {
                isLow = false
                break
            }
        }
        if (isLow) swingIdx += i
    }
    if (swingIdx.size < 2) {
        return BodyConfirmCheck(label, "未识别到足够的回调低点", false)
    }

    // 从最近往前取两个间隔 ≥10 个交易日的低点
    var lastIdx = -1
    var prevIdx = -1
    for (i in swingIdx.asReversed()) {
        if (lastIdx < 0) {
            lastIdx = i
        } else if (lastIdx - i >= 10) {
            prevIdx = i
            break
        }
    }
    if (prevIdx < 0) {
        return BodyConfirmCheck(label, "回调低点间隔过近，无法确认", false)
    }

    val prevLow = pts[prevIdx].close
    val lastLow = pts[lastIdx].close
    val current = pts.last().close
    val afterMin = pts.drop(lastIdx + 1).minOfOrNull { it.close }

    val higher = lastLow > prevLow * 1.001f
    val notBroken = afterMin == null || afterMin >= prevLow
    val aboveLast = current >= lastLow * 1.03f
    val detail = "低点 ${fmt(prevLow, 0)} → ${fmt(lastLow, 0)}" +
        "（${fmtSigned((lastLow / prevLow - 1f) * 100f, 1)}%），" +
        "现价较最新低点 ${fmtSigned((current / lastLow - 1f) * 100f, 1)}%"
    return BodyConfirmCheck(label, detail, higher && notBroken && aboveLast)
}

// ============ ③ 放量上涨 ============

private fun volumeUpCheck(asset: AssetTrend): BodyConfirmCheck {
    val label = "放量上涨（20 日量能/涨幅）"
    val pts = asset.points
    if (pts.size < 121) return BodyConfirmCheck(label, "历史数据不足 120 日", false)

    val vol20 = pts.takeLast(20).map { it.volume }.average().toFloat()
    val vol120 = pts.takeLast(120).map { it.volume }.average().toFloat()
    if (vol120 <= 0f) return BodyConfirmCheck(label, "成交量数据缺失", false)

    val ratio = vol20 / vol120
    val ret20 = pts.last().close / pts[pts.size - 21].close - 1f
    val pass = ratio >= 1.2f && ret20 >= 0.02f
    val detail = "20 日均量 ${fmt(ratio, 2)}× 120 日 · " +
        "20 日涨幅 ${fmtSigned(ret20 * 100f, 1)}%"
    return BodyConfirmCheck(label, detail, pass)
}

// ============ 工具 ============

private fun fmt(v: Float, decimals: Int): String =
    String.format(Locale.US, "%.${decimals}f", v)

private fun fmtSigned(v: Float, decimals: Int): String =
    String.format(Locale.US, "%+.${decimals}f", v)
