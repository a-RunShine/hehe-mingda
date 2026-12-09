package edu.swun.aci.signer

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 教学周次随日历推进的重算（#126「跨教学周时自动按当前日历重算周次」）。
 *
 * ## 为什么不能只信「上次同步时的周次」
 *
 * 整学期缓存在同步当天保存了 `week`，但同步可能是一周多以前做的：每次打开 App
 * 都拿那份旧值，首页会一直停在第 N 周、今日课表按第 N 周的周次过滤 —— 星期一打开
 * 看到的还是上周的课。排程同理：早间同步闹钟随快照排定，快照里的周次在跨周后就是旧的。
 *
 * ## 为什么用「日历推进」而不是「再问一次教务」
 *
 * 教务的 `todayWeekNum` 才是权威，但它需要一次网络请求；而界面在离线、断网、
 * 瑞数阻断时仍要显示一个**诚实的**周次。同步成功过、且知道当时是第几周与哪一天，
 * 就能按自然日推算出「今天应该是第几周」：跨一个周一就 +1。
 *
 * ## 边界
 *
 * - 只往前推，不往回退：时钟被改早时不把周次减回去（那会让今日课表突然清空）。
 * - 上限夹在 `maxWeek`：学期结束后不会显示「第 25 周」。
 * - 上限同时夹在 [MAX_TEACHING_WEEK]：maxWeek 配置本身异常大时不至于溢出。
 */
object TeachingWeek {

    /** 教学周的硬上限（一个学期不可能超过 30 周）。 */
    const val MAX_TEACHING_WEEK: Int = 30

    /**
     * 从「同步当时的日期 + 当时的周次」推算 [today] 所在的教学周。
     *
     * @param syncedAt 上次同步成功时的日期
     * @param syncedWeek 那次同步拿到的教学周（`todayWeekNum`）
     * @param today 要算的日期（调用方传入，纯函数不读墙钟）
     * @param maxWeek 学期总周数（用户可改），<= 0 时按 [MAX_TEACHING_WEEK] 处理
     */
    fun resolve(
        syncedAt: LocalDate,
        syncedWeek: Int,
        today: LocalDate,
        maxWeek: Int,
    ): Int {
        val capped = ceiling(maxWeek)
        val base = syncedWeek.coerceIn(1, capped)
        if (!today.isAfter(syncedAt)) return base
        val elapsedDays = ChronoUnit.DAYS.between(syncedAt, today)
        // 以周一为一周的第一天：把「跨过几个周一」换算成加了几个教学周。
        val crossedMondays = ((syncedAt.dayOfWeek.value - 1) + elapsedDays) / 7L
        return (base + crossedMondays.toInt()).coerceIn(1, capped)
    }

    /**
     * 从「学期第 1 周的周一」推算 [today] 所在的教学周（跨周且没有同步日期时的兜底）。
     *
     * 只有同时知道学期起始日与今天才用得上；两者都不知道时调用方应保留快照周次。
     */
    fun resolveFromTermStart(termStartMonday: LocalDate, today: LocalDate, maxWeek: Int): Int {
        val capped = ceiling(maxWeek)
        val start = termStartMonday.with(DayOfWeek.MONDAY)
        if (today.isBefore(start)) return 1
        val weeks = (ChronoUnit.DAYS.between(start, today) / 7L).toInt() + 1
        return weeks.coerceIn(1, capped)
    }

    /**
     * 冷启动读缓存时留下的两份周次。
     *
     * [syncedWeek] 是磁盘 / 服务器上的原始周次，之后每次问「今天第几周」都只能用它。
     * [resolvedWeek] 是按 [today] 推过**一次**的展示周。把它再喂回 [resolve] 会把
     * 跨过的周一加第二次：第 5 周、同步日 2026-11-30、今天 2026-12-14，一次是 7，
     * 两次是 9。
     */
    data class LoadedWeek(
        val syncedOn: LocalDate,
        val syncedWeek: Int,
        val resolvedWeek: Int,
    )

    /** 读缓存或刚同步完：原始周次原样留下，展示周只算一次。 */
    fun load(syncedOn: LocalDate, rawWeek: Int, today: LocalDate, maxWeek: Int): LoadedWeek =
        LoadedWeek(
            syncedOn = syncedOn,
            syncedWeek = rawWeek,
            resolvedWeek = resolve(syncedOn, rawWeek, today, maxWeek),
        )

    /**
     * 再问一次「今天第几周」。
     *
     * 输入必须是 [load] 留下的原始周次。用 [LoadedWeek.resolvedWeek] 当同步周次
     * 就是冷启动被加两次的那条接线。
     */
    fun current(loaded: LoadedWeek, today: LocalDate, maxWeek: Int): Int =
        resolve(loaded.syncedOn, loaded.syncedWeek, today, maxWeek)

    /**
     * 只按日历推进、**不夹学期总周数**的原始周次（#154 的兜底排班护栏）。
     *
     * 为什么必须有不夹上限的版本：[resolve] 的使命是「给界面一个诚实的展示周次」，
     * 夹在 maxWeek 是正确行为。但兜底排班必须先知道「按日历今天本该是第几周」，
     * 才判得出「已经越过学期末」—— 若先夹到 20 再比较，第 21 周永远等于 20，
     * 寒假里的幽灵闹钟就会一直排下去。
     *
     * 只夹「最小值 1」与硬上限 [MAX_TEACHING_WEEK]（防脏数据溢出），不夹 maxWeek。
     */
    fun resolveRaw(syncedAt: LocalDate, syncedWeek: Int, today: LocalDate): Int {
        val base = syncedWeek.coerceIn(1, MAX_TEACHING_WEEK)
        if (!today.isAfter(syncedAt)) return base
        val elapsedDays = ChronoUnit.DAYS.between(syncedAt, today)
        val crossedMondays = ((syncedAt.dayOfWeek.value - 1) + elapsedDays) / 7L
        return base + crossedMondays.toInt()
    }

    /** maxWeek 只接受 1..[MAX_TEACHING_WEEK]；越界按硬上限处理（不静默返回 0 周）。 */
    private fun ceiling(maxWeek: Int): Int =
        if (maxWeek in 1..MAX_TEACHING_WEEK) maxWeek else MAX_TEACHING_WEEK
}
