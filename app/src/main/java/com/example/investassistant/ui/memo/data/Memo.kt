package com.example.investassistant.ui.memo.data

import java.util.UUID

/** 备忘类型：普通备忘走艾宾浩斯曲线；教条走长期周期回顾 */
enum class MemoType { NORMAL, DOCTRINE }

/** 教条回顾周期 */
enum class DoctrinePeriod(val days: Int, val label: String) {
    MONTH(30, "每月"),
    QUARTER(90, "每季度"),
    HALF_YEAR(182, "每半年"),
    YEAR(365, "每年")
}

/** 复习评价 */
enum class ReviewResult(val label: String) {
    FORGOT("忘了"),
    VAGUE("模糊"),
    REMEMBERED("记住了")
}

/** 情境标签，如：低估值、降息 */
data class Tag(
    val id: String = UUID.randomUUID().toString(),
    val name: String = ""
)

/** 预置情境标签名称（首次使用时初始化） */
val PRESET_TAG_NAMES = listOf("低估值", "降息", "加息", "恐慌", "流动性危机", "牛市贪婪")

/** 备忘条目 */
data class Memo(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val content: String = "",
    val type: MemoType = MemoType.NORMAL,
    val tagIds: List<String> = emptyList(),
    /** 教条周期，普通备忘为 null */
    val doctrinePeriod: DoctrinePeriod? = null,
    /** 普通备忘当前曲线档位，0 起 */
    val curveStep: Int = 0,
    /** 下次到期时间（到期日 0 点） */
    val nextDueAt: Long = 0L,
    val reviewCount: Int = 0,
    val lastResult: ReviewResult? = null,
    val lastReviewAt: Long? = null,
    /** 普通备忘走完曲线后毕业，不再提醒 */
    val graduated: Boolean = false,
    val enabled: Boolean = true,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)
