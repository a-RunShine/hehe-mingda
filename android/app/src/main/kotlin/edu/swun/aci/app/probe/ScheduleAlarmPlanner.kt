package edu.swun.aci.app.probe

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.WindowSpan
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** 一条已排定的窗口闹钟：闹钟序号、触发墙钟、触发毫秒与来源时段。 */
data class PlannedWindowAlarm(
    val index: Int,
    val requestCode: Int,
    val week: Int,
    val triggerAt: LocalDateTime,
    val triggerAtMillis: Long,
    val span: WindowSpan,
)

/**
 * 一次重注册的结果：排上了几条窗口闹钟、早间同步定在什么时候、跳过了几条过期时段，**以及
 * 每一条精确闹钟是否真的被系统受理**。
 *
 * 为什么要把失败计数带出来：`scheduleExact` 在没有精确闹钟权限 / 被 ROM 拒绝时返回
 * 「N 个可签时段已排定」—— 用户看到的是一句成功文案，实际一条闹钟都没排上
 * （CODING_STANDARDS 第 2 条：返回值必须区分「排上」与「被拒」）。
 */
data class ScheduleSyncResult(
    val windowAlarms: List<PlannedWindowAlarm>,
    val morningSyncAtMillis: Long,
    val skippedSpans: Int,
    /** 下一次早间同步是否真的排上了。false = 系统拒绝了这次排程。 */
    val morningSyncScheduled: Boolean = true,
    /** 有多少条窗口闹钟被系统拒绝（0 = 全部排上）。 */
    val failedWindowAlarms: Int = 0,
    /**
     * 系统是否允许精确闹钟。**默认 false（fail-closed）**：一个没带这个字段的
     * 结果绝不能因为「其它都排上了」就被当成成功 —— 没有精确闹钟权限时
     * setAndAllowWhileIdle 会被推迟到几分钟甚至几小时后，等于整节课没人值守。
     */
    val exactAlarmGranted: Boolean = false,
) {
    /**
     * 这一次重注册是否**真的**全部排上。
     *
     * 三个条件缺一不可：系统给了精确闹钟权限、下次早间同步排上了、没有窗口闹钟被拒。
     * 仍然宣布「已排定」—— 用户看到的是一句成功文案，实际一条准点闹钟都没有。
     */
    val allScheduled: Boolean
        get() = exactAlarmGranted && morningSyncScheduled && failedWindowAlarms == 0
}

/**
 * Slice 2 的**精确闹钟规划器**：早间同步 + 每个可签时段一条唤醒。
 *
 * ## 为什么不能复用 ProbeScheduler 的 requestCode
 *
 * 2001/2002 已经被「探活 / 自动重登」占住，且 ProbeScheduler.requestCodeFor 对未知 mode
 * 会**退回 2001**（有单测钉着这个口径）。窗口闹钟若也用 2001，注册时就会被 FLAG_UPDATE_CURRENT
 * 当成「更新探活闹钟」，两者互相覆盖；取消一个等于取消另一个。所以这里从 2100 起另开一段，
 * 并给每条闹钟一个**不同的 data URI**（PendingIntent 的 identity 只认 action + data + type +
 * component，不看 extras）。
 *
 * ## 为什么纯函数里不许读墙钟
 *
 * 「今天 / 明天」「已结束 / 正在窗内 / 还没开始」这三个判断全部取决于 now。函数内部
 * 各读一次系统墙钟的后果是：单测只能跑在真实时间附近，边界（差 1 秒、
 * 跨零点、DST 切换）永远测不到，而线上错的恰好是边界。所以 now / zoneId 一律由调用方传入。
 */
object ScheduleAlarmPlanner {

    /** 早间同步：拉课表、落盘当日快照、再注册窗口闹钟。 */
    const val MODE_MORNING_SYNC = "morning_sync"

