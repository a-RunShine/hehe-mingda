package edu.swun.aci.app.ui.app

import edu.swun.aci.app.probe.DutyStatus
import edu.swun.aci.clockin.ClockInPlan
import edu.swun.aci.clockin.ClockInPoint
import edu.swun.aci.clockin.ClockInWindow
import edu.swun.aci.clockin.home.ClassroomDutyFacts
import edu.swun.aci.clockin.home.ClassroomStatus
import edu.swun.aci.clockin.home.ClockInFacts
import edu.swun.aci.clockin.home.ClockInStatus
import edu.swun.aci.clockin.home.ClockInStatusMapper
import edu.swun.aci.clockin.home.HomeAlertFact
import edu.swun.aci.clockin.home.HomeAlertSeverity
import edu.swun.aci.clockin.home.HomeCourseFacts
import edu.swun.aci.clockin.home.HomeDutyFacts
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * `:app` 的界面状态 → 首页双值守看板的中性事实（#356）。
 *
 * 这一层只做**翻译**：`DutyStatusCardModel` / `HomeHonesty` / 签到失败投影的知识
 * 到这里为止，`HomeDutyBoard` 不认识它们。两个消费者（生产首页与截图夹具）共用
 * 同一份翻译，避免「真机走一套、对拍走另一套」。
 *
 * 课堂状态读的是 `DutyStatusCardModel.status` 这个**类型化**字段，不靠中文标题反推：
 * 改一句文案不该让首页悄悄退回「同步未知」（CODING_STANDARDS 第 5 条）。
 */
object HomeDutyFactsAdapter {

    fun of(
        state: HomeState,
        signFailure: HomeSignFailureState,
        now: LocalDateTime = LocalDateTime.now(),
    ): HomeDutyFacts {
        val honesty = state.honesty
        val duty = state.duty
        val dutyStatus = duty?.status
        val blocked = signFailure.visible
        val coursesKnown = honesty.hasSemester && !honesty.syncing && honesty.syncFailure == null
        val totalCount = state.todayCourses.size
        // 已签数是**今天真实签过的课**，不是「DONE 时等于总数、其余恒 0」。
        val signedCount = state.todayCourses.count { it.name in state.signedCourseNames }
        val baseStatus = classroomStatus(
            blocked, state.dutyEnabled, honesty.syncing, coursesKnown,
            totalCount, dutyStatus, honesty.phase,
        )
        // 今天的课全部签过，且值守正在等待 / 轮询：这才是「已完成」的生产来源。
        val status = if (
            baseStatus in setOf(ClassroomStatus.WAITING, ClassroomStatus.POLLING) &&
            coursesKnown && totalCount > 0 && signedCount >= totalCount
        ) {
            ClassroomStatus.DONE
        } else {
            baseStatus
        }
        return HomeDutyFacts(
            classroom = ClassroomDutyFacts(
                enabled = state.dutyEnabled,
                status = status,
                signedCount = signedCount,
                totalCount = totalCount,
                nextCourseAt = nextCourseAfter(state.todayCourses, now.toLocalTime()),
                courseName = signFailure.mostUrgent?.courseName
                    ?: state.todayCourses.firstOrNull()?.name,
                coursesKnown = coursesKnown,
                signedInWindow = (dutyStatus as? DutyStatus.Polling)?.signedCountInWindow ?: 0,
            ),
            clockIn = liveClockIn(state.clockIn, now),
            // 告警的排序 / 去重唯一来源是 HomeWarningProjector；适配器只把真实事实交出去。
            alerts = state.homeWarnings.entries.map {
                HomeAlertFact(
                    id = it.id,
                    severity = when (it.severity) {
                        HomeWarningSeverity.HARD -> HomeAlertSeverity.HARD
                        HomeWarningSeverity.ADVISORY -> HomeAlertSeverity.ADVISORY
                    },
                    title = it.title,
                    detail = it.detail,
                    actionId = it.action.name,
                )
            },
            todayCourses = state.todayCourses.map {
                HomeCourseFacts(
                    name = it.name,
                    room = it.room,
                    teacher = it.teacher,
                    startSection = it.startSection,
                    endSection = it.endSection,
                    startTime = it.startTime,
                    endTime = it.endTime,
                )
            },
            now = now,
        )
    }

