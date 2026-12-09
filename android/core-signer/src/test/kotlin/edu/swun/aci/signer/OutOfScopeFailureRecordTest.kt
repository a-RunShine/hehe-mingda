package edu.swun.aci.signer

import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 「位置不在范围」失败事实的记录契约（#222）。
 *
 * 只钉外部行为：提交被拒且同一活动 `checkAllowSign` 明确 `NOT_IN_SCOPE` 时写一条
 * `OUT_OF_SCOPE`；其它拒绝原因不写；重复重试按 activityId 幂等；记录动作不改变
 * 签到控制流（仍返回 Skipped，仍没有已签记录）。
 */
class OutOfScopeFailureRecordTest {

    private val clock = FakeClock().apply {
        // 08:40 在 08:30-10:05 的可签时段内，兜底有效期用的是这一段。
        setLocal(LocalDateTime.of(2026, 11, 26, 8, 40, 0))
    }
    private val config = SignerConfig.builtIn().withRoomsConfirmed()
    private val notifier = RecordingNotifier()

    private fun course(): CourseScheduleItem = CourseScheduleItem(
        kcm = "高等数学",
        kbid = "KB-1",
        jxbid = "JXB-1",
        kssj = "08:30",
        jssj = "10:05",
        jasmc = "BX-109",
        skxq = 4,
        ksjc = "0102",
        jsjc = "0304",
        zcmc = "1-16周",
    )

    private fun transport(
        allowStatus: String,
        signBody: String = """{"code":500}""",
        signinDetail: String = """{"code":200,"data":{"signinType":"GENERAL","leftSeconds":600}}""",
    ): FakePageTransport = FakePageTransport().apply {
        respondOk(
            SignerEndpoints.CHECK_ALLOW_SIGN,
            """{"code":200,"data":{"status":"$allowStatus"}}""",
        )
        respondOk(SignerEndpoints.QUERY_SIGNIN_DETAIL, """{"code":200,"data":{"signStatus":0}}""")
        respondOk(SignerEndpoints.SIGNIN_DETAIL, signinDetail)
        respondOk(SignerEndpoints.SIGN, signBody)
    }

    private suspend fun execute(
        transport: FakePageTransport,
        store: InMemoryStateStore,
        activityId: String = "activity_1",
    ): ActivitySignExecutor.Result {
        val recovery = SessionRecoveryCoordinator(transport, store, notifier, clock) { config }
        val executor = ActivitySignExecutor(transport, store, notifier, clock) { config }
        return executor.execute(course(), activityId, 13, recovery)
    }

    @Test
    @DisplayName("提交被拒 + NOT_IN_SCOPE：写一条 OUT_OF_SCOPE，字段与控制流都对")
    fun recordsOutOfScopeFailure() = runBlocking {
        val transport = transport(allowStatus = "NOT_IN_SCOPE")
        val store = InMemoryStateStore(config)

        val result = execute(transport, store)

        assertTrue(result is ActivitySignExecutor.Result.Skipped, "记录失败不改变控制流：" + result)
        assertTrue(store.signed.isEmpty(), "提交被拒不得写已签记录")
        val failure = store.failures.values.single()
        assertEquals("activity_1", failure.activityId)
        assertEquals("高等数学", failure.courseName)
        assertEquals("BX-109", failure.roomName)
        assertEquals("08:30-10:05", failure.courseTime)
        assertEquals(SignFailureReason.OUT_OF_SCOPE, failure.reason)
        assertEquals(SignFailureStatus.OPEN, failure.status)
        assertEquals(SignFailureSource.AUTO, failure.source)
        assertEquals(false, failure.prompted)
        assertEquals(clock.nowEpochMillis(), failure.occurredAtEpochMillis)
        assertEquals(clock.nowEpochMillis() + 600_000L, failure.expiresAtEpochMillis)
        assertTrue(failure.detail.contains("status=200"), failure.detail)
        assertTrue(failure.detail.contains("code=500"), failure.detail)
    }

    @Test
    @DisplayName("提交被拒但 checkAllowSign 不是 NOT_IN_SCOPE：落到「教务没说明原因」，不冒充位置失败")
    fun otherRejectReasonsBecomeServerUnknown() = runBlocking {
        for (status in listOf("IS_ALLOW", "NOT_IN_TIME", "SIGN_LIMIT_OVER", "SOMETHING_NEW")) {
            val store = InMemoryStateStore(config)
            val result = execute(transport(allowStatus = status), store)
            assertTrue(result is ActivitySignExecutor.Result.Skipped, status)
            assertEquals(
                SignFailureReason.UNKNOWN_SERVER_REASON,
                store.failures.values.single().reason,
                "只有 NOT_IN_SCOPE 才算位置失败：" + status,
            )
        }
    }

    @Test
    @DisplayName("提交成功时不写失败事实")
    fun successDoesNotRecordFailure() = runBlocking {
        val store = InMemoryStateStore(config)
        val result = execute(
            transport(allowStatus = "NOT_IN_SCOPE", signBody = """{"code":200}"""),
            store,
        )
        assertTrue(result is ActivitySignExecutor.Result.Signed, result.toString())
        assertTrue(store.failures.isEmpty(), "签上了就不该有失败卡")
    }

    @Test
    @DisplayName("同一活动重复重试只保留一条，已提示标记不被覆盖")
    fun retryIsIdempotentAndKeepsPrompted() = runBlocking {
        val transport = transport(allowStatus = "NOT_IN_SCOPE")
        val store = InMemoryStateStore(config)

        execute(transport, store)
        store.markSignFailurePrompted("activity_1")
        execute(transport, store)

        assertEquals(1, store.failures.size, "同一 activityId 必须幂等")
        assertTrue(store.failures.getValue("activity_1").prompted, "重试不得把 prompted 改回 false")
        assertEquals(2, store.recordFailureCalls, "每次重试都更新同一条，而不是新增")
    }

    @Test
    @DisplayName("拿不到 leftSeconds：用可签时段结束兜底，并在 detail 注明是估算")
    fun fallsBackToWindowEndAndSaysSo() = runBlocking {
        val transport = transport(
            allowStatus = "NOT_IN_SCOPE",
            signinDetail = """{"code":200,"data":{"signinType":"GENERAL"}}""",
        )
        val store = InMemoryStateStore(config)

        execute(transport, store)

        val failure = store.failures.values.single()
        // 08:40 + (10:05 + 5 分钟课后缓冲 - 08:40) = 90 分钟。
        assertEquals(clock.nowEpochMillis() + 90 * 60_000L, failure.expiresAtEpochMillis)
        assertTrue(failure.detail.contains("按可签时段估算"), failure.detail)
    }

    @Test
    @DisplayName("失败事实写不进去时仍按原逻辑跳过，不抛异常也不影响后续轮次")
    fun recordingFailureDoesNotChangeControlFlow() = runBlocking {
        val transport = transport(allowStatus = "NOT_IN_SCOPE")
        val store = InMemoryStateStore(config).apply { failOnRecordFailure = true }

        val result = execute(transport, store)

        assertTrue(result is ActivitySignExecutor.Result.Skipped, result.toString())
        assertTrue(store.signed.isEmpty())
        assertTrue(store.failures.isEmpty())
        assertEquals(1, transport.callsTo(SignerEndpoints.SIGN).size, "提交仍要发出")
    }
}
