package com.example.investassistant.ui.compose

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.investassistant.ui.theme.InvestColors
import com.example.investassistant.ui.theme.formatProfit
import com.example.investassistant.ui.viewmodel.InvestmentViewModel
import java.util.Locale

/**
 * 统计分析页面（浅色现代理财风）
 * 结构：总收益 Hero 卡 → 核心指标网格 → 盈亏分布环形图（Canvas 自绘）→ 信心度进度条 → 投资误区折叠卡
 */
@Composable
fun StatisticsScreen(
    viewModel: InvestmentViewModel,
    modifier: Modifier = Modifier
) {
    val evenCount = viewModel.totalInvestments - viewModel.profitableCount - viewModel.lossCount

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)
    ) {
        // ========== 页面标题 ==========
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "统计分析",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = InvestColors.TextPrimary
                )
                Text(
                    text = "用数据看清你的投资习惯",
                    fontSize = 12.sp,
                    color = InvestColors.TextTertiary
                )
            }
        }

        // ========== 总收益 Hero 卡 ==========
        item {
            HeroProfitCard(
                totalProfit = viewModel.totalProfit,
                winRate = viewModel.winRate,
                totalInvestments = viewModel.totalInvestments
            )
        }

        // ========== 核心指标 2×2 网格 ==========
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MiniStatCard(
                        label = "投资次数",
                        value = viewModel.totalInvestments.toString(),
                        valueColor = InvestColors.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    MiniStatCard(
                        label = "胜率",
                        value = percentText(viewModel.winRate),
                        valueColor = InvestColors.AccentDark,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MiniStatCard(
                        label = "盈利次数",
                        value = viewModel.profitableCount.toString(),
                        valueColor = InvestColors.Profit,
                        modifier = Modifier.weight(1f)
                    )
                    MiniStatCard(
                        label = "亏损次数",
                        value = viewModel.lossCount.toString(),
                        valueColor = InvestColors.Loss,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // ========== 盈亏分布（Canvas 环形图） ==========
        item {
            ProfitDistributionCard(
                profit = viewModel.profitableCount,
                loss = viewModel.lossCount,
                even = evenCount
            )
        }

        // ========== 信心度分析 ==========
        item {
            ConfidenceCard(
                avgConfidence = viewModel.avgConfidence,
                avgConfidenceProfitable = viewModel.avgConfidenceProfitable,
                avgConfidenceLoss = viewModel.avgConfidenceLoss
            )
        }

        // ========== 投资误区（折叠） ==========
        item {
            TipsFoldCard()
        }
    }
}

/** 总收益 Hero 卡：品牌绿渐变底 + 大数字 */
@Composable
private fun HeroProfitCard(totalProfit: Float, winRate: Float, totalInvestments: Int) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF3B82F6), Color(0xFF1D4ED8))
                )
            )
            .padding(20.dp)
    ) {
        Column {
            Text(
                text = "总收益",
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.75f)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = formatProfit(totalProfit),
                fontSize = 32.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                HeroMiniStat(label = "胜率", value = percentText(winRate))
                HeroMiniStat(label = "投资次数", value = totalInvestments.toString())
            }
        }
    }
}

@Composable
private fun HeroMiniStat(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.65f)
        )
        Text(
            text = value,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White
        )
    }
}

/** 小型指标卡 */
@Composable
private fun MiniStatCard(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = InvestColors.CardBg),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(text = label, fontSize = 12.sp, color = InvestColors.TextTertiary)
            Text(
                text = value,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = valueColor
            )
        }
    }
}

/** 盈亏分布卡：环形图 + 图例 */
@Composable
private fun ProfitDistributionCard(profit: Int, loss: Int, even: Int) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = InvestColors.CardBg),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
        ) {
            Text(
                text = "盈亏分布",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = InvestColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProfitDonut(
                    profit = profit,
                    loss = loss,
                    even = even,
                    modifier = Modifier.size(120.dp)
                )
                Spacer(modifier = Modifier.width(24.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LegendItem(color = InvestColors.Profit, label = "盈利", count = profit)
                    LegendItem(color = InvestColors.Loss, label = "亏损", count = loss)
                    LegendItem(color = InvestColors.Even, label = "持平", count = even)
                }
            }
        }
    }
}