    /** 类型化值守状态 → 课堂半卡九态。`null` 是「还没判定出来」，退回课表事实。 */
    private fun classroomStatus(
        blocked: Boolean,
        enabled: Boolean,
        syncing: Boolean,
        coursesKnown: Boolean,
        todayCourseCount: Int,
        dutyStatus: DutyStatus?,
        honestyPhase: HomeTodayPhase,
    ): ClassroomStatus {
        if (blocked) return ClassroomStatus.BLOCKED
        if (!enabled) return ClassroomStatus.OFF
        if (syncing) return ClassroomStatus.SYNCING
        return when (dutyStatus) {
            null -> when {
                !coursesKnown -> ClassroomStatus.SYNC_UNKNOWN
                honestyPhase == HomeTodayPhase.NO_CLASS_TODAY -> ClassroomStatus.NO_CLASS
                honestyPhase == HomeTodayPhase.HAS_CLASS -> ClassroomStatus.WAITING
                else -> ClassroomStatus.SYNC_UNKNOWN
            }
            DutyStatus.Disabled -> ClassroomStatus.OFF
            DutyStatus.Syncing -> ClassroomStatus.SYNCING
            is DutyStatus.Blocked -> when {
                !coursesKnown -> ClassroomStatus.SYNC_UNKNOWN
                todayCourseCount == 0 -> ClassroomStatus.NO_CLASS
                else -> ClassroomStatus.WAITING
            }
            is DutyStatus.WarmingUp -> if (coursesKnown) ClassroomStatus.WARMING else ClassroomStatus.SYNC_UNKNOWN
            is DutyStatus.Polling -> if (coursesKnown) ClassroomStatus.POLLING else ClassroomStatus.SYNC_UNKNOWN
            is DutyStatus.WaitingWindow -> when {
                !coursesKnown -> ClassroomStatus.SYNC_UNKNOWN
                todayCourseCount == 0 -> ClassroomStatus.NO_CLASS
                else -> ClassroomStatus.WAITING
            }
        }
    }

    /** 下一节 = 今天还没开始、且开始时间最晚晚于现在的那一节；不是「今天第一节」。 */
    private fun nextCourseAfter(courses: List<TodayCourse>, now: LocalTime): LocalTime? =
        courses.mapNotNull { course ->
            course.startTime.toLocalTimeOrNull()?.takeIf { it.isAfter(now) }
        }.minOrNull()

    /**
     * 时段型的三态（未到 / 可打卡 / 已截止）跟着当前时刻走；已完成与需验证是账本结论，
     * 不随闹钟翻面。这样首页开着不动也会在 21:30 自己从「未到时段」变成「可以打卡」。
     */
    private fun liveClockIn(facts: ClockInFacts, now: LocalDateTime): ClockInFacts {
        val status = liveStatus(facts, now)
        return ClockInFacts(
            enabled = facts.enabled,
            status = status,
            windowStart = facts.windowStart,
            windowEnd = facts.windowEnd,
            remaining = if (status == ClockInStatus.READY) {
                facts.windowEnd?.let { end ->
                    java.time.Duration.between(now.toLocalTime(), end).takeIf { !it.isNegative && !it.isZero }
                }
            } else {
                facts.remaining
            },
            doneAt = facts.doneAt,
            detail = facts.detail,
            pollingActive = facts.pollingActive,
        )
    }

    /**
     * 时间翻面不在这里重写一套比较：把已知时段交给 [ClockInStatusMapper.of]，与首页、
     * 详情的三态（未到 / 可打卡 / 已截止）共用同一份判定。
     */
    private fun liveStatus(facts: ClockInFacts, now: LocalDateTime): ClockInStatus {
        val start = facts.windowStart ?: return facts.status
        val end = facts.windowEnd ?: return facts.status
        if (!facts.enabled) return facts.status
        if (facts.status !in setOf(
                ClockInStatus.NOT_YET,
                ClockInStatus.READY,
                ClockInStatus.CLOSED,
            )
        ) {
            return facts.status
        }
        val plan = ClockInPlan.Ready(
            date = now.toLocalDate(),
            window = ClockInWindow(start, end),
            targetAt = LocalDateTime.of(now.toLocalDate(), start),
            point = ClockInPoint.DEFAULT,
        )
        return ClockInStatusMapper.of(plan = plan, now = now)
    }

    private fun String.toLocalTimeOrNull(): LocalTime? =
        runCatching { LocalTime.parse(this) }.getOrNull()
}
