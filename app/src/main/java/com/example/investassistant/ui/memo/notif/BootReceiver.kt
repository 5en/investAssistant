package com.example.investassistant.ui.memo.notif

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机 / 系统时间变更 / 时区变更后重排每日闹钟 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> DailyAlarm.schedule(context)
        }
    }
}
