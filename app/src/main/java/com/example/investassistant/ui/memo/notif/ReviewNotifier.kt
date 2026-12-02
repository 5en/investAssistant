package com.example.investassistant.ui.memo.notif

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.investassistant.R
import com.example.investassistant.ui.activity.MainActivity

/** 复习提醒通知：渠道管理 + 汇总通知 / 每月情境检查通知发送 */
object ReviewNotifier {
    const val CHANNEL_ID = "memo_review_reminder"
    const val CHANNEL_ID_SITUATION = "memo_situation_check"
    const val EXTRA_OPEN_REVIEW = "extra_open_review"
    const val EXTRA_OPEN_MEMO = "extra_open_memo"
    private const val NOTIFICATION_ID = 1001
    private const val NOTIFICATION_ID_SITUATION = 1002

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val review = NotificationChannel(
                CHANNEL_ID,
                "记忆复习提醒",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "按记忆曲线提醒你回顾已记录的备忘"
            }
            val situation = NotificationChannel(
                CHANNEL_ID_SITUATION,
                "情境检查提醒",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "每月提醒你复核当前市场情境标签"
            }
            nm.createNotificationChannel(review)
            nm.createNotificationChannel(situation)
        }
    }

    fun canNotify(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** 发送每日汇总通知，点击进入复习流程。返回是否真正发出（用于决定是否记录已提醒日期） */
    fun showReviewNotification(context: Context, count: Int): Boolean {
        if (!canNotify(context)) return false
        ensureChannel(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(EXTRA_OPEN_REVIEW, true)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("今天有 $count 条备忘待复习")
            .setContentText("点开回顾一遍，把纪律记牢")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        return runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }.isSuccess
    }

    /** 每月情境检查提醒：引导复核当前市场情境标签，点击直达备忘页的情境开关 */
    fun showSituationCheckNotification(context: Context) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(EXTRA_OPEN_MEMO, true)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = "当前市场处于什么环境？去点亮降息/加息/恐慌/流动性危机等情境标签，" +
            "相关教条会每日提醒你。"
        val notification = NotificationCompat.Builder(context, CHANNEL_ID_SITUATION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("每月情境检查")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_SITUATION, notification)
        }
    }
}
