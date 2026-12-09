package com.example.investassistant.ui.memo.notif

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.example.investassistant.ui.memo.data.MemoSPUtils
import java.util.concurrent.TimeUnit

/** WorkManager 每日兜底：闹钟丢失 / 被 ROM 冻结推迟时，用周期任务补发当日提醒 */
class ReminderFallbackWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        runCatching { ReminderDelivery.deliver(applicationContext) }
        return Result.success()
    }
}

/**
 * 兜底任务排期：
 * - 首次运行安排在下一次复习时刻 + 30 分钟；
 * - 之后每 12 小时运行一次，未到提醒时刻 / 当天已提醒会自动跳过；
 * - 开机、进程首次启动时调用 [ensure]（不重置已有排期），提醒时间或开关变化时调用 [reschedule]。
 */
object ReminderFallback {
    private const val WORK_NAME = "memo_daily_fallback"
    private const val FIRST_DELAY_AFTER_REVIEW_MS = 30 * 60 * 1000L

    fun ensure(context: Context) = enqueue(context, ExistingPeriodicWorkPolicy.KEEP)

    fun reschedule(context: Context) =
        enqueue(context, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE)

    private fun enqueue(context: Context, policy: ExistingPeriodicWorkPolicy) {
        val app = context.applicationContext
        val wm = WorkManager.getInstance(app)
        val settings = MemoSPUtils.getSettings()
        if (!settings.notificationsEnabled) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val firstAt = DailyAlarm.nextTriggerTime(settings.reviewHour, settings.reviewMinute) +
            FIRST_DELAY_AFTER_REVIEW_MS
        val delay = (firstAt - System.currentTimeMillis()).coerceAtLeast(60_000L)
        val request = PeriodicWorkRequestBuilder<ReminderFallbackWorker>(12, TimeUnit.HOURS)
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, policy, request)
    }
}
