package edu.swun.aci.clockin.home

import edu.swun.aci.campus.bus.BusBoard
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 首页双值守看板的中性事实（#356）。
 *
 * 这里**不认识** `:app` 的 `DutyStatusCardModel` / `HomeHonesty`：适配器负责把界面状态
 * 翻译成这些事实，看板只做「事实 → 文案 / 色调 / 动作 id」的一次映射。
 * 不读墙钟，[HomeDutyFacts.now] 由调用方传入。
 */

/** 课堂半卡的九态。与票面一致；`NO_CLASS` 只能在课表已知时出现。 */
enum class ClassroomStatus {
    OFF,
    SYNCING,
    WAITING,
    WARMING,
    POLLING,
    BLOCKED,
    NO_CLASS,
    DONE,
    SYNC_UNKNOWN,
}

/** 晚打卡半卡的五态。未核验一律 [VERIFY_REQUIRED]，不得写成 [DONE]。 */
enum class ClockInStatus {
    NOT_YET,
    READY,
    DONE,
    CLOSED,
    VERIFY_REQUIRED,
}

/** 半卡的视觉色调。红只给「没签上」，琥珀给「需验证 / 可处理」。 */
enum class DutyTone {
    NORMAL,
    WARN,
    BAD,
    IDLE,
}

data class ClassroomDutyFacts(
    val enabled: Boolean,
    val status: ClassroomStatus,
    /** 今天已经签过的课数（真实事实，不是「DONE 时等于总数」的推断）。 */
    val signedCount: Int = 0,
    val totalCount: Int = 0,
    /** 当前可签窗口内已签次数；只有轮询态才有值。 */
    val signedInWindow: Int = 0,
    val nextCourseAt: LocalTime? = null,
    val courseName: String? = null,
    /** 课表是否已经同步过：决定「今天无课」还是「同步未知」。 */
    val coursesKnown: Boolean = true,
)

data class ClockInFacts(
    val enabled: Boolean,
    val status: ClockInStatus,
    val windowStart: LocalTime? = null,
    val windowEnd: LocalTime? = null,
    val remaining: Duration? = null,
    val doneAt: LocalTime? = null,
    /** 异常时给底行的短句，例如「登录过期 · 去验证」。 */
    val detail: String? = null,
    /**
     * 后台晚打卡轮询是否正在运行。只改变 READY 态的底行文案
     * （「正在轮询打卡…」），不新增状态色、不压过终态。
     */
    val pollingActive: Boolean = false,
)

data class HomeAlertFact(
    val id: String,
    val severity: HomeAlertSeverity,
    val title: String,
    val detail: String,
    val actionId: String,
)

enum class HomeAlertSeverity {
    HARD,
    ADVISORY,
}

data class HomeAlertRow(
    val id: String,
    val severity: HomeAlertSeverity,
    val title: String,
    val detail: String,
    val actionId: String,
)

/** 今日课表一行；看板只用来判断「今天有没有课」，不负责排版。 */
data class HomeCourseFacts(
    val name: String,
    val room: String = "",
    val teacher: String = "",
    val startSection: Int = 0,
    val endSection: Int = 0,
    val startTime: String = "",
    val endTime: String = "",
)

data class HomeDutyFacts(
    val classroom: ClassroomDutyFacts,
    val clockIn: ClockInFacts,
    val alerts: List<HomeAlertFact> = emptyList(),
    val todayCourses: List<HomeCourseFacts> = emptyList(),
    val now: LocalDateTime,
)

/** 今日课表位置的空态。只有课表已知时才说「今天没课」。 */
enum class HomeEmptyState(val title: String, val detail: String) {
    NO_CLASS("今天没课", "课表里今天没有课。"),
    SYNC_UNKNOWN("课表未同步", "同步完成后才能判断今天有没有课。"),
}

/**
 * 双栏卡的尺寸规格。
 *
 * 为什么把它放进投影结果而不是让 UI 自己算：正常、异常、空态之间切换时，
 * 双栏卡总高、图标坞与今日课表的位置都不许跳动。把尺寸做成投影的一部分，
 * 「高度随状态变」就能在纯 JVM 单测里被抓到，而不是只能靠截图。
 */
data class HomeDutyLayout(
    val halfCardHeightDp: Int,
    val bottomLineHeightDp: Int,
    val dockHeightDp: Int,
)

data class DutyHalfCard(
    val id: String,
    val title: String,
    val statusLabel: String,
    val bottomLine: String,
    val tone: DutyTone,
    val enabled: Boolean,
    val actionId: String?,
    val heightDp: Int,
)

data class HomeDutyProjection(
    val classroom: DutyHalfCard,
    val clockIn: DutyHalfCard,
    val alerts: List<HomeAlertRow>,
    val alertOverflow: Int,
    val emptyState: HomeEmptyState?,
    val layout: HomeDutyLayout,
)

/** 六个图标坞的固定顺序与身份（对称 2×3）。 */
enum class DockId {
    BUS,
    ROOMS,
    SCORES,
    CALENDAR,
    CARD,
    EXAMS,
}

data class HomeDockFacts(
    /** 校车只读层的当前 board；null = 还没有数据。 */
    val bus: BusBoard? = null,
    /** 校历只读层给出的当前教学周；null = 还没同步。 */
    val calendarWeek: Int? = null,
)

data class HomeDockItem(
    val id: DockId,
    val label: String,
    val subtitle: String,
    val enabled: Boolean = true,
    /** 首页点击是否发请求。前四个只负责「进二级页」，一卡通只出轻提示。 */
    val fetches: Boolean = false,
)
