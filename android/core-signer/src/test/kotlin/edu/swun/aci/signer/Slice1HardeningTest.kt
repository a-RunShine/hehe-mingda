package edu.swun.aci.signer

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/** Slice 1 边界行为与防护回归测试（重试边界、告警去重、设备标识稳定、教室竞争与恢复预算）。 */
class Slice1HardeningTest {

    // ------------------------------------------------------------ 提交重试

    @Test
    @DisplayName("传输层失败按 maxSignRetries 重试，最终成功")
    fun transportFailureIsRetried() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(maxSignRetries = 2),
        )
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_retry", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL"}}""",
        )
        harness.transport.respond(
            SignerEndpoints.SIGN,
            RawProbeResponse(-1, null, raw = "EXC: net::ERR_CONNECTION_RESET"),
            RawProbeResponse(-1, null, raw = "EXC: net::ERR_CONNECTION_RESET"),
            harness.transport.ok("""{"code":200}"""),
        )

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Signed, "传输层失败重试后必须签上：" + step)
        assertEquals(3, harness.transport.callsTo(SignerEndpoints.SIGN).size, "maxRetries=2 共 3 次尝试")
    }

    @Test
    @DisplayName("传输层失败次数用尽：不签、记 sign_failed，且不无限重试")
    fun transportFailureExhaustsRetries() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(maxSignRetries = 1),
        )
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_down", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL"}}""",
        )
        harness.transport.respondTransportError(SignerEndpoints.SIGN)

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertEquals(2, harness.transport.callsTo(SignerEndpoints.SIGN).size, "maxRetries=1 共 2 次尝试")
        assertFalse(harness.store.signed.containsKey("activity_down"))
        assertTrue(harness.store.eventsOf("sign_failed").isNotEmpty())
    }

    @Test
    @DisplayName("HTTP 200 + 业务 code != 200：绝不重试（重复提交会静默累积进考勤）")
    fun businessErrorIsNeverRetried() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(maxSignRetries = 3),
        )
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_biz", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL"}}""",
        )
        harness.transport.respondOk(SignerEndpoints.SIGN, """{"code":500,"msg":"不在范围内"}""")

        harness.orchestrator.beginWindow(13, emptyList()).step()
        assertEquals(1, harness.transport.callsTo(SignerEndpoints.SIGN).size, "业务结论不允许重试")
    }


    // ------------------------------------------------------------ 提交重试：非业务响应

    @Test
    @DisplayName("HTTP 500：按 maxSignRetries 重试，最终成功（旧实现零重试）")
    fun http500IsRetriedToSuccess() = runBlocking {
        val harness = retryHarness(activityId = "activity_500", maxSignRetries = 2)
        harness.transport.respond(
            SignerEndpoints.SIGN,
            RawProbeResponse(500, null, raw = "boom"),
            RawProbeResponse(500, null, raw = "boom"),
            harness.transport.ok("""{"code":200}"""),
        )

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Signed, "HTTP 500 重试后必须签上：" + step)
        assertEquals(3, harness.transport.callsTo(SignerEndpoints.SIGN).size, "maxRetries=2 共 3 次尝试")
    }

    @Test
    @DisplayName("HTTP 200 + 非 JSON：按 maxSignRetries 重试，最终成功（旧实现零重试）")
    fun http200NonJsonIsRetriedToSuccess() = runBlocking {
        val harness = retryHarness(activityId = "activity_nonjson", maxSignRetries = 1)
        harness.transport.respond(
            SignerEndpoints.SIGN,
            RawProbeResponse(200, null, raw = "<html>not json</html>"),
            harness.transport.ok("""{"code":200}"""),
        )

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Signed, "非 JSON 重试后必须签上：" + step)
        assertEquals(2, harness.transport.callsTo(SignerEndpoints.SIGN).size, "maxRetries=1 共 2 次尝试")
    }

    @Test
    @DisplayName("HTTP 500 次数用尽：放弃、记 sign_failed，且不无限重试")
    fun http500ExhaustsRetries() = runBlocking {
        val harness = retryHarness(activityId = "activity_500down", maxSignRetries = 1)
        harness.transport.respond(SignerEndpoints.SIGN, RawProbeResponse(500, null, raw = "boom"))

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertEquals(2, harness.transport.callsTo(SignerEndpoints.SIGN).size, "maxRetries=1 共 2 次尝试")
        assertFalse(harness.store.signed.containsKey("activity_500down"))
        assertTrue(harness.store.eventsOf("sign_failed").isNotEmpty())
    }

    @Test
    @DisplayName("HTTP 200 + JSON code != 200：一次都不重试（业务结论，重试会重复提交）")
    fun businessConclusionNeverRetried() = runBlocking {
        val harness = retryHarness(activityId = "activity_biz2", maxSignRetries = 5)
        harness.transport.respondOk(SignerEndpoints.SIGN, """{"code":412,"msg":"不在签到范围内"}""")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertEquals(1, harness.transport.callsTo(SignerEndpoints.SIGN).size, "业务结论允许零重试")
    }

    /** 装配一条「发现 -> 未签 -> detail 就绪」的链路，提交响应由用例自己预置。 */
    private fun retryHarness(activityId: String, maxSignRetries: Int): AttendanceOrchestrationTest.Harness {
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(maxSignRetries = maxSignRetries),
        )
        runBlocking { harness.orchestrator.morningSync() }
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = activityId, isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL"}}""",
        )
        return harness
    }

    @Test
    @DisplayName("恢复链跑完后仍是坏响应：signin/detail 不得被包成 Ok（Std Round2）")
    fun recoveryThenStillBadIsNeverOk() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_bad_detail", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        // signin/detail 永远 500：恢复链（瑞数预热）能「成功」，但重问还是 500。
        harness.transport.respond(SignerEndpoints.SIGNIN_DETAIL, RawProbeResponse(500, null, raw = "boom"))

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        val reason = (step as DutyStep.Skipped).reason
        assertTrue(
            reason.contains("500") || reason.contains("API") || reason.contains("健康响应"),
            "必须暴露真实原因，而不是报成「签到方式不支持」：" + reason,
        )
        assertTrue(
            harness.notifier.alerts(AlertKind.UNSUPPORTED_SIGN_TYPE).isEmpty(),
            "服务端坏了不能报成「签到方式不支持」",
        )
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "拿不到 detail 时不得提交")
    }

    // ------------------------------------------------------------ 坐标可信度告警

    @Test
    @DisplayName("!verified 教室：提交成功但必须留下「未实测」事件 + 告警")
    fun unverifiedRoomWarns() = runBlocking {
        // #160 起 M-222 归属内置明德楼（忽略 SampleRooms 单间配置）；这里改用非内置的 TY-101
        // 搭配 verified=false 测试手选坐标的「未实测」告警路径本身。
        val unverifiedNonBuiltin = SignerConfig.builtIn().withRoomsConfirmed(
            SampleRooms.rooms + RoomRule.Configured(
                jasmc = "TY-101", latitude = 30.5664, longitude = 103.9638, accuracy = 30, verified = false,
            ),
        )
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            config = unverifiedNonBuiltin,
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"未实测课","kbid":"KB-U","jxbid":"JXB-U","kssj":"08:30","jssj":"10:05",
                 "jasmc":"TY-101","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_unverified", signinType = "GENERAL")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Signed, "未实测不等于不能签：" + step)
        assertTrue(harness.store.eventsOf("room_unverified").isNotEmpty(), "必须留下未实测事件")
        val alert = harness.notifier.alerts(AlertKind.COORD_WARNING).single()
        assertTrue(alert.body.contains("TY-101"), alert.body)
        assertTrue(alert.body.contains("未经实测"), alert.body)
        assertTrue(alert.body.contains("本次用"), alert.body)
    }

    @Test
    @DisplayName("兜底坐标：必须显式告警，而不是悄悄用兜底点签")
    fun fallbackCoordsWarn() = runBlocking {
        // #160 起 ASLM0222 已可绑定（会进待配并阻断盲签）；这里用空白地点（不进待配）
        // 触发真实的兜底分支，继续验证兜底日志、坐标提交与告警。
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"空地点课","kbid":"KB-F","jxbid":"JXB-F","kssj":"08:30","jssj":"10:05",
                 "jasmc":"","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(allowFallback = true),
        )
        harness.orchestrator.morningSync()
        // 清掉早间同步那条「新待配教室」告警，只看签到时的兜底告警。
        harness.notifier.notifications.clear()
        harness.respondSigning(activityId = "activity_fallback", signinType = "GENERAL")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Signed, "允许兜底时必须签：" + step)
        assertTrue(harness.store.eventsOf("fallback_used").isNotEmpty())
        val alert = harness.notifier.alerts(AlertKind.COORD_WARNING).single()
        assertTrue(alert.body.contains("本次使用兜底坐标"), alert.body)
        assertTrue(alert.body.contains("提交"), alert.body)
        val submitted = harness.transport.callsTo(SignerEndpoints.SIGN).single()
        assertEquals("fallback", harness.store.signed["activity_fallback"]!!.roomName)
        assertNotNull(submitted.bodyField("latitude"))
    }


    @Test
    @DisplayName("连续 3 轮 verified=false：坐标 HIGH 告警只发一次（告警风暴守门，Std B2）")
    fun unverifiedRoomAlertOncePerWindow() = runBlocking {
        // #160 起 M-222 归属内置明德楼；改用非内置 TY-101 测试 verified=false 的窗口去重告警。
        val unverifiedNonBuiltin = SignerConfig.builtIn().withRoomsConfirmed(
            SampleRooms.rooms + RoomRule.Configured(
                jasmc = "TY-101", latitude = 30.5664, longitude = 103.9638, accuracy = 30, verified = false,
            ),
        )
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            config = unverifiedNonBuiltin,
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"未实测课","kbid":"KB-U2","jxbid":"JXB-U2","kssj":"08:30","jssj":"10:05",
                 "jasmc":"TY-101","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_storm", signinType = "GENERAL")
        // 提交持续业务失败 -> 活动不会被记为已签 -> 每一轮都会重新走到坐标告警分支。
        harness.transport.respondOk(SignerEndpoints.SIGN, """{"code":500,"msg":"不在范围内"}""")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        duty.step()
        duty.step()
        duty.step()

        assertEquals(
            1,
            harness.notifier.alerts(AlertKind.COORD_WARNING).size,
            "同一教室同一类别在窗口内只该告警一次",
        )
        assertEquals(3, harness.store.eventsOf("room_unverified").size, "事件每轮照记（诊断要密度）")
    }

    @Test
    @DisplayName("连续 3 轮兜底坐标：HIGH 告警只发一次（Std B2）")
    fun fallbackCoordsAlertOncePerWindow() = runBlocking {
        // #160 起 ASLM0222 已可绑定；改用空白地点走兜底分支验证窗口内告警去重。
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"空地点课","kbid":"KB-F2","jxbid":"JXB-F2","kssj":"08:30","jssj":"10:05",
                 "jasmc":"","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(allowFallback = true),
        )
        harness.orchestrator.morningSync()
        harness.notifier.notifications.clear()
        harness.respondSigning(activityId = "activity_fb", signinType = "GENERAL")
        harness.transport.respondOk(SignerEndpoints.SIGN, """{"code":500,"msg":"不在范围内"}""")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        duty.step()
        duty.step()
        duty.step()

        assertEquals(1, harness.notifier.alerts(AlertKind.COORD_WARNING).size, "兜底告警只发一次")
        assertEquals(3, harness.store.eventsOf("fallback_used").size)
    }

    // ------------------------------------------------------------ 常驻条时间戳

    @Test
    @DisplayName("每一轮 step 都刷新常驻条时间戳：两次相隔 8 秒必须看到两个不同的 hh:mm:ss")
    fun foregroundRefreshEveryStep() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respondOk(SignerEndpoints.CURRENT_LESSON, """{"code":200,"data":{"activityList":[]}}""")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val afterBegin = harness.notifier.foregroundUpdates
        val firstAt = harness.notifier.lastForegroundAt

        harness.clock.advanceMillis(8_000L)
        duty.step()
        val secondAt = harness.notifier.lastForegroundAt

        harness.clock.advanceMillis(8_000L)
        duty.step()
        val thirdAt = harness.notifier.lastForegroundAt

        assertTrue(harness.notifier.foregroundUpdates >= afterBegin + 2, "两次 step 必须各刷新一次")
        assertNotNull(firstAt)
        assertTrue(firstAt != secondAt, "8 秒后时间戳必须变化：" + firstAt + " -> " + secondAt)
        assertTrue(secondAt != thirdAt, "再过 8 秒必须继续变化：" + secondAt + " -> " + thirdAt)
        // 秒级差必须真的是 8 秒（ClockText.hhmmss 口径）。
        assertEquals(8, secondsBetween(firstAt!!, secondAt!!), "时间戳必须差 8 秒")
        assertEquals(8, secondsBetween(secondAt!!, thirdAt!!), "时间戳必须差 8 秒")
    }

    private fun secondsBetween(from: String, to: String): Int {
        fun parse(value: String): Int {
            val parts = value.split(":")
            return parts[0].toInt() * 3600 + parts[1].toInt() * 60 + parts[2].toInt()
        }
        return parse(to) - parse(from)
    }

    // ------------------------------------------------------------ 教室版本含坐标

    @Test
    @DisplayName("roomVersion 必须随坐标 / verified 变化（否则补完后告警门不放行）")
    fun roomVersionTracksCoordinates() {
        val base = SignerConfig.builtIn().withRoomsConfirmed()
        val before = base.roomVersion()

        val moved = base.copy(
            rooms = base.rooms.map {
                if (it is RoomRule.Configured && it.jasmc == "M-222") {
                    it.copy(latitude = it.latitude + 0.0001)
                } else {
                    it
                }
            },
        )
        assertTrue(before != moved.roomVersion(), "只改坐标时版本也必须变")

        val verified = base.copy(
            rooms = base.rooms.map {
                if (it is RoomRule.Configured && it.jasmc == "M-222") it.copy(verified = true) else it
            },
        )
        assertTrue(before != verified.roomVersion(), "verified 变化也必须让版本变")

        val fallbackMoved = base.copy(fallback = base.fallback.copy(latitude = base.fallback.latitude + 0.01))
        assertTrue(before != fallbackMoved.roomVersion(), "兜底坐标变化也必须让版本变")

        assertEquals(before, SignerConfig.builtIn().withRoomsConfirmed().roomVersion(), "同一份配置必须得到同一个版本")
    }

    // ------------------------------------------------------------ 设备标识

    @Test
    @DisplayName("deviceId 跨两次提交稳定（不再每次换一个 mac）")
    fun deviceIdIsStable() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            harness.transport.ok(activityJson(activityId = "activity_a1", isEnd = false)),
            harness.transport.ok(activityJson(activityId = "activity_a2", isEnd = false)),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL"}}""",
        )
        harness.transport.respondOk(SignerEndpoints.SIGN, """{"code":200}""")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        duty.step()
        duty.step()

        val sent = harness.transport.callsTo(SignerEndpoints.SIGN).map { it.bodyField("mac") }
        assertEquals(2, sent.size, sent.toString())
        assertEquals(sent[0], sent[1], "同一个会话里的 mac 必须恒定：" + sent)
        assertNotNull(harness.store.deviceId, "deviceId 必须被持久化")
    }

    // ------------------------------------------------------------ 签到码来源

    @Test
    @DisplayName("NUMBER 既无种子也无静态码：拒绝提交，不发 code=\"\"")
    fun numberWithoutCodeIsBlocked() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_nocode", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"NUMBER"}}""",
        )

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "绝不能发 code=\"\"")
        assertTrue(harness.store.eventsOf("sign_code_missing").isNotEmpty())
    }

    @Test
    @DisplayName("SignCode 来源：GENERAL 与 UNKNOWN 必须可区分")
    fun signCodeSourcesAreDistinct() {
        val general = SignCodeResolver.resolve("GENERAL", emptyMap(), "ACT", 0L)
        assertEquals(SignCode.Source.GENERAL, general.source)
        assertTrue(general.isCodeExpectedEmpty)

        val unknown = SignCodeResolver.resolve("WEIRD", emptyMap(), "ACT", 0L)
        assertEquals(SignCode.Source.UNKNOWN, unknown.source)
        assertFalse(unknown.isCodeExpectedEmpty)

        val numberEmpty = SignCodeResolver.resolve("NUMBER", emptyMap(), "ACT", 0L)
        assertEquals(SignCode.Source.UNKNOWN, numberEmpty.source)
        assertFalse(numberEmpty.isCodeExpectedEmpty)
    }

    // ------------------------------------------------------------ 教室竞争规则

    @Test
    @DisplayName("同一间教室既有待配项又有坐标时，已配置胜出（刚点完地图就该能签）")
    fun configuredBeatsPendingForSameRoom() {
        val registry = RoomRegistry.of(
            rooms = listOf(
                RoomRule.Pending(jasmc = "TY-101"),
                RoomRule.Configured(
                    jasmc = "TY-101",
                    latitude = 30.5, longitude = 103.9, accuracy = 30, verified = true,
                ),
            ),
            confirmedRooms = setOf("TY-101"),
        )
        val verdict = registry.verdict("TY-101", allowFallback = false)
        assertEquals(RoomVerdictSource.MANUAL_BINDING, verdict.source, "实际：" + verdict)
        assertTrue(verdict.canSign)
        assertEquals("TY-101", verdict.displayName)
        assertEquals(30.5, verdict.coords!!.latitude, 0.0)
    }

    @Test
    @DisplayName("同名判定不区分大小写；未登记的同前缀教室仍然不命中")
    fun sameRoomIsCaseInsensitiveAndPrefixNeverGuesses() {
        val registry = RoomRegistry.of(
            rooms = listOf(
                RoomRule.Pending(jasmc = "xj-101"),
                RoomRule.Configured(
                    jasmc = "XJ-101",
                    latitude = 30.5, longitude = 103.9, accuracy = 30, verified = true,
                ),
            ),
            confirmedRooms = setOf("XJ-101"),
        )
        val verdict = registry.verdict("xj-101", allowFallback = false)
        assertEquals(RoomVerdictSource.MANUAL_BINDING, verdict.source, "实际：" + verdict)
        assertTrue(verdict.canSign)
        assertNull(registry.match("XJ-999"), "同前缀但未登记的教室不许被猜中")
    }

    @Test
    @DisplayName("#160 待配扫描：空白不产生条目，无分隔符教室代码不再被过滤（可去选点）")
    fun pendingScanKeepsCodeShapedNames() {
        // #98/#152 曾将无分隔符教室代码（ASLM0222）判成不可绑定并过滤掉；
        // #160 明确推翻该限制，允许其以规范化原名参与手动绑定，仅空白跳过。
        val registry = SampleRooms.registry()
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "空白", jasmc = "   "),
                CourseScheduleItem(kcm = "代码A", jasmc = "ASLM0222"),
                CourseScheduleItem(kcm = "代码B", jasmc = "ASLX1109"),
                CourseScheduleItem(kcm = "前缀", jasmc = "TY-101"),
                CourseScheduleItem(kcm = "场馆", jasmc = "体育馆"),
            ),
        )
        assertEquals(
            listOf("ASLM0222", "ASLX1109", "TY-101", "体育馆"),
            registry.scanPendingRooms(schedule),
        )
    }

    @Test
    @DisplayName("#160 FallbackDisabled 且地点是无分隔符代码（非 jasmc==jasdm）：留下失败事实（#224 不再单独发旧告警）")
    fun codeShapedLocationRecordsFailureWithoutLegacyAlert() = runBlocking {
        // #152 曾将 ASLM0222 深链指向 Today；#160 改为可按原名手动绑定。
        // #224 起六类失败由日级合并通知承载，旧 UNCONFIGURED_ROOM 告警不再单独发；
        // 这里改为断言失败事实里的地点，深链由投影层给出（SignFailureProjectorTest）。
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"代码形态课程","kbid":"KB-J","jxbid":"JXB-J","kssj":"08:30","jssj":"10:05",
                 "jasmc":"ASLM0222","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        harness.orchestrator.morningSync()
        harness.notifier.notifications.clear()
        harness.respondSigning(activityId = "activity_jasdm", signinType = "GENERAL")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertTrue(
            harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).isEmpty(),
            "六类失败已由日级合并通知承载，不能再单独发旧告警",
        )
        val failure = harness.store.failures.values.single()
        assertEquals(SignFailureReason.UNCONFIGURED_ROOM, failure.reason)
        assertEquals("ASLM0222", failure.roomName, "可绑定地点必须留在失败事实里")
    }

    // ------------------------------------------------------------ 时钟与测试工具一致性

    @Test
    @DisplayName("FakeClock 两个默认值必须指向同一时刻")
    fun fakeClockDefaultsAreConsistent() {
        val clock = FakeClock()
        val fromLocal = FakeClock.DEFAULT_LOCAL_DATETIME
            .atZone(FakeClock.CST).toInstant().toEpochMilli()
        assertEquals(fromLocal, clock.nowEpochMillis(), "默认 epoch 与默认本地时刻不同步")
        assertEquals(FakeClock.DEFAULT_LOCAL_DATETIME, clock.currentLocalDateTime())
    }

    @Test
    @DisplayName("ClockText.hhmm / hhmmss：秒级与分钟级两个口径都只此一处")
    fun clockTextHasBothFormats() {
        val moment = LocalDateTime.of(2026, 11, 26, 8, 5, 9)
        assertEquals("08:05", ClockText.hhmm(moment))
        assertEquals("08:05:09", ClockText.hhmmss(moment))
    }

    // ------------------------------------------------------------ 端口契约

    @Test
    @DisplayName("RawProbeResponse.redirected 默认为 false，且不污染健康分类")
    fun redirectedDefaultsFalse() {
        val normal = RawProbeResponse(200, null)
        assertFalse(normal.redirected)
        assertTrue(RawProbeResponse(200, null, redirected = true).redirected)
    }

    @Test
    @DisplayName("同一协调器：第二次恢复失败绝不再提交 CAS 表单（预算真的被跨轮共享）")
    fun coordinatorBudgetIsSharedAcrossCalls() = runBlocking {
        val transport = FakePageTransport()
        transport.respond(SignerEndpoints.USER_INFO, RawProbeResponse(302, null, raw = ""))
        transport.reloginResult = ReloginResult(ReloginOutcome.NOT_READY, "页面还没建好")
        val store = InMemoryStateStore()
        store.credential = CredentialLoad.Present(StoredCredential("200000000001", "test-only-password"))
        val notifier = RecordingNotifier()
        val coordinator = SessionRecoveryCoordinator(
            transport = transport,
            stateStore = store,
            notifier = notifier,
            clock = FakeClock(),
        ) { SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true) }

        val health = HealthResult(HealthState.SESSION_EXPIRED, "302")
        val first = coordinator.recover(health)
        assertTrue(first is SessionRecoveryCoordinator.Outcome.Halted)
        assertEquals(1, transport.reloginCount)

        val second = coordinator.recover(health)
        assertTrue(second is SessionRecoveryCoordinator.Outcome.Halted)
        assertEquals(1, transport.reloginCount, "同一协调器第二次恢复不得再提交表单（ADR-0004）")
        assertTrue(store.eventsOf("auto_relogin_budget_exhausted").isNotEmpty())
    }

    @Test
    @DisplayName("协调器的瑞数预算常量与 ADR-0004 对齐")
    fun recoveryBudgetConstants() {
        assertEquals(2, SessionRecoveryCoordinator.MAX_RUSHI_RETRIES)
        val budget = RecoveryBudget(maxSubmissions = 1)
        assertTrue(budget.tryConsume(), "第一次必须放行")
        assertFalse(budget.tryConsume(), "第二次必须拒绝（ADR-0004 只允许 1 次表单提交）")
        assertEquals(0, budget.remaining)
    }
}
