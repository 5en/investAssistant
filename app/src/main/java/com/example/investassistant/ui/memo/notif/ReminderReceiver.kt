package com.example.investassistant.ui.memo.notif

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 每日复习闹钟触发（主/备闹钟共用）：投递当日提醒，并重排下一次主备闹钟 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DailyAlarm.ACTION_DAILY_REVIEW) return
        // 幂等投递：当天已提醒过会自动跳过，主闹钟与备用闹钟重复触发也安全
        runCatching { ReminderDelivery.deliver(context) }
        runCatching { DailyAlarm.schedule(context) }
    }
}
