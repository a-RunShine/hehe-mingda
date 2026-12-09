package edu.swun.aci.signer

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * `checkAllowSign` 只读探针的返回值契约（#221）。
 *
 * 探针仍然只读、不门禁、顺序在 `querySigninDetail` 之前；本测试只钉住新增的返回值：
 * 后续提交失败路径要能区分「位置不在范围」与「教务没说明原因」。
 */
class CheckAllowSignProbeTest {

    private fun response(status: Int, body: String?): RawProbeResponse = RawProbeResponse(
        status = status,
        body = body?.let { kotlinx.serialization.json.Json.parseToJsonElement(it) as kotlinx.serialization.json.JsonObject },
    )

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

    // ------------------------------------------------------------ 解析

    @Test
    @DisplayName("拿到 data.status 原文；位置不在范围时 isOutOfScope 为真")
    fun extractsNotInScope() {
        val probe = CheckAllowSignProbe.from(
            response(200, """{"code":200,"data":{"status":"NOT_IN_SCOPE"}}"""),
        )
        assertEquals(200, probe.httpStatus)
        assertEquals("NOT_IN_SCOPE", probe.serverStatus)
        assertTrue(probe.isOutOfScope)
    }

    @Test
    @DisplayName("其它已知状态不算位置不在范围（SIGN_LIMIT_OVER 等归「教务没说明原因」）")
    fun otherStatusesAreNotOutOfScope() {
        for (status in listOf("IS_ALLOW", "IS_SIGNING", "NOT_IN_TIME", "SIGN_LIMIT_OVER")) {
            val probe = CheckAllowSignProbe.from(
                response(200, """{"code":200,"data":{"status":"$status"}}"""),
            )
            assertEquals(status, probe.serverStatus)
            assertFalse(probe.isOutOfScope, status)
        }
    }

    @Test
    @DisplayName("未知状态、缺字段与传输失败都不崩，且不会被误判成位置不在范围")
    fun unknownInputsAreSafe() {
        val unknown = CheckAllowSignProbe.from(
            response(200, """{"code":200,"data":{"status":"SOMETHING_NEW"}}"""),
        )
        assertEquals("SOMETHING_NEW", unknown.serverStatus)
        assertFalse(unknown.isOutOfScope, "未知状态必须落到「教务没说明原因」一侧")

        val missingStatus = CheckAllowSignProbe.from(response(200, """{"code":200,"data":{}}"""))
        assertNull(missingStatus.serverStatus)
        assertFalse(missingStatus.isOutOfScope)

        val missingData = CheckAllowSignProbe.from(response(200, """{"code":200}"""))
        assertNull(missingData.serverStatus)
        assertFalse(missingData.isOutOfScope)

        val transportFailure = CheckAllowSignProbe.from(
            RawProbeResponse(PageTransport.TRANSPORT_FAILURE_STATUS, null, raw = "EXC: offline"),
        )
        assertEquals(PageTransport.TRANSPORT_FAILURE_STATUS, transportFailure.httpStatus)
        assertNull(transportFailure.serverStatus)
        assertFalse(transportFailure.isOutOfScope)
    }

    @Test
    @DisplayName("HTTP 非 200 时即使 body 写着 NOT_IN_SCOPE 也不算——两个信号必须同时成立")
    fun nonOkHttpIsNeverOutOfScope() {
        val probe = CheckAllowSignProbe.from(
            response(500, """{"code":500,"data":{"status":"NOT_IN_SCOPE"}}"""),
        )
        assertEquals(500, probe.httpStatus)
        assertEquals("NOT_IN_SCOPE", probe.serverStatus)
        assertFalse(probe.isOutOfScope)
    }

    // ------------------------------------------------------------ 服务端可签状态归一（#296）

    @Test
    @DisplayName("服务端状态归一：IS_ALLOW / IS_SIGNING 都算可签，其余各归各的，未知为 null")
    fun normalizesServerSignStatus() {
        assertEquals(ServerSignStatus.ALLOW, ServerSignStatus.fromWire("IS_ALLOW"))
        assertEquals(ServerSignStatus.ALLOW, ServerSignStatus.fromWire("IS_SIGNING"))
        assertEquals(ServerSignStatus.NOT_IN_TIME, ServerSignStatus.fromWire("NOT_IN_TIME"))
        assertEquals(ServerSignStatus.NOT_IN_SCOPE, ServerSignStatus.fromWire("NOT_IN_SCOPE"))
        assertEquals(ServerSignStatus.LIMIT_OVER, ServerSignStatus.fromWire("SIGN_LIMIT_OVER"))
        assertNull(ServerSignStatus.fromWire("SOMETHING_NEW"), "未知状态必须落回本地推算，不能猜")
        assertNull(ServerSignStatus.fromWire(null))
    }

