package edu.swun.aci.app.widget

import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.SignRecord
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 把「今天的课 + 已签记录 + 现在几点」折成组件要的一屏。
 *
 * 纯函数，不读磁盘、不读安装包里的课表。可签时段与值守排程同一套缓冲：
 * 上课前 10 分钟到下课后 5 分钟。已签只认 [SignRecord] 的课程名和日期，
 * 跟今日进度与首页已签计数同口径；没有记录的已过时段才是漏签。
 */
enum class WidgetSurface { SIGN, PLAIN }

data class WidgetLesson(
    val name: String,
    val room: String,
    val startMinutes: Int,
    val endMinutes: Int,
    val startLabel: String,
    val periodLabel: String,
)

object WidgetSnapshotPlanner {

    const val OPEN_BEFORE_MIN: Int = 10
    const val CLOSE_AFTER_MIN: Int = 5

    /** 节次表上的今天。节次解析不出来的课跳过，不编一个时刻。 */
    fun lessonsFromItems(items: List<CourseScheduleItem>): List<WidgetLesson> {
        return items.mapNotNull { item ->
            val startSection = InsightEngine.sectionOf(item.ksjc) ?: return@mapNotNull null
            val endSection = InsightEngine.sectionOf(item.jsjc) ?: return@mapNotNull null
            val startMin = InsightEngine.periodStart(startSection) ?: return@mapNotNull null
            val endMin = InsightEngine.periodEnd(endSection) ?: return@mapNotNull null
            WidgetLesson(
                name = item.kcm,
                room = item.jasmc,
                startMinutes = startMin,
                endMinutes = endMin,
                startLabel = InsightEngine.fmtClock(startMin),
                periodLabel = if (startSection == endSection) {
                    "第 " + startSection + " 节"
                } else {
                    "第 " + startSection + "-" + endSection + " 节"
                },
            )
        }.sortedBy { it.startMinutes }
    }

