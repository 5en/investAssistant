package com.example.investassistant.ui.theme

import androidx.compose.ui.graphics.Color
import java.util.Locale
import kotlin.math.abs

/**
 * 投资模块统一视觉规范（浅色现代理财风）
 * 仅作用于「记录投资 / 历史记录 / 统计分析」三个页面，不影响全局主题
 */
object InvestColors {
    /** 页面背景（柔和浅灰） */
    val PageBg = Color(0xFFF5F6FA)

    /** 卡片背景 */
    val CardBg = Color(0xFFFFFFFF)

    /** 主文字 */
    val TextPrimary = Color(0xFF111827)

    /** 次级文字 */
    val TextSecondary = Color(0xFF6B7280)

    /** 弱化文字 */
    val TextTertiary = Color(0xFF9CA3AF)

    /** 分隔线 */
    val Divider = Color(0xFFF0F1F5)

    /** 浅灰容器（未选中 chip、进度条轨道等） */
    val Muted = Color(0xFFF3F4F6)

    /** 主色：金融蓝 */
    val Accent = Color(0xFF2563EB)

    /** 深蓝（强调文字/按钮按下态） */
    val AccentDark = Color(0xFF1D4ED8)

    /** 浅蓝底（标签/选中态底色） */
    val AccentLight = Color(0xFFEFF6FF)

    /** 盈利红（国内习惯：红涨绿跌） */
    val Profit = Color(0xFFE53935)

    /** 盈利红浅底 */
    val ProfitBg = Color(0x14E53935)

    /** 亏损绿 */
    val Loss = Color(0xFF16A34A)

    /** 亏损绿浅底 */
    val LossBg = Color(0x1416A34A)

    /** 持平灰 */
    val Even = Color(0xFF9CA3AF)
}

/** 金额格式化：10000 -> ¥10,000，-1234 -> -¥1,234 */
fun formatMoney(value: Float): String {
    val rounded = value.toInt()
    val absText = String.format(Locale.CHINA, "%,d", abs(rounded))
    return if (rounded < 0) "-¥$absText" else "¥$absText"
}

/** 收益格式化（带正负号）：120 -> +¥120，-50 -> -¥50，0 -> ¥0 */
fun formatProfit(value: Float): String {
    val rounded = value.toInt()
    val absText = String.format(Locale.CHINA, "%,d", abs(rounded))
    return when {
        rounded > 0 -> "+¥$absText"
        rounded < 0 -> "-¥$absText"
        else -> "¥0"
    }
}
