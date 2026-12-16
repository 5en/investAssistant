package com.example.investassistant.ui.macro

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.investassistant.ui.activity.MacroHistoryActivity
import com.example.investassistant.ui.theme.BrandGreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private const val DAY_MS = 24 * 60 * 60 * 1000L

// 鱼头/机会用红、鱼尾/风险用绿（符合 A 股涨红跌绿习惯），中性灰
private val BullRed = Color(0xFFD32F2F)
private val BearGreen = Color(0xFF2E7D32)
private val NeutralGray = Color(0xFF9E9E9E)
private val SecondaryOrange = Color(0xFFFB8C00)

private val timeWindows = listOf("1Y" to 365L, "3Y" to 1095L, "5Y" to 1825L, "10Y" to 3650L)
private val regionTabs = listOf("中国", "美国")

// 美国档位仅作外部环境输入（与后端 compute_region 的美国 advice 同文案）
private const val US_EXTERNAL_ADVICE =
    "美国仅作外部环境输入：用于对中国指数仓位的联动判断与大宗商品（金/银/铜）影响判断；" +
        "美股建议长期持有，本策略不适用美股择时"

/**
 * 宏观周期页：中美周期定位（鱼头 / 鱼身 / 鱼尾，鱼身含利率+量价三要素确认）
 * + 宏观指标图表（每项标注对资产的影响）。
 */
@Composable
fun MacroScreen(viewModel: MacroViewModel = viewModel()) {
    val state = viewModel.uiState
    var windowKey by rememberSaveable { mutableStateOf("5Y") }
    var regionIndex by rememberSaveable { mutableIntStateOf(0) }
    val windowStart = remember(windowKey) {
        val days = timeWindows.firstOrNull { it.first == windowKey }?.second ?: 1825L
        System.currentTimeMillis() - days * DAY_MS
    }
    val data = state.data
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        // 标题栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("宏观周期", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    buildStatusText(state),
                    fontSize = 10.sp,
                    color = NeutralGray
                )
            }
            if (state.loading || state.refreshing) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            } else {
                IconButton(onClick = { viewModel.load(force = true) }) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = "刷新",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            state.error?.let { err ->
                item {
                    Text(err, fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                }
            }
            if (data == null) {
                item { TimeWindowSelector(windowKey) { windowKey = it } }
                item {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 60.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (state.loading) {
                            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                        } else {
                            Text("暂无数据，请点击右上角刷新", fontSize = 12.sp, color = NeutralGray)
                        }
                    }
                }
            } else {
                // 周期定位（中美 8 信号）
                item { CycleCard(data) }
                item { CommodityCard(data) }
                item { TimeWindowSelector(windowKey) { windowKey = it } }
                item { OtherDataHeader() }
                item { RegionSelector(regionIndex) { regionIndex = it } }
                val region = if (regionIndex == 0) MacroRegion.CN else MacroRegion.US
                items(data.series.filter { it.region == region }, key = { it.key }) {
                    IndicatorCard(it, windowStart)
                }
                item { Disclaimer() }
            }
            // 历史统计入口（不依赖当次数据是否加载成功）
            item {
                HistoryEntryCard {
                    context.startActivity(Intent(context, MacroHistoryActivity::class.java))
                }
            }
        }
    }
}

@Composable
private fun HistoryEntryCard(onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("历史统计 · 系统可靠性", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "按建议仓位操作的模拟收益、分阶段表现与调仓记录 + 定时任务实盘跟踪（仅沪深300）",
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = NeutralGray
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "查看 ›",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

private fun buildStatusText(state: MacroUiState): String {
    val time = if (state.lastUpdated > 0)
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(state.lastUpdated))
    else "—"
    return "更新于 $time · 本地缓存 6 小时"
}

@Composable
private fun TimeWindowSelector(selected: String, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        timeWindows.forEach { (label, _) ->
            FilterChip(
                selected = selected == label,
                onClick = { onSelect(label) },
                label = { Text(label, fontSize = 12.sp) }
            )
        }
    }
}

@Composable
private fun RegionSelector(selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        regionTabs.forEachIndexed { index, label ->
            FilterChip(
                selected = selected == index,
                onClick = { onSelect(index) },
                label = { Text(label, fontSize = 12.sp) }
            )
        }
    }
}

// ============ 指标说明弹框 ============

