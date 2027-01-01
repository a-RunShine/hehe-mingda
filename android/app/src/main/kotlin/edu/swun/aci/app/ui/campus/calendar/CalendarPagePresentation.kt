package edu.swun.aci.app.ui.campus.calendar

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.calendar.CalendarBoard
import edu.swun.aci.campus.calendar.CalendarDay
import edu.swun.aci.campus.calendar.CalendarDayAnnotation
import edu.swun.aci.campus.calendar.CalendarDayDetail
import edu.swun.aci.campus.calendar.CalendarDayStatus
import edu.swun.aci.campus.calendar.CalendarProgressPhase
import edu.swun.aci.campus.calendar.CalendarQuery
import edu.swun.aci.campus.calendar.CalendarTermChoice
import edu.swun.aci.campus.calendar.CalendarWeekRow
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth

/**
 * 校历页的**唯一一次**「board → 文案」映射（#354）。
 *
 * 页面不重算周次、距结课天数或有课日：这些值只来自 `CalendarBoard`。这里只决定
 * 四态各自说什么、详情卡怎么排版、月份与学期胶囊怎么循环。
 */

/** 失败 / 空态的阶段，页面据此选择图标与动作。 */
enum class CalendarPhase {
    CONTENT,
    STALE_CONTENT,
    NO_DATA,
    OUT_OF_RANGE,
    DATA_CORRUPT,
    SESSION_EXPIRED,
    TRANSPORT_FAILED,
}

/** 页面可执行的下一动作；文案与动作必须成对出现。 */
enum class CalendarActionKind { REFRESH, SYNC, VERIFY, RETRY }

data class CalendarAction(val kind: CalendarActionKind, val label: String)

data class CalendarNotice(val text: String, val action: CalendarAction)

sealed interface CalendarAnnotationView {
    data object None : CalendarAnnotationView

    /** [insideTodayCircle] 为 true 时画在今天的实心圆内，不在圈外再画第二个点。 */
    data class CourseDot(val insideTodayCircle: Boolean) : CalendarAnnotationView

    data class HolidayLabel(val text: String) : CalendarAnnotationView
}

data class CalendarDayView(
    val date: LocalDate,
    val dayOfMonth: Int,
    val inDisplayedMonth: Boolean,
    val outOfRange: Boolean,
    val isToday: Boolean,
    val isSelected: Boolean,
    val isExamWeek: Boolean,
    val annotation: CalendarAnnotationView,
)

data class CalendarWeekView(
    /** 周次数字；学期外是「假」。 */
    val label: String,
    val isCurrent: Boolean,
    val isExamWeek: Boolean,
    val days: List<CalendarDayView>,
)

data class CalendarCourseView(
    val section: String,
    val time: String,
    val name: String,
    val room: String,
)

sealed interface CalendarDetailBody {
    data class Courses(val rows: List<CalendarCourseView>) : CalendarDetailBody
    data class Text(val text: String) : CalendarDetailBody
}

data class CalendarDetailView(
    val title: String,
    val subtitle: String,
    val tag: String,
    val body: CalendarDetailBody,
    val goToSchedule: String?,
)

sealed interface CalendarPageView {

    data class Content(
        val phase: CalendarPhase,
        val activeTermIndex: Int,
        val termLabel: String,
        val monthLabel: String,
        val progressText: String,
        val progressFraction: Float,
        val staleNotice: CalendarNotice?,
        val weeks: List<CalendarWeekView>,
        val detail: CalendarDetailView,
        val footer: String,
    ) : CalendarPageView

    data class Notice(
        val phase: CalendarPhase,
        val title: String,
        val message: String,
        val action: CalendarAction,
    ) : CalendarPageView
}

/**
 * 页面交互状态：月份、选中日、学期胶囊。纯数据，不读墙钟。
 *
 * 月份切换按原型：翻到「今天所在的月」自动选今天，否则选当月 1 日；
 * 学期胶囊随之落到选中日所在 / 之后最近的一个学期。
 */
