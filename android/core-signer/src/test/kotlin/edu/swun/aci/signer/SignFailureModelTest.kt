package edu.swun.aci.signer

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 签到失败事实的纯 JVM 契约（#221）。
 *
 * 只测对外可观察的行为：六类原因的稳定取值、未知值落到哪里、同一活动的幂等合并，
 * 以及「按本地自然日读取、跨天未过期保留、手动测试不出现」的可见规则。
 *
 * 这里不测存储实现；真实 DataStore 的落盘契约在 app 模块的 `DataStoreStateStoreTest`。
 */
class SignFailureModelTest {

    private val cst: ZoneOffset = ZoneOffset.ofHours(8)

    private val day: LocalDate = LocalDate.of(2026, 12, 3)

    private val yesterday: LocalDate = day.minusDays(1)

    private val noon: Long = at(day, 12, 0)

    private fun at(date: LocalDate, hour: Int, minute: Int = 0): Long =
        date.atTime(hour, minute).atZone(cst).toInstant().toEpochMilli()

    private fun failure(
        activityId: String = "act-1",
        courseName: String = "高等数学",
        reason: SignFailureReason = SignFailureReason.OUT_OF_SCOPE,
        status: SignFailureStatus = SignFailureStatus.OPEN,
        source: SignFailureSource = SignFailureSource.AUTO,
        occurredAt: Long = noon - 60_000,
        expiresAt: Long = noon + 60_000,
        prompted: Boolean = false,
        detail: String = "status=500 code=500",
    ): SignFailure = SignFailure(
        activityId = activityId,
        courseName = courseName,
        roomName = "BS-241",
        courseTime = "08:30-10:05",
        occurredAtEpochMillis = occurredAt,
        expiresAtEpochMillis = expiresAt,
        reason = reason,
        detail = detail,
        status = status,
        prompted = prompted,
        source = source,
    )

    // ------------------------------------------------------------ 六类原因

    @Test
    @DisplayName("六类失败原因都有稳定的取值与可解析的 wire 串")
    fun sixReasonsRoundTripByWire() {
        val expected = listOf(
            "OUT_OF_SCOPE",
            "UNCONFIGURED_ROOM",
            "UNSUPPORTED_SIGN_TYPE",
            "UNKNOWN_STATUS",
            "ACTIVITY_EXPIRED",
            "UNKNOWN_SERVER_REASON",
        )
        assertEquals(expected, SignFailureReason.entries.map { it.wire })
        for (reason in SignFailureReason.entries) {
            assertEquals(reason, SignFailureReason.fromWire(reason.wire), reason.wire)
        }
    }

    @Test
    @DisplayName("未知原因不崩：空串、null 与没见过的值都落到「教务没说明原因」")
    fun unknownReasonFallsBackToServerUnknown() {
        for (unknown in listOf(null, "", "SOMETHING_NEW", "out_of_scope", "0")) {
            assertEquals(
                SignFailureReason.UNKNOWN_SERVER_REASON,
                SignFailureReason.fromWire(unknown),
                "未知原因必须落到 UNKNOWN_SERVER_REASON：" + unknown,
            )
        }
    }

    @Test
    @DisplayName("未知状态与来源不崩，按「不静默丢掉一条真实失败」落到 OPEN / AUTO")
    fun unknownStatusAndSourceStayVisible() {
        // 为什么不是 EXPIRED / MANUAL_TEST：那会把一条真失败静默藏起来，
        // 与「界面说没有、系统其实不知道」是同一类错误。宁可先显示，由投影决定怎么呈现。
        assertEquals(SignFailureStatus.OPEN, SignFailureStatus.fromWire("PAUSED"))
        assertEquals(SignFailureStatus.OPEN, SignFailureStatus.fromWire(null))
        assertEquals(SignFailureSource.AUTO, SignFailureSource.fromWire("SOMETHING_NEW"))
        assertEquals(SignFailureSource.AUTO, SignFailureSource.fromWire(null))
        assertEquals(SignFailureSource.MANUAL_TEST, SignFailureSource.fromWire("MANUAL_TEST"))
    }

    // ------------------------------------------------------------ 有效期

