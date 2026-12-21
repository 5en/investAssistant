package com.example.investassistant.ui.macro

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val LINKAGE_PREFS = "macro_us_linkage"
private const val KEY_CONFIRMED = "confirmed"
private const val KEY_CANDIDATE = "candidate"
private const val KEY_CANDIDATE_COUNT = "candidate_count"
private const val KEY_LAST_DATE = "last_date"
private const val KEY_TODAY_STAGE = "today_stage"
private const val KEY_TODAY_PENDING = "today_pending"
private const val KEY_TODAY_PENDING_DAYS = "today_pending_days"

/** 当日联动用的美国档位；[pendingLive] 为转好但尚未确认的新档位（确认中，[pendingDays]/3 天） */
data class UsLinkageStage(
    val stage: String,
    val pendingLive: String? = null,
    val pendingDays: Int = 0
)

/**
 * 跨市场联动的美国档位（对应后端 state.regions["us"] 的 confirmed / candidate / candidate_count，
 * 2026-12-21 候选 A「联动放宽等确认」，规则见 [linkageUsStage]）：
 * - 按自然日推进一次（同后端 process_region 的 3 天确认状态机），同日重复调用返回当日结果；
 * - 美国档位转好时等确认，转差当日即用最新档位（只推迟加仓、从不推迟减仓）。
 * 多日未打开 App 时本地确认进度可能滞后于后端（与鱼身持有状态的本地持久化同一局限）。
 */
fun resolveUsLinkageStage(context: Context, usLatest: String): UsLinkageStage {
    val prefs = context.applicationContext
        .getSharedPreferences(LINKAGE_PREFS, Context.MODE_PRIVATE)
    val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    if (prefs.getString(KEY_LAST_DATE, null) == today) {
        val stage = prefs.getString(KEY_TODAY_STAGE, null)
        if (stage != null) {
            val pending = prefs.getString(KEY_TODAY_PENDING, null)
            return UsLinkageStage(
                stage = stage,
                pendingLive = pending,
                pendingDays = if (pending != null) prefs.getInt(KEY_TODAY_PENDING_DAYS, 0) else 0
            )
        }
    }
    val savedConfirmed = prefs.getString(KEY_CONFIRMED, null)
    if (savedConfirmed == null) {
        // 首次运行：记录基线（同后端 process_region 首次运行）
        prefs.edit()
            .putString(KEY_CONFIRMED, usLatest)
            .putString(KEY_CANDIDATE, null)
            .putInt(KEY_CANDIDATE_COUNT, 0)
            .putString(KEY_LAST_DATE, today)
            .putString(KEY_TODAY_STAGE, usLatest)
            .putString(KEY_TODAY_PENDING, null)
            .putInt(KEY_TODAY_PENDING_DAYS, 0)
            .apply()
        return UsLinkageStage(usLatest)
    }
    var confirmed: String = savedConfirmed
    var candidate: String? = prefs.getString(KEY_CANDIDATE, null)
    var count = prefs.getInt(KEY_CANDIDATE_COUNT, 0)
    // 1) 当日联动档位：先按昨日状态判定（与后端「先算中国联动、再推进美国状态机」一致）
    val linkage = linkageUsStage(usLatest, confirmed, candidate, count)
    val waitConfirm = linkage != usLatest
    // 2) 推进美国档位确认状态机（与后端 process_region 一致）
    if (usLatest == confirmed) {
        candidate = null
        count = 0
    } else if (candidate == usLatest) {
        count += 1
    } else {
        candidate = usLatest
        count = 1
    }
    if (count >= LINKAGE_CONFIRM_DAYS) {
        confirmed = usLatest
        candidate = null
        count = 0
    }
    val pendingDays = if (waitConfirm) count else 0
    prefs.edit()
        .putString(KEY_CONFIRMED, confirmed)
        .putString(KEY_CANDIDATE, candidate)
        .putInt(KEY_CANDIDATE_COUNT, count)
        .putString(KEY_LAST_DATE, today)
        .putString(KEY_TODAY_STAGE, linkage)
        .putString(KEY_TODAY_PENDING, if (waitConfirm) usLatest else null)
        .putInt(KEY_TODAY_PENDING_DAYS, pendingDays)
        .apply()
    return UsLinkageStage(linkage, if (waitConfirm) usLatest else null, pendingDays)
}
