package com.example.investassistant.ui.compose.memo

import android.app.AlarmManager
import android.app.TimePickerDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.investassistant.ui.activity.InvestmentActivity
import com.example.investassistant.ui.memo.MemoViewModel
import com.example.investassistant.ui.memo.data.Tag
import com.example.investassistant.ui.memo.notif.DailyAlarm
import com.example.investassistant.ui.memo.notif.ReviewNotifier
import com.example.investassistant.ui.theme.BrandGreen
import java.util.Locale

/** 尝试打开各厂商的自启动/后台运行设置页；找不到则退回应用详情页并提示 */
private fun openAutostartSettings(context: Context) {
    val candidates = listOf(
        ComponentName(
            "com.coloros.safecenter",
            "com.coloros.safecenter.permission.startup.StartupAppListActivity"
        ),
        ComponentName(
            "com.oplus.safecenter",
            "com.oplus.safecenter.permission.startup.StartupAppListActivity"
        ),
        ComponentName(
            "com.miui.securitycenter",
            "com.miui.permcenter.autostart.AutoStartManagementActivity"
        ),
        ComponentName(
            "com.vivo.permissionmanager",
            "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
        ),
        ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ComponentName(
            "com.huawei.systemmanager",
            "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
        ),
        ComponentName(
            "com.huawei.systemmanager",
            "com.huawei.systemmanager.optimize.process.ProtectActivity"
        ),
        ComponentName(
            "com.hihonor.systemmanager",
            "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
        ),
        ComponentName("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity")
    )
    val launched = candidates.any { component ->
        runCatching {
            context.startActivity(
                Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.isSuccess
    }
    if (launched) return
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            )
        )
    }
    Toast.makeText(
        context,
        "未找到自启动设置页，请在系统设置的应用管理里允许本应用自启动/后台运行",
        Toast.LENGTH_LONG
    ).show()
}