data class CalendarPageState(
    val today: LocalDate,
    val month: YearMonth,
    val selected: LocalDate,
    val termId: String? = null,
) {

    fun toQuery(): CalendarQuery = CalendarQuery(
        today = today,
        month = month,
        selected = selected,
        termId = termId,
    )

    fun select(date: LocalDate): CalendarPageState = copy(selected = date)

    fun showMonth(target: YearMonth, terms: List<CalendarTermChoice>): CalendarPageState {
        val nextSelected = if (YearMonth.from(today) == target) today else target.atDay(1)
        return copy(
            month = target,
            selected = nextSelected,
            termId = termFor(nextSelected, terms)?.id,
        )
    }

    fun previousMonth(terms: List<CalendarTermChoice>): CalendarPageState =
        showMonth(month.minusMonths(1), terms)

    fun nextMonth(terms: List<CalendarTermChoice>): CalendarPageState =
        showMonth(month.plusMonths(1), terms)

    fun backToToday(terms: List<CalendarTermChoice>): CalendarPageState = copy(
        month = YearMonth.from(today),
        selected = today,
        termId = termFor(today, terms)?.id,
    )

    fun switchTerm(term: CalendarTermChoice): CalendarPageState =
        if (!today.isBefore(term.start) && !today.isAfter(term.end)) {
            copy(termId = term.id, month = YearMonth.from(today), selected = today)
        } else {
            copy(termId = term.id, month = YearMonth.from(term.start), selected = term.start)
        }

    /**
     * 学期胶囊循环：从当前显示的那个学期走到下一个。
     *
     * [activeTermId] 是 board 实际选中的学期；首次进入时 [termId] 还是 null，
     * 页面要把 board 的结果传进来，否则「今天在春季」会误从秋季开始循环。
     */
    fun nextTerm(
        terms: List<CalendarTermChoice>,
        activeTermId: String? = termId,
    ): CalendarPageState {
        if (terms.isEmpty()) return this
        val index = terms.indexOfFirst { it.id == (activeTermId ?: termId) }
            .takeIf { it >= 0 }
            ?: 0
        return switchTerm(terms[(index + 1) % terms.size])
    }

    private fun termFor(date: LocalDate, terms: List<CalendarTermChoice>): CalendarTermChoice? =
        terms.firstOrNull { !date.isBefore(it.start) && !date.isAfter(it.end) }
            ?: terms.firstOrNull { it.start.isAfter(date) }
            ?: terms.lastOrNull()
}

object CalendarPageProjector {

    const val FOOTER: String = "校历来自教务系统 · 调课与临时安排以学校通知为准"

    private val WEEK_LABELS = listOf("一", "二", "三", "四", "五", "六", "日")

    fun project(readout: Readout<CalendarBoard>, state: CalendarPageState): CalendarPageView =
        when (readout) {
            is Readout.Fresh -> content(readout.value, state, stale = null)
            is Readout.Stale -> content(readout.value, state, stale = staleNotice(readout.age))
            is Readout.Missing -> when (readout.reason) {
                ReadoutReason.NO_DATA -> notice(
                    phase = CalendarPhase.NO_DATA,
                    title = "暂未同步到校历数据",
                    message = "同步之后，学期周次、假期和考试安排都会出现在这里",
                    action = CalendarAction(CalendarActionKind.SYNC, "重新同步"),
                )
                ReadoutReason.OUT_OF_SEMESTER -> notice(
                    phase = CalendarPhase.OUT_OF_RANGE,
                    title = "不在校历范围内",
                    message = "当前日期不在校历覆盖范围内。",
                    action = CalendarAction(CalendarActionKind.SYNC, "重新同步"),
                )
                ReadoutReason.SESSION -> verifyNotice()
                ReadoutReason.CORRUPT -> corruptNotice()
                else -> retryNotice()
            }
            is Readout.Failed -> when (readout.reason) {
                ReadoutReason.SESSION -> verifyNotice()
                ReadoutReason.CORRUPT -> corruptNotice()
                else -> retryNotice()
            }
        }