/** 感叹号图标：点击弹出该指标 / 信号的说明（无说明文案时不显示） */
@Composable
private fun InfoDot(title: String, content: String?) {
    if (content.isNullOrBlank()) return
    var show by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .clickable { show = true },
        contentAlignment = Alignment.Center
    ) {
        val markColor = MaterialTheme.colorScheme.onSurfaceVariant
        Canvas(
            Modifier
                .size(14.dp)
                .background(NeutralGray.copy(alpha = 0.28f), CircleShape)
        ) {
            // 手绘感叹号：竖条 + 圆点，几何居中，避免文字基线下沉
            val stroke = 1.7.dp.toPx()
            val cx = size.width / 2f
            drawLine(
                markColor,
                start = Offset(cx, size.height * 0.25f),
                end = Offset(cx, size.height * 0.57f),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
            drawCircle(
                markColor,
                radius = stroke * 0.55f,
                center = Offset(cx, size.height * 0.76f)
            )
        }
    }
    if (show) {
        AlertDialog(
            onDismissRequest = { show = false },
            confirmButton = {
                TextButton(onClick = { show = false }) { Text("知道了") }
            },
            title = { Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) },
            text = { Text(content, fontSize = 12.sp, lineHeight = 19.sp) }
        )
    }
}

// ============ 周期定位卡 ============

@Composable
private fun CycleCard(data: MacroData) {
    val us = remember(data) { scoreRegion(data, MacroRegion.US) }
    val cn = remember(data) { scoreRegion(data, MacroRegion.CN) }
    if (us == null && cn == null) return
    val usConfirm = remember(data) { confirmBodyPhase(data, MacroRegion.US) }
    val cnConfirm = remember(data) { confirmBodyPhase(data, MacroRegion.CN) }
    val context = LocalContext.current
    // 鱼身持有迟滞（与后端 state.body_holding 同口径）：本地保存上一日持有状态
    val usHolding = remember(data) {
        resolveBodyHolding(context, MacroRegion.US, usConfirm, us?.totalScore ?: 0)
    }
    val cnHolding = remember(data) {
        resolveBodyHolding(context, MacroRegion.CN, cnConfirm, cn?.totalScore ?: 0)
    }
    // 跨市场联动（与后端 apply_cross_positions 同口径）：仅美国 -> 中国、仅建议仓位
    val usStage = if (usHolding) "鱼身" else us?.verdict
    val cnStage = if (cnHolding) "鱼身" else cn?.verdict
    val cnBaseParts = cnStage?.let { suggestedPositionParts(it) }
    var cnParts = cnBaseParts
    var cnCrossNote: String? = null
    // 鱼身三要素达 2/3（任一方鱼身预警）：鱼身前仓位上限放宽至 8 成
    val bodyNear = listOfNotNull(usConfirm, cnConfirm).any {
        it.totalCount > 0 && it.confirmedCount >= it.totalCount - 1
    }
    val preBodyCap = if (bodyNear) BODY_NEAR_POSITION_PARTS else DUAL_HEAD_POSITION_PARTS
    if (cnBaseParts != null) {
        // 联动份数：按美国档位分档扣减（2026-12-14 起负向扣减不再按中国阶段减半）
        val delta = crossDeltaFor(usStage)
        val adjusted = (cnBaseParts + delta).let { p ->
            (if (cnStage != "鱼身") minOf(p, preBodyCap) else p).coerceIn(0, 30)
        }
        if (adjusted != cnBaseParts) {
            val reason = when {
                delta > 0 && cnStage == "鱼头区域" && usStage == "鱼头区域" ->
                    "中美双处鱼头，共振加仓"
                delta > 0 -> "外部顺风，加仓"
                else -> "外部逆风，减仓"
            }
            val action = if (delta > 0) "上调" else "下调"
            cnCrossNote = "联动：美国 $usStage → 中国仓位由 $cnBaseParts/30 ${action}至 $adjusted/30（$reason）"
        }
        cnParts = adjusted
    }
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("周期定位 · 鱼头 / 鱼身 / 鱼尾", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            us?.let {
                ScoreBlock("美国（外部环境）", it, usConfirm, usHolding, null, null, US_EXTERNAL_ADVICE)
            }
            if (us != null && cn != null) HorizontalDivider()
            cn?.let { ScoreBlock("中国", it, cnConfirm, cnHolding, cnParts, cnCrossNote) }
        }
    }
}

