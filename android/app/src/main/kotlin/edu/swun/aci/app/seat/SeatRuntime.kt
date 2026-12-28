package edu.swun.aci.app.seat

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import edu.swun.aci.app.probe.ProbeForegroundService
import edu.swun.aci.app.probe.ProbeScheduler
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.seat.BookingRunOutcome
import edu.swun.aci.seat.ChaoxingClearOutcome
import edu.swun.aci.seat.ChaoxingCookies
import edu.swun.aci.seat.ChaoxingSeatReadAdapter
import edu.swun.aci.seat.ChaoxingSeatWriteAdapter
import edu.swun.aci.seat.ChaoxingSession
import edu.swun.aci.seat.DefaultSeatAutomation
import edu.swun.aci.seat.DefaultSeatDesk
import edu.swun.aci.seat.SeatAutomation
import edu.swun.aci.seat.SeatDesk
import edu.swun.aci.seat.SeatHttpGet
import edu.swun.aci.seat.SeatHttpResponse
import edu.swun.aci.seat.SeatLedgerLoad
import edu.swun.aci.seat.SeatLedgerStore
import edu.swun.aci.seat.SeatPreferencesLoad
import edu.swun.aci.seat.SeatRules
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 图书馆座位的运行时装配：唯一把真实适配器接进 `:core-seat` 深模块的地方。
 *
 * 页面、前台服务、开机接收器与 WorkManager 兜底都从这里取深模块：
 * `SeatDesk`（页面读写偏好 / 预览 / 今日结果）与 `SeatAutomation`（18:00 自动预约编排）。
 * 调度只排闹钟、兜底与拉起现有前台服务的座位模式，不在外层写业务规则。
 */
object SeatRuntime {

    fun desk(context: Context, now: () -> LocalDateTime = { LocalDateTime.now() }): SeatDesk {
        val appContext = context.applicationContext
        return DefaultSeatDesk(
            preferencesPort = SharedPreferencesSeatPort(appContext),
            readPort = readPort(appContext),
            session = ChaoxingSession(AndroidChaoxingCookieJar()),
            ledgerPort = SharedPreferencesSeatLedgerPort(appContext),
            clock = now,
        )
    }

    fun automation(
        context: Context,
        now: () -> LocalDateTime = { LocalDateTime.now() },
        sleeper: suspend (Long) -> Unit = { delay(it) },
    ): SeatAutomation {
        val appContext = context.applicationContext
        return DefaultSeatAutomation(
            preferencesPort = SharedPreferencesSeatPort(appContext),
            readPort = readPort(appContext),
            writePort = writePort(appContext),
            ledgerPort = SharedPreferencesSeatLedgerPort(appContext),
            notifier = AndroidSeatNotifier(appContext),
            clock = now,
            sleeper = sleeper,
        )
    }

    private fun readPort(appContext: Context): ChaoxingSeatReadAdapter =
        ChaoxingSeatReadAdapter(
            cookieHeader = { CookieManager.getInstance().getCookie(ChaoxingCookies.ORIGIN) },
            httpGet = AndroidSeatHttpGet,
            log = { message -> runCatching { Log.i("SeatRead", message) } },
        )

    private fun writePort(appContext: Context): ChaoxingSeatWriteAdapter =
        ChaoxingSeatWriteAdapter(
            cookieHeader = { CookieManager.getInstance().getCookie(ChaoxingCookies.ORIGIN) },
            http = AndroidSeatHttpTransport,
            log = { message -> runCatching { Log.i("SeatWrite", message) } },
        )

    /** 退出登录 / 换号 / 页面退出超星：只清超星独立白名单 Cookie。 */
    fun clearChaoxingSession(): ChaoxingClearOutcome =
        ChaoxingSession(AndroidChaoxingCookieJar()).clear()

    fun exactAlarmGranted(context: Context): Boolean =
        ProbeScheduler.canScheduleExactAlarms(context.applicationContext)

    fun isBookingRunning(): Boolean =
        ProbeForegroundService.activeServiceMode == SeatAlarmPlanner.MODE_SEAT_BOOKING

    /** 目标日账本是否已收口（本地读取，不碰网络）。损坏按未收口处理，让窗口内补跑并告警。 */
    internal fun isSettled(context: Context, now: LocalDateTime): Boolean {
        val targetDate = SeatRules.targetDateForRun(now.toLocalDate())
        val load = SeatLedgerStore(SharedPreferencesSeatLedgerPort(context.applicationContext)).load(targetDate)
        return load is SeatLedgerLoad.Loaded && load.record.completed
    }