/** Canvas 自绘环形图 */
@Composable
private fun ProfitDonut(
    profit: Int,
    loss: Int,
    even: Int,
    modifier: Modifier = Modifier
) {
    val total = profit + loss + even
    val segments = listOf(
        profit to InvestColors.Profit,
        loss to InvestColors.Loss,
        even to InvestColors.Even
    ).filter { it.first > 0 }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp)
        ) {
            val strokeWidth = size.minDimension * 0.11f
            // 轨道
            drawArc(
                color = Color(0xFFEFF0F4),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
            // 数据段
            if (total > 0) {
                val gap = if (segments.size > 1) 4f else 0f
                var startAngle = -90f
                segments.forEach { (value, color) ->
                    val sweep = value.toFloat() / total * 360f
                    drawArc(
                        color = color,
                        startAngle = startAngle + gap / 2,
                        sweepAngle = (sweep - gap).coerceAtLeast(1f),
                        useCenter = false,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                    )
                    startAngle += sweep
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = total.toString(),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = InvestColors.TextPrimary
            )
            Text(
                text = "总次数",
                fontSize = 11.sp,
                color = InvestColors.TextTertiary
            )
        }
    }
}

@Composable
private fun LegendItem(color: Color, label: String, count: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            fontSize = 13.sp,
            color = InvestColors.TextSecondary,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "$count 次",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = InvestColors.TextPrimary
        )
    }
}

/** 信心度分析卡：三组进度条 */
@Composable
private fun ConfidenceCard(
    avgConfidence: Float,
    avgConfidenceProfitable: Float,
    avgConfidenceLoss: Float
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = InvestColors.CardBg),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "信心度分析",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = InvestColors.TextPrimary
            )
            ConfidenceBarRow(label = "平均信心度", value = avgConfidence, color = InvestColors.Accent)
            ConfidenceBarRow(
                label = "盈利时平均信心度",
                value = avgConfidenceProfitable,
                color = InvestColors.Profit
            )
            ConfidenceBarRow(
                label = "亏损时平均信心度",
                value = avgConfidenceLoss,
                color = InvestColors.Loss
            )
            ConfidenceBarRow(label = "信心度准确率", value = 0f, color = InvestColors.Even)
        }
    }
}

@Composable
private fun ConfidenceBarRow(label: String, value: Float, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = label, fontSize = 13.sp, color = InvestColors.TextSecondary)
            Text(
                text = percentText(value),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = color
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Color(0xFFEFF0F4))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction = (value / 100f).coerceIn(0f, 1f))
                    .clip(RoundedCornerShape(3.dp))
                    .background(color)
            )
        }
    }
}

/** 投资误区折叠卡：默认收起，点击展开全文 */
@Composable
private fun TipsFoldCard() {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = InvestColors.CardBg),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize()
                .clickable { expanded = !expanded }
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "必背投资误区",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = InvestColors.TextPrimary
                )
                Icon(
                    imageVector = if (expanded) {
                        Icons.Default.KeyboardArrowUp
                    } else {
                        Icons.Default.KeyboardArrowDown
                    },
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = InvestColors.TextTertiary
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (expanded) {
                TipSection(
                    title = "止盈后为什么总想再入场？",
                    content = TIPS_CHASE_TEXT
                )
                Spacer(modifier = Modifier.height(16.dp))
                TipSection(
                    title = "为什么普通投资者害怕空仓？",
                    content = TIPS_EMPTY_POSITION_TEXT
                )
            } else {
                Text(
                    text = "追涨止盈的贪婪心理、害怕空仓的 FOMO 心态……点击查看完整误区与防治方法",
                    fontSize = 13.sp,
                    color = InvestColors.TextTertiary,
                    maxLines = 2
                )
            }
        }
    }
}

@Composable
private fun TipSection(title: String, content: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = InvestColors.AccentDark
        )
        Text(
            text = content,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = InvestColors.TextSecondary
        )
    }
}

/** 百分比文案 */
private fun percentText(value: Float): String = String.format(Locale.CHINA, "%.1f%%", value)