    /**
     * 当天已签的「课程名 → HH:mm」。
     *
     * 同一门课签了多次，留最晚的一次。课程名对不上、或不是今天的，不参与判定。
     */
    fun marksFrom(records: List<SignRecord>, today: LocalDate, zone: ZoneId): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (record in records.sortedBy { it.signedAtEpochMillis }) {
            val name = record.courseName.trim()
            if (name.isEmpty()) continue
            val zoned = Instant.ofEpochMilli(record.signedAtEpochMillis).atZone(zone)
            if (zoned.toLocalDate() != today) continue
            val time = zoned.toLocalTime()
            out[name] = "%02d:%02d".format(time.hour, time.minute)
        }
        return out
    }

    fun focusIndex(snap: WidgetSnapshot): Int {
        val current = snap.today.indexOfFirst { it.state == RowState.CURRENT }
        if (current >= 0) return current
        val upcoming = snap.today.indexOfFirst { it.state == RowState.FUTURE }
        if (upcoming >= 0) return upcoming
        return snap.today.lastIndex.coerceAtLeast(0)
    }

    fun build(
        surface: WidgetSurface,
        authenticated: Boolean,
        scheduleSynced: Boolean,
        dutyEnabled: Boolean,
        lessons: List<WidgetLesson>,
        signedAtByCourse: Map<String, String>,
        nowMinutes: Int,
    ): WidgetSnapshot {
        if (!authenticated) {
            return empty(
                surface,
                WidgetKind.NO_DATA,
                WidgetTone.IDLE,
                "未登录",
                "还没登录",
                "打开应用，登录后再看今天的课",
            )
        }
        if (!scheduleSynced) {
            return empty(
                surface,
                WidgetKind.NO_DATA,
                WidgetTone.IDLE,
                "未同步",
                "还没同步课表",
                "打开应用同步一次",
            )
        }
        if (surface == WidgetSurface.SIGN && !dutyEnabled) {
            return empty(
                surface,
                WidgetKind.SERVICE_OFF,
                WidgetTone.IDLE,
                "已关闭",
                "自动值守已关闭",
                "不会替你签到",
            )
        }
        val ordered = lessons.sortedBy { it.startMinutes }
        if (ordered.isEmpty()) {
            return empty(
                surface,
                WidgetKind.NO_CLASS,
                WidgetTone.IDLE,
                "今天无课",
                "今天没有课",
                "好好休息一下吧",
            )
        }
        return if (surface == WidgetSurface.SIGN) {
            signSnapshot(ordered, signedAtByCourse, nowMinutes)
        } else {
            plainSnapshot(ordered, nowMinutes)
        }
    }

    private fun signSnapshot(
        lessons: List<WidgetLesson>,
        signedAtByCourse: Map<String, String>,
        nowMinutes: Int,
    ): WidgetSnapshot {
        val rows = lessons.map { lesson ->
            val open = lesson.startMinutes - OPEN_BEFORE_MIN
            val close = lesson.endMinutes + CLOSE_AFTER_MIN
            val signedAt = signedAtByCourse[lesson.name]
            val state = when {
                signedAt != null -> RowState.PAST
                nowMinutes > close -> RowState.PAST
                nowMinutes >= open -> RowState.CURRENT
                else -> RowState.FUTURE
            }
            WidgetCourse(
                start = lesson.startLabel,
                name = lesson.name,
                room = lesson.room,
                period = lesson.periodLabel,
                key = lesson.startLabel + "|" + lesson.name,
                state = state,
                signed = signedAt != null,
            )
        }
        val signedCount = lessons.count { signedAtByCourse.containsKey(it.name) }
        val missCount = lessons.count { lesson ->
            signedAtByCourse[lesson.name] == null &&
                nowMinutes > lesson.endMinutes + CLOSE_AFTER_MIN
        }
        val current = lessons.firstOrNull { lesson ->
            val open = lesson.startMinutes - OPEN_BEFORE_MIN
            val close = lesson.endMinutes + CLOSE_AFTER_MIN
            nowMinutes in open..close
        }
        val next = lessons.firstOrNull { it.startMinutes - OPEN_BEFORE_MIN > nowMinutes }
        val status = when {
            current != null && signedAtByCourse.containsKey(current.name) -> signedStatus(
                current,
                signedAtByCourse.getValue(current.name),
                signedCount,
                lessons.size,
            )
            current != null -> WidgetStatus(
                kind = WidgetKind.IN_WINDOW,
                tone = WidgetTone.LIVE,
                label = "正在签",
                bigNumber = (current.endMinutes + CLOSE_AFTER_MIN - nowMinutes).coerceAtLeast(0).toString(),
                prefix = "关窗还剩",
                unit = "分钟",
                title = current.name,
                room = current.room,
                period = current.periodLabel,
                ringProgress = progressOf(signedCount, lessons.size),
            )
            next != null -> WidgetStatus(
                kind = WidgetKind.BEFORE_WINDOW,
                tone = WidgetTone.OK,
                label = "守候正常",
                bigNumber = (next.startMinutes - OPEN_BEFORE_MIN - nowMinutes).coerceAtLeast(0).toString(),
                prefix = "距开窗",
                unit = "分钟",
                title = next.name,
                room = next.room,
                period = next.periodLabel,
                ringProgress = progressOf(signedCount, lessons.size),
            )
            signedCount >= lessons.size -> signedStatus(
                lessons.last(),
                signedAtByCourse[lessons.last().name] ?: "",
                signedCount,
                lessons.size,
            )
            else -> WidgetStatus(
                kind = WidgetKind.REQUIRED,
                tone = WidgetTone.WARN,
                label = "今日结束",
                title = lessons.last().name,
                room = lessons.last().room,
                period = lessons.last().periodLabel,
                subTitle = "今天有 " + missCount + " 节没有签上",
                ringProgress = progressOf(signedCount, lessons.size),
            )
        }
        return pack(WidgetSurface.SIGN, status, rows, signedCount)
    }

    private fun plainSnapshot(lessons: List<WidgetLesson>, nowMinutes: Int): WidgetSnapshot {
        val rows = lessons.map { lesson ->
            val state = when {
                nowMinutes > lesson.endMinutes -> RowState.PAST
                nowMinutes >= lesson.startMinutes -> RowState.CURRENT
                else -> RowState.FUTURE
            }
            WidgetCourse(
                start = lesson.startLabel,
                name = lesson.name,
                room = lesson.room,
                period = lesson.periodLabel,
                key = lesson.startLabel + "|" + lesson.name,
                state = state,
                signed = false,
            )
        }
        val current = lessons.firstOrNull { nowMinutes in it.startMinutes..it.endMinutes }
        val next = lessons.firstOrNull { it.startMinutes > nowMinutes }
        val status = when {
            current != null -> {
                val span = (current.endMinutes - current.startMinutes).coerceAtLeast(1)
                val elapsed = (nowMinutes - current.startMinutes).coerceIn(0, span)
                WidgetStatus(
                    kind = WidgetKind.IN_WINDOW,
                    tone = WidgetTone.LIVE,
                    label = "正在上课",
                    bigNumber = (current.endMinutes - nowMinutes).coerceAtLeast(0).toString(),
                    prefix = "还剩",
                    unit = "分钟",
                    title = current.name,
                    room = current.room,
                    period = current.periodLabel,
                    ringProgress = (elapsed * 100 / span).coerceIn(0, 100),
                )
            }
            next != null -> {
                val mins = (next.startMinutes - nowMinutes).coerceAtLeast(0)
                WidgetStatus(
                    kind = WidgetKind.BEFORE_WINDOW,
                    tone = WidgetTone.OK,
                    label = if (mins <= 60) "即将上课" else "下一节课",
                    bigNumber = mins.toString(),
                    unit = "分钟后",
                    title = next.name,
                    room = next.room,
                    period = next.periodLabel,
                )
            }
            else -> WidgetStatus(
                kind = WidgetKind.SIGNED,
                tone = WidgetTone.OK,
                label = "已下课",
                title = lessons.last().name,
                room = lessons.last().room,
                period = lessons.last().periodLabel,
                subTitle = "今天的课上完了",
            )
        }
        return pack(WidgetSurface.PLAIN, status, rows, signedCount = 0)
    }

    private fun signedStatus(
        lesson: WidgetLesson,
        at: String,
        signedCount: Int,
        total: Int,
    ): WidgetStatus = WidgetStatus(
        kind = WidgetKind.SIGNED,
        tone = WidgetTone.OK,
        label = "已签",
        bigNumber = at,
        prefix = "签到于",
        title = lesson.name,
        room = lesson.room,
        period = lesson.periodLabel,
        ringProgress = progressOf(signedCount, total),
    )

    private fun pack(
        surface: WidgetSurface,
        status: WidgetStatus,
        rows: List<WidgetCourse>,
        signedCount: Int,
    ): WidgetSnapshot {
        val snap = WidgetSnapshot(
            status = status,
            today = rows,
            todayCount = rows.size,
            signedCount = signedCount,
            rightHeader = "今日课程",
            spoken = "",
        )
        return snap.copy(spoken = speak(surface, snap))
    }

    private fun empty(
        surface: WidgetSurface,
        kind: WidgetKind,
        tone: WidgetTone,
        label: String,
        title: String,
        subTitle: String,
    ): WidgetSnapshot {
        val status = WidgetStatus(
            kind = kind,
            tone = tone,
            label = label,
            title = title,
            subTitle = subTitle,
        )
        val snap = WidgetSnapshot(status = status, rightHeader = "", spoken = "")
        return snap.copy(spoken = speak(surface, snap))
    }

    private fun speak(surface: WidgetSurface, snap: WidgetSnapshot): String {
        val head = if (surface == WidgetSurface.SIGN) "签到组件" else "课表组件"
        val parts = ArrayList<String>()
        parts.add(head)
        parts.add(snap.status.label)
        if (snap.status.title.isNotBlank()) parts.add(snap.status.title)
        snap.status.subTitle?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        for (row in snap.today) {
            parts.add(row.start + " " + row.name + " " + rowWord(surface, row))
        }
        return parts.joinToString("。")
    }

    fun rowWord(surface: WidgetSurface, row: WidgetCourse): String = when (surface) {
        WidgetSurface.PLAIN -> when (row.state) {
            RowState.CURRENT -> "正在上课"
            RowState.PAST -> "已下课"
            else -> "未开始"
        }
        WidgetSurface.SIGN -> when {
            row.signed -> "已签"
            row.state == RowState.CURRENT -> "进行中"
            row.state == RowState.PAST -> "漏签"
            else -> "待签"
        }
    }

    private fun progressOf(signed: Int, total: Int): Int =
        if (total <= 0) 0 else (signed * 100 / total).coerceIn(0, 100)
}
