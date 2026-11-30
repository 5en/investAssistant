package com.example.investassistant.ui.compose.memo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.investassistant.ui.memo.data.DoctrinePeriod
import com.example.investassistant.ui.memo.data.Memo
import com.example.investassistant.ui.memo.data.MemoType
import com.example.investassistant.ui.memo.data.Tag
import com.example.investassistant.ui.theme.BrandGreen

/** 新建 / 编辑备忘弹层 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MemoEditSheet(
    memo: Memo?,
    tags: List<Tag>,
    onDismiss: () -> Unit,
    onSave: (Memo) -> Unit,
    onDelete: (Memo) -> Unit,
    onRestart: (Memo) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var title by remember { mutableStateOf(memo?.title ?: "") }
    var content by remember { mutableStateOf(memo?.content ?: "") }
    var type by remember { mutableStateOf(memo?.type ?: MemoType.NORMAL) }
    var period by remember { mutableStateOf(memo?.doctrinePeriod ?: DoctrinePeriod.QUARTER) }
    var selectedTagIds by remember { mutableStateOf(memo?.tagIds?.toSet() ?: emptySet()) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (memo == null) "新建备忘" else "编辑备忘",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("标题") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = content,
                onValueChange = { content = it },
                label = { Text("内容") },
                minLines = 4,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth()
            )

            Text("类型", fontSize = 13.sp, color = Color.Gray)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = type == MemoType.NORMAL,
                    onClick = { type = MemoType.NORMAL },
                    label = { Text("普通备忘") }
                )
                FilterChip(
                    selected = type == MemoType.DOCTRINE,
                    onClick = { type = MemoType.DOCTRINE },
                    label = { Text("长期教条") }
                )
            }

            if (type == MemoType.DOCTRINE) {
                Text("回顾周期", fontSize = 13.sp, color = Color.Gray)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DoctrinePeriod.entries.forEach { p ->
                        FilterChip(
                            selected = period == p,
                            onClick = { period = p },
                            label = { Text(p.label) }
                        )
                    }
                }
            } else {
                Text(
                    "将按记忆曲线复习：1/2/4/7/15/30/60 天",
                    fontSize = 12.sp,
                    color = Color.Gray
                )
            }

            Text("情境标签", fontSize = 13.sp, color = Color.Gray)
            if (tags.isEmpty()) {
                Text("暂无标签，可在「设置」中添加", fontSize = 12.sp, color = Color.Gray)
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    tags.forEach { tag ->
                        FilterChip(
                            selected = tag.id in selectedTagIds,
                            onClick = {
                                selectedTagIds = if (tag.id in selectedTagIds) {
                                    selectedTagIds - tag.id
                                } else {
                                    selectedTagIds + tag.id
                                }
                            },
                            label = { Text(tag.name) }
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (memo != null) {
                    TextButton(onClick = { onDelete(memo) }) {
                        Text("删除", color = Color(0xFFD32F2F))
                    }
                    if (memo.graduated) {
                        TextButton(onClick = { onRestart(memo) }) {
                            Text("重新开始", color = BrandGreen)
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("取消") }
                Button(
                    enabled = title.isNotBlank() || content.isNotBlank(),
                    onClick = {
                        val base = memo ?: Memo()
                        onSave(
                            base.copy(
                                title = title.trim().ifEmpty { content.trim().take(15) },
                                content = content.trim(),
                                type = type,
                                tagIds = selectedTagIds.toList(),
                                doctrinePeriod = if (type == MemoType.DOCTRINE) period else null,
                                enabled = true
                            )
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BrandGreen,
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("保存")
                }
            }
        }
    }
}
