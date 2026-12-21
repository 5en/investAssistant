package com.example.investassistant.ui.macro

import android.content.Context

private const val BODY_HOLD_PREFS = "macro_body_hold"
private const val KEY_PREFIX = "holding_"

/**
 * 鱼身持有状态本地持久化（对应后端 state.regions[*].body_holding）。
 *
 * App 每次拿到新数据（按 data 实例 remember 一次）以本地保存的上一状态推进一次：
 * 规则与后端 compute_region 一致（三要素 3/3 进入；已持有且总分 ≥ +2、三要素 ≥ 2/3 继续；
 * 否则退出）。参考资产缺失（confirm == null）时冻结：保持原状态不做进出，
 * UI 展示「鱼身 · 冻结（数据暂缺）/ 三要素今日未复核」（与后端冻结提醒同口径，2026-12-21）。
 */
fun resolveBodyHolding(
    context: Context,
    region: MacroRegion,
    confirm: BodyConfirm?,
    score: Int
): Boolean {
    val prefs = context.applicationContext
        .getSharedPreferences(BODY_HOLD_PREFS, Context.MODE_PRIVATE)
    val key = KEY_PREFIX + region.name
    val prev = prefs.getBoolean(key, false)
    if (confirm == null || confirm.totalCount <= 0) return prev
    val holding = nextBodyHolding(prev, confirm.totalCount, confirm.confirmedCount, score)
    if (holding != prev) {
        prefs.edit().putBoolean(key, holding).apply()
    }
    return holding
}