// ============ 大宗商品袖套卡 ============

@Composable
private fun CommodityCard(data: MacroData) {
    val advices = remember(data) { computeCommodities(data) }
    if (advices.isEmpty()) return
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("大宗商品 · 独立 30 份袖套", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(4.dp))
                InfoDot("大宗商品袖套", commoditySleeveInfo())
            }
            Text(
                "与 A 股袖套分开核算；单品种上限 $COMMODITY_CAP_PARTS 份，" +
                    "环境基准：强顺风 8~10 / 顺风 5~7 / 中性 2~4 / 逆风 0~2",
                fontSize = 10.sp,
                color = NeutralGray
            )
            advices.forEach { advice ->
                val color = when (advice.env) {
                    "强顺风", "顺风" -> BullRed
                    "中性" -> NeutralGray
                    else -> BearGreen
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(advice.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(8.dp))
                        Surface(color = color.copy(alpha = 0.12f), shape = RoundedCornerShape(6.dp)) {
                            Text(
                                "${advice.env}  ${if (advice.score > 0) "+" else ""}${advice.score} 分",
                                color = color,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            "建议 ${advice.parts}/$COMMODITY_SLEEVE_PARTS 份",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = color
                        )
                    }
                    Text(
                        advice.reasons.joinToString("；"),
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = NeutralGray
                    )
                }
            }
            Text(
                "袖套合计 ${advices.sumOf { it.parts }}/$COMMODITY_SLEEVE_PARTS 份，" +
                    "金银铜各自独立上限、不影响 A 股仓位",
                fontSize = 10.sp,
                color = NeutralGray
            )
        }
    }
}

