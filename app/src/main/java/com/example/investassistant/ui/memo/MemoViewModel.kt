package com.example.investassistant.ui.memo

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.example.investassistant.ui.memo.data.Memo
import com.example.investassistant.ui.memo.data.MemoSPUtils
import com.example.investassistant.ui.memo.data.MemoSettings
import com.example.investassistant.ui.memo.data.PRESET_TAG_NAMES
import com.example.investassistant.ui.memo.data.ReviewResult
import com.example.investassistant.ui.memo.data.Tag
import com.example.investassistant.ui.memo.notif.DailyAlarm
import com.example.investassistant.ui.memo.notif.ReviewNotifier
import java.util.Calendar
import java.util.UUID

/**
 * 备忘模块状态：列表、标签、情境开关、设置。
 * 全部数据落在 MemoSPUtils（本地 SP + Gson）。
 */
class MemoViewModel(application: Application) : AndroidViewModel(application) {

    var memos by mutableStateOf<List<Memo>>(emptyList())
        private set

    var tags by mutableStateOf<List<Tag>>(emptyList())
        private set

    var activeTagIds by mutableStateOf<Set<String>>(emptySet())
        private set

    var settings by mutableStateOf(MemoSPUtils.getSettings())
        private set

    init {
        ensurePresetTags()
        reload()
        runCatching { DailyAlarm.schedule(getApplication()) }
        compensateMissedNotification()
    }

    /** 首次使用时写入预置情境标签 */
    private fun ensurePresetTags() {
        val s = MemoSPUtils.getSettings()
        if (!s.tagsInitialized) {
            MemoSPUtils.saveTags(PRESET_TAG_NAMES.map { Tag(name = it) })
            MemoSPUtils.saveSettings(s.copy(tagsInitialized = true))
        }
    }

    fun reload() {
        memos = MemoSPUtils.getMemos()
        tags = MemoSPUtils.getTags()
        activeTagIds = MemoSPUtils.getActiveTagIds()
        settings = MemoSPUtils.getSettings()
    }

    // ===== 条目 =====

    fun addMemo(memo: Memo) {
        memos = memos + ReviewScheduler.initialSchedule(memo)
        persistMemos()
    }

    fun updateMemo(memo: Memo) {
        val old = memos.find { it.id == memo.id }
        var target = memo.copy(updatedAt = System.currentTimeMillis())
        if (old != null && (old.type != memo.type || old.doctrinePeriod != memo.doctrinePeriod)) {
            // 类型或周期变化时重新排期
            target = ReviewScheduler.initialSchedule(target.copy(curveStep = 0, graduated = false))
        }
        memos = memos.map { if (it.id == target.id) target else it }
        persistMemos()
    }

    fun deleteMemo(id: String) {
        memos = memos.filterNot { it.id == id }
        persistMemos()
    }

    /** 已毕业条目重新开始曲线 */
    fun restartMemo(memo: Memo) {
        updateMemo(ReviewScheduler.restart(memo))
    }

    fun reviewMemo(memoId: String, result: ReviewResult) {
        val memo = memos.find { it.id == memoId } ?: return
        val updated = ReviewScheduler.applyResult(memo, result)
        memos = memos.map { if (it.id == memoId) updated else it }
        persistMemos()
        recordReviewToday()
    }

    /** 记录今天已复习条数：达到每日上限后今日队列不再出现新条目 */
    private fun recordReviewToday() {
        val today = ReviewScheduler.dateString()
        val updated = if (settings.reviewedDate == today) {
            settings.copy(reviewedCount = settings.reviewedCount + 1)
        } else {
            settings.copy(reviewedDate = today, reviewedCount = 1)
        }
        settings = updated
        MemoSPUtils.saveSettings(updated)
    }

    // ===== 情境标签 =====

    fun toggleActiveTag(tagId: String) {
        activeTagIds =
            if (tagId in activeTagIds) activeTagIds - tagId else activeTagIds + tagId
        MemoSPUtils.saveActiveTagIds(activeTagIds)
    }

    fun addTag(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || tags.any { it.name == trimmed }) return false
        tags = tags + Tag(id = UUID.randomUUID().toString(), name = trimmed)
        MemoSPUtils.saveTags(tags)
        return true
    }

    fun renameTag(tagId: String, name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || tags.any { it.id != tagId && it.name == trimmed }) return false
        tags = tags.map { if (it.id == tagId) it.copy(name = trimmed) else it }
        MemoSPUtils.saveTags(tags)
        return true
    }

    /** 拖拽排序：把 fromIndex 处的标签移动到 toIndex，顺序即持久化顺序 */
    fun moveTag(fromIndex: Int, toIndex: Int) {
        if (fromIndex == toIndex) return
        if (fromIndex !in tags.indices || toIndex !in tags.indices) return
        tags = tags.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        MemoSPUtils.saveTags(tags)
    }

    /** 删除标签只解除关联，不删条目 */
    fun deleteTag(tagId: String) {
        tags = tags.filterNot { it.id == tagId }
        MemoSPUtils.saveTags(tags)
        memos = memos.map {
            if (tagId in it.tagIds) it.copy(tagIds = it.tagIds - tagId) else it
        }
        persistMemos()
        if (tagId in activeTagIds) {
            activeTagIds = activeTagIds - tagId
            MemoSPUtils.saveActiveTagIds(activeTagIds)
        }
    }

    // ===== 队列 =====

    fun todayQueue(): List<Memo> =
        ReviewScheduler.buildTodayQueue(
            memos,
            activeTagIds,
            ReviewScheduler.remainingQuota(settings)
        )

    // ===== 设置 =====

    fun updateSettings(newSettings: MemoSettings) {
        settings = newSettings
        MemoSPUtils.saveSettings(newSettings)
        runCatching { DailyAlarm.schedule(getApplication()) }
    }

    // ===== 备份 =====

    fun exportBackup(): String = MemoSPUtils.exportBackup()

    fun importBackup(json: String): Boolean {
        val ok = MemoSPUtils.importBackup(json)
        if (ok) {
            reload()
            runCatching { DailyAlarm.schedule(getApplication()) }
        }
        return ok
    }

    private fun persistMemos() = MemoSPUtils.saveMemos(memos)

    /** 启动补偿：每天复习时间已过、今天还没发过提醒且队列有内容时补发一条通知（对抗 ROM 杀后台） */
    private fun compensateMissedNotification() {
        runCatching {
            val app = getApplication<Application>()
            if (!settings.notificationsEnabled || !ReviewNotifier.canNotify(app)) return
            val cal = Calendar.getInstance()
            val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            if (nowMinutes < settings.reviewHour * 60 + settings.reviewMinute) return
            val today = ReviewScheduler.dateString()
            if (settings.lastNotifiedDate == today) return
            val queue = todayQueue()
            if (queue.isEmpty()) return
            if (!ReviewNotifier.showReviewNotification(app, queue.size)) return
            val updated = settings.copy(lastNotifiedDate = today)
            settings = updated
            MemoSPUtils.saveSettings(updated)
        }
    }
}
