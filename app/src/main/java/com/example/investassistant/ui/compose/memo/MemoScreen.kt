package com.example.investassistant.ui.compose.memo

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.investassistant.ui.activity.MemoEditActivity
import com.example.investassistant.ui.memo.MemoViewModel
import com.example.investassistant.ui.memo.data.DoctrinePeriod
import com.example.investassistant.ui.memo.data.Memo
import com.example.investassistant.ui.memo.data.MemoType
import com.example.investassistant.ui.theme.BrandGreen
import com.example.investassistant.ui.theme.BrandGreenLight
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备忘主页面：情境开关 + 今日待复习 + 条目列表。
 * 复习流程和编辑弹层作为内部状态切换，不引入导航库。
 */
@Composable
fun MemoScreen(
    viewModel: MemoViewModel,
    openReview: Boolean = false,
    onOpenReviewConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    var reviewQueue by remember { mutableStateOf<List<Memo>?>(null) }
    var showPermissionTip by remember { mutableStateOf(false) }

    fun openEditor(memo: Memo?) {
        val intent = Intent(context, MemoEditActivity::class.java).apply {
            if (memo != null) putExtra(MemoEditActivity.EXTRA_MEMO_ID, memo.id)
        }
        context.startActivity(intent)
    }

    // 从编辑页返回 / 回到前台时，重新加载本地数据，保持列表最新
    LifecycleResumeEffect(Unit) {
        viewModel.reload()
        onPauseOrDispose { }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> showPermissionTip = !granted }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            viewModel.settings.notificationsEnabled &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            if (!viewModel.settings.notifPermissionAsked) {
                viewModel.updateSettings(viewModel.settings.copy(notifPermissionAsked = true))
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                showPermissionTip = true
            }
        }
    }

    LaunchedEffect(openReview) {
        if (openReview) {
            val queue = viewModel.todayQueue()
            if (queue.isNotEmpty()) reviewQueue = queue
            onOpenReviewConsumed()
        }
    }

    val queue by remember { derivedStateOf { viewModel.todayQueue() } }

    val currentQueue = reviewQueue
    if (currentQueue != null) {
        ReviewScreen(
            queue = currentQueue,
            tagNamesOf = { ids ->
                ids.mapNotNull { id -> viewModel.tags.find { it.id == id }?.name }
                    .joinToString(" · ")
            },
            onResult = viewModel::reviewMemo,
            onClose = { reviewQueue = null }
        )
        return
    }

    Box(Modifier.fillMaxSize()) {
        val sorted = viewModel.memos.sortedWith(
            compareBy<Memo> { if (it.enabled && !it.graduated) 0 else 1 }
                .thenBy { it.nextDueAt }
        )
        // 整页合并为一个 LazyColumn：标题/情境/待复习卡片随条目一起上滑
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(bottom = 96.dp)
        ) {
            // 标题
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(top = 16.dp)
                ) {
                    Text("记忆备忘", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "按记忆曲线回顾，把纪律刻进脑子",
                        fontSize = 12.sp,
                        color = Color.Gray
                    )
                }
            }

            // 通知权限提示条
            if (showPermissionTip) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(top = 10.dp)
                            .clickable {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    )
                                }
                            },
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            "通知权限未开启，每日复习提醒将无法送达。点击去开启",
                            fontSize = 12.sp,
                            color = Color(0xFFB26A00),
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            // 情境开关
            item {
                Spacer(Modifier.height(14.dp))
                Text(
                    "情境（点亮后每日轮播相关条目）",
                    fontSize = 12.sp,
                    color = Color.Gray,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                if (viewModel.tags.isEmpty()) {
                    Text(
                        "暂无标签，可在「设置」中添加",
                        fontSize = 12.sp,
                        color = Color.Gray,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                    )
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(viewModel.tags, key = { it.id }) { tag ->
                            FilterChip(
                                selected = tag.id in viewModel.activeTagIds,
                                onClick = { viewModel.toggleActiveTag(tag.id) },
                                label = { Text(tag.name, fontSize = 12.sp) }
                            )
                        }
                    }
                }
            }

            // 今日待复习卡片
            if (queue.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(top = 4.dp),
                        colors = CardDefaults.cardColors(containerColor = BrandGreenLight),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "今日待复习 ${queue.size} 条",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = BrandGreen
                                )
                                Text(
                                    "按记忆曲线安排，今天该回顾了",
                                    fontSize = 12.sp,
                                    color = Color(0xFF557755)
                                )
                            }
                            Button(
                                onClick = {
                                    val q = viewModel.todayQueue()
                                    if (q.isNotEmpty()) reviewQueue = q
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = BrandGreen),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("开始复习")
                            }
                        }
                    }
                }
            }

            // 条目列表
            if (sorted.isEmpty()) {
                item {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 60.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "还没有备忘\n点右下角「+」记下第一条",
                            fontSize = 13.sp,
                            color = Color.Gray,
                            textAlign = TextAlign.Center,
                            lineHeight = 20.sp
                        )
                    }
                }
            } else {
                item { Spacer(Modifier.height(10.dp)) }
                items(sorted, key = { it.id }) { memo ->
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 5.dp)) {
                        MemoCard(
                            memo = memo,
                            tagNames = memo.tagIds.mapNotNull { id ->
                                viewModel.tags.find { it.id == id }?.name
                            },
                            onClick = { openEditor(memo) }
                        )
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { openEditor(null) },
            containerColor = BrandGreen,
            contentColor = Color.White,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
        ) {
            Icon(Icons.Filled.Add, contentDescription = "新建备忘")
        }
    }
}

@Composable
private fun MemoCard(
    memo: Memo,
    tagNames: List<String>,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(0xFFE0E0E0)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                memo.title.ifBlank { "（无标题）" },
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val preview = markdownToPlain(memo.content)
            if (preview.isNotBlank()) {
                Text(
                    preview,
                    fontSize = 13.sp,
                    color = Color(0xFF666666),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // 底部单行元信息：类型徽章 + 情境标签靠左，提醒日期右对齐
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TypeBadge(memo)
                if (tagNames.isNotEmpty()) {
                    // 最多展示 3 个标签，其余折叠为 +N，超出省略，避免挤压错位
                    val shown = tagNames.take(3).joinToString(" ") { "#$it" }
                    val extra = tagNames.size - 3
                    Text(
                        text = if (extra > 0) "$shown +$extra" else shown,
                        fontSize = 11.sp,
                        color = Color(0xFF999999),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                // 已巩固条目徽章已表达状态，右侧不再重复；已停用保留提示
                if (!memo.graduated) {
                    Text(
                        dueLabel(memo),
                        fontSize = 11.sp,
                        color = if (!memo.enabled) Color.Gray else BrandGreen,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun TypeBadge(memo: Memo) {
    val text = when {
        memo.graduated -> "已巩固"
        memo.type == MemoType.DOCTRINE ->
            "教条 · ${memo.doctrinePeriod?.label ?: DoctrinePeriod.QUARTER.label}"
        else -> "曲线 · 第${minOf(memo.curveStep + 1, 7)}/7档"
    }
    Box(
        Modifier
            .background(BrandGreenLight, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(text, fontSize = 11.sp, color = BrandGreen)
    }
}

private fun dueLabel(memo: Memo): String {
    return when {
        memo.graduated -> "已巩固"
        !memo.enabled -> "已停用"
        memo.nextDueAt <= System.currentTimeMillis() -> "今日提醒"
        else -> "下次提醒 ${SimpleDateFormat("M月d日", Locale.CHINA).format(Date(memo.nextDueAt))}"
    }
}