    /**
     * 重排本地闹钟时是否保留正在生效的课堂窗口看门狗。
     *
     * 只在前台服务正以课堂窗口模式运行时保留；其余情况（服务没跑 / 其它模式）一律重排。
     */
    fun preserveActiveWatchdog(isRunningInProcess: Boolean, activeServiceMode: String?): Boolean =
        isRunningInProcess && activeServiceMode == MODE_COURSE_WINDOW
    const val REQUEST_CODE_MORNING_SYNC = 2100
    const val URI_MORNING_SYNC = "swun-aci://schedule-alarm/morning-sync"

    /** 单个可签时段的唤醒。 */
    const val MODE_COURSE_WINDOW = "course_window"
    const val REQUEST_CODE_WINDOW_BASE = 2101

    /** 窗口内周期性看门狗：服务被杀/锁屏停止后，在窗内自动拉起失守窗口（#342）。 */
    const val MODE_WINDOW_WATCHDOG = "window_watchdog"
    const val REQUEST_CODE_WINDOW_WATCHDOG = 2150
    const val URI_WINDOW_WATCHDOG = "swun-aci://schedule-alarm/window-watchdog"
    const val WINDOW_WATCHDOG_INTERVAL_MINUTES = 5L

    /** 一天最多排多少条窗口闹钟。超出的部分由 planWindowAlarms 截断（序号连续，便于取消）。 */
    const val MAX_WINDOW_ALARMS = 32

    /** 节假日 / 无课日的兜底早间同步时刻（配置缺失时的显式缺省，不是静默猜测）。 */
    const val DEFAULT_MORNING_SYNC_TEXT = "07:30"

    /** 调用方没传学期总周数时的兜底上限（与 UiPreferences 的默认 20 周同口径）。 */
    const val DEFAULT_WEEK_CEILING: Int = 20

    const val EXTRA_WINDOW_INDEX = "extra_window_index"
    const val EXTRA_WEEK = "extra_week"
    const val EXTRA_WINDOW_STOP_AT_ISO = "extra_window_stop_at_iso"

    /** 系统按「组件 + action」路由这条广播；它是 ProbeScheduler.ACTION_PROBE_ALARM 的别名。 */
    const val ACTION_SCHEDULE_ALARM = ProbeScheduler.ACTION_PROBE_ALARM

    /** 第 index 条窗口闹钟的 requestCode（越界时夹到合法区间，绝不复用探活的两个）。 */
    fun requestCodeForWindow(index: Int): Int =
        REQUEST_CODE_WINDOW_BASE + index.coerceIn(0, MAX_WINDOW_ALARMS - 1)

    /** 第 index 条窗口闹钟的 data URI。**每条都不同**，否则 PendingIntent 会互相顶掉。 */
    fun uriForWindow(index: Int): String = "swun-aci://schedule-alarm/window/" + index

    /**
     * 解析 "HH:mm"。非法返回 null —— 不抛异常，也不回一个「大概对」的时刻。
     *
     * 为什么不抛：这个值来自用户配置，配置坏了应该走 parseLocalTimeOrFallback 显式降级，
     * 而不是让早间同步整个崩掉（那天会一条闹钟都排不上）。
     */
    fun parseLocalTime(text: String?): LocalTime? {
        val raw = text?.trim().orEmpty()
        val parts = raw.split(":")
        if (parts.size != 2) return null
        val hour = parts[0].trim().toIntOrNull() ?: return null
        val minute = parts[1].trim().toIntOrNull() ?: return null
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return null
        return LocalTime.of(hour, minute)
    }

    /** 解析失败时显式回退到 fallbackText；两者都非法才回退到 DEFAULT_MORNING_SYNC_TEXT。 */
    fun parseLocalTimeOrFallback(
        text: String?,
        fallbackText: String = DEFAULT_MORNING_SYNC_TEXT,
    ): LocalTime = parseLocalTime(text)
        ?: parseLocalTime(fallbackText)
        ?: requireNotNull(parseLocalTime(DEFAULT_MORNING_SYNC_TEXT)) { "内置兜底时刻必须可解析" }

