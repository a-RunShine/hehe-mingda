package edu.swun.aci.signer

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * 整学期缓存的**兜底排班**（#154）。
 *
 * ## 为什么需要它
 *
 * 早间同步可能失败（弱网、瑞数拦截），开机时也可能还没同步。旧实现在「今天没有
 * 当日快照」时只能判「排不出来」，于是那一天一个窗口都没有 —— 用户什么都没做错。
 * 整学期课表本来就在本地（课表页与洞察用它），配上「同步当天是第几周、当天是哪天」，
 * 就足以按日历推进出今天该守哪些课。
 *
 * ## 双护栏（缺一不可）
 *
 * 1. **年龄**：距最近一次成功联网同步不得超过 [Guardrails.MAX_AGE_DAYS] 天
 *    （第 14 天仍可用，第 15 天起拒绝）。再旧的课表调课早就变了，继续排等于按旧课表
 *    拦人。
 * 2. **周次**：按日历自然推进出的原始周次不得超过学期总周数 [Guardrails.maxWeek]
 *    （默认 20）。否则寒暑假里「第 23 周」还会每天排一堆幽灵闹钟。
 *
 * 两条都**必须在夹上限之前判**：先把周次夹进 maxWeek 再比较，第 21 周永远等于 20，
 * 第二条护栏就永远不会触发（见 [TeachingWeek.resolveRaw]）。
 *
 * ## 为什么 Expired 不能和 Missing 合并
 *
 * 「还没有缓存」= 等下一次同步就好；「缓存过期了」= 必须让用户联网同步新学期课表，
 * 并且**立刻停掉**本地兜底排班（否则过期数据会继续排闹钟）。两者的处置完全不同
 * （CODING_STANDARDS 第 2 条），压成一个 null 就再也分不出来了。
 *
 * 本文件是纯函数：不读墙钟、不碰 Android、不发请求。
 */
data class SemesterFallbackCache(
    val term: String,
    /** 上次成功联网同步那天的日期（由 `syncedAtEpochMillis` 在壳层换算）。 */
    val syncedOn: LocalDate,
    /** 那次同步拿到的原始教学周（`todayWeekNum`），不是展示周。 */
    val syncedWeek: Int,
    val schedule: SemesterSchedule,
)

/** 兜底排班的两条护栏。默认值即产品口径（14 天 / 20 周）。 */
data class FallbackGuardrails(
    val maxAgeDays: Long = MAX_AGE_DAYS,
    val maxWeek: Int = DEFAULT_MAX_WEEK,
) {
    companion object {
        /** 距最近一次成功联网同步的最大天数：14 天整仍可用，第 15 天拒绝。 */
        const val MAX_AGE_DAYS: Long = 14L

        /** 学期总周数的产品默认值。 */
        const val DEFAULT_MAX_WEEK: Int = 20

        val DEFAULT: FallbackGuardrails = FallbackGuardrails()
    }
}

/** 过期原因：年龄 / 周次 / 两者同时越界。三者对用户的说法不同。 */
enum class FallbackExpiry(val wire: String) {
    /** 距上次联网同步超过 14 天。 */
    AGE_EXCEEDED("age_exceeded"),

    /** 日历推进出的周次已越过学期总周数（寒暑假）。 */
    WEEK_EXCEEDED("week_exceeded"),

    /** 两条同时越界。 */
    AGE_AND_WEEK_EXCEEDED("age_and_week_exceeded"),
}

/** 一次兜底派生的显式结局。**三种取值互斥且穷尽**。 */
sealed class FallbackScheduleOutcome {

    /** 派生成功：可以直接当作今日快照排闹钟。 */
    data class Valid(
        val snapshot: DailyScheduleSnapshot,
        val ageDays: Long,
        val rawWeek: Int,
    ) : FallbackScheduleOutcome()

    /** 缓存存在但已越过护栏：调用方必须停排并提示联网同步。 */
    data class Expired(
        val expiry: FallbackExpiry,
        val ageDays: Long,
        val rawWeek: Int,
        val maxWeek: Int,
    ) : FallbackScheduleOutcome()

    /** 本地根本没有整学期缓存（首装 / 清过数据）：只能等一次联网同步。 */
    data object Missing : FallbackScheduleOutcome()
}

/** 兜底排班派生器（纯函数，可 JVM 单测）。 */
object SemesterFallbackPlanner {

    /**
     * 从整学期缓存派生今天的排期。
     *
     * @param cached 整学期缓存；null 表示从未同步过
     * @param today 今天（由调用方传入，本函数不读墙钟）
     * @param now 用于计算可签时段的具体时刻
     * @param config 缓冲分钟 / 唤醒提前量 / 合并间隔 / 教室表都取自它
     * @param guardrails 两条护栏（默认 14 天 / 20 周）
     */
    fun derive(
        cached: SemesterFallbackCache?,
        today: LocalDate,
        now: LocalDateTime,
        config: SignerConfig,
        guardrails: FallbackGuardrails = FallbackGuardrails.DEFAULT,
    ): FallbackScheduleOutcome {
        if (cached == null) return FallbackScheduleOutcome.Missing
        // 时钟被改早时年龄按 0 算：不能因为负年龄就放行（也不能因此拒绝，
        // 那是「用户自己改了系统时间」的另一种表现，周次护栏仍然管着）。
        val ageDays = ChronoUnit.DAYS.between(cached.syncedOn, today).coerceAtLeast(0L)
        val rawWeek = TeachingWeek.resolveRaw(cached.syncedOn, cached.syncedWeek, today)
        val maxWeek = guardrails.maxWeek

        val ageExceeded = ageDays > guardrails.maxAgeDays
        val weekExceeded = rawWeek > maxWeek
        if (ageExceeded || weekExceeded) {
            return FallbackScheduleOutcome.Expired(
                expiry = when {
                    ageExceeded && weekExceeded -> FallbackExpiry.AGE_AND_WEEK_EXCEEDED
                    ageExceeded -> FallbackExpiry.AGE_EXCEEDED
                    else -> FallbackExpiry.WEEK_EXCEEDED
                },
                ageDays = ageDays,
                rawWeek = rawWeek,
                maxWeek = maxWeek,
            )
        }

        val weekday = today.dayOfWeek.value
        val todaysRaw = cached.schedule.items().filter { item ->
            item.skxq == weekday && rawWeek in WeekResolver.resolve(item).weeks
        }
        // 没有 queryCourseInfo 可补：直接走节次 table 把连堂的下课时刻拉长。
        val todays = CourseSchedulePlanner.prepareDutyCourses(todaysRaw, courseInfo = null)
        val spans = CourseSchedulePlanner.buildWindowSpansDetailed(
            courses = todays,
            now = now,
            wakeLeadMinutes = config.wakeLeadMinutes,
            mergeGapMinutes = config.mergeGapMinutes,
            policy = config.windowPolicy(),
            registry = config.roomRegistry(),
        ).spans
        return FallbackScheduleOutcome.Valid(
            snapshot = DailyScheduleSnapshot(
                date = today,
                term = cached.term,
                week = rawWeek,
                todayCourses = todays,
                spans = spans,
            ),
            ageDays = ageDays,
            rawWeek = rawWeek,
        )
    }
}
