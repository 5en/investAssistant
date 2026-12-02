package com.example.investassistant.ui.compose.memo

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.investassistant.ui.memo.data.Memo
import com.example.investassistant.ui.memo.data.ReviewResult
import com.example.investassistant.ui.theme.BrandGreen

/**
 * 翻牌主动回忆复习：正面标题 + 标签，点击翻面看全文，三键评价后进入下一条。
 */
@Composable
fun ReviewScreen(
    queue: List<Memo>,
    tagNamesOf: (List<String>) -> String,
    onResult: (String, ReviewResult) -> Unit,
    onClose: () -> Unit
) {
    var index by remember { mutableIntStateOf(0) }
    var flipped by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<ReviewResult>>(emptyList()) }

    val current = queue.getOrNull(index)
    val finished = current == null

    fun answer(result: ReviewResult) {
        val memo = queue.getOrNull(index) ?: return
        onResult(memo.id, result)
        results = results + result
        index += 1
        flipped = false
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 20.dp)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (finished) "复习完成" else "今日复习 ${index + 1} / ${queue.size}",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = "关闭")
            }
        }

        if (finished) {
            Spacer(Modifier.weight(1f))
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("本轮复习完成", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(
                    "记住 ${results.count { it == ReviewResult.REMEMBERED }} · " +
                        "模糊 ${results.count { it == ReviewResult.VAGUE }} · " +
                        "忘了 ${results.count { it == ReviewResult.FORGOT }}",
                    fontSize = 14.sp,
                    color = Color.Gray
                )
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = onClose,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BrandGreen),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("完成", fontSize = 16.sp)
            }
        } else {
            val memo = current
            Spacer(Modifier.height(20.dp))
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clickable(enabled = !flipped) { flipped = true },
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE0E0E0)),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(24.dp)
                ) {
                    val tagNames = tagNamesOf(memo.tagIds)
                    if (tagNames.isNotEmpty()) {
                        Text(tagNames, fontSize = 12.sp, color = BrandGreen)
                        Spacer(Modifier.height(10.dp))
                    }
                    Text(
                        memo.title.ifBlank { "（无标题）" },
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 30.sp
                    )
                    Spacer(Modifier.height(14.dp))
                    if (flipped) {
                        HorizontalDivider(color = Color(0xFFEEEEEE))
                        Spacer(Modifier.height(14.dp))
                        Column(
                            Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                        ) {
                            if (memo.content.isBlank()) {
                                Text(
                                    "（无内容）",
                                    fontSize = 15.sp,
                                    lineHeight = 24.sp,
                                    color = Color(0xFF444444)
                                )
                            } else {
                                MarkdownBody(text = memo.content)
                            }
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                        Text(
                            "先在心里回忆一遍\n点击卡片翻面",
                            fontSize = 13.sp,
                            color = Color.Gray,
                            textAlign = TextAlign.Center,
                            lineHeight = 20.sp,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            if (flipped) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { answer(ReviewResult.FORGOT) },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, Color(0xFFD32F2F)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("忘了", color = Color(0xFFD32F2F))
                    }
                    OutlinedButton(
                        onClick = { answer(ReviewResult.VAGUE) },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, Color(0xFFF57C00)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("模糊", color = Color(0xFFF57C00))
                    }
                    Button(
                        onClick = { answer(ReviewResult.REMEMBERED) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = BrandGreen),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("记住了", color = Color.White)
                    }
                }
            } else {
                Spacer(Modifier.height(48.dp))
            }
        }
    }
}