    @Test
    @DisplayName("只有 OPEN 且 expiresAt 晚于当前时刻才算仍可处理")
    fun openMeansUnresolvedAndNotExpired() {
        assertTrue(failure().isOpenAt(noon), "未过期且 OPEN 必须可处理")
        assertFalse(failure(expiresAt = noon).isOpenAt(noon), "恰好到点即过期（开区间比较）")
        assertFalse(failure(expiresAt = noon - 1).isOpenAt(noon))
        assertFalse(failure(status = SignFailureStatus.RESOLVED).isOpenAt(noon))
        assertFalse(failure(status = SignFailureStatus.EXPIRED).isOpenAt(noon))
    }

    // ------------------------------------------------------------ 幂等合并

    @Test
    @DisplayName("同一活动重复记录只更新描述字段，已弹过窗保持、终态不回到 OPEN")
    fun mergeSameActivityKeepsPromptedAndTerminalStatus() {
        val existing = failure(
            courseName = "旧课程名",
            detail = "status=500",
            status = SignFailureStatus.RESOLVED,
            prompted = true,
        )
        val incoming = failure(
            courseName = "新课程名",
            detail = "status=502",
            status = SignFailureStatus.OPEN,
            prompted = false,
        )

        val merged = SignFailures.merge(existing, incoming)

        assertEquals("新课程名", merged.courseName, "描述字段取最新一次")
        assertEquals("status=502", merged.detail)
        assertTrue(merged.prompted, "已经弹过窗的失败不能在重试时重新弹")
        assertEquals(SignFailureStatus.RESOLVED, merged.status, "终态不能被一次迟到的重试改回 OPEN")
    }

    @Test
    @DisplayName("手动测试不得覆盖已有 AUTO 记录，真实失败仍可见")
    fun manualTestDoesNotOverrideAutoFailure() {
        val auto = failure(source = SignFailureSource.AUTO, status = SignFailureStatus.OPEN)
        val manual = failure(source = SignFailureSource.MANUAL_TEST)
        val store = linkedMapOf<String, SignFailure>()

        // 真实失败先落盘，随后同活动的手动测试写入：来源必须仍是 AUTO。
        store[auto.activityId] = SignFailures.merge(store[auto.activityId], auto)
        store[manual.activityId] = SignFailures.merge(store[manual.activityId], manual)

        assertEquals(SignFailureSource.AUTO, store.getValue(auto.activityId).source)
        assertEquals(
            listOf(auto.activityId),
            SignFailures.visible(store.values, day, noon, cst).map { it.activityId },
            "AUTO OPEN + MANUAL 之后，真实失败仍须可见",
        )
    }

    @Test
    @DisplayName("首次记录原样保留；OPEN 记录可被显式标成 RESOLVED")
    fun mergeFirstRecordAndExplicitResolution() {
        val incoming = failure(prompted = true)
        assertEquals(incoming, SignFailures.merge(null, incoming))

        val resolved = SignFailures.merge(
            failure(),
            failure(status = SignFailureStatus.RESOLVED),
        )
        assertEquals(SignFailureStatus.RESOLVED, resolved.status)
    }

    @Test
    @DisplayName("不同活动是不同记录，不会被合并掉")
    fun differentActivitiesStaySeparate() {
        val first = failure(activityId = "act-1")
        val second = failure(activityId = "act-2", courseName = "大学物理")

        assertEquals(first, SignFailures.merge(null, first))
        assertEquals(second, SignFailures.merge(null, second))
        assertEquals(
            listOf("act-1", "act-2"),
            SignFailures.visible(listOf(first, second), day, noon, cst).map { it.activityId },
        )
    }

    // ------------------------------------------------------------ 按日期读取

    @Test
    @DisplayName("按本地自然日读取：当天记录全部返回，按发生时间升序")
    fun loadsWholeLocalDay() {
        val early = failure(activityId = "early", occurredAt = at(day, 8, 0), expiresAt = at(day, 9, 0))
        val late = failure(activityId = "late", occurredAt = at(day, 16, 0), expiresAt = at(day, 17, 0))
        val resolvedToday = failure(
            activityId = "resolved-today",
            occurredAt = at(day, 10, 0),
            status = SignFailureStatus.RESOLVED,
        )

        val visible = SignFailures.visible(listOf(late, resolvedToday, early), day, noon, cst)

        assertEquals(listOf("early", "resolved-today", "late"), visible.map { it.activityId })
    }

