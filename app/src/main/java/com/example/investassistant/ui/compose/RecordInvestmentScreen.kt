package com.example.investassistant.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.investassistant.ui.data.InvestmentRecord
import com.example.investassistant.ui.theme.InvestColors
import com.example.investassistant.ui.theme.formatMoney
import com.example.investassistant.ui.viewmodel.InvestmentViewModel
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

/**
 * 投资记录页面（浅色现代理财风）
 * 根布局使用 LazyColumn，表单 + 待记录列表统一滚动
 */
@Composable
fun RecordInvestmentScreen(
    viewModel: InvestmentViewModel = viewModel(),
    onSavePendingRecord: (InvestmentRecord) -> Unit,
    // 列表项结果记录回调，供外部处理业务（如更新ViewModel）
    onRecordResult: (InvestmentRecord, Float, String) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier
) {
    // 弹窗状态：选中的待记录结果的投资项
    val (selectedRecord, setSelectedRecord) = remember { mutableStateOf<InvestmentRecord?>(null) }
    // 表单状态
    val (amount, setAmount) = remember { mutableStateOf(10000f) }
    val (confidence, setConfidence) = remember { mutableStateOf(50f) }
    val (note, setNote) = remember { mutableStateOf("") }
    val (profit, setProfit) = remember { mutableStateOf(0f) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)
    ) {
        // ========== 页面标题 ==========
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "记录投资",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = InvestColors.TextPrimary
                )
                Text(
                    text = "坚持记录，用数据复盘每一次决策",
                    fontSize = 12.sp,
                    color = InvestColors.TextTertiary
                )
            }
        }

        // ========== 表单卡片：金额 + 信心度 ==========
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = InvestColors.CardBg),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp)
                ) {
                    // ---- 投资金额 ----
                    Text(text = "投资金额", fontSize = 13.sp, color = InvestColors.TextSecondary)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = formatMoney(amount),
                        fontSize = 28.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = InvestColors.AccentDark
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    AmountQuickChips(amount = amount, onAmountChange = { setAmount(it) })
                    Slider(
                        value = amount,
                        onValueChange = { setAmount(it) },
                        valueRange = 1000f..100000f,
                        colors = investSliderColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(text = "¥1,000", fontSize = 11.sp, color = InvestColors.TextTertiary)
                        Text(text = "¥100,000", fontSize = 11.sp, color = InvestColors.TextTertiary)
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 16.dp),
                        color = InvestColors.Divider
                    )

                    // ---- 决策信心度 ----
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(text = "决策信心度", fontSize = 13.sp, color = InvestColors.TextSecondary)
                        Text(
                            text = "${confidence.toInt()}%",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = InvestColors.AccentDark
                        )
                    }
                    Slider(
                        value = confidence,
                        onValueChange = { setConfidence(it) },
                        valueRange = 0f..100f,
                        colors = investSliderColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(text = "0%", fontSize = 11.sp, color = InvestColors.TextTertiary)
                        Text(text = "100%", fontSize = 11.sp, color = InvestColors.TextTertiary)
                    }
                }
            }
        }

        // ========== 投资备注输入框 ==========
        item {
            OutlinedTextField(
                value = note,
                onValueChange = { setNote(it) },
                label = { Text("投资备注") },
                placeholder = { Text("记录投资理由或关键信息...") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = InvestColors.Accent,
                    unfocusedBorderColor = Color(0xFFE5E7EB),
                    focusedContainerColor = InvestColors.CardBg,
                    unfocusedContainerColor = InvestColors.CardBg,
                    focusedLabelColor = InvestColors.Accent,
                    unfocusedLabelColor = InvestColors.TextSecondary,
                    cursorColor = InvestColors.Accent
                )
            )
        }

        // ========== 保存按钮 ==========
        item {
            Button(
                onClick = {
                    val record = InvestmentRecord(
                        id = UUID.randomUUID().toString(),
                        amount = amount,
                        confidence = confidence,
                        note = note,
                        profit = profit,
                        investDate = System.currentTimeMillis()
                    )
                    onSavePendingRecord(record)
                    // 保存后重置表单
                    setAmount(10000f)
                    setConfidence(50f)
                    setNote("")
                    setProfit(0f)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = InvestColors.Accent,
                    contentColor = Color.White
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
            ) {
                Text(text = "保存投资记录", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        // ========== 待记录结果列表标题 ==========
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "待记录结果",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = InvestColors.TextPrimary
                )
                if (viewModel.pendingRecords.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(InvestColors.AccentLight)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "${viewModel.pendingRecords.size}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = InvestColors.AccentDark
                        )
                    }
                }
            }
        }

        // ========== 空状态 ==========
        if (viewModel.pendingRecords.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = InvestColors.CardBg),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "暂无待记录结果的投资",
                            fontSize = 13.sp,
                            color = InvestColors.TextTertiary
                        )
                    }
                }
            }
        }

        // ========== 待记录投资项 ==========
        items(
            items = viewModel.pendingRecords,
            key = { it.id }
        ) { record ->
            PendingRecordItem(
                record = record,
                onRecordResult = { setSelectedRecord(record) }
            )
        }
    }

    // ========== 弹窗：记录投资结果 ==========
    selectedRecord?.let { record ->
        RecordResultDialog(
            record = record,
            onDismiss = { setSelectedRecord(null) },
            onConfirm = { profit, resultNote ->
                onRecordResult(record, profit, resultNote)
                setSelectedRecord(null)
            }
        )
    }
}