    /**
     * 下一次早间同步的触发毫秒。
     *
     * 规则：今天 syncTime **严格晚于** now 就排今天，否则排明天。用 atZone(zoneId)
     * 而不是手工加天数，跨 DST 的那一天才会落到正确的墙钟。
     */
    fun nextMorningSyncTriggerMillis(
        syncTimeText: String,
        now: LocalDateTime,
        zoneId: ZoneId,
    ): Long {
        val syncTime = parseLocalTimeOrFallback(syncTimeText)
        val todayAt = LocalDateTime.of(now.toLocalDate(), syncTime)
        val target = if (todayAt.isAfter(now)) todayAt else todayAt.plusDays(1)
        return target.atZone(zoneId).toInstant().toEpochMilli()
    }

    /**
     * 把当日快照里的时段排成闹钟。
     *
     * 三分支对应三种真实现场：
     *  1. stopAt <= now：这段已经结束，**必须跳过**。不跳的后果是开机 / 早间同步每次都在
     *     过去时刻 setAlarmClock，系统立刻触发广播 → 前台服务被反复拉起；
     *  2. wakeAt <= now < stopAt：正在窗内（典型是开机或早间同步晚于 wakeAt）。此时
     *     必须**马上**醒来，否则这节课的整段值守会全部错过；
     *  3. wakeAt > now：按精确时刻排。
     *
     * 返回的列表最多 MAX_WINDOW_ALARMS 条，序号从 0 连续编号（取消时按同一编号遍历）。
     */
    /**
     * 闹钟里该写哪个教学周：**按今天重算**，而不是照抄快照里的那一周（#126）。
     *
     * 为什么必须重算：快照是早间同步那天生成的，而闹钟可能在快照生成后好几天
     * 才被重新注册（开机、改配置、回来前台）。跨过周一之后，快照里的周次就旧了，
     * 而周次决定「这节课这周到底上不上」（`WeekResolver` 用 zcmc 过滤）——
     * 用旧周次排出来的时段，到了那周可能根本不是这节课，表现是「到点了什么都没发生」。
     *
     * 口径与界面完全一致：走 [edu.swun.aci.signer.TeachingWeek.resolve]，两处不能各算一套。
     */
    fun resolveAlarmWeek(
        snapshotWeek: Int,
        snapshotDate: LocalDate,
        today: LocalDateTime,
        maxWeek: Int,
    ): Int = edu.swun.aci.signer.TeachingWeek.resolve(
        syncedAt = snapshotDate,
        syncedWeek = snapshotWeek,
        today = today.toLocalDate(),
        maxWeek = maxWeek,
    )

    /**
     * 此刻已经落在窗内（`wakeAt <= now < stopAt`）的时段。
     *
     * 调用方拿到非空结果应当**直接拉起**课程窗口前台服务，而不是再排一条补醒闹钟：
     * 2 秒延迟低于 AlarmManager 常见的最小提前量，被 OEM 省掉就是整节课漏值守（#149）。
     */
    fun activeWindowSpans(spans: List<WindowSpan>, now: LocalDateTime): List<WindowSpan> =
        spans.filter { !now.isBefore(it.wakeAt) && now.isBefore(it.stopAt) }

    fun planWindowAlarms(
        spans: List<WindowSpan>,
        week: Int,
        now: LocalDateTime,
        zoneId: ZoneId,
    ): List<PlannedWindowAlarm> {
        val planned = ArrayList<PlannedWindowAlarm>()
        for (span in spans) {
            if (planned.size >= MAX_WINDOW_ALARMS) break
            if (!span.stopAt.isAfter(now)) continue
            // #151：窗内那一段不再排「2 秒补醒」闹钟。
            // 2 秒低于系统常见的 5 秒最小提前量，且一旦被 OEM 省略就再也补不上；
            // 现在的责任方是调用方：看到 activeWindowSpans 非空就直接拉起窗口服务。
            if (!span.wakeAt.isAfter(now)) continue
            val triggerAt = span.wakeAt
            val index = planned.size
            planned.add(
                PlannedWindowAlarm(
                    index = index,
                    requestCode = requestCodeForWindow(index),
                    week = week,
                    triggerAt = triggerAt,
                    triggerAtMillis = triggerAt.atZone(zoneId).toInstant().toEpochMilli(),
                    span = span,
                ),
            )
        }
        return planned
    }