    sealed class SeatScheduleSync {
        data object Disabled : SeatScheduleSync()
        data class Corrupt(val reason: String) : SeatScheduleSync()
        data class Scheduled(
            val nextOpenAt: LocalDateTime,
            /** false = 未授精确闹钟权限，已降级为不精确闹钟，可能被推迟。 */
            val exactAlarmGranted: Boolean,
        ) : SeatScheduleSync()
    }

    data class SeatRunReport(
        val outcome: BookingRunOutcome?,
        val message: String,
    )

    /**
     * 排程唯一入口：读当前座位偏好，开启则排下一次 18:00 闹钟 + 入队 WorkManager 兜底，
     * 关闭或偏好损坏则成对撤掉闹钟与兜底任务。
     */
    suspend fun syncSchedule(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): SeatScheduleSync {
        val appContext = context.applicationContext
        val load = desk(appContext, { now }).loadPreferences()
        val enabled = when (load) {
            is SeatPreferencesLoad.Corrupt -> {
                cancelScheduling(appContext)
                RecentRunLogStore.append(appContext, "座位预约偏好损坏，已停止自动排程：${load.reason}")
                return SeatScheduleSync.Corrupt(load.reason)
            }
            SeatPreferencesLoad.Missing -> false
            is SeatPreferencesLoad.Loaded -> load.preferences.enabled
        }
        if (!enabled) {
            cancelScheduling(appContext)
            return SeatScheduleSync.Disabled
        }
        val exact = runCatching { SeatAlarmPlanner.scheduleNext(appContext, now, zoneId) }
            .getOrElse { error ->
                RecentRunLogStore.append(
                    appContext,
                    "座位预约闹钟排程失败：${error.javaClass.simpleName}",
                )
                false
            }
        enqueueFallback(appContext, now, zoneId)
        return SeatScheduleSync.Scheduled(SeatAlarmPlanner.nextOpenAt(now), exact)
    }

    fun cancelScheduling(context: Context) {
        val appContext = context.applicationContext
        runCatching { SeatAlarmPlanner.cancel(appContext) }
        runCatching { SeatBookingFallbackWorker.cancel(appContext) }
    }

    fun enqueueFallback(context: Context, now: LocalDateTime, zoneId: ZoneId) {
        runCatching { SeatBookingFallbackWorker.enqueue(context.applicationContext, now, zoneId) }
            .onFailure { error ->
                RecentRunLogStore.append(
                    context.applicationContext,
                    "座位预约兜底任务入队失败：${error.javaClass.simpleName}",
                )
            }
    }

    /**
     * 回到前台 / 页面打开时的本地对齐：排下一次闹钟；
     * 若此刻正在 18:00–18:03 窗口内、未收口且服务没在跑，立刻拉起前台服务补跑。
     */
    suspend fun reconcileOnForeground(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ) {
        val appContext = context.applicationContext
        val sync = syncSchedule(appContext, now, zoneId)
        if (sync !is SeatScheduleSync.Scheduled) return
        val decision = SeatSchedulePolicy.decideWake(
            enabled = true,
            now = now,
            running = isBookingRunning(),
            settled = isSettled(appContext, now),
        )
        if (decision == SeatSchedulePolicy.WakeDecision.StartNow) {
            startService(appContext, manual = false)
        }
    }

    /**
     * 开机只做本地重排：不碰网络、不拉起前台服务。
     * 18:00 窗口内且目标日账本未收口时，排一条 3 秒后的精确补跑闹钟（2301）由接收器拉起服务。
     */
    suspend fun rescheduleOnBoot(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ) {
        val appContext = context.applicationContext
        val sync = syncSchedule(appContext, now, zoneId)
        if (sync !is SeatScheduleSync.Scheduled) return
        if (SeatRules.isWithinBookingRetryWindow(now) && !isSettled(appContext, now)) {
            val retryAt = now.plusSeconds(3)
            runCatching { SeatAlarmPlanner.scheduleBootRetry(appContext, retryAt, zoneId) }
            RecentRunLogStore.append(
                appContext,
                "开机时处于 18:00 座位预约窗口且未收口，已安排补跑：$retryAt",
            )
        }
    }

