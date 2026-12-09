package com.example.investassistant.ui.memo.notif

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.investassistant.ui.activity.MainActivity
import com.example.investassistant.ui.memo.data.MemoSPUtils
import java.util.Calendar

/** 每日复习闹钟：每天固定复习时间触发一次汇总检查 */
object DailyAlarm {
    private const val REQUEST_CODE = 2001
    /** 备用闹钟：主闹钟之后 90 分钟再触发一次（接收端幂等，当天已提醒会自动跳过） */
    private const val BACKUP_REQUEST_CODE = 2002
    private const val BACKUP_DELAY_MS = 90 * 60 * 1000L
    private const val SHOW_REQUEST_CODE = 3001
    const val ACTION_DAILY_REVIEW = "com.example.investassistant.action.DAILY_REVIEW"

    fun schedule(context: Context) {
        val settings = MemoSPUtils.getSettings()
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context)
        if (!settings.notificationsEnabled) {
            am.cancel(pi)
            am.cancel(backupPendingIntent(context))
            return
        }
        val triggerAt = nextTriggerTime(settings.reviewHour, settings.reviewMinute)
        // 使用闹钟类闹钟（setAlarmClock）：系统最高优先级，
        // 国产 ROM 的速冻/闹钟代理（如 ColorOS OplusAlarmAdjustment）一般不会推迟它，
        // 代价是状态栏会显示“下一个闹钟”图标。
        val showIntent = PendingIntent.getActivity(
            context,
            SHOW_REQUEST_CODE,
            Intent(context, MainActivity::class.java).apply {
                putExtra(ReviewNotifier.EXTRA_OPEN_REVIEW, true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val ok = runCatching {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent), pi)
        }.isSuccess
        if (!ok) {
            // 极少数设备 setAlarmClock 失败（如未授予“闹钟和提醒”权限）时，退回普通精确/非精确闹钟
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
        }
        // 备用闹钟：主闹钟 90 分钟后再触发一次，用于对抗 ROM 吞掉主闹钟、
        // 或主闹钟投递时进程被冻结的情况（非精确闹钟无需精确闹钟权限）
        runCatching {
            am.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt + BACKUP_DELAY_MS,
                backupPendingIntent(context)
            )
        }
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pendingIntent(context))
        am.cancel(backupPendingIntent(context))
    }

    private fun pendingIntent(context: Context): PendingIntent = broadcast(context, REQUEST_CODE)

    private fun backupPendingIntent(context: Context): PendingIntent =
        broadcast(context, BACKUP_REQUEST_CODE)

    private fun broadcast(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).setAction(ACTION_DAILY_REVIEW)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 下一次触发时间：今天的复习时刻已过则排到明天 */
    fun nextTriggerTime(hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }
}
