package com.example.investassistant.ui.memo.notif

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.investassistant.ui.memo.ReviewScheduler
import com.example.investassistant.ui.memo.data.MemoSPUtils
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 每日复习闹钟触发：计算今日队列，有内容则发汇总通知，并重排明天的闹钟 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DailyAlarm.ACTION_DAILY_REVIEW) return
        val settings = MemoSPUtils.getSettings()
        if (settings.notificationsEnabled) {
            val queue = ReviewScheduler.buildTodayQueue(
                memos = MemoSPUtils.getMemos(),
                activeTagIds = MemoSPUtils.getActiveTagIds(),
                limit = settings.dailyLimit
            )
            if (queue.isNotEmpty()) {
                // 只有通知真正发出才记录已提醒日期，否则当天启动补偿还能补发
                val posted = ReviewNotifier.showReviewNotification(context, queue.size)
                if (posted) {
                    MemoSPUtils.saveSettings(
                        settings.copy(lastNotifiedDate = todayString())
                    )
                }
            }
            // 每月 1 号：额外提醒复核情境标签（与复习队列无关）
            if (Calendar.getInstance().get(Calendar.DAY_OF_MONTH) == 1) {
                ReviewNotifier.showSituationCheckNotification(context)
            }
        }
        // 重排下一次（明天同一时刻）
        DailyAlarm.schedule(context)
    }

    private fun todayString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
}