/** 设置页：提醒配置、权限状态、情境标签管理、数据备份 */
@Composable
fun SettingsScreen(viewModel: MemoViewModel) {
    val context = LocalContext.current
    val settings = viewModel.settings

    fun canScheduleExact(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
                .canScheduleExactAlarms()
    fun isBatteryExempt(): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .isIgnoringBatteryOptimizations(context.packageName)

    var hasNotifPermission by remember { mutableStateOf(ReviewNotifier.canNotify(context)) }
    var exactAlarmGranted by remember { mutableStateOf(canScheduleExact()) }
    var batteryExempt by remember { mutableStateOf(isBatteryExempt()) }

    // 从系统设置返回前台时重新检测所有权限，并按最新状态重排主/备闹钟
    LifecycleResumeEffect(Unit) {
        hasNotifPermission = ReviewNotifier.canNotify(context)
        exactAlarmGranted = canScheduleExact()
        batteryExempt = isBatteryExempt()
        runCatching { DailyAlarm.schedule(context) }
        onPauseOrDispose { }
    }

    var showAddTag by remember { mutableStateOf(false) }
    var newTagName by remember { mutableStateOf("") }
    var editingTag by remember { mutableStateOf<Tag?>(null) }
    var editingTagName by remember { mutableStateOf("") }

    // 情境标签拖拽排序：当前被拖标签、拖动位移、各行高度（用于交换阈值）
    var draggingTagId by remember { mutableStateOf<String?>(null) }
    var tagDragOffset by remember { mutableStateOf(0f) }
    val tagRowHeights = remember { mutableStateMapOf<String, Float>() }
    val haptic = LocalHapticFeedback.current

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(viewModel.exportBackup().toByteArray(Charsets.UTF_8))
            } ?: error("无法写入文件")
        }.isSuccess
        Toast.makeText(
            context,
            if (ok) "导出成功" else "导出失败",
            Toast.LENGTH_SHORT
        ).show()
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val json = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        val ok = json != null && viewModel.importBackup(json)
        Toast.makeText(
            context,
            if (ok) "导入成功" else "导入失败：文件格式不正确",
            Toast.LENGTH_SHORT
        ).show()
    }

    fun openSettingsIntent(intent: Intent) {
        runCatching { context.startActivity(intent) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = 16.dp)
        ) {
            Text("设置", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("投资入口、提醒、标签与数据备份", fontSize = 12.sp, color = Color.Gray)
        }
        Spacer(Modifier.height(16.dp))

        // ===== 投资 =====
        SettingsSection("投资") {
            SettingsRow(
                title = "投资记录",
                subtitle = "记录投资决策、历史记录与统计分析",
                onClick = {
                    context.startActivity(Intent(context, InvestmentActivity::class.java))
                }
            ) {
                Text("进入 ›", fontSize = 13.sp, color = BrandGreen)
            }
        }

        // ===== 提醒 =====
        SettingsSection("提醒") {
            if (settings.notificationsEnabled &&
                (!hasNotifPermission || !exactAlarmGranted || !batteryExempt)
            ) {
                Text(
                    "有权限未开启，每日提醒可能被系统延迟或吞掉，请逐项开启下方标红项",
                    fontSize = 12.sp,
                    color = Color(0xFFC62828),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
            SettingsRow(title = "通知提醒") {
                Switch(
                    checked = settings.notificationsEnabled,
                    onCheckedChange = {
                        viewModel.updateSettings(settings.copy(notificationsEnabled = it))
                    }
                )
            }
            SettingsRow(
                title = "每日复习时间",
                subtitle = "到点检查待复习内容并推送汇总提醒",
                onClick = {
                    TimePickerDialog(
                        context,
                        { _, hour, minute ->
                            viewModel.updateSettings(
                                settings.copy(reviewHour = hour, reviewMinute = minute)
                            )
                        },
                        settings.reviewHour,
                        settings.reviewMinute,
                        true
                    ).show()
                }
            ) {
                Text(
                    String.format(Locale.CHINA, "%02d:%02d", settings.reviewHour, settings.reviewMinute),
                    fontSize = 14.sp,
                    color = BrandGreen
                )
            }
            SettingsRow(title = "每日复习上限", subtitle = "超出的顺延到明天，不会丢失") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        if (settings.dailyLimit > 1) {
                            viewModel.updateSettings(settings.copy(dailyLimit = settings.dailyLimit - 1))
                        }
                    }) { Text("−", fontSize = 18.sp) }
                    Text("${settings.dailyLimit} 条", fontSize = 14.sp)
                    TextButton(onClick = {
                        if (settings.dailyLimit < 20) {
                            viewModel.updateSettings(settings.copy(dailyLimit = settings.dailyLimit + 1))
                        }
                    }) { Text("+", fontSize = 18.sp) }
                }
            }
            SettingsRow(
                title = "通知权限",
                subtitle = if (hasNotifPermission) "已开启" else "未开启，点击去开启",
                onClick = {
                    openSettingsIntent(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    )
                }
            ) { StatusDot(hasNotifPermission) }
            SettingsRow(
                title = "精确提醒权限",
                subtitle = if (exactAlarmGranted) "已开启" else "未开启，提醒可能延迟",
                onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        openSettingsIntent(
                            Intent(
                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                }
            ) { StatusDot(exactAlarmGranted) }
            SettingsRow(
                title = "电池优化豁免",
                subtitle = if (batteryExempt) "已豁免，提醒可按时送达" else "未豁免，提醒可能被系统延迟",
                onClick = {
                    // 优先直接弹系统豁免对话框（点允许后进入 AOSP 白名单，状态即时变绿）
                    val requestIntent = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    )
                    val launched = runCatching { context.startActivity(requestIntent) }.isSuccess
                    if (!launched) {
                        openSettingsIntent(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }
            ) { StatusDot(batteryExempt) }
            SettingsRow(
                title = "后台运行（自启动）",
                subtitle = "允许本应用自启动与后台活动；系统不支持状态查询，需手动确认",
                onClick = { openAutostartSettings(context) }
            ) {
                Text("去设置", fontSize = 13.sp, color = BrandGreen)
            }
        }

        // ===== 情境标签 =====
        SettingsSection("情境标签") {
            if (viewModel.tags.isEmpty()) {
                Text(
                    "暂无标签",
                    fontSize = 12.sp,
                    color = Color.Gray,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            } else if (viewModel.tags.size > 1) {
                Text(
                    "长按拖动可调整顺序",
                    fontSize = 11.sp,
                    color = Color.Gray,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
                )
            }
            viewModel.tags.forEach { tag ->
                key(tag.id) {
                    val dragging = draggingTagId == tag.id
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer { translationY = if (dragging) tagDragOffset else 0f }
                            .background(if (dragging) Color.White else Color.Transparent)
                            .then(
                                if (dragging) Modifier.shadow(6.dp, RoundedCornerShape(8.dp))
                                else Modifier
                            )
                            .onGloballyPositioned {
                                tagRowHeights[tag.id] = it.size.height.toFloat()
                            }
                            .pointerInput(tag.id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        draggingTagId = tag.id
                                        tagDragOffset = 0f
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        tagDragOffset += dragAmount.y
                                        val from = viewModel.tags.indexOfFirst { it.id == tag.id }
                                        if (from < 0) return@detectDragGesturesAfterLongPress
                                        if (tagDragOffset > 0f) {
                                            // 向下拖：越过下一行一半高度即交换
                                            val next = viewModel.tags.getOrNull(from + 1)
                                            val h = next?.let { tagRowHeights[it.id] }
                                                ?: return@detectDragGesturesAfterLongPress
                                            if (tagDragOffset > h / 2f) {
                                                viewModel.moveTag(from, from + 1)
                                                tagDragOffset -= h
                                            }
                                        } else if (tagDragOffset < 0f) {
                                            // 向上拖：越过上一行一半高度即交换
                                            val prev = viewModel.tags.getOrNull(from - 1)
                                            val h = prev?.let { tagRowHeights[it.id] }
                                                ?: return@detectDragGesturesAfterLongPress
                                            if (-tagDragOffset > h / 2f) {
                                                viewModel.moveTag(from, from - 1)
                                                tagDragOffset += h
                                            }
                                        }
                                    },
                                    onDragEnd = {
                                        draggingTagId = null
                                        tagDragOffset = 0f
                                    },
                                    onDragCancel = {
                                        draggingTagId = null
                                        tagDragOffset = 0f
                                    }
                                )
                            }
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Menu,
                            contentDescription = "长按拖动排序",
                            tint = if (dragging) BrandGreen else Color(0xFFCCCCCC),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(tag.name, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        IconButton(onClick = {
                            editingTag = tag
                            editingTagName = tag.name
                        }) {
                            Icon(
                                Icons.Filled.Edit,
                                contentDescription = "编辑标签",
                                tint = Color(0xFF999999),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(onClick = { viewModel.deleteTag(tag.id) }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "删除标签",
                                tint = Color(0xFF999999),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
            TextButton(
                onClick = { showAddTag = true },
                modifier = Modifier.padding(horizontal = 8.dp)
            ) {
                Text("＋ 新增标签", color = BrandGreen)
            }
        }

        // ===== 数据备份 =====
        SettingsSection("数据备份") {
            SettingsRow(
                title = "导出备份",
                subtitle = "保存为 JSON 文件，防止换机丢失",
                onClick = { exportLauncher.launch("invest_memo_backup.json") }
            ) {
                Text("导出", fontSize = 13.sp, color = BrandGreen)
            }
            SettingsRow(
                title = "导入备份",
                subtitle = "从 JSON 文件恢复（覆盖当前数据）",
                onClick = { importLauncher.launch(arrayOf("application/json")) }
            ) {
                Text("导入", fontSize = 13.sp, color = BrandGreen)
            }
        }

        Spacer(Modifier.height(32.dp))
    }

    // 新增标签
    if (showAddTag) {
        AlertDialog(
            onDismissRequest = { showAddTag = false },
            title = { Text("新增情境标签") },
            text = {
                OutlinedTextField(
                    value = newTagName,
                    onValueChange = { newTagName = it },
                    label = { Text("标签名称") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (viewModel.addTag(newTagName)) {
                        showAddTag = false
                        newTagName = ""
                    } else {
                        Toast.makeText(context, "名称不能为空或重复", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("添加") }
            },
            dismissButton = {
                TextButton(onClick = { showAddTag = false }) { Text("取消") }
            }
        )
    }

    // 重命名标签
    editingTag?.let { tag ->
        AlertDialog(
            onDismissRequest = { editingTag = null },
            title = { Text("重命名标签") },
            text = {
                OutlinedTextField(
                    value = editingTagName,
                    onValueChange = { editingTagName = it },
                    label = { Text("标签名称") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (viewModel.renameTag(tag.id, editingTagName)) {
                        editingTag = null
                    } else {
                        Toast.makeText(context, "名称不能为空或重复", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingTag = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp)
    ) {
        Text(
            title,
            fontSize = 12.sp,
            color = Color.Gray,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
        )
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            border = BorderStroke(1.dp, Color(0xFFEEEEEE)),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(Modifier.padding(vertical = 4.dp), content = content)
        }
    }
}

@Composable
private fun SettingsRow(
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp)
            if (subtitle != null) {
                Text(subtitle, fontSize = 11.sp, color = Color.Gray)
            }
        }
        trailing()
    }
}

@Composable
private fun StatusDot(granted: Boolean) {
    Box(
        Modifier
            .size(10.dp)
            .background(
                if (granted) BrandGreen else Color(0xFFE0A800),
                CircleShape
            )
    )
}