/** 统一滑块配色：品牌绿轨道 + 浅灰未选中轨道 */
@Composable
private fun investSliderColors() = SliderDefaults.colors(
    activeTrackColor = InvestColors.Accent,
    thumbColor = InvestColors.Accent,
    inactiveTrackColor = Color(0xFFE5E7EB),
    activeTickColor = Color.Transparent,
    inactiveTickColor = Color.Transparent
)

/** 快捷金额胶囊 */
@Composable
private fun AmountQuickChips(
    amount: Float,
    onAmountChange: (Float) -> Unit
) {
    val options = listOf(10_000, 50_000, 100_000)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { value ->
            val selected = amount.toInt() == value
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) InvestColors.AccentLight else InvestColors.Muted)
                    .clickable { onAmountChange(value.toFloat()) }
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(
                    text = when (value) {
                        10_000 -> "1万"
                        50_000 -> "5万"
                        else -> "10万"
                    },
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) InvestColors.AccentDark else InvestColors.TextSecondary
                )
            }
        }
    }
}

/**
 * 待记录结果的投资列表项
 */
@Composable
fun PendingRecordItem(
    record: InvestmentRecord,
    onRecordResult: () -> Unit // 点击"记录结果"的回调
) {
    val dateFormat = SimpleDateFormat("yyyy/MM/dd", Locale.CHINA)
    val investDate = dateFormat.format(record.investDate)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = InvestColors.CardBg),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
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
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(InvestColors.AccentLight)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "信心 ${record.confidence.toInt()}%",
                                fontSize = 11.sp,
                                color = InvestColors.AccentDark
                            )
                        }
                        Text(text = investDate, fontSize = 12.sp, color = InvestColors.TextTertiary)
                    }
                }
                Button(
                    onClick = onRecordResult,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = InvestColors.AccentLight,
                        contentColor = InvestColors.AccentDark
                    ),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
                ) {
                    Text(text = "记录结果", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (record.note.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = record.note,
                    fontSize = 13.sp,
                    color = InvestColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// 预览函数（可选，方便开发时查看UI）
@Preview(showBackground = true, widthDp = 360)
@Composable
fun RecordInvestmentScreenPreview() {
    RecordInvestmentScreen(
        onSavePendingRecord = {},
        onRecordResult = { _, _, _ -> }
    )
}