@Composable
private fun ScoreBlock(
    name: String,
    score: RegionScore,
    bodyConfirm: BodyConfirm?,
    bodyHolding: Boolean,
    positionParts: Int?,
    crossNote: String?,
    adviceOverride: String? = null
) {
    val bodyConfirmed = bodyConfirm?.allConfirmed == true
    val holdingOnly = bodyHolding && !bodyConfirmed
    val bodyTwoThird = bodyConfirm != null && !bodyConfirm.allConfirmed &&
        bodyConfirm.confirmedCount == bodyConfirm.totalCount - 1
    val color = when {
        bodyConfirmed || holdingOnly -> SecondaryOrange
        score.totalScore >= 1 -> BullRed
        score.totalScore <= -1 -> BearGreen
        else -> NeutralGray
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Surface(color = color.copy(alpha = 0.12f), shape = RoundedCornerShape(6.dp)) {
                Text(
                    text = when {
                        bodyConfirmed -> "鱼身 · 趋势确认"
                        holdingOnly -> "鱼身 · 持有期"
                        else -> "${score.verdict}  ${if (score.totalScore > 0) "+" else ""}${score.totalScore} 分"
                    },
                    color = color,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
            if (bodyConfirmed || holdingOnly) {
                Spacer(Modifier.width(6.dp))
                Text(
                    "${score.verdict} ${if (score.totalScore > 0) "+" else ""}${score.totalScore} 分",
                    fontSize = 10.sp,
                    color = NeutralGray
                )
            }
        }
        Text(
            when {
                adviceOverride != null -> adviceOverride
                bodyConfirmed ->
                    "鱼身主升确认：三要素齐备，属于历史上最值得持有的阶段；后续紧盯量能与低点是否维持，任一要素走坏需重新评估"
                holdingOnly ->
                    "鱼身持有期：三要素 ${bodyConfirm?.confirmedCount}/${bodyConfirm?.totalCount}、" +
                        "总分 ${if (score.totalScore > 0) "+" else ""}${score.totalScore}，" +
                        "满足总分 ≥ +2 且三要素 ≥ 2/3，继续持有鱼身；不满足则按 8 信号分数回落对应阶段"
                else -> score.advice
            },
            fontSize = 11.sp,
            color = NeutralGray
        )
        positionParts?.let { parts ->
            val suffix = when {
                parts >= 30 -> "满仓"
                parts == 0 -> "空仓"
                else -> "约 ${parts / 3} 成"
            }
            Text(
                "建议持仓 ${parts}/30 份（$suffix）",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = color
            )
        }
        crossNote?.let {
            Text(it, fontSize = 10.sp, lineHeight = 15.sp, color = NeutralGray)
        }
        if (holdingOnly) {
            Text(
                "鱼身持有期：三要素未齐备（${bodyConfirm?.confirmedCount}/${bodyConfirm?.totalCount}），" +
                    "但已进入鱼身且总分 ≥ +2、三要素 ≥ 2/3，按规则继续持有鱼身（30/30）；" +
                    "一旦总分跌破 +2 或三要素低于 2/3 即退出鱼身",
                fontSize = 10.sp,
                lineHeight = 15.sp,
                color = SecondaryOrange
            )
        } else if (bodyTwoThird) {
            Text(
                "鱼身尚未确认：三要素满足 2/3，仍需三项齐备才能进入鱼身；" +
                    "已进入鱼身后，总分 ≥ +2 且三要素 ≥ 2/3 可继续持有鱼身",
                fontSize = 10.sp,
                lineHeight = 15.sp,
                color = SecondaryOrange
            )
        }
        BodyConfirmSection(bodyConfirm, bodyConfirmed, holdingOnly)
        if (bodyConfirmed && score.totalScore <= -1) {
            val headwinds = score.checks.filter { it.triggered && it.score < 0 }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "⚠ 背离警示：鱼身确认但 8 信号总分 " +
                        "${if (score.totalScore > 0) "+" else ""}${score.totalScore}" +
                        "（${score.verdict}），宏观逆风与量价确认相反",
                    fontSize = 10.sp,
                    lineHeight = 15.sp,
                    color = BearGreen
                )
                if (headwinds.isNotEmpty()) {
                    Text(
                        "逆风项：" + headwinds.joinToString("；") { "${it.label}：${it.detail}" },
                        fontSize = 10.sp,
                        lineHeight = 15.sp,
                        color = BearGreen
                    )
                }
                Text(
                    "阶段与鱼身资格维持不变（仓位上限于 30/30；若受美国联动影响，实际建议持仓见下方说明）；" +
                        "逆风期不宜追高，紧盯三要素，一旦总分跌破 +2 或三要素低于 2/3 即退出鱼身",
                    fontSize = 10.sp,
                    lineHeight = 15.sp,
                    color = BearGreen
                )
            }
        }
        score.checks.forEach { check ->
            val markColor = when {
                !check.triggered -> NeutralGray
                check.score > 0 -> BullRed
                else -> BearGreen
            }
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    if (check.triggered) "✓" else "✗",
                    fontSize = 11.sp,
                    color = markColor,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.width(6.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            check.label,
                            fontSize = 12.sp,
                            color = if (check.triggered) MaterialTheme.colorScheme.onSurface else NeutralGray,
                            fontWeight = if (check.triggered) FontWeight.Medium else FontWeight.Normal,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        val info = signalInfo(check.label)
                        if (info != null) {
                            Spacer(Modifier.width(2.dp))
                            InfoDot(check.label, info)
                        }
                    }
                    val scoreSuffix =
                        if (check.triggered) "（%+d 分）".format(check.score) else ""
                    Text(check.detail + scoreSuffix, fontSize = 10.sp, color = NeutralGray)
                }
            }
        }
    }
}