    /** planWindowAlarms 的计数投影：无课日 / 全部时段已过时返回 0。 */
    fun planWindowAlarmsCount(
        spans: List<WindowSpan>,
        week: Int,
        now: LocalDateTime,
        zoneId: ZoneId,
    ): Int = planWindowAlarms(spans, week, now, zoneId).size

    /** 这条闹钟对应的广播 Intent。**只投递广播**，绝不在这里 startForegroundService。 */
    fun alarmIntent(context: Context, mode: String, requestCode: Int, week: Int = 0): Intent {
        val intent = Intent(context, ProbeAlarmReceiver::class.java)
            .setAction(ACTION_SCHEDULE_ALARM)
            .putExtra(ProbeForegroundService.EXTRA_MODE, mode)
            .putExtra(EXTRA_WEEK, week)
        if (mode == MODE_MORNING_SYNC) {
            intent.setData(Uri.parse(URI_MORNING_SYNC))
        } else if (mode == MODE_WINDOW_WATCHDOG) {
            intent.setData(Uri.parse(URI_WINDOW_WATCHDOG))
        } else {
            val index = (requestCode - REQUEST_CODE_WINDOW_BASE).coerceAtLeast(0)
            intent.putExtra(EXTRA_WINDOW_INDEX, index)
            intent.setData(Uri.parse(uriForWindow(index)))
        }
        return intent
    }

