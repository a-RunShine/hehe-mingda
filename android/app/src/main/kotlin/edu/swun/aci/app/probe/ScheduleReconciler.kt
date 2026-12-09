package edu.swun.aci.app.probe

import edu.swun.aci.app.data.AlarmSyncState
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.WindowSpan
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 「今天排的闹钟还对不对」的**纯**核对逻辑（零 Android、零墙钟）。
 *
 * 为什么需要它：开机、回到前台、改完配置之后都要回答同一个问题 ——
 * 是本地的闹钟已经对了（什么都不用做），还是必须重排一次。重排会碰 AlarmManager，
 * 但**绝不能**顺手再拉一次教务接口：那会把「回到前台」变成一次网络同步，
 * 弱网下表现为界面转圈、而用户只是想看一眼。
 */
object ScheduleReconciler {

    /**
     * 今天这一次排程是否**真的被系统受理过**（不看已收口时段的账）。
     *
     * 这是「等待窗口中」唯一的证据来源，也是 [alarmsNeedReschedule] 的前半段判据：
     *  1. 系统给了精确闹钟权限 —— 否则排了也不会准点响；
     *  2. 账本记录的排程结论也是「权限给了」—— 计划写进账本不等于系统收下了；
     *  3. 排程日期是今天 —— 跨零点后旧账本是垃圾；
     *  4. 早间同步排上了 —— 否则明天不会自己醒；
     *  5. 没有窗口闹钟被系统拒绝。
     *
     * 为什么两处必须复用同一份判据（#91 / H2）：判定层与对账层各写一份「什么算排上了」
     * 之后，只要两边对不上，界面就会在自己的口径里宣布「等待中」而实际一条闹钟都没有。
     */
    fun scheduleAcceptedToday(
        alarmSync: AlarmSyncState,
        exactAlarmGranted: Boolean,
        today: LocalDate,
    ): Boolean {
        if (!exactAlarmGranted) return false
        if (!alarmSync.exactAlarmGranted) return false
        if (alarmSync.scheduledDate != today.toString()) return false
        if (!alarmSync.morningSyncScheduled) return false
        if (alarmSync.failedWindowAlarms > 0) return false
        return true
    }

    /**
     * 本地闹钟是否需要重排。
     *
     * 前五个判据由 [scheduleAcceptedToday] 统一给出（排了也不会响 / 跨天 / 明天不会醒 /
     * 那几段被拒 / 系统没受理），第六个是只属于对账的：**已排的计划与「现在还需要响的
     * 时段」是否一一对应**。
     *
     * ## 为什么必须只比未来时段（#151 集成修复）
     *
     * [ScheduleAlarmPlanner.planWindowAlarms] 现在会**跳过已经身处其中的时段**
     * （`wakeAt <= now`）：窗内那段由「直接拉起窗口值守」负责，不再排 2 秒补醒闹钟。
     * 于是窗内调用 `syncScheduleAlarms` 只会写下未来时段（或一条都没有）。
     *
     * 旧判据却拿 `stopAt.isAfter(now)` 当期望集合，窗内时它包含当前这一段 ——
     * 账本里永远少这一条，`alarmsNeedReschedule` 就永远为真，`ON_RESUME` 每轮都
     * 返回 `RescheduleLocalAlarmsOnly` 并重新碰一次 AlarmManager（无限重排循环）。
     *
     * 现在的两条判据：
     *  1. 每一个**尚未唤醒**的时段都必须已经排上（认得 `spanKey` 就用它，老账本用收口时刻）；
     *  2. 账本里不许残留「既不在未来、也已经收口」的幽灵时段。
     *
     * 正在窗内（`wakeAt <= now < stopAt`）的时段既不需要闹钟、也不算幽灵 ——
     * 它在 [validActiveOrFuture] 里，但不在 [expectedFutureSpans] 里。
     */
    fun alarmsNeedReschedule(
        alarmSync: AlarmSyncState,
        snapshot: DailyScheduleSnapshot,
        exactAlarmGranted: Boolean,
        today: LocalDate,
        now: LocalDateTime,
    ): Boolean {
        if (!scheduleAcceptedToday(alarmSync, exactAlarmGranted, today)) return true
        val expectedFutureSpans = snapshot.spans.filter { it.wakeAt.isAfter(now) }
        val validActiveOrFuture = snapshot.spans.filter { it.stopAt.isAfter(now) }
        val planned = alarmSync.plannedWindows

        /** 这条已排计划对应的是不是这个时段（优先 spanKey，老账本退回收口时刻）。 */
        fun matches(
            plannedWindow: edu.swun.aci.app.data.PlannedWindowRecord,
            span: WindowSpan,
        ): Boolean = if (plannedWindow.spanKey != null) {
            plannedWindow.spanKey == span.spanKey
        } else {
            plannedWindow.stopAtIso == span.stopAt.toString()
        }

        // 1) 每个未来时段都必须排上：漏一条 = 开课没人叫醒。
        if (expectedFutureSpans.any { span -> planned.none { matches(it, span) } }) return true

        // 2) 账本里的每一条都必须仍属于「窗内或未来」：已收口的残留必须清掉。
        return planned.any { plannedWindow ->
            validActiveOrFuture.none { matches(plannedWindow, it) }
        }
    }
}
