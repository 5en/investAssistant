package com.example.investassistant.ui.memo

import com.example.investassistant.ui.memo.data.DoctrinePeriod
import com.example.investassistant.ui.memo.data.Memo
import com.example.investassistant.ui.memo.data.MemoSettings
import com.example.investassistant.ui.memo.data.MemoType
import com.example.investassistant.ui.memo.data.ReviewResult
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 排期算法（纯函数，无 Android 依赖，便于测试）：
 * - 普通备忘：艾宾浩斯曲线 1/2/4/7/15/30/60 天，三键复习调整档位
 * - 教条：固定 90/182/365 天周期，复习结果不影响周期
 */
object ReviewScheduler {

    /** 普通备忘曲线间隔（天） */
    val CURVE_INTERVALS = listOf(1, 2, 4, 7, 15, 30, 60)

    /** 普通备忘走满多少档后毕业 */
    val CURVE_MAX_STEP = CURVE_INTERVALS.size

    fun startOfDay(timeMillis: Long): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = timeMillis
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun addDays(timeMillis: Long, days: Int): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = timeMillis
        cal.add(Calendar.DAY_OF_YEAR, days)
        return cal.timeInMillis
    }

    /** 今天 0 点之后 days 天的 0 点 */
    fun daysAfterToday(days: Int, now: Long = System.currentTimeMillis()): Long =
        addDays(startOfDay(now), days)

    /** 新建条目时的首次排期：普通备忘明天到期，教条按周期到期 */
    fun initialSchedule(memo: Memo, now: Long = System.currentTimeMillis()): Memo {
        val due = when (memo.type) {
            MemoType.NORMAL -> daysAfterToday(CURVE_INTERVALS[0], now)
            MemoType.DOCTRINE -> daysAfterToday(
                memo.doctrinePeriod?.days ?: DoctrinePeriod.QUARTER.days,
                now
            )
        }
        return memo.copy(
            nextDueAt = due,
            createdAt = if (memo.createdAt <= 0L) now else memo.createdAt,
            updatedAt = now
        )
    }

    /** 应用复习结果，返回更新后的备忘 */
    fun applyResult(
        memo: Memo,
        result: ReviewResult,
        now: Long = System.currentTimeMillis()
    ): Memo {
        return when (memo.type) {
            MemoType.NORMAL -> {
                val step = when (result) {
                    ReviewResult.REMEMBERED -> memo.curveStep + 1
                    ReviewResult.VAGUE -> memo.curveStep
                    ReviewResult.FORGOT -> 0
                }
                val base = memo.copy(
                    reviewCount = memo.reviewCount + 1,
                    lastResult = result,
                    lastReviewAt = now,
                    updatedAt = now
                )
                if (step >= CURVE_MAX_STEP) {
                    // 走完曲线，毕业不再提醒
                    base.copy(curveStep = CURVE_MAX_STEP, graduated = true)
                } else {
                    base.copy(
                        curveStep = step,
                        nextDueAt = daysAfterToday(CURVE_INTERVALS[step], now)
                    )
                }
            }
            MemoType.DOCTRINE -> memo.copy(
                nextDueAt = daysAfterToday(
                    memo.doctrinePeriod?.days ?: DoctrinePeriod.QUARTER.days,
                    now
                ),
                reviewCount = memo.reviewCount + 1,
                lastResult = result,
                lastReviewAt = now,
                updatedAt = now
            )
        }
    }

    /** 已毕业条目重新开始曲线 */
    fun restart(memo: Memo, now: Long = System.currentTimeMillis()): Memo {
        val reset = memo.copy(
            curveStep = 0,
            graduated = false,
            reviewCount = 0,
            lastResult = null,
            lastReviewAt = null,
            enabled = true
        )
        return initialSchedule(reset, now)
    }

    /** 是否今天到期（到期日 <= 今天） */
    fun isDueToday(memo: Memo, now: Long = System.currentTimeMillis()): Boolean =
        memo.enabled && !memo.graduated && memo.nextDueAt <= startOfDay(addDays(now, 1))

    /** yyyy-MM-dd 日期串，用于跨天判断 */
    fun dateString(timeMillis: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timeMillis))

    /**
     * 今日剩余可复习条数 = 每日上限 - 今日已复习。
     * 已复习条数按 reviewedDate 判断，跨天自动视为 0。
     */
    fun remainingQuota(settings: MemoSettings, now: Long = System.currentTimeMillis()): Int {
        val reviewed =
            if (settings.reviewedDate == dateString(now)) settings.reviewedCount else 0
        return (settings.dailyLimit - reviewed).coerceAtLeast(0)
    }

    /**
     * 今日复习队列 = 到期条目 + 生效情境标签的轮播条目（每标签 1 条，最久未复习优先），
     * 按“今日剩余额度”截断；额度用完返回空，当天不再出现新的待复习。
     */
    fun buildTodayQueue(
        memos: List<Memo>,
        activeTagIds: Set<String>,
        limit: Int,
        now: Long = System.currentTimeMillis()
    ): List<Memo> {
        if (limit <= 0) return emptyList()
        val due = memos.filter { isDueToday(it, now) }.sortedBy { it.nextDueAt }
        val dueIds = due.map { it.id }.toSet()
        val rotation = activeTagIds.flatMap { tagId ->
            memos.asSequence()
                .filter { it.enabled && !it.graduated && it.id !in dueIds && it.tagIds.contains(tagId) }
                .sortedBy { it.lastReviewAt ?: 0L }
                .take(1)
                .toList()
        }.distinctBy { it.id }
        return (due + rotation).take(limit)
    }
}