    /**
     * 精确排程：能拿到精确闹钟权限就 setAlarmClock，否则退化到 setAndAllowWhileIdle。
     *
     * **返回值说的是「这是一条精确闹钟吗」，不是「这次调用有没有抛异常」**：
     * 没有权限时仍然尽力用 setAndAllowWhileIdle 排一条（总比完全不排好），
     * 但必须返回 false —— 否则调用方会把「会被推迟几分钟到几小时」的那条
     * 当成准点闹钟，然后在用户漏签之后才发现排程从头就没生效
     * （CODING_STANDARDS 第 2 条：返回值必须区分「精确排上」与「降级排上」）。
     */
    fun scheduleExact(context: Context, triggerAtMillis: Long, intent: Intent, requestCode: Int): Boolean {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val granted = ProbeScheduler.canScheduleExactAlarms(context)
        return try {
            if (granted) {
                // showIntent 必须非空：点系统闹钟图标要能回到主页看值守状态。
                manager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(triggerAtMillis, showMainActivityIntent(context)),
                    pending,
                )
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
                Log.w(TAG, "没有精确闹钟权限，窗口闹钟退化为 setAndAllowWhileIdle（可能被推迟）")
            }
            granted
        } catch (e: SecurityException) {
            Log.w(TAG, "排程窗口闹钟被系统拒绝：" + e.javaClass.simpleName)
            false
        }
    }

    /**
     * 系统闹钟图标点开后的跳转目标：主页。
     *
     * 用 `packageManager.getLaunchIntentForPackage` 而不是自己拼 `MainActivity::class`：
     * 这个模块不该反向依赖 `app` 里的 Activity 类，且启动入口若有别名也能跟着走。
     */
    private fun showMainActivityIntent(context: Context): PendingIntent {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(context.packageName)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * 计算下一次窗口看门狗闹钟的触发时刻（纯函数，不读系统墙钟）。
     *
     * 仅当 `now + intervalMinutes < stopAt` 时排下一跳；若窗口已结束或剩余时间不足一个间隔，
     * 返回 null，避免在窗口收口后无意义唤醒。
     */
    fun nextWatchdogTriggerAt(
        now: LocalDateTime,
        stopAt: LocalDateTime,
        intervalMinutes: Long = WINDOW_WATCHDOG_INTERVAL_MINUTES,
    ): LocalDateTime? {
        if (!now.isBefore(stopAt)) return null
        val candidate = now.plusMinutes(intervalMinutes.coerceAtLeast(1L))
        return if (candidate.isBefore(stopAt)) candidate else null
    }

    /** 排定当前可签时段内的周期性看门狗闹钟；若已近收口则取消旧看门狗并返回 false。 */
    fun scheduleWindowWatchdog(
        context: Context,
        week: Int,
        stopAt: LocalDateTime,
        now: LocalDateTime,
        zoneId: ZoneId,
        intervalMinutes: Long = WINDOW_WATCHDOG_INTERVAL_MINUTES,
    ): Boolean {
        val triggerAt = nextWatchdogTriggerAt(now, stopAt, intervalMinutes)
        if (triggerAt == null) {
            cancelWindowWatchdog(context)
            return false
        }
        val triggerAtMillis = triggerAt.atZone(zoneId).toInstant().toEpochMilli()
        val intent = alarmIntent(context, MODE_WINDOW_WATCHDOG, REQUEST_CODE_WINDOW_WATCHDOG, week)
            .putExtra(EXTRA_WINDOW_STOP_AT_ISO, stopAt.toString())
        return scheduleExact(context, triggerAtMillis, intent, REQUEST_CODE_WINDOW_WATCHDOG)
    }

    /** 取消窗口内看门狗闹钟。正常收口或关闭自动值守时调用。 */
    fun cancelWindowWatchdog(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pending = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_WINDOW_WATCHDOG,
            alarmIntent(context, MODE_WINDOW_WATCHDOG, REQUEST_CODE_WINDOW_WATCHDOG),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        try {
            manager.cancel(pending)
        } catch (e: Exception) {
            Log.w(TAG, "取消窗口看门狗闹钟失败：" + e.javaClass.simpleName)
        }
    }

    /** 取消全部窗口闹钟。重注册之前必须先调，否则旧的过期时段会一直留着。 */
    fun cancelWindowAlarms(context: Context, cancelWatchdog: Boolean = true) {
        if (cancelWatchdog) {
            cancelWindowWatchdog(context)
        }
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        for (index in 0 until MAX_WINDOW_ALARMS) {
            val requestCode = requestCodeForWindow(index)
            val intent = alarmIntent(context, MODE_COURSE_WINDOW, requestCode)
            val pending = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            try {
                manager.cancel(pending)
            } catch (e: Exception) {
                Log.w(TAG, "取消窗口闹钟失败（index=" + index + "）：" + e.javaClass.simpleName)
            }
        }
    }

    /** 取消早间同步兜底闹钟（与排程时的 requestCode / Intent 完全配对）。 */
    fun cancelMorningSyncAlarm(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pending = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_MORNING_SYNC,
            alarmIntent(context, MODE_MORNING_SYNC, REQUEST_CODE_MORNING_SYNC),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        try {
            manager.cancel(pending)
        } catch (e: Exception) {
            Log.w(TAG, "取消早间同步闹钟失败：" + e.javaClass.simpleName)
        }
    }

    /** 取消全部排程闹钟：早间同步 + 全部窗口。自动值守关闭时必须先清干净。 */
    fun cancelAllScheduleAlarms(context: Context) {
        cancelMorningSyncAlarm(context)
        cancelWindowAlarms(context)
    }

    /**
     * 重注册：先取消旧窗口闹钟，再按快照排下次早间同步与今日剩余时段。
     *
     * 返回结果供调用方写屏内日志 —— 「排了几条 / 跳了几条 / 早间同步几点」是排查
     * 「今天怎么没醒」的唯一线索，不能只留在 logcat 里。
     */
    fun syncScheduleAlarms(
        context: Context,
        config: SignerConfig,
        snapshot: DailyScheduleSnapshot,
        now: LocalDateTime,
        zoneId: ZoneId,
        /**
         * 学期总周数（用户可在「我的 · 课表配置」改）。
         *
         * 默认 [DEFAULT_WEEK_CEILING]：调用方拿不到用户配置时按常见的 20 周收口，
         * 总比不夹（可能排出「第 40 周」）安全。它只影响跨周重算的上限，
         * 不会让哪一节课不掉队 —— 夹小了最多是学期末尾几周显示得更晚。
         */
        maxWeek: Int = DEFAULT_WEEK_CEILING,
        preserveActiveWatchdog: Boolean = false,
    ): ScheduleSyncResult {
        if (!config.dutyEnabled) {
            // 自动值守总开关已关：取消全部闹钟并显式报告「一条都没排」，
            // 绝不能因为跳过分支就让调用方误以为排程成功（CODING_STANDARDS §2）。
            cancelAllScheduleAlarms(context)
            return ScheduleSyncResult(
                windowAlarms = emptyList(),
                morningSyncAtMillis = 0L,
                skippedSpans = snapshot.spans.size,
                morningSyncScheduled = false,
                failedWindowAlarms = 0,
                exactAlarmGranted = false,
            )
        }
        cancelWindowAlarms(context, cancelWatchdog = !preserveActiveWatchdog)
        // 权限在这里只读一次：后续每条排程的 Boolean 都要与它结合才有意义。
        val exactAlarmGranted = ProbeScheduler.canScheduleExactAlarms(context)
        val morningSyncAt = nextMorningSyncTriggerMillis(config.morningSyncLocalTime, now, zoneId)
        // 周次按今天重算（#126）：快照可能是几天前生成的，跨过周一就该进下一周。
        // maxWeek 取自同一份配置口径，与界面一致。
        val week = resolveAlarmWeek(
            snapshotWeek = snapshot.week,
            snapshotDate = snapshot.date,
            today = now,
            maxWeek = maxWeek,
        )
        // 每一条都必须收下 Boolean：它是「这一次到底排上没有」的唯一证据。
        val morningOk = scheduleExact(
            context,
            morningSyncAt,
            alarmIntent(context, MODE_MORNING_SYNC, REQUEST_CODE_MORNING_SYNC, week),
            REQUEST_CODE_MORNING_SYNC,
        )
        val planned = planWindowAlarms(snapshot.spans, week, now, zoneId)
        var failedWindows = 0
        for (alarm in planned) {
            val intent = alarmIntent(context, MODE_COURSE_WINDOW, alarm.requestCode, week)
                .putExtra(EXTRA_WINDOW_STOP_AT_ISO, alarm.span.stopAt.toString())
            if (!scheduleExact(context, alarm.triggerAtMillis, intent, alarm.requestCode)) {
                failedWindows += 1
            }
        }
        val skipped = snapshot.spans.size - planned.size
        Log.i(
            TAG,
            "重注册课表闹钟：窗口 " + planned.size + " 条（被拒 " + failedWindows + " 条），跳过 " +
                skipped + " 条过期时段，早间同步" + if (morningOk) "已排定" else "被系统拒绝" +
                "，精确闹钟权限" + if (exactAlarmGranted) "已授予" else "未授予（全部降级为不精确闹钟）",
        )
        return ScheduleSyncResult(
            windowAlarms = planned,
            morningSyncAtMillis = morningSyncAt,
            skippedSpans = skipped,
            morningSyncScheduled = morningOk,
            failedWindowAlarms = failedWindows,
            exactAlarmGranted = exactAlarmGranted,
        )
    }

    private const val TAG = "ScheduleAlarmPlanner"
}
