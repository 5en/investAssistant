package com.example.investassistant.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.investassistant.ui.data.InvestmentRecord
import com.example.investassistant.ui.theme.InvestColors
import com.example.investassistant.ui.theme.formatMoney
import com.example.investassistant.ui.theme.formatProfit
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 投资历史记录页面（浅色现代理财风）
 * @param records 投资记录列表
 * @param onClearAllClick 清空所有记录的点击事件（已确认后）
 * @param onDeleteRecord 单个记录删除的回调（已确认后）
 */
@Composable
fun HistoryScreen(
    records: List<InvestmentRecord>,
    onClearAllClick: () -> Unit,
    onDeleteRecord: (InvestmentRecord) -> Unit,
    modifier: Modifier = Modifier
) {
    // 按时间字段倒序排序
    val sortedRecords = records.sortedByDescending { it.closeDate }

    // 待确认删除的单条记录（左滑触发，确认后才真正删除）
    var pendingDeleteRecord by remember { mutableStateOf<InvestmentRecord?>(null) }
    // 是否显示“清空全部记录”确认弹框
    var showClearAllConfirm by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)
    ) {
        // 标题栏（含清空按钮）
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "历史记录",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = InvestColors.TextPrimary
                    )
                    Text(
                        text = "共 ${sortedRecords.size} 条投资记录",
                        fontSize = 12.sp,
                        color = InvestColors.TextTertiary
                    )
                }
                // 清空记录按钮（描边弱化样式）
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, Color(0xFFE5E7EB), RoundedCornerShape(10.dp))
                        .clickable { showClearAllConfirm = true }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = "清空记录",
                        fontSize = 13.sp,
                        color = InvestColors.TextSecondary
                    )
                }
            }
        }

        // 空状态
        if (sortedRecords.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = InvestColors.CardBg),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "暂无历史记录",
                            fontSize = 13.sp,
                            color = InvestColors.TextTertiary
                        )
                    }
                }
            }
        }

        // 投资记录列表
        items(sortedRecords, key = { it.id }) { record ->
            // 左滑不再直接删除，先进入“待确认”状态
            InvestmentRecordItem(
                record = record,
                onRequestDelete = { pendingDeleteRecord = it }
            )
        }
    }

    // 单条删除确认弹框（左滑触发）
    pendingDeleteRecord?.let { record ->
        AlertDialog(
            onDismissRequest = { pendingDeleteRecord = null },
            title = { Text("删除这条记录？") },
            text = {
                Text("将删除 ${formatMoney(record.amount)} 的历史记录，删除后无法恢复。")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteRecord = null
                    onDeleteRecord(record)
                }) {
                    Text("删除", color = InvestColors.Profit)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteRecord = null }) {
                    Text("取消")
                }
            }
        )
    }

    // 清空全部记录确认弹框
    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            title = { Text("清空全部记录？") },
            text = {
                Text("将删除全部 ${sortedRecords.size} 条历史记录，此操作不可恢复。")
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearAllConfirm = false
                    onClearAllClick()
                }) {
                    Text("清空", color = InvestColors.Profit)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}

/**
 * 投资记录Item（左滑触发删除确认）
 * @param onRequestDelete 左滑完成后的“请求删除”回调，由上层弹确认框决定是否删除
 */
@Composable
private fun InvestmentRecordItem(
    record: InvestmentRecord,
    onRequestDelete: (InvestmentRecord) -> Unit
) {
    // 滑过阈值后只触发确认回调，卡片本身始终弹回原位
    // positionalThreshold = 70%：需滑过 70% 距离才触发，降低误触概率
    val swipeState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) {
                onRequestDelete(record)
            }
            false
        },
        positionalThreshold = { totalDistance -> totalDistance * 0.7f }
    )

    SwipeToDismissBox(
        state = swipeState,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(InvestColors.ProfitBg, RoundedCornerShape(20.dp))
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "删除",
                    tint = InvestColors.Profit
                )
                Text(
                    text = "删除",
                    color = InvestColors.Profit,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        },
        content = {
            val dateFormat = SimpleDateFormat("yyyy/MM/dd", Locale.CHINA)
            val investDate = dateFormat.format(record.investDate)
            val closeDate = dateFormat.format(record.closeDate)

            // 盈亏配色（红盈绿亏）
            val profitColor = when {
                record.profit > 0 -> InvestColors.Profit
                record.profit < 0 -> InvestColors.Loss
                else -> InvestColors.Even
            }
            val profitPillBg = when {
                record.profit > 0 -> InvestColors.ProfitBg
                record.profit < 0 -> InvestColors.LossBg
                else -> InvestColors.Muted
            }
            val statusLabel = when {
                record.profit > 0 -> "盈利"
                record.profit < 0 -> "亏损"
                else -> "持平"
            }

            // 计算收益率（保留1位小数，避免金额为0崩溃）
            val profitRate = if (record.amount == 0f) 0f else (record.profit / record.amount) * 100
            val profitRateText = String.format(Locale.CHINA, "%.1f%%", profitRate)

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                colors = CardDefaults.cardColors(containerColor = InvestColors.CardBg)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    // 1. 金额 + 盈亏胶囊（第一行）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = formatMoney(record.amount),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = InvestColors.TextPrimary
                            )
                            // 信心度微型进度条 + 状态标签
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ConfidenceMiniBar(value = record.confidence)
                                Text(
                                    text = "信心 ${record.confidence.toInt()}%",
                                    fontSize = 12.sp,
                                    color = InvestColors.TextTertiary
                                )
                                Text(
                                    text = statusLabel,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = profitColor
                                )
                            }
                        }
                        // 盈亏胶囊标签
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(profitPillBg)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "${formatProfit(record.profit)} · $profitRateText",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = profitColor
                            )
                        }
                    }

                    // 2. 投资备注
                    if (record.note.isNotBlank()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "投资备注: ${record.note}",
                            fontSize = 13.sp,
                            color = InvestColors.TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // 3. 经验总结
                    record.resultNote?.takeIf { it.isNotBlank() }?.let { summary ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "经验总结: $summary",
                            fontSize = 13.sp,
                            color = InvestColors.Accent,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // 4. 时间信息（底部，分隔线之上）
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = InvestColors.Divider)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "投资 $investDate",
                            fontSize = 11.sp,
                            color = InvestColors.TextTertiary
                        )
                        Text(
                            text = "结果 $closeDate",
                            fontSize = 11.sp,
                            color = InvestColors.TextTertiary
                        )
                    }
                }
            }
        }
    )
}

/** 信心度微型进度条 */
@Composable
private fun ConfidenceMiniBar(value: Float) {
    Box(
        modifier = Modifier
            .width(56.dp)
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color(0xFFEDEFF3))
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction = (value / 100f).coerceIn(0f, 1f))
                .clip(RoundedCornerShape(2.dp))
                .background(InvestColors.Accent)
        )
    }
}