    private fun content(
        board: CalendarBoard,
        state: CalendarPageState,
        stale: CalendarNotice?,
    ): CalendarPageView.Content = CalendarPageView.Content(
        phase = if (stale == null) CalendarPhase.CONTENT else CalendarPhase.STALE_CONTENT,
        activeTermIndex = board.terms.indexOfFirst { it.id == board.activeTerm.id }.coerceAtLeast(0),
        termLabel = board.activeTerm.name,
        monthLabel = monthLabel(board.month),
        progressText = progressText(board),
        progressFraction = board.progress.fraction.coerceIn(0f, 1f),
        staleNotice = stale,
        weeks = board.weeks.map(::weekView),
        detail = detailView(state.selected, board.detail),
        footer = FOOTER,
    )

    private fun weekView(row: CalendarWeekRow): CalendarWeekView = CalendarWeekView(
        label = row.week?.toString() ?: "假",
        isCurrent = row.isCurrentWeek,
        isExamWeek = row.isExamWeek,
        days = row.days.map(::dayView),
    )

    private fun dayView(day: CalendarDay): CalendarDayView = CalendarDayView(
        date = day.date,
        dayOfMonth = day.date.dayOfMonth,
        inDisplayedMonth = day.inDisplayedMonth,
        outOfRange = day.outOfRange,
        isToday = day.isToday,
        isSelected = day.isSelected,
        isExamWeek = day.isExamWeek,
        annotation = when (val annotation = day.annotation) {
            is CalendarDayAnnotation.None -> CalendarAnnotationView.None
            is CalendarDayAnnotation.CourseDot -> CalendarAnnotationView.CourseDot(
                insideTodayCircle = annotation.insideTodayCircle,
            )
            is CalendarDayAnnotation.HolidayLabel -> CalendarAnnotationView.HolidayLabel(
                annotation.text,
            )
        },
    )

    private fun detailView(
        selected: LocalDate,
        detail: Readout<CalendarDayDetail>,
    ): CalendarDetailView {
        val title = "${selected.monthValue}月${selected.dayOfMonth}日"
        return when (detail) {
            is Readout.Missing -> if (detail.reason == ReadoutReason.OUT_OF_SEMESTER) {
                CalendarDetailView(
                    title = title,
                    subtitle = "不在校历范围内",
                    tag = "不在校历范围内",
                    body = CalendarDetailBody.Text("不在校历范围内"),
                    goToSchedule = null,
                )
            } else {
                CalendarDetailView(
                    title = title,
                    subtitle = "",
                    tag = "",
                    body = CalendarDetailBody.Text("暂未同步到校历数据"),
                    goToSchedule = null,
                )
            }
            is Readout.Failed -> CalendarDetailView(
                title = title,
                subtitle = "",
                tag = "",
                body = CalendarDetailBody.Text("暂未同步到校历数据"),
                goToSchedule = null,
            )
            is Readout.Fresh -> dayDetailView(detail.value)
            is Readout.Stale -> dayDetailView(detail.value)
        }
    }

    private fun dayDetailView(detail: CalendarDayDetail): CalendarDetailView {
        val weekday = weekdayLabel(detail.date)
        val subtitle = detail.week?.let { "第 $it 周 · $weekday" }
            ?: detail.holidayName
            ?: "不在学期内"
        val rows = detail.courses.map { course ->
            CalendarCourseView(
                section = course.section,
                time = course.time,
                name = course.name,
                room = course.room,
            )
        }
        val body = if (rows.isNotEmpty()) {
            CalendarDetailBody.Courses(rows)
        } else {
            CalendarDetailBody.Text(emptyBody(detail))
        }
        return CalendarDetailView(
            title = "${detail.date.monthValue}月${detail.date.dayOfMonth}日",
            subtitle = subtitle,
            tag = tag(detail),
            body = body,
            goToSchedule = detail.scheduleTarget?.let { "去课表查看第 ${it.week} 周" },
        )
    }