    fun startService(context: Context, manual: Boolean) {
        try {
            ProbeForegroundService.start(
                context = context.applicationContext,
                mode = SeatAlarmPlanner.MODE_SEAT_BOOKING,
                manual = manual,
            )
        } catch (error: Exception) {
            Log.w("SeatRuntime", "拉起座位预约前台服务失败：${error.javaClass.simpleName}")
            RecentRunLogStore.append(
                context.applicationContext,
                "拉起座位预约前台服务失败：${error.javaClass.simpleName}",
            )
        }
    }

    /**
     * 前台服务内执行一轮自动预约：服务只负责壳层（通知 / 唤醒锁 / 进度），
     * 「规则、幂等、核验、账本、通知分类」全部在 `DefaultSeatAutomation.runBooking`。
     * 结束后无论结果如何都按当前偏好重排下一次 18:00 与兜底。
     */
    suspend fun runScheduledBooking(
        context: Context,
        manual: Boolean,
        onProgress: (String) -> Unit = {},
        clock: () -> LocalDateTime = { LocalDateTime.now() },
        zoneId: ZoneId = ZoneId.systemDefault(),
        sleeper: suspend (Long) -> Unit = { delay(it) },
    ): SeatRunReport {
        val appContext = context.applicationContext
        val load = desk(appContext, clock).loadPreferences()
        val enabled = when (load) {
            is SeatPreferencesLoad.Corrupt ->
                return SeatRunReport(null, "座位偏好损坏：${load.reason}")
            SeatPreferencesLoad.Missing -> false
            is SeatPreferencesLoad.Loaded -> load.preferences.enabled
        }
        if (!enabled && !manual) {
            cancelScheduling(appContext)
            return SeatRunReport(null, "自动预约已关闭，忽略定时唤醒")
        }
        if (!manual) {
            val waitMs = SeatSchedulePolicy.waitUntilOpenMillis(clock())
            if (waitMs > 0L) {
                onProgress("图书馆座位：等待 18:00 开放预约…")
                sleeper(waitMs)
            }
        }
        val automation = automation(appContext, clock, sleeper)
        return try {
            val outcome = automation.runBooking(clock())
            SeatRunReport(outcome, describeOutcome(outcome))
        } finally {
            withContext(NonCancellable) {
                runCatching { syncSchedule(appContext, LocalDateTime.now(), zoneId) }
            }
        }
    }

    internal fun describeOutcome(outcome: BookingRunOutcome): String = when (outcome) {
        is BookingRunOutcome.Planned -> {
            val reserved = outcome.plan.segments.count { it.status == edu.swun.aci.seat.SegmentStatus.RESERVED }
            when {
                reserved == 0 -> "没抢到座位（${outcome.date}）：全部时段未预约成功"
                reserved == outcome.plan.segments.size && outcome.plan.uncovered.isEmpty() ->
                    "已预约 ${outcome.plan.seat} 号 ${outcome.plan.segments.size} 段（${outcome.date}）"
                else -> "部分预约成功：成功 $reserved 段，其余见账本与通知"
            }
        }
        is BookingRunOutcome.Disabled -> "自动预约已关闭，未提交（${outcome.date}）"
        is BookingRunOutcome.NoSeat -> "没抢到座位（${outcome.date}）：${outcome.reason.message}"
        is BookingRunOutcome.NeedsHuman -> "需要人工处理：${outcome.reason}"
        is BookingRunOutcome.QueryFailed -> "查询余座失败（${outcome.date}）：${outcome.message}"
    }
}

/**
 * 只读 HTTP 的真实传输适配器：`HttpURLConnection` GET，带 `CookieManager` 的会话 Cookie。
 *
 * 不跟随跨域重定向、不做任何写请求；失败返回状态码 0，由核心适配器转成传输失败分类。
 */
object AndroidSeatHttpGet : SeatHttpGet {

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    override suspend fun get(url: String, cookieHeader: String?): SeatHttpResponse =
        withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/json, text/plain, */*")
                    setRequestProperty("User-Agent", USER_AGENT)
                    if (!cookieHeader.isNullOrBlank()) setRequestProperty("Cookie", cookieHeader)
                }
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                SeatHttpResponse(statusCode = code, body = body, location = location)
            } catch (c: CancellationException) {
                throw c
            } catch (_: IOException) {
                SeatHttpResponse(statusCode = 0)
            } catch (_: Exception) {
                SeatHttpResponse(statusCode = 0)
            } finally {
                conn?.disconnect()
            }
        }
}
