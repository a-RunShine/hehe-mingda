package edu.swun.aci.app.probe

import android.content.Context
import edu.swun.aci.app.data.SemesterCache
import edu.swun.aci.signer.FallbackExpiry
import edu.swun.aci.signer.FallbackGuardrails
import edu.swun.aci.signer.FallbackScheduleOutcome
import edu.swun.aci.signer.SemesterFallbackCache
import edu.swun.aci.signer.SemesterFallbackPlanner
import edu.swun.aci.signer.SignerConfig
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把磁盘上的整学期缓存接到 [SemesterFallbackPlanner] 上（#154）。
 *
 * 为什么单独一层：四个壳层（[BootReceiver] / [MorningSyncWorker] /
 * [ProbeForegroundService] / MainActivity）都要做同一件「读缓存 -> 推导今天」的事。
 * 各写一份的话，护栏参数与「损坏怎么办」迟早分叉，而分叉的表现是
 * 「开机按 14 天判、前台按 30 天判」这种没人能解释的差异。
 *
 * **损坏绝不静默**：[load] 让 CorruptionException 原样抛出，由各调用点走共享的
 * [RuntimeNotifications.reportCorruption]。
 */
object SemesterFallbackSource {

    /**
     * 读整学期缓存并按今天的日历派生兜底排期。
     *
     * @param maxWeek 用户设定的学期总周数（护栏上限）；越界由 [FallbackGuardrails] 兜住
     * @throws androidx.datastore.core.CorruptionException 缓存文件在但读不出来
     */
    suspend fun derive(
        context: Context,
        today: LocalDate,
        now: LocalDateTime,
        config: SignerConfig,
        maxWeek: Int,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): FallbackScheduleOutcome = withContext(Dispatchers.IO) {
        val cached = SemesterCache(context).load()
            ?: return@withContext FallbackScheduleOutcome.Missing
        // 同步日按用户所在时区换算：缓存里存的是 epoch 毫秒，跨时区按 UTC 取日期会差一天。
        val syncedOn = java.time.Instant.ofEpochMilli(cached.syncedAtEpochMillis)
            .atZone(zoneId)
            .toLocalDate()
        SemesterFallbackPlanner.derive(
            cached = SemesterFallbackCache(
                term = cached.term,
                syncedOn = syncedOn,
                syncedWeek = cached.week,
                schedule = cached.schedule,
            ),
            today = today,
            now = now,
            config = config,
            guardrails = FallbackGuardrails(maxWeek = maxWeek),
        )
    }

    /**
     * 过期提醒的**唯一**组装点（#154 / #150 A2）。
     *
     * 四个壳层（[BootReceiver] / [MorningSyncWorker] / [ProbeForegroundService] /
     * MainActivity）原先各拼一遍字段与文案，于是「14 天」的说法、提醒的 action、
     * 甚至字段顺序都开始分叉。现在只在这里组装，非 Expired 一律返回 null ——
     * 调用方据此决定「要不要停排 / 要不要清闹钟」，而不是自己判类型。
     */
    fun toExpiryNotice(outcome: FallbackScheduleOutcome): SemesterCacheExpiryNotice? =
        (outcome as? FallbackScheduleOutcome.Expired)?.let { expired ->
            noticeFor(expired.expiry, expired.ageDays, expired.rawWeek, expired.maxWeek)
        }

    /** 同上，但直接收四个字段 —— 供只拿到 [ServiceRuntimeLogic.SnapshotSource.Expired] 的壳层复用。 */
    fun noticeFor(
        expiry: FallbackExpiry,
        ageDays: Long,
        rawWeek: Int,
        maxWeek: Int,
    ): SemesterCacheExpiryNotice = SemesterCacheExpiryNotice(
        expiry = expiry,
        ageDays = ageDays,
        rawWeek = rawWeek,
        maxWeek = maxWeek,
        message = ServiceRuntimeLogic.expiredCacheMessage(expiry, ageDays, rawWeek, maxWeek),
    )
}
