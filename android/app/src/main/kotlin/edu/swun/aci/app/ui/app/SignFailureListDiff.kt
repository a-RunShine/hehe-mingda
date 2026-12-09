package edu.swun.aci.app.ui.app

/**
 * 一行失败在两次列表状态之间的变化（#240）。
 *
 * 只按 [SignFailureRow.activityId] 认身份：同一活动的重复失败是 [UPDATED]，
 * 同一门课的新签到活动是新记录，算 [INSERTED]（#220 第 10 节）。
 */
enum class SignFailureRowChange {
    /** 这一行是新插入的：展开 / 淡入 / 上滑，落定后脉冲。 */
    INSERTED,

    /** 同一活动的记录变了：原地更新、脉冲，不新增行、不改布局。 */
    UPDATED,

    /** 内容和位置都没变：不播任何动画。 */
    UNCHANGED,
}

/** 对比结果里的一行：界面按 [change] 决定这一行怎么进场。 */
data class SignFailureListDiffEntry(
    val row: SignFailureRow,
    val change: SignFailureRowChange,
)

/**
 * 两次列表状态之间的差异（#240）。
 *
 * [entries] 与当前列表同序（投影已经按上课时间从早到晚排好），所以
 * [insertedIndexes] 就是新行在列表里的插入位置——较早的课插到中间，较晚的课加在下面。
 * [scrollTargetIndex] 取最后一个插入位置：一次插入多条时，滚到最靠下、最可能看不见的那条。
 *
 * 被移除的行（补签成功 / 过期）不出现在 [entries] 里：投影的过滤已经把它们拿掉，
 * 列表直接少一行即可，本票不为移除播动画。
 */
data class SignFailureListDiff(
    val entries: List<SignFailureListDiffEntry> = emptyList(),
    val insertedIndexes: List<Int> = emptyList(),
    val updatedActivityIds: List<String> = emptyList(),
) {
    val insertedCount: Int get() = insertedIndexes.size

    /** 这一行这一次该怎么进场；不在对比结果里时按「没变」处理。 */
    fun changeOf(activityId: String): SignFailureRowChange =
        entries.firstOrNull { it.row.activityId == activityId }?.change
            ?: SignFailureRowChange.UNCHANGED

    /** 需要滚进可见区域的行下标；没有插入时为 null。 */
    val scrollTargetIndex: Int? get() = insertedIndexes.lastOrNull()

    companion object {
        /**
         * 卡片刚打开时的基线：当前所有行都算「本来就在」，不播插入动画。
         *
         * 后台积累的多条失败打开时应该直接作为一张列表出现，而不是自己一行行展开。
         */
        fun baseline(rows: List<SignFailureRow>): SignFailureListDiff =
            SignFailureListDiff(
                entries = rows.map { SignFailureListDiffEntry(it, SignFailureRowChange.UNCHANGED) },
            )
    }
}

/**
 * 列表差异的纯规则（#240）。
 *
 * 输入是「这张卡片上次展示的行」与「现在投影出来的行」，输出每行该怎么进场。
 * 排序、合并与过滤不在这里做：投影保证当前列表已经按上课时间去重、过滤并排序，
 * 这里只回答「哪一行是新的、哪一行在原地变了」。
 */
object SignFailureListDiffPolicy {

    fun diff(
        previous: List<SignFailureRow>,
        current: List<SignFailureRow>,
    ): SignFailureListDiff {
        val previousById = previous.associateBy { it.activityId }
        val inserted = mutableListOf<Int>()
        val updated = mutableListOf<String>()
        val entries = current.mapIndexed { index, row ->
            val old = previousById[row.activityId]
            val change = when {
                old == null -> {
                    inserted += index
                    SignFailureRowChange.INSERTED
                }
                // 数据类相等：文字、原因、到期时间、发生时间都没变才算「没变」。
                // 同一活动重试即使文案一模一样，occurredAt 也会变，仍算原行更新。
                old == row -> SignFailureRowChange.UNCHANGED
                else -> {
                    updated += row.activityId
                    SignFailureRowChange.UPDATED
                }
            }
            SignFailureListDiffEntry(row, change)
        }
        return SignFailureListDiff(
            entries = entries,
            insertedIndexes = inserted,
            updatedActivityIds = updated,
        )
    }
}
