package com.example.investassistant.ui.macro

import java.util.Locale

/** 宏观指标所属地区 */
enum class MacroRegion { US, CN }

/** 单个数据点（time 为 epoch millis，label 用于坐标轴展示） */
data class MacroPoint(
    val time: Long,
    val label: String,
    val value: Float
)

/**
 * 一条宏观指标时间序列（points 按时间升序）。
 *
 * @param secondaryPoints 可选第二条线；[bandStyle] 为 true 时作为区间下限（如美联储目标利率下限）
 * @param stepLine 阶梯线（利率类数据）
 * @param referenceLine 参考线（PMI 荣枯线 50、CPI 警戒线 3% 等）
 * @param impact 该指标对资产（宽基）的影响说明，展示在指标卡底部
 */
data class MacroSeries(
    val key: String,
    val region: MacroRegion,
    val title: String,
    val unit: String = "",
    val points: List<MacroPoint>,
    val secondaryPoints: List<MacroPoint>? = null,
    val primaryLabel: String? = null,
    val secondaryLabel: String? = null,
    val stepLine: Boolean = false,
    val bandStyle: Boolean = false,
    val referenceLine: Float? = null,
    val referenceLabel: String? = null,
    val impact: String? = null,
    val decimals: Int = 1
)

/** 参考资产的单个交易日（收盘价 + 成交量，仅用于鱼身量价确认） */
data class AssetTrade(
    val time: Long,
    val close: Float,
    val volume: Float
)

/** 鱼身确认的参考资产日线序列（points 按时间升序，地区内唯一） */
data class AssetTrend(
    val key: String,
    val region: MacroRegion,
    val name: String,
    val points: List<AssetTrade>
)

/**
 * 一次完整拉取的宏观数据包（可直接 Gson 序列化做缓存）。
 *
 * @param cacheVersion 缓存结构版本；Gson 读旧缓存时该字段为旧值/0，用于安全丢弃旧结构
 */
data class MacroData(
    val cacheVersion: Int = 4,
    val series: List<MacroSeries> = emptyList(),
    val assets: List<AssetTrend> = emptyList(),
    val fetchedAt: Long = 0L
)

internal fun formatValue(value: Float, decimals: Int): String =
    String.format(Locale.US, "%.${decimals}f", value)
