package edu.swun.aci.signer

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

/** 窗口每轮配置刷新、queryCourseInfo 空返回与参数、以及签到 401 恢复的回归测试。 */
class WindowConfigRefreshTest {

    @Test
    @DisplayName("窗口进行中去地图绑好教室：下一轮立即按新配置签上")
    fun bindingAddedMidWindowTakesEffectOnNextStep() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            unknownLocation = true,
            clockLocal = LocalDateTime.of(2026, 11, 26, 10, 30),
        )
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_live_bind", signinType = "GENERAL")
        harness.transport.respondOk(
            SignerEndpoints.CHECK_ALLOW_SIGN,
            """{"code":200,"data":{"status":"IS_ALLOW"}}""",
        )
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val first = duty.step()
        assertTrue(first is DutyStep.Skipped, "绑点前应拒签：" + first)

        // 用户收到未匹配通知后立刻去地图绑好 TY-101。
        harness.store.config = harness.store.config.copy(
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.PREFIX,
                    key = "TY",
                    buildingName = "体育馆",
                    latitude = 30.5691,
                    longitude = 103.9615,
                    verified = true,
                ),
            ),
            dutyEnabled = true,
            allowFallback = false,
        )
        val second = duty.step()
        assertTrue(second is DutyStep.Signed, "绑点后当节剩余时间应立即可签：" + second)
        assertEquals("activity_live_bind", (second as DutyStep.Signed).activityId)
    }

    @Test
    @DisplayName("queryCourseInfo 请求体只含 xnxqdm 与 skzc，不再带 page=course")
    fun courseInfoRequestDropsPageParam() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay()
        harness.orchestrator.morningSync()
        val call = harness.transport.callsTo(SignerEndpoints.QUERY_COURSE_INFO).single()
        val body = call.bodyJsonObject!!
        assertEquals(setOf("xnxqdm", "skzc"), body.keys)
        assertEquals(null, body["page"])
    }

    @Test
    @DisplayName("queryCourseInfo 返回空 data：只记一条空返回事件，不批量写 unmatched")
    fun emptyCourseInfoRecordsSingleEvent() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            courseInfo = """{"code":200,"data":[]}""",
        )
        harness.orchestrator.morningSync()
        assertTrue(harness.store.eventsOf("course_info_empty").isNotEmpty(), "空返回必须明确记录")
        assertTrue(harness.store.eventsOf("course_info_unmatched").isEmpty(), "空返回不该写大量 unmatched")
    }

    @Test
    @DisplayName("signin/sign 返回 HTTP 200 + code=401：走会话失效恢复链，而不是普通业务拒签跳过")
    fun signReturning401TriggersSessionRecovery() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true),
        )
        harness.store.credential = CredentialLoad.Present(StoredCredential("200000000001", "test-only-password"))
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_401", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL","leftSeconds":600}}""",
        )
        harness.transport.respondOk(SignerEndpoints.SIGN, """{"code":401,"msg":"未登录"}""")
        harness.transport.reloginResult = ReloginResult.success()

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()

        assertEquals(1, harness.transport.clearCount, "401 必须清业务会话票据")
        assertEquals(1, harness.transport.reloginCount, "401 必须走一次自动重登恢复")
        assertTrue(step !is DutyStep.Skipped || harness.transport.callsTo(SignerEndpoints.SIGN).size >= 2)
        assertTrue(harness.store.failures.isEmpty(), "会话失效不是普通业务拒签失败事实")
    }

    @Test
    @DisplayName("无效 Base32 TOTP 密钥：返回空串可控失败，不抛 IllegalArgumentException")
    fun invalidTotpSecretFailsControlled() {
        val generated = Totp.generate("!!!!", 30, 1764115200L)
        assertEquals("", generated)
        val resolved = SignCodeResolver.resolve(
            signinType = "NUMBER",
            detail = mapOf("totpSecret" to "!!!!", "refreshInterval" to 30),
            activityId = "activity_invalid_totp",
            epochSeconds = 1764115200L,
        )
        assertEquals("", resolved.code)
        assertEquals(SignCode.Source.TOTP, resolved.source)
    }
}
