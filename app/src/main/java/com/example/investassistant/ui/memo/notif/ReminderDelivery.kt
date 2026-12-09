package com.example.investassistant.ui.memo.notif

import android.content.Context
import com.example.investassistant.ui.memo.ReviewScheduler
import com.example.investassistant.ui.memo.data.MemoSPUtils
import java.util.Calendar

/**
 * 每日提醒的统一投递入口：主/备闹钟、WorkManager 兜底、App 启动补偿共用。
 * 幂等：同一天最多发一条复习汇总通知、一条月度情境检查通知。
 */
object ReminderDelivery {

    /** 返回本次是否真正发出了通知（用于调试与未来扩展） */
    fun deliver(context: Context): Boolean {
        val app = context.applicationContext
        val settings = MemoSPUtils.getSettings()
        if (!settings.notificationsEnabled) return false
        if (!ReviewNotifier.canNotify(app)) return false

        val now = Calendar.getInstance()
        val nowMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        // 还没到今天设定的提醒时刻，什么都不发
        if (nowMinutes < settings.reviewHour * 60 + settings.reviewMinute) return false

        val today = ReviewScheduler.dateString()
        var posted = false

        if (settings.lastNotifiedDate != today) {
            val queue = ReviewScheduler.buildTodayQueue(
                memos = MemoSPUtils.getMemos(),
                activeTagIds = MemoSPUtils.getActiveTagIds(),
                // 今日剩余额度（每日上限 - 今日已复习），额度用完则不再提醒
                limit = ReviewScheduler.remainingQuota(settings)
            )
            if (queue.isNotEmpty() && ReviewNotifier.showReviewNotification(app, queue.size)) {
                // 只有通知真正发出才记录已提醒日期，否则后续兜底还能补发
                MemoSPUtils.saveSettings(settings.copy(lastNotifiedDate = today))
                posted = true
            }
        }

        // 每月 1 号：额外提醒复核情境标签（与复习队列无关），同一天只提醒一次
        if (now.get(Calendar.DAY_OF_MONTH) == 1 && MemoSPUtils.getSituationCheckDate() != today) {
            ReviewNotifier.showSituationCheckNotification(app)
            MemoSPUtils.saveSituationCheckDate(today)
            posted = true
        }
        return posted
    }
}
