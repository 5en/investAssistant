package com.example.investassistant.ui.memo.notif

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机 / 应用更新 / 系统时间变更 / 时区变更后重排每日闹钟与兜底任务 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                runCatching { DailyAlarm.schedule(context) }
                runCatching { ReminderFallback.ensure(context) }
            }
        }
    }
}