@Composable
private fun BodyConfirmSection(confirm: BodyConfirm?, allConfirmed: Boolean, holdingOnly: Boolean) {
    if (confirm == null) {
        Text(
            "鱼身未确认 · 参考资产数据不足，暂时无法判定（刷新后重试）",
            fontSize = 10.sp,
            color = NeutralGray
        )
        return
    }
    Text(
        when {
            allConfirmed -> "鱼身已确认 · 参考 ${confirm.assetName}（${confirm.totalCount}/${confirm.totalCount}）"
            holdingOnly -> "鱼身持有期 · 满足 ${confirm.confirmedCount}/${confirm.totalCount} 项条件" +
                "（参考 ${confirm.assetName}），按持有迟滞继续留在鱼身"
            else -> "鱼身未确认 · 满足 ${confirm.confirmedCount}/${confirm.totalCount} 项条件" +
                "（参考 ${confirm.assetName}）"
        },
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = if (allConfirmed || holdingOnly) SecondaryOrange else MaterialTheme.colorScheme.onSurfaceVariant
    )
    confirm.checks.forEach { c ->
        Row(verticalAlignment = Alignment.Top) {
            Text(
                if (c.confirmed) "✓" else "✗",
                fontSize = 11.sp,
                color = if (c.confirmed) BullRed else NeutralGray,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.width(6.dp))
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        c.label,
                        fontSize = 12.sp,
                        color = if (c.confirmed) MaterialTheme.colorScheme.onSurface else NeutralGray,
                        fontWeight = if (c.confirmed) FontWeight.Medium else FontWeight.Normal,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    val info = bodyInfo(c.label)
                    if (info != null) {
                        Spacer(Modifier.width(2.dp))
                        InfoDot(c.label, info)
                    }
                }
                Text(c.detail, fontSize = 10.sp, color = NeutralGray)
            }
        }
    }
    if (!allConfirmed) {
        Text(
            if (holdingOnly)
                "持有规则：总分 ≥ +2 且三要素 ≥ 2/3 继续持有鱼身；一旦不满足即按当日分数回落"
            else
                "三项条件同时满足才判定进入鱼身阶段；进入后总分 ≥ +2 且三要素 ≥ 2/3 可继续持有",
            fontSize = 10.sp,
            color = NeutralGray
        )
    }
    HorizontalDivider()
}

// ============ 其他数据分区标题 ============

@Composable
private fun OtherDataHeader() {
    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("其他宏观数据 · 对资产的影响", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "以下指标单独展示趋势及对资产的影响，供交叉验证参考",
            fontSize = 10.sp,
            color = NeutralGray
        )
    }
}

// ============ 指标卡 ============

@Composable
private fun IndicatorCard(series: MacroSeries, windowStart: Long) {
    val latest = series.points.lastOrNull()
    val prev = series.points.getOrNull(series.points.size - 2)
    Card {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(series.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                val info = seriesInfo(series.key)
                if (info != null) {
                    Spacer(Modifier.width(2.dp))
                    InfoDot(series.title, info)
                }
                Spacer(Modifier.weight(1f))
                latest?.let {
                    Text(
                        formatValue(it.value, series.decimals) + series.unit,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = BrandGreen
                    )
                }
            }
            Row(Modifier.padding(top = 2.dp)) {
                if (latest != null && prev != null) {
                    val delta = latest.value - prev.value
                    val arrow = when {
                        delta > 0.0001f -> "▲"
                        delta < -0.0001f -> "▼"
                        else -> "—"
                    }
                    Text(
                        "较上期 $arrow ${formatValue(abs(delta), series.decimals)}",
                        fontSize = 10.sp,
                        color = NeutralGray
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Text("最新 ${latest?.label ?: "—"}", fontSize = 10.sp, color = NeutralGray)
                series.secondaryPoints?.lastOrNull()?.let { sec ->
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "${series.secondaryLabel ?: ""} ${formatValue(sec.value, series.decimals)}${series.unit}",
                        fontSize = 10.sp,
                        color = NeutralGray
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            if (latest == null) {
                Text("暂无数据", fontSize = 11.sp, color = NeutralGray)
            } else {
                MacroLineChart(
                    lines = buildList {
                        add(ChartLine(series.points, BrandGreen))
                        series.secondaryPoints?.let { add(ChartLine(it, SecondaryOrange)) }
                    },
                    windowStart = windowStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    referenceLine = series.referenceLine,
                    referenceLabel = series.referenceLabel,
                    stepLine = series.stepLine,
                    band = series.bandStyle,
                    decimals = series.decimals,
                    legend = if (series.secondaryPoints != null) listOf(
                        (series.primaryLabel ?: "主指标") to BrandGreen,
                        (series.secondaryLabel ?: "副指标") to SecondaryOrange
                    ) else null
                )
            }
            series.impact?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    "资产影响：$it",
                    fontSize = 10.sp,
                    color = NeutralGray,
                    lineHeight = 14.sp
                )
            }
        }
    }
}

@Composable
private fun Disclaimer() {
    Text(
        "数据来源：东方财富公开数据接口（含转载的统计局数据），发布存在滞后；" +
            "中国城镇调查失业率在部分网络环境可能不可用。" +
            "信号阈值为经验参考值，本页内容仅供参考，不构成投资建议。",
        fontSize = 10.sp,
        color = NeutralGray,
        lineHeight = 15.sp,
        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
    )
}