private const val TIPS_CHASE_TEXT =
    "1. 贪婪心理：止盈后看到行情延续，会产生“利润没吃满”的遗憾感，进而渴望抓住剩余趋势实现利润最大化，忽视了期货和股票市场趋势随时可能反转的风险，陷入“赚了还想赚”的贪婪误区。\n" +
            "\n" +
            "2. 锚定效应影响：将此前的盈利点位和趋势走势作为“锚点”，主观认定行情会按照原有轨迹继续，忽略了市场供需、资金面等因素的变化，对趋势拐点缺乏警惕。\n" +
            "\n" +
            "3. 侥幸与认知偏差：把趋势延续的偶然性当成必然性，误以为“追进去还能赚”，同时高估自己对趋势的判断能力，低估追高/追涨的风险，陷入“这次不一样”的侥幸心理。\n" +
            "\n" +
            "4. 交易规则缺失：没有明确的二次入场标准，止盈后仅凭情绪和视觉上的趋势延续就决策，导致交易行为脱离理性框架。\n" +
            "\n" +
            "防治方法\n" +
            "\n" +
            "1. 建立刚性的二次入场规则\n" +
            "\n" +
            "◦ 止盈后若想再次入场，必须重新满足预设的交易信号（如期货需突破关键阻力位且成交量放大，股票需站稳均线并出现量价齐升形态），无信号坚决不追单。\n" +
            "\n" +
            "◦ 设定追单仓位限制，追单仓位不得超过首次入场仓位的50%，且总仓位不超过账户资金的30%，降低风险敞口。\n" +
            "\n" +
            "2. 接受“盈利不完美”的现实\n" +
            "\n" +
            "◦ 明确期货和股票市场中“吃满所有行情”是不可能的，止盈本身就是对已有利润的锁定，将“部分盈利”视为成功交易，而非“错过的利润”。\n" +
            "\n" +
            "◦ 可以在交易笔记中记录“止盈后未追单的盈利案例”，强化“见好就收”的正向记忆。\n" +
            "\n" +
            "3. 设置冷静期与复盘机制\n" +
            "\n" +
            "◦ 止盈后强制设置30分钟-1小时的冷静期，期间不做任何交易决策，待情绪平复后再客观分析行情是否具备二次入场条件。\n" +
            "\n" +
            "◦ 每次追单亏损后，详细记录行情走势、入场原因、亏损点，总结共性问题（如追在趋势末端、无确认信号入场等），形成避坑清单。\n" +
            "\n" +
            "4. 转移注意力与心理暗示\n" +
            "\n" +
            "◦ 止盈后可暂时离开交易软件，参与其他非交易活动（如运动、阅读），避免持续盯盘放大“错过行情”的焦虑感。\n" +
            "\n" +
            "◦ 反复给自己心理暗示：“落袋为安的利润才是真实的，追单的风险远大于潜在收益”，强化理性交易的思维。\n"

private const val TIPS_EMPTY_POSITION_TEXT =
    "普通投资者害怕空仓、不愿拿着钱等待，核心是心理认知偏差+市场环境诱导的双重作用，具体可以归结为这几点：\n" +
            "\n" +
            "1. 错失恐惧症（FOMO）主导决策：看到市场偶尔的反弹、板块轮动或者别人赚钱的消息，会下意识觉得“空仓就是错过盈利机会”，反而忽略了“持仓可能亏损”的风险，把“不赚”等同于“亏损”。\n" +
            "\n" +
            "2. 机会成本的错觉放大：容易过度关注“钱没投出去的潜在收益损失”，却低估了持仓时的波动风险和实际亏损概率，比如拿着现金的“无风险收益”（如货币基金）被忽略，只盯着股票/期货的潜在涨幅。\n" +
            "\n" +
            "3. 市场噪音的持续干扰：财经媒体、社交平台天天推送“热点标的”“抄底机会”，营造出“市场永远有机会”的氛围，让空仓的等待变得焦虑，总担心“踏空一波大行情”。\n" +
            "\n" +
            "4. 对“确定性”的心理依赖：持仓时哪怕标的下跌，也会觉得“有资产在手”，心理上有个“抓手”；而空仓要面对“什么时候入场”的未知，这种不确定性比暂时的亏损更让人不安。\n" +
            "\n" +
            "5. 过往踏空/亏损的补偿心理：如果之前有过踏空大涨行情，或者持仓亏损后急于回本，会形成“不能再空仓”的惯性，怕再次错过翻身机会，反而陷入“越怕空仓越乱操作”的循环。"
