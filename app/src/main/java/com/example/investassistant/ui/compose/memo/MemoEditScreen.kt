package com.example.investassistant.ui.compose.memo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.investassistant.ui.memo.data.DoctrinePeriod
import com.example.investassistant.ui.memo.data.Memo
import com.example.investassistant.ui.memo.data.MemoType
import com.example.investassistant.ui.memo.data.Tag
import com.example.investassistant.ui.theme.BrandGreen

/**
 * 新建 / 编辑备忘全屏页面。
 * 内容按 Markdown 语法书写，顶栏「预览 / 编辑」切换格式渲染效果；
 * 正在输入内容且软键盘弹起时，自动隐藏标题/类型/标签等控件，只保留顶栏与内容区，
 * 收起键盘后恢复完整布局。
 * 未保存时按返回（含系统返回键）会弹确认，防止手滑丢失正在编辑的内容。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MemoEditScreen(
    memo: Memo?,
    tags: List<Tag>,
    onClose: () -> Unit,
    onSave: (Memo) -> Unit,
    onDelete: (Memo) -> Unit,
    onRestart: (Memo) -> Unit
) {
    var title by remember { mutableStateOf(memo?.title ?: "") }
    var content by remember { mutableStateOf(memo?.content ?: "") }
    var type by remember { mutableStateOf(memo?.type ?: MemoType.NORMAL) }
    var period by remember { mutableStateOf(memo?.doctrinePeriod ?: DoctrinePeriod.QUARTER) }
    var selectedTagIds by remember { mutableStateOf(memo?.tagIds?.toSet() ?: emptySet()) }
    var showDiscard by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    // 软键盘弹起且正在编辑内容时，收起其余控件，只保留顶栏 + 内容区
    val density = LocalDensity.current
    var contentFocused by remember { mutableStateOf(false) }
    val contentOnly = WindowInsets.ime.getBottom(density) > 0 && contentFocused

    // Markdown 预览模式：渲染格式排版，隐藏编辑控件
    var previewMode by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    val initialTagIds = remember { memo?.tagIds?.toSet() ?: emptySet() }
    val dirty = title.trim() != (memo?.title ?: "").trim() ||
        content.trim() != (memo?.content ?: "").trim() ||
        type != (memo?.type ?: MemoType.NORMAL) ||
        period != (memo?.doctrinePeriod ?: DoctrinePeriod.QUARTER) ||
        selectedTagIds != initialTagIds

    fun requestClose() {
        if (dirty) showDiscard = true else onClose()
    }

    fun save() {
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
    }

    BackHandler { requestClose() }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.White)
            .statusBarsPadding()
            .imePadding()
    ) {
        // 顶栏：返回 / 标题 / 预览切换 / 删除 / 保存
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { requestClose() }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = Color(0xFF333333)
                )
            }
            Text(
                if (memo == null) "新建备忘" else "编辑备忘",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.weight(1f))
            if (memo != null) {
                IconButton(onClick = { showDeleteConfirm = true }) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = "删除",
                        tint = Color(0xFFD32F2F)
                    )
                }
            }
            TextButton(
                onClick = {
                    if (!previewMode) {
                        // 进入预览前收起键盘，避免紧凑布局残留
                        keyboard?.hide()
                        focusManager.clearFocus()
                        contentFocused = false
                    }
                    previewMode = !previewMode
                }
            ) {
                Text(
                    if (previewMode) "编辑" else "预览",
                    fontSize = 15.sp,
                    color = Color(0xFF666666)
                )
            }
            TextButton(
                enabled = title.isNotBlank() || content.isNotBlank(),
                onClick = { save() }
            ) {
                Text("保存", fontSize = 15.sp, color = BrandGreen)
            }
        }

        if (previewMode) {
            // Markdown 预览：标题与正文分开渲染，标题完整显示、样式区别于正文
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp)
            ) {
                val previewTitle = title.trim().ifEmpty { content.trim().take(15) }
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(vertical = 8.dp)
                ) {
                    if (previewTitle.isNotEmpty()) {
                        Text(
                            previewTitle,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 28.sp,
                            color = Color(0xFF222222)
                        )
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = Color(0xFFE0E0E0))
                        Spacer(Modifier.height(8.dp))
                    }
                    if (content.isBlank()) {
                        Box(
                            Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("内容为空，切回「编辑」输入", fontSize = 13.sp, color = Color.Gray)
                        }
                    } else {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                        ) {
                            MarkdownBody(text = content)
                        }
                    }
                }
            }
        } else {
            // 内容框固定占可视高度 60%；标签多行换行展示，过多时整页上下滚动
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp)
            ) {
                // 键盘弹起紧凑模式下仍撑满可视区，与之前一致
                val contentFieldHeight =
                    if (contentOnly) maxHeight else maxHeight * 0.6f
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                ) {
                    if (!contentOnly) {
                        OutlinedTextField(
                            value = title,
                            onValueChange = { title = it },
                            label = { Text("标题（可选，默认取内容前 15 字）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(Modifier.height(8.dp))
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
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                DoctrinePeriod.entries.forEach { p ->
                                    FilterChip(
                                        selected = period == p,
                                        onClick = { period = p },
                                        label = { Text(p.label) }
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))
                    }
                    OutlinedTextField(
                        value = content,
                        onValueChange = { content = it },
                        label = { Text("内容（支持 Markdown）") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(contentFieldHeight)
                            .onFocusChanged { contentFocused = it.isFocused }
                    )

                    if (!contentOnly) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "情境标签（可多选，点亮的情境会每日轮播相关条目）",
                            fontSize = 11.sp,
                            color = Color.Gray
                        )
                        if (tags.isEmpty()) {
                            Text(
                                "暂无标签，可在「设置」中添加",
                                fontSize = 12.sp,
                                color = Color.Gray,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        } else {
                            // 多行换行展示全部标签，无需横向滑动
                            FlowRow(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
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

                        if (memo != null && memo.graduated) {
                            TextButton(onClick = { onRestart(memo) }) {
                                Text("重新开始记忆曲线", color = BrandGreen, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDiscard) {
        AlertDialog(
            onDismissRequest = { showDiscard = false },
            title = { Text("放弃修改？") },
            text = { Text("当前编辑的内容尚未保存，返回将丢失") },
            confirmButton = {
                TextButton(onClick = {
                    showDiscard = false
                    onClose()
                }) { Text("放弃", color = Color(0xFFD32F2F)) }
            },
            dismissButton = {
                TextButton(onClick = { showDiscard = false }) { Text("继续编辑") }
            }
        )
    }

    if (showDeleteConfirm && memo != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除这条备忘？") },
            text = { Text("删除后无法恢复") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    onDelete(memo)
                }) { Text("删除", color = Color(0xFFD32F2F)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") }
            }
        )
    }
}
