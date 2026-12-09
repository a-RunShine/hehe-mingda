package edu.swun.aci.signer

import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 失败事实的生命周期规则（#225）：到期收口、自动弹窗的候选集合，以及
 * 「读取时把到点的 OPEN 落成 EXPIRED」这条存储接缝。
 */
class SignFailureLifecycleTest {

    private val cst: ZoneOffset = ZoneOffset.ofHours(8)

    private val day: LocalDate = LocalDate.of(2026, 12, 5)

    private val now: Long = at(day, 12, 0)

    private fun at(date: LocalDate, hour: Int, minute: Int = 0): Long =
        date.atTime(hour, minute).atZone(cst).toInstant().toEpochMilli()

    private fun failure(
        activityId: String = "act-1",
        status: SignFailureStatus = SignFailureStatus.OPEN,
        source: SignFailureSource = SignFailureSource.AUTO,
        occurredAt: Long = now - 60_000,
        expiresAt: Long = now + 60_000,
        prompted: Boolean = false,
    ): SignFailure = SignFailure(
        activityId = activityId,
        courseName = "高等数学",
        roomName = "BS-241",
        courseTime = "08:30-10:05",
        occurredAtEpochMillis = occurredAt,
        expiresAtEpochMillis = expiresAt,
        reason = SignFailureReason.OUT_OF_SCOPE,
        detail = "status=200 code=500 allow=NOT_IN_SCOPE",
        status = status,
        prompted = prompted,
        source = source,
    )

    // ------------------------------------------------------------ 到期收口

    @Test
    @DisplayName("到点仍是 OPEN 的失败才算到期；now == expiresAt 也算过期")
    fun expiredPicksOnlyOpenAndDue() {
        val failures = listOf(
            failure(activityId = "past", expiresAt = now - 1),
            failure(activityId = "boundary", expiresAt = now),
            failure(activityId = "future", expiresAt = now + 1),
            failure(activityId = "resolved", status = SignFailureStatus.RESOLVED, expiresAt = now - 1),
            failure(activityId = "already-expired", status = SignFailureStatus.EXPIRED, expiresAt = now - 1),
        )

        assertEquals(
            listOf("boundary", "past"),
            SignFailureLifecycle.expiredActivityIds(failures, now),
        )
    }

    @Test
    @DisplayName("同一活动多余记录只返回一次到期 ID")
    fun expiredDeduplicatesActivityId() {
        val failures = listOf(
            failure(activityId = "dup", expiresAt = now - 1),
            failure(activityId = "dup", expiresAt = now - 2, occurredAt = now - 120_000),
        )

        assertEquals(listOf("dup"), SignFailureLifecycle.expiredActivityIds(failures, now))
    }

    // ------------------------------------------------------------ 自动弹窗

    @Test
    @DisplayName("只弹 AUTO、OPEN、未过期且没弹过的失败")
    fun promptableOnlyPicksUnpromptedVisibleAutoFailures() {
        val failures = listOf(
            failure(activityId = "new"),
            failure(activityId = "prompted", prompted = true),
            failure(activityId = "manual", source = SignFailureSource.MANUAL_TEST),
            failure(activityId = "resolved", status = SignFailureStatus.RESOLVED),
            failure(activityId = "expired", expiresAt = now),
        )

        assertEquals(listOf("new"), SignFailureLifecycle.promptableActivityIds(failures, now))
    }

    @Test
    @DisplayName("同一活动只要有一条弹过，整条活动就不再自动弹")
    fun promptableExcludesActivityWhenAnyRecordWasPrompted() {
        val failures = listOf(
            failure(activityId = "mixed", prompted = true, occurredAt = now - 120_000),
            failure(activityId = "mixed", prompted = false, occurredAt = now - 60_000),
        )

        assertTrue(
            SignFailureLifecycle.promptableActivityIds(failures, now).isEmpty(),
            "旧数据里同一活动有多条时，弹过一条就算弹过",
        )
    }

    @Test
    @DisplayName("阻塞判断不在纯规则里：事实仍返回，由调用方决定暂缓")
    fun promptableDoesNotKnowAboutBlocking() {
        assertEquals(
            listOf("act-1"),
            SignFailureLifecycle.promptableActivityIds(listOf(failure()), now),
        )
    }

    // ------------------------------------------------------------ 存储接缝

    @Test
    @DisplayName("读取时把到点的 OPEN 落成 EXPIRED，跨重启仍是终态")
    fun loadExpiringOverduePersistsExpiredStatus() = runBlocking {
        val store = InMemoryStateStore()
        store.recordSignFailure(failure(activityId = "due", expiresAt = now - 1))
        store.recordSignFailure(failure(activityId = "alive", expiresAt = now + 1))

        val first = store.loadSignFailuresExpiringOverdue(day, now)
        assertEquals(SignFailureStatus.EXPIRED, first.single { it.activityId == "due" }.status)
        assertEquals(SignFailureStatus.OPEN, first.single { it.activityId == "alive" }.status)
        assertEquals(
            SignFailureStatus.EXPIRED,
            store.failures.getValue("due").status,
            "收口是写动作，不是只在返回值里改状态",
        )

        // 幂等：再读一次不会把已过期的记录改来改去，也不影响仍有效的记录。
        val second = store.loadSignFailuresExpiringOverdue(day, now)
        assertEquals(SignFailureStatus.EXPIRED, second.single { it.activityId == "due" }.status)
        assertEquals(SignFailureStatus.OPEN, second.single { it.activityId == "alive" }.status)
    }

    @Test
    @DisplayName("跨天仍有效的活动保留；前一天的卡片不会带到今天")
    fun crossDayKeepsOnlyStillOpenActivities() = runBlocking {
        val store = InMemoryStateStore()
        val yesterday = day.minusDays(1)
        store.recordSignFailure(
            failure(activityId = "cross-open", occurredAt = at(yesterday, 23), expiresAt = now + 60_000),
        )
        store.recordSignFailure(
            failure(activityId = "cross-due", occurredAt = at(yesterday, 22), expiresAt = now - 1),
        )

        val visible = store.loadSignFailuresExpiringOverdue(day, now)
        assertEquals(listOf("cross-open"), visible.map { it.activityId })
        assertFalse(visible.any { it.activityId == "cross-due" })
    }
}
