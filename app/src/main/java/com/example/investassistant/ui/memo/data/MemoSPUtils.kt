package com.example.investassistant.ui.memo.data

import android.content.Context
import android.content.SharedPreferences
import com.example.investassistant.ui.memo.ReviewScheduler
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** 备忘模块设置 */
data class MemoSettings(
    val reviewHour: Int = 20,
    val reviewMinute: Int = 0,
    val notificationsEnabled: Boolean = true,
    val dailyLimit: Int = 5,
    /** 预置标签是否已初始化（用户删光后不再自动加回） */
    val tagsInitialized: Boolean = false,
    /** 上次发提醒通知的日期 yyyy-MM-dd，用于启动补偿与去重 */
    val lastNotifiedDate: String = "",
    /** 是否已自动请求过通知权限 */
    val notifPermissionAsked: Boolean = false,
    /** 今日已复习条数所属日期 yyyy-MM-dd（跨天自动归零） */
    val reviewedDate: String = "",
    /** 今日已复习条数，配合 dailyLimit 控制每日总量 */
    val reviewedCount: Int = 0
)

/** 备份文件结构 */
data class MemoBackup(
    val version: Int = 1,
    val memos: List<Memo> = emptyList(),
    val tags: List<Tag> = emptyList(),
    val settings: MemoSettings = MemoSettings(),
    val activeTagIds: List<String> = emptyList()
)

/**
 * 备忘模块持久化：独立 SP 文件 + Gson JSON。
 * 与现有 SPUtils 保持同一模式；数据量在个人备忘量级（数千条内）性能足够。
 */
object MemoSPUtils {
    private const val SP_NAME = "MemoSP"
    private const val KEY_MEMOS = "memos"
    private const val KEY_TAGS = "tags"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_ACTIVE_TAGS = "active_tags"
    private const val KEY_SITUATION_CHECK_DATE = "situation_check_date"

    private lateinit var sp: SharedPreferences
    private val gson = Gson()

    fun init(context: Context) {
        sp = context.applicationContext.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)
    }

    // ===== 条目 =====
    fun getMemos(): List<Memo> = runCatching {
        val json = sp.getString(KEY_MEMOS, "") ?: ""
        if (json.isEmpty()) emptyList()
        else gson.fromJson<List<Memo>>(json, object : TypeToken<List<Memo>>() {}.type)
            .filterNotNull()
            .map { it.repaired() }
    }.getOrDefault(emptyList())

    fun saveMemos(memos: List<Memo>) {
        sp.edit().putString(KEY_MEMOS, gson.toJson(memos)).apply()
    }

    // ===== 标签 =====
    fun getTags(): List<Tag> = runCatching {
        val json = sp.getString(KEY_TAGS, "") ?: ""
        if (json.isEmpty()) emptyList()
        else gson.fromJson<List<Tag>>(json, object : TypeToken<List<Tag>>() {}.type)
            .filterNotNull()
            .map { tag -> Tag(id = (tag.id as String?).orEmpty().ifEmpty { java.util.UUID.randomUUID().toString() }, name = (tag.name as String?).orEmpty()) }
    }.getOrDefault(emptyList())

    fun saveTags(tags: List<Tag>) {
        sp.edit().putString(KEY_TAGS, gson.toJson(tags)).apply()
    }

    // ===== 情境开关状态 =====
    fun getActiveTagIds(): Set<String> = runCatching {
        val json = sp.getString(KEY_ACTIVE_TAGS, "") ?: ""
        if (json.isEmpty()) emptySet()
        else gson.fromJson<List<String>>(json, object : TypeToken<List<String>>() {}.type)
            .filterNotNull()
            .toSet()
    }.getOrDefault(emptySet())

    fun saveActiveTagIds(ids: Set<String>) {
        sp.edit().putString(KEY_ACTIVE_TAGS, gson.toJson(ids.toList())).apply()
    }

    // ===== 设置 =====
    fun getSettings(): MemoSettings = runCatching {
        val json = sp.getString(KEY_SETTINGS, "") ?: ""
        if (json.isEmpty()) MemoSettings()
        else gson.fromJson(json, MemoSettings::class.java)?.let { s ->
            // Gson 对新增的非空 String 字段可能给 null，统一修复
            @Suppress("USELESS_CAST")
            s.copy(
                reviewedDate = (s.reviewedDate as String?) ?: "",
                lastNotifiedDate = (s.lastNotifiedDate as String?) ?: "",
                dailyLimit = if (s.dailyLimit <= 0) 5 else s.dailyLimit,
                reviewedCount = s.reviewedCount.coerceAtLeast(0)
            )
        }
    }.getOrNull() ?: MemoSettings()

    fun saveSettings(settings: MemoSettings) {
        sp.edit().putString(KEY_SETTINGS, gson.toJson(settings)).apply()
    }

    // ===== 月度情境检查提醒：上次提醒日期（yyyy-MM-dd，用于去重） =====

    fun getSituationCheckDate(): String = runCatching {
        sp.getString(KEY_SITUATION_CHECK_DATE, "") ?: ""
    }.getOrDefault("")

    fun saveSituationCheckDate(date: String) {
        sp.edit().putString(KEY_SITUATION_CHECK_DATE, date).apply()
    }

    // ===== 备份 =====
    fun exportBackup(): String = gson.toJson(
        MemoBackup(
            memos = getMemos(),
            tags = getTags(),
            settings = getSettings(),
            activeTagIds = getActiveTagIds().toList()
        )
    )

    fun importBackup(json: String): Boolean = runCatching {
        val backup = gson.fromJson(json, MemoBackup::class.java) ?: return false
        @Suppress("USELESS_CAST")
        val memos = (backup.memos as List<Memo?>?).orEmpty().filterNotNull().map { it.repaired() }
        @Suppress("USELESS_CAST")
        val tags = (backup.tags as List<Tag?>?).orEmpty().filterNotNull()
        saveMemos(memos)
        saveTags(tags)
        saveActiveTagIds(backup.activeTagIds.toSet())
        saveSettings(backup.settings)
        true
    }.getOrDefault(false)

    /**
     * Gson 反序列化不会应用 Kotlin 默认值（新增字段可能是 null/0），这里统一修复。
     */
    @Suppress("USELESS_CAST")
    private fun Memo.repaired(): Memo {
        val now = System.currentTimeMillis()
        return copy(
            title = (title as String?) ?: "",
            content = (content as String?) ?: "",
            type = (type as MemoType?) ?: MemoType.NORMAL,
            tagIds = (tagIds as List<String?>?)?.filterNotNull() ?: emptyList(),
            nextDueAt = if (nextDueAt <= 0L) ReviewScheduler.daysAfterToday(1, now) else nextDueAt,
            createdAt = if (createdAt <= 0L) now else createdAt,
            updatedAt = if (updatedAt <= 0L) now else updatedAt
        )
    }
}