    @Test
    @DisplayName("探针把 data.status 归一成 ServerSignStatus；拿不到则为 null")
    fun probeExposesNormalizedStatus() {
        assertEquals(
            ServerSignStatus.NOT_IN_TIME,
            CheckAllowSignProbe.from(response(200, """{"code":200,"data":{"status":"NOT_IN_TIME"}}""")).signStatus,
        )
        assertNull(CheckAllowSignProbe.from(response(200, """{"code":200}""")).signStatus)
    }

    @Test
    @DisplayName("HTTP 非 200 即使 body 带 status 也不产出服务端状态，hero 回退本地推算")
    fun nonOkHttpNeverProducesServerSignStatus() {
        val probe = CheckAllowSignProbe.from(
            response(500, """{"code":500,"data":{"status":"NOT_IN_SCOPE"}}"""),
        )
        assertEquals("NOT_IN_SCOPE", probe.serverStatus, "原始字符串仍保留，供失败分类使用")
        assertNull(probe.signStatus, "失败请求不能产出展示状态")

        val serverError = CheckAllowSignProbe.from(
            response(412, """{"code":412,"data":{"status":"NOT_IN_TIME"}}"""),
        )
        assertNull(serverError.signStatus)

        // 红证明的另一半：同一份 body 换成 200 就必须产出状态，否则这条测试只是永远为 null。
        assertEquals(
            ServerSignStatus.NOT_IN_SCOPE,
            CheckAllowSignProbe.from(response(200, """{"code":200,"data":{"status":"NOT_IN_SCOPE"}}""")).signStatus,
        )
    }

    // ------------------------------------------------------------ 执行器里的探针

    @Test
    @DisplayName("执行器把探针状态与活动剩余秒写进本轮事实；剩余秒来自已取的 signin/detail，不新增请求")
    fun executorRecordsServerFactsWithoutExtraRequest() = runBlocking {
        val transport = FakePageTransport()
        transport.respondOk(
            SignerEndpoints.CHECK_ALLOW_SIGN,
            """{"code":200,"data":{"status":"NOT_IN_TIME"}}""",
        )
        transport.respondOk(SignerEndpoints.QUERY_SIGNIN_DETAIL, """{"code":200,"data":{"signStatus":0}}""")
        transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL","leftSeconds":540}}""",
        )
        transport.respondOk(SignerEndpoints.SIGN, """{"code":200}""")
        val store = InMemoryStateStore()
        val config = SignerConfig.builtIn().withRoomsConfirmed()
        val clock = FakeClock()
        val notifier = RecordingNotifier()
        val facts = ServerSignFacts()
        val executor = ActivitySignExecutor(transport, store, notifier, clock, facts = facts) { config }
        val recovery = SessionRecoveryCoordinator(transport, store, notifier, clock) { config }

        val result = executor.execute(course(), "activity_facts", 13, recovery)

        assertTrue(result is ActivitySignExecutor.Result.Signed, "状态只作事实，不门禁提交：" + result)
        assertEquals(ServerSignStatus.NOT_IN_TIME, facts.serverSignStatus)
        assertEquals(clock.nowEpochMillis() + 540_000L, facts.activityEndsAtEpochMillis)
        assertEquals(1, transport.callsTo(SignerEndpoints.SIGNIN_DETAIL).size, "不得为剩余时间另发请求")
    }

    @Test
    @DisplayName("执行器探针返回状态，且仍然只读：只发一次 GET、不提交、不写已签")
    fun executorProbeReturnsStatusAndStaysReadOnly() = runBlocking {
        val transport = FakePageTransport()
        transport.respondOk(
            SignerEndpoints.CHECK_ALLOW_SIGN,
            """{"code":200,"data":{"status":"NOT_IN_SCOPE"}}""",
        )
        val store = InMemoryStateStore()
        val config = SignerConfig.builtIn().withRoomsConfirmed()
        val clock = FakeClock()
        val notifier = RecordingNotifier()
        val executor = ActivitySignExecutor(transport, store, notifier, clock) { config }

        val probe = executor.probeCheckAllowSign(course(), "activity_probe", 13)

        assertEquals("NOT_IN_SCOPE", probe.serverStatus)
        assertTrue(probe.isOutOfScope)
        val call = transport.calls.single()
        assertEquals("GET", call.method)
        assertTrue(call.path.startsWith(SignerEndpoints.CHECK_ALLOW_SIGN), call.path)
        assertTrue(store.signed.isEmpty(), "探针不得产生已签记录")
        assertEquals(1, store.eventsOf("check_allow_sign").size, "探针仍按原行为写一条日事件")
    }
}
