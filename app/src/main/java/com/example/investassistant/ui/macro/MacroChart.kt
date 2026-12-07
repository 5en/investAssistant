package com.example.investassistant.ui.macro

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** 一条图线 */
data class ChartLine(
    val points: List<MacroPoint>,
    val color: Color
)

/**
 * 宏观数据折线图（纯 Canvas 自绘，无第三方图表库）。
 *
 * 支持：参考线（PMI 荣枯线等）、阶梯线（利率）、区间带（利率上下限）、
 * 多线叠加、图内图例（右上角标注各线含义，如目标利率上限/下限）、
 * 窗口起点归一化（起点 = 100）。
 */
@Composable
fun MacroLineChart(
    lines: List<ChartLine>,
    windowStart: Long,
    modifier: Modifier = Modifier,
    referenceLine: Float? = null,
    referenceLabel: String? = null,
    stepLine: Boolean = false,
    band: Boolean = false,
    decimals: Int = 1,
    normalizeStart: Boolean = false,
    legend: List<Pair<String, Color>>? = null
) {
    val textMeasurer = rememberTextMeasurer()
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    val refColor = MaterialTheme.colorScheme.error.copy(alpha = 0.75f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
    val legendBg = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)
    val labelStyle = TextStyle(fontSize = 9.sp, color = labelColor)

    Canvas(modifier = modifier) {
        val padTop = 14.dp.toPx()
        val padBottom = 13.dp.toPx()
        if (size.width <= 0f || size.height <= 0f) return@Canvas

        // 按时间窗裁剪；normalizeStart 时以窗口内首个点归一化为 100
        val visible: List<Pair<List<MacroPoint>, Color>> = lines.mapNotNull { line ->
            val raw = line.points.filter { it.time >= windowStart }
            if (raw.isEmpty()) return@mapNotNull null
            val pts = if (normalizeStart) {
                val base = raw.first().value
                if (base == 0f) return@mapNotNull null
                raw.map { it.copy(value = it.value / base * 100f) }
            } else raw
            pts to line.color
        }
        if (visible.isEmpty()) return@Canvas

        val allPoints = visible.flatMap { it.first }
        val minT = allPoints.minOf { it.time }
        val maxT = allPoints.maxOf { it.time }
        var minY = allPoints.minOf { it.value }
        var maxY = allPoints.maxOf { it.value }
        if (referenceLine != null) {
            minY = minOf(minY, referenceLine)
            maxY = maxOf(maxY, referenceLine)
        }
        if (maxY - minY < 1e-6f) {
            minY -= 1f
            maxY += 1f
        } else {
            val pad = (maxY - minY) * 0.12f
            minY -= pad
            maxY += pad
        }

        // 预测量 Y 轴刻度文字，据此给绘图区左侧留白：
        // 避免刻度文字被折线穿过，也避免左下角刻度与 X 轴首标签重叠
        val tickLayouts = listOf(maxY, (maxY + minY) / 2f, minY).map { v ->
            textMeasurer.measure(
                AnnotatedString(String.format(Locale.US, "%.${decimals}f", v)),
                labelStyle
            )
        }
        val padLeft = tickLayouts.maxOf { it.size.width } + 8.dp.toPx()
        val plotW = size.width - padLeft
        val plotH = size.height - padTop - padBottom
        if (plotW <= 24.dp.toPx() || plotH <= 0f) return@Canvas

        fun xOf(t: Long): Float =
            if (maxT == minT) padLeft + plotW / 2f
            else padLeft + (t - minT).toFloat() / (maxT - minT).toFloat() * plotW

        fun yOf(v: Float): Float = padTop + (1f - (v - minY) / (maxY - minY)) * plotH

        // 水平网格
        for (i in 0..2) {
            val y = padTop + plotH * i / 2f
            drawLine(gridColor, Offset(padLeft, y), Offset(size.width, y), strokeWidth = 1f)
        }

        // Y 轴刻度文字（上/中/下），画在左侧留白内
        tickLayouts.forEachIndexed { i, layout ->
            val y = (padTop + plotH * i / 2f + 2.dp.toPx())
                .coerceIn(0f, size.height - layout.size.height)
            drawText(layout, topLeft = Offset(2.dp.toPx(), y))
        }

        // 参考线（虚线）
        if (referenceLine != null) {
            val y = yOf(referenceLine)
            drawLine(
                refColor, Offset(padLeft, y), Offset(size.width, y),
                strokeWidth = 1.2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
            )
            if (!referenceLabel.isNullOrBlank()) {
                val layout = textMeasurer.measure(
                    AnnotatedString(referenceLabel),
                    labelStyle.copy(color = refColor)
                )
                drawText(
                    layout,
                    topLeft = Offset(
                        size.width - layout.size.width - 2.dp.toPx(),
                        (y - layout.size.height - 1.dp.toPx()).coerceAtLeast(0f)
                    )
                )
            }
        }

        // 区间带（如美联储目标利率上下限）
        if (band && visible.size >= 2) {
            val upper = visible[0].first
            val lower = visible[1].first
            if (upper.size >= 2 && lower.size >= 2) {
                val path = Path()
                upper.forEachIndexed { i, p ->
                    if (i == 0) path.moveTo(xOf(p.time), yOf(p.value))
                    else path.lineTo(xOf(p.time), yOf(p.value))
                }
                lower.asReversed().forEach { p -> path.lineTo(xOf(p.time), yOf(p.value)) }
                path.close()
                drawPath(path, visible[0].second.copy(alpha = 0.15f))
            }
        }

        // 折线 + 末端圆点
        visible.forEach { (points, color) ->
            val path = Path()
            points.forEachIndexed { i, p ->
                val x = xOf(p.time)
                val y = yOf(p.value)
                if (i == 0) {
                    path.moveTo(x, y)
                } else if (stepLine) {
                    path.lineTo(x, yOf(points[i - 1].value))
                    path.lineTo(x, y)
                } else {
                    path.lineTo(x, y)
                }
            }
            drawPath(
                path, color,
                style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            val last = points.last()
            drawCircle(color, radius = 2.5.dp.toPx(), center = Offset(xOf(last.time), yOf(last.value)))
        }

        // X 轴首尾时间标签：首标签从绘图区左缘开始，避免与左下角 Y 轴刻度重叠；
        // 空间不足时省略首标签，避免两个时间标签互相重叠
        val firstLabel = visible.first().first.first().label
        val lastLabel = visible.first().first.last().label
        val firstLayout = textMeasurer.measure(AnnotatedString(firstLabel), labelStyle)
        val lastLayout = textMeasurer.measure(AnnotatedString(lastLabel), labelStyle)
        val lastX = size.width - lastLayout.size.width
        if (padLeft + firstLayout.size.width + 8.dp.toPx() <= lastX) {
            drawText(firstLayout, topLeft = Offset(padLeft, size.height - firstLayout.size.height))
        }
        drawText(lastLayout, topLeft = Offset(lastX, size.height - lastLayout.size.height))

        // 图内图例：右上角标注各线颜色含义（如美联储目标利率上限/下限），带半透明底衬避免压线
        if (!legend.isNullOrEmpty()) {
            val entries = legend.mapNotNull { (label, color) ->
                if (label.isBlank()) null
                else textMeasurer.measure(AnnotatedString(label), labelStyle) to color
            }
            if (entries.isNotEmpty()) {
                val lineW = 10.dp.toPx()
                val gap = 3.dp.toPx()
                val maxTextW = entries.maxOf { it.first.size.width }
                val blockW = lineW + gap + maxTextW
                if (blockW <= plotW * 0.6f) {
                    val rowGap = 2.dp.toPx()
                    val totalH = entries.fold(0) { acc, e -> acc + e.first.size.height } +
                        (entries.size - 1) * rowGap
                    val right = size.width - 2.dp.toPx()
                    val left = right - blockW
                    val top = padTop + 2.dp.toPx()
                    drawRoundRect(
                        color = legendBg,
                        topLeft = Offset(left - 4.dp.toPx(), top - 2.dp.toPx()),
                        size = Size(blockW + 8.dp.toPx(), totalH + 4.dp.toPx()),
                        cornerRadius = CornerRadius(4.dp.toPx())
                    )
                    var y = top
                    entries.forEach { (layout, color) ->
                        val midY = y + layout.size.height / 2f
                        drawLine(
                            color,
                            Offset(left, midY),
                            Offset(left + lineW, midY),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                        drawText(layout, topLeft = Offset(left + lineW + gap, y))
                        y += layout.size.height + rowGap
                    }
                }
            }
        }
    }
}