    @Test
    @DisplayName("跨天保留的只有「OPEN 且未过期」的记录；昨天已解决或已过期的不回来")
    fun keepsOnlyOpenUnexpiredCrossDayRecords() {
        val stillOpen = failure(
            activityId = "cross-open",
            occurredAt = at(yesterday, 23, 50),
            expiresAt = noon + 60_000,
        )
        val alreadyExpired = failure(
            activityId = "cross-expired",
            occurredAt = at(yesterday, 23, 50),
            expiresAt = noon - 1,
        )
        val alreadyResolved = failure(
            activityId = "cross-resolved",
            occurredAt = at(yesterday, 23, 50),
            expiresAt = noon + 60_000,
            status = SignFailureStatus.RESOLVED,
        )

        val visible = SignFailures.visible(
            listOf(stillOpen, alreadyExpired, alreadyResolved),
            day,
            noon,
            cst,
        )

        assertEquals(listOf("cross-open"), visible.map { it.activityId })
    }

    @Test
    @DisplayName("手动测试来源永远不出现在用户可见查询里（输入非空，证明过滤真的发生）")
    fun manualTestNeverVisible() {
        val manual = failure(activityId = "manual", source = SignFailureSource.MANUAL_TEST)
        val auto = failure(activityId = "auto", occurredAt = at(day, 9, 0))

        val visible = SignFailures.visible(listOf(manual, auto), day, noon, cst)

        assertEquals(2, listOf(manual, auto).size, "坏样本必须是两条，否则空结果是恒真的")
        assertEquals(listOf("auto"), visible.map { it.activityId })
        assertFalse(visible.any { it.source == SignFailureSource.MANUAL_TEST })
    }

    // ------------------------------------------------------------ 红证明

    @Test
    @DisplayName("红证明：去掉来源 / 跨天 / 过期任一过滤，坏实现都会与本规则得出不同结果")
    fun visibilityRulesAreNotVacuous() {
        val manual = failure(activityId = "manual", source = SignFailureSource.MANUAL_TEST)
        val crossOpen = failure(
            activityId = "cross-open",
            occurredAt = at(yesterday, 23, 50),
            expiresAt = noon + 60_000,
        )
        val crossExpired = failure(
            activityId = "cross-expired",
            occurredAt = at(yesterday, 23, 50),
            expiresAt = noon - 1,
        )
        val all = listOf(manual, crossOpen, crossExpired)

        // 不过滤来源的坏实现会把手动测试带进来。
        val withoutSourceFilter = all.filter { it.status == SignFailureStatus.OPEN }
        assertTrue(withoutSourceFilter.any { it.source == SignFailureSource.MANUAL_TEST })
        assertFalse(SignFailures.visible(all, day, noon, cst).any { it.source == SignFailureSource.MANUAL_TEST })

        // 只保留「当天发生」的坏实现会丢掉跨天仍有效的记录。
        fun occurredDate(failure: SignFailure): LocalDate =
            java.time.Instant.ofEpochMilli(failure.occurredAtEpochMillis).atZone(cst).toLocalDate()

        val sameDayOnly = all.filter { occurredDate(it) == day }
        assertTrue(
            sameDayOnly.none { it.activityId == "cross-open" },
            "坏样本必须真的丢掉跨天记录，否则这条红证明没有意义",
        )
        assertTrue(SignFailures.visible(all, day, noon, cst).any { it.activityId == "cross-open" })

        // 不过滤过期的坏实现会把昨天已经结束的记录留下。
        val withoutExpiryCheck = all.filter { it.activityId != "manual" }
        assertTrue(withoutExpiryCheck.any { it.activityId == "cross-expired" })
        assertFalse(SignFailures.visible(all, day, noon, cst).any { it.activityId == "cross-expired" })
    }
}
