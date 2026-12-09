package edu.swun.aci.app.parity

import edu.swun.aci.app.ui.DutyStatusCardModel
import edu.swun.aci.app.ui.app.HomeState
import edu.swun.aci.app.ui.app.TodayCourse
import edu.swun.aci.app.ui.app.buildTodayRows
import edu.swun.aci.campus.bus.BusBoardProjector
import edu.swun.aci.campus.bus.BusDaySchedule
import edu.swun.aci.campus.bus.BusDayType
import edu.swun.aci.campus.bus.BusDirection
import edu.swun.aci.campus.bus.BusSchedule
import edu.swun.aci.clockin.home.ClockInFacts
import edu.swun.aci.clockin.home.ClockInStatus
import edu.swun.aci.clockin.home.HomeDockFacts
import java.time.Duration
import java.time.LocalDateTime
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import java.time.LocalTime

/**
 * 只给 androidTest 用的一学期课。
 *
 * 人名、课号、教室都是编的，不是任何在校学生。这段代码打进测试包，
 * 不进 app-debug.apk。
 */
object ParityFixture {

    const val WEEK = 3
    const val MAX_WEEK = 20
    const val TODAY_INDEX = 3
    const val TERM = "2026-2027学年 第1学期"
    const val FEE = 4800

    private fun course(
        name: String,
        code: String,
        room: String,
        day: Int,
        start: String,
        end: String,
        weeks: String,
        teacher: String = "甲老师",
    ) = CourseScheduleItem(
        kcm = name,
        kch = code,
        jasmc = room,
        skxq = day,
        ksjc = start,
        jsjc = end,
        zcmc = weeks,
        jsxm = teacher,
    )

    val semester: SemesterSchedule = SemesterSchedule(
        theorySchedule = listOf(
            course("高等数学", "DEMO-MATH", "BX-202", 1, "1", "2", "1-16周"),
            course("线性代数", "DEMO-LIN", "M-305", 1, "7", "8", "9-16周"),
            course("大学英语", "DEMO-ENG", "H-110", 2, "3", "4", "1-16周"),
            course("程序设计基础", "DEMO-CS", "SY-101", 3, "1", "2", "1-16周"),
            // 周三最后一节。教师名单独用，滚动后不会和上面的「甲老师」认成同一个节点。
            course("大学物理", "DEMO-PHY", "BX-202", 3, "5", "6", "1-8周", teacher = "丙老师"),
            course("体育", "DEMO-PE", "M-305", 4, "3", "4", "1-16周"),
            course("形势与政策", "DEMO-POL", "H-110", 5, "1", "2", "1-16周"),
            // 周五第 11 节，工作日网格的最底一行。周末关掉后它仍在屏上。
            course("实验物理", "DEMO-LAB", "BX-202", 5, "11", "11", "1-16周", teacher = "丁老师"),
            course("艺术鉴赏", "DEMO-ART", "SY-101", 6, "9", "10", "9-16周"),
        ),
    )

    val credits: Map<String, Double> = mapOf(
        "高等数学" to 4.0,
        "线性代数" to 3.0,
        "大学英语" to 3.0,
        "程序设计基础" to 3.0,
        "大学物理" to 3.0,
        "体育" to 1.0,
        "形势与政策" to 2.0,
        "艺术鉴赏" to 2.0,
        "实验物理" to 1.0,
    )

    val today: List<TodayCourse> = buildTodayRows(semester, WEEK, TODAY_INDEX)

    val home: HomeState by lazy {
        HomeState(
        greeting = "下午好",
        dateLine = "12月2日 星期三 · 第3周",
        week = WEEK,
        maxWeek = MAX_WEEK,
        termName = TERM,
        dutyEnabled = true,
        duty = DutyStatusCardModel(
            status = edu.swun.aci.app.probe.DutyStatus.WaitingWindow("下一时段 08:20 开始"),
            statusHeadline = "等待窗口中",
            statusDetail = "下一时段 08:20 开始",
            blockerCards = emptyList(),
            warnings = emptyList(),
        ),
        syncing = false,
        todayCourses = today,
        semester = semester,
        annualFee = FEE,
        todayIndex = TODAY_INDEX,
        creditsByName = credits,
        // 右半卡与图标坞的对拍事实：晚打卡可打卡、校车下一班、校历第 15 周。
        clockIn = ClockInFacts(
            enabled = true,
            status = ClockInStatus.READY,
            windowStart = LocalTime.of(21, 30),
            windowEnd = LocalTime.of(23, 25),
            remaining = Duration.ofMinutes(20),
        ),
        dock = HomeDockFacts(
            bus = BusBoardProjector.project(
                busSchedule,
                BusDirection.AIRPORT_TO_WUHOU,
                BusDayType.WEEKDAY,
                LocalDateTime.of(2026, 12, 2, 14, 0),
            ),
            calendarWeek = 15,
        ),
    )
    }

    val archiveCourse: CourseScheduleItem = semester.theorySchedule.first { it.kcm == "高等数学" }

    /** 校车截图夹具：班次数刻意不是 30 / 12，证明 UI 的数字来自数据。 */
    val busSchedule: BusSchedule = BusSchedule(
        days = listOf(
            busDay(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKDAY, "07:30", "08:00", "08:30", "09:00", "12:00", "14:10", "17:40", "18:40", "21:50", "22:30"),
            busDay(BusDirection.WUHOU_TO_AIRPORT, BusDayType.WEEKDAY, "07:45", "08:15", "08:45", "09:15", "12:15", "14:25", "17:55", "18:55", "22:05", "22:45"),
            busDay(BusDirection.AIRPORT_TO_WUHOU, BusDayType.WEEKEND_HOLIDAY, "08:00", "10:00", "12:00", "15:00", "18:00", "21:00", "22:00"),
            busDay(BusDirection.WUHOU_TO_AIRPORT, BusDayType.WEEKEND_HOLIDAY, "08:20", "10:20", "12:20", "15:20", "18:20", "21:20", "22:20"),
        ),
        travelMinutes = mapOf(BusDayType.WEEKDAY to 25, BusDayType.WEEKEND_HOLIDAY to 28),
    )

    private fun busDay(direction: BusDirection, dayType: BusDayType, vararg times: String): BusDaySchedule =
        BusDaySchedule(direction, dayType, times.map { LocalTime.parse(it) })
}