    private fun tag(detail: CalendarDayDetail): String = when (detail.status) {
        CalendarDayStatus.TEACHING -> when (val days = detail.daysToTeachEnd) {
            0 -> "今天是结课日"
            null -> ""
            else -> "距结课 $days 天"
        }
        CalendarDayStatus.EXAM_WEEK -> detail.daysToBreak?.let { "考试周 · 距放假 $it 天" }
            ?: "考试周 · 按考试安排走"
        CalendarDayStatus.HOLIDAY -> {
            val longBreak = detail.holidayName == "寒假" || detail.holidayName == "暑假"
            if (longBreak) {
                detail.daysToNextTermStart?.let { "假期中 · 距下学期开学 $it 天" } ?: "假期中"
            } else {
                detail.daysToTeachEnd?.let { "假期中 · 距结课 $it 天" }
                    ?: detail.daysToNextTermStart?.let { "假期中 · 距下学期开学 $it 天" }
                    ?: "假期中"
            }
        }
        CalendarDayStatus.BEFORE_TERM -> detail.daysToTermStart?.let { "未开学 · 距开学 $it 天" }
            ?: "未开学"
        CalendarDayStatus.AFTER_TERM -> detail.daysToNextTermStart
            ?.let { "假期中 · 距下学期开学 $it 天" }
            ?: "假期中"
    }

    private fun emptyBody(detail: CalendarDayDetail): String = when (detail.status) {
        CalendarDayStatus.TEACHING -> if (detail.coursesKnown) {
            "当天没有安排课程"
        } else {
            "尚未取得当日课表"
        }
        CalendarDayStatus.EXAM_WEEK -> "考试周，按考试安排走"
        CalendarDayStatus.HOLIDAY -> when (detail.holidayName) {
            "国庆", "元旦" -> "${detail.holidayName}假期，好好休息"
            else -> "假期中，好好休息"
        }
        CalendarDayStatus.BEFORE_TERM -> detail.daysToTermStart
            ?.let { "还未开学，距开学 $it 天" }
            ?: "还未开学"
        CalendarDayStatus.AFTER_TERM -> "假期中，好好休息"
    }

    private fun progressText(board: CalendarBoard): String = when (board.progress.phase) {
        CalendarProgressPhase.IN_TERM ->
            "第 ${board.progress.currentWeek ?: 1} 周 · 共 ${board.progress.totalWeeks} 周"
        CalendarProgressPhase.BEFORE_TERM -> "共 ${board.progress.totalWeeks} 周 · 未开学"
        CalendarProgressPhase.AFTER_TERM -> "共 ${board.progress.totalWeeks} 周 · 已结束"
    }

    fun monthLabel(month: YearMonth): String = "${month.year}年${month.monthValue}月"

    fun weekdayLabel(date: LocalDate): String = "周" + WEEK_LABELS[date.dayOfWeek.value - 1]

    /** 「数据较旧 · 12 分钟前同步」：只说过去了多久，不猜具体同步时刻。 */
    fun staleNotice(age: Duration): CalendarNotice = CalendarNotice(
        text = "数据较旧 · " + agoLabel(age) + "同步",
        action = CalendarAction(CalendarActionKind.REFRESH, "刷新"),
    )

    private fun agoLabel(age: Duration): String {
        val minutes = age.toMinutes()
        return when {
            minutes < 1 -> "刚刚"
            minutes < 60 -> "$minutes 分钟前"
            else -> "${minutes / 60} 小时前"
        }
    }

    private fun verifyNotice() = notice(
        phase = CalendarPhase.SESSION_EXPIRED,
        title = "需要重新验证校园账号",
        message = "校园会话过期后，校历需要重新验证才能读取。",
        action = CalendarAction(CalendarActionKind.VERIFY, "去验证"),
    )

    private fun corruptNotice() = notice(
        phase = CalendarPhase.DATA_CORRUPT,
        title = "本地校历数据损坏",
        message = "重新同步会覆盖损坏的缓存，不会丢学期设置。",
        action = CalendarAction(CalendarActionKind.SYNC, "重新同步"),
    )

    private fun retryNotice() = notice(
        phase = CalendarPhase.TRANSPORT_FAILED,
        title = "校历没取到",
        message = "网络或教务接口暂时不可用，稍后重试。",
        action = CalendarAction(CalendarActionKind.RETRY, "重试"),
    )

    private fun notice(
        phase: CalendarPhase,
        title: String,
        message: String,
        action: CalendarAction,
    ) = CalendarPageView.Notice(phase, title, message, action)
}
