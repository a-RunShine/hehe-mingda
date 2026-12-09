package edu.swun.aci.signer

import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 六类签到失败事实的记录接缝（#223）。
 *
 * 只钉外部行为：每条现有跳过 / 提交失败路径写出的原因、字段与控制流；不属于本规格的
 * `AlertKind`（数据缺陷、签到详情拉取失败、落盘失败等）不写失败事实；记录失败不改变
 * 原来的 `Skipped` / `Signed` 返回。
 */
class SignFailureRecordTest {

    private val clock = FakeClock().apply {
        // 08:40 在 08:30-10:05 的可签时段内，兜底有效期用这一段。
        setLocal(LocalDateTime.of(2026, 11, 26, 8, 40, 0))
    }

    private fun course(
        room: String = "BX-109",
        kcm: String = "高等数学",
        jasdm: String? = null,
        kssj: String = "08:30",
        jssj: String = "10:05",
    ): CourseScheduleItem = CourseScheduleItem(
        kcm = kcm,
        kbid = "KB-1",
        jxbid = "JXB-1",
        kssj = kssj,
        jssj = jssj,
        jasmc = room,
        jasdm = jasdm,
        skxq = 4,
        ksjc = "0102",
        jsjc = "0304",
        zcmc = "1-16周",
    )

    private fun transport(
        allowStatus: String = "NOT_IN_SCOPE",
        signBody: String = """{"code":500}""",
        signinDetail: String = """{"code":200,"data":{"signinType":"GENERAL","leftSeconds":600}}""",
        queryDetail: String = """{"code":200,"data":{"signStatus":0}}""",
    ): FakePageTransport = FakePageTransport().apply {
        respondOk(SignerEndpoints.CHECK_ALLOW_SIGN, """{"code":200,"data":{"status":"$allowStatus"}}""")
        respondOk(SignerEndpoints.QUERY_SIGNIN_DETAIL, queryDetail)
        respondOk(SignerEndpoints.SIGNIN_DETAIL, signinDetail)
        respondOk(SignerEndpoints.SIGN, signBody)
    }

    private suspend fun execute(
        transport: FakePageTransport,
        store: InMemoryStateStore,
        config: SignerConfig,
        course: CourseScheduleItem = course(),
        activityId: String = "activity_1",
        notifier: RecordingNotifier = RecordingNotifier(),
        source: SignFailureSource = SignFailureSource.AUTO,
    ): ActivitySignExecutor.Result {
        val recovery = SessionRecoveryCoordinator(transport, store, notifier, clock) { config }
        val executor = ActivitySignExecutor(transport, store, notifier, clock) { config }
        return executor.execute(course, activityId, 13, recovery, source = source)
    }

    private fun confirmedConfig(): SignerConfig = SignerConfig.builtIn().withRoomsConfirmed()

    private suspend fun runWith(
        transport: FakePageTransport,
        config: SignerConfig = confirmedConfig(),
        course: CourseScheduleItem = course(),
    ): Pair<InMemoryStateStore, ActivitySignExecutor.Result> {
        val store = InMemoryStateStore(config)
        return store to execute(transport, store, config, course)
    }

    @Test
    @DisplayName("地点没绑定（未匹配 / 兜底被禁）：写一条 UNCONFIGURED_ROOM")
    fun unconfiguredRoomIsRecorded() = runBlocking {
        // builtIn 没有已确认教室、兜底关闭：未知地点走 UNMATCHED。
        val config = SignerConfig.builtIn()
        val (store, result) = runWith(
            transport = transport(),
            config = config,
            course = course(room = "ZZ-999"),
        )

        assertTrue(result is ActivitySignExecutor.Result.Skipped, result.toString())
        val failure = store.failures.values.single()
        assertEquals(SignFailureReason.UNCONFIGURED_ROOM, failure.reason)
        assertEquals("ZZ-999", failure.roomName)
        assertEquals(clock.nowEpochMillis() + 600_000L, failure.expiresAtEpochMillis)
        assertTrue(failure.detail.contains("room=UNMATCHED"), failure.detail)
    }

    @Test
    @DisplayName("签到方式不在白名单：写一条 UNSUPPORTED_SIGN_TYPE")
    fun unsupportedSignTypeIsRecorded() = runBlocking {
        val config = confirmedConfig().copy(acceptTypes = setOf("NUMBER"))
        val (store, result) = runWith(
            transport = transport(),
            config = config,
        )

        assertTrue(result is ActivitySignExecutor.Result.Skipped, result.toString())
        val failure = store.failures.values.single()
        assertEquals(SignFailureReason.UNSUPPORTED_SIGN_TYPE, failure.reason)
        assertTrue(failure.detail.contains("signinType=GENERAL"), failure.detail)
        assertEquals(clock.nowEpochMillis() + 600_000L, failure.expiresAtEpochMillis)
    }

    @Test
    @DisplayName("需要非空 code 却取不到：同样写 UNSUPPORTED_SIGN_TYPE，并注明 sign_code_missing")
    fun missingSignCodeIsRecorded() = runBlocking {
        val config = confirmedConfig().copy(acceptTypes = setOf("NUMBER"))
        val (store, result) = runWith(
            transport = transport(
                signinDetail = """{"code":200,"data":{"signinType":"NUMBER","leftSeconds":600}}""",
            ),
            config = config,
        )

        assertTrue(result is ActivitySignExecutor.Result.Skipped, result.toString())
        val failure = store.failures.values.single()
        assertEquals(SignFailureReason.UNSUPPORTED_SIGN_TYPE, failure.reason)
        assertTrue(failure.detail.contains("sign_code_missing"), failure.detail)
    }

    @Test
    @DisplayName("去重查询无法判定（fail closed）：写一条 UNKNOWN_STATUS")
    fun unknownDedupStatusIsRecorded() = runBlocking {
        val (store, result) = runWith(
            transport = transport(queryDetail = """{"code":200,"data":{}}"""),
        )

        assertTrue(result is ActivitySignExecutor.Result.Skipped, result.toString())
        val failure = store.failures.values.single()
        assertEquals(SignFailureReason.UNKNOWN_STATUS, failure.reason)
        assertTrue(failure.detail.contains("querySigninDetail"), failure.detail)
        // 拿不到 leftSeconds 时用可签时段结束兜底，并注明是估算。
        assertEquals(clock.nowEpochMillis() + 90 * 60_000L, failure.expiresAtEpochMillis)
        assertTrue(failure.detail.contains("按可签时段估算"), failure.detail)
    }

    @Test
    @DisplayName("活动已经结束（leftSeconds<=0）：写一条 ACTIVITY_EXPIRED")
    fun expiredActivityIsRecorded() = runBlocking {
        val (store, result) = runWith(
            transport = transport(
                signinDetail = """{"code":200,"data":{"signinType":"GENERAL","leftSeconds":0}}""",
            ),
        )

        assertTrue(result is ActivitySignExecutor.Result.Skipped, result.toString())
        val failure = store.failures.values.single()
        assertEquals(SignFailureReason.ACTIVITY_EXPIRED, failure.reason)
        assertEquals("leftSeconds=0", failure.detail)
        assertEquals(clock.nowEpochMillis(), failure.expiresAtEpochMillis, "有效期就是此刻，投影不会展示它")
    }

    @Test
    @DisplayName("提交被拒但 checkAllowSign 不是 NOT_IN_SCOPE：写一条 UNKNOWN_SERVER_REASON")
    fun unknownServerReasonIsRecorded() = runBlocking {
        val (store, result) = runWith(
            transport = transport(allowStatus = "SIGN_LIMIT_OVER"),
        )

        assertTrue(result is ActivitySignExecutor.Result.Skipped, result.toString())
        val failure = store.failures.values.single()
        assertEquals(SignFailureReason.UNKNOWN_SERVER_REASON, failure.reason)
        assertTrue(failure.detail.contains("allow=SIGN_LIMIT_OVER"), failure.detail)
        assertTrue(failure.detail.contains("status=200"), failure.detail)
        assertTrue(failure.detail.contains("code=500"), failure.detail)
    }

    @Test
    @DisplayName("提交被拒 + NOT_IN_SCOPE：仍写 OUT_OF_SCOPE（#222 不回归）")
    fun outOfScopeStillRecorded() = runBlocking {
        val (store, result) = runWith(transport = transport(allowStatus = "NOT_IN_SCOPE"))

        assertTrue(result is ActivitySignExecutor.Result.Skipped, result.toString())
        assertEquals(SignFailureReason.OUT_OF_SCOPE, store.failures.values.single().reason)
    }

    @Test
    @DisplayName("不属于本规格的 AlertKind 不写失败事实：数据缺陷、签到详情拉取失败")
    fun excludedAlertKindsDoNotRecordFailures() = runBlocking {
        // 1) jasmc == jasdm：永久数据缺陷，走 DATA_DEFECT。
        val defect = runWith(
            transport = transport(),
            course = course(room = "BX-109", jasdm = "BX-109"),
        )
        assertTrue(defect.second is ActivitySignExecutor.Result.Skipped, defect.second.toString())
        assertTrue(defect.first.failures.isEmpty(), "数据缺陷不该变成补签提醒")

        // 2) signin/detail 拉不到：DETAIL_UNAVAILABLE，是可重试的接口问题，不是六类失败。
        val detailMissing = FakePageTransport().apply {
            respondOk(SignerEndpoints.CHECK_ALLOW_SIGN, """{"code":200,"data":{"status":"IS_ALLOW"}}""")
            respondOk(SignerEndpoints.QUERY_SIGNIN_DETAIL, """{"code":200,"data":{"signStatus":0}}""")
            respond(SignerEndpoints.SIGNIN_DETAIL, RawProbeResponse(500, null))
        }
        val withoutDetail = runWith(transport = detailMissing)
        assertTrue(withoutDetail.second is ActivitySignExecutor.Result.Skipped, withoutDetail.second.toString())
        assertTrue(withoutDetail.first.failures.isEmpty(), "签到详情拉取失败不该写失败事实")
    }

    @Test
    @DisplayName("签到成功不写失败事实")
    fun successDoesNotRecordFailure() = runBlocking {
        val (store, result) = runWith(
            transport = transport(allowStatus = "NOT_IN_SCOPE", signBody = """{"code":200}"""),
        )

        assertTrue(result is ActivitySignExecutor.Result.Signed, result.toString())
        assertTrue(store.failures.isEmpty())
        assertFalse(store.signed.isEmpty())
    }

    @Test
    @DisplayName("同一活动重复重试仍然只有一条，已提示标记不被覆盖")
    fun retryIsIdempotent() = runBlocking {
        val config = confirmedConfig()
        val store = InMemoryStateStore(config)
        val transport = transport(allowStatus = "NOT_IN_SCOPE")

        execute(transport, store, config)
        store.markSignFailurePrompted("activity_1")
        execute(transport, store, config)

        assertEquals(1, store.failures.size, "同一 activityId 必须幂等")
        assertTrue(store.failures.getValue("activity_1").prompted)
        assertEquals(2, store.recordFailureCalls)
    }

    // ------------------------------------------------------------ 收口与来源（#225）

    @Test
    @DisplayName("后来补签成功：同一活动的失败事实标成 RESOLVED")
    fun laterSuccessResolvesFailure() = runBlocking {
        val config = confirmedConfig()
        val store = InMemoryStateStore(config)
        execute(transport = transport(allowStatus = "NOT_IN_SCOPE"), store = store, config = config)
        assertEquals(SignFailureStatus.OPEN, store.failures.getValue("activity_1").status)

        val success = execute(
            transport = transport(allowStatus = "IS_ALLOW", signBody = """{"code":200}"""),
            store = store,
            config = config,
        )
        assertTrue(success is ActivitySignExecutor.Result.Signed, success.toString())
        assertEquals(
            SignFailureStatus.RESOLVED,
            store.failures.getValue("activity_1").status,
            "补签成功后失败事实必须收口",
        )
    }

    @Test
    @DisplayName("服务端判定已签：与真正补签走同一条收口")
    fun serverAlreadySignedResolvesFailure() = runBlocking {
        val config = confirmedConfig()
        val store = InMemoryStateStore(config)
        execute(transport = transport(allowStatus = "NOT_IN_SCOPE"), store = store, config = config)

        val alreadySigned = execute(
            transport = transport(queryDetail = """{"code":200,"data":{"signStatus":1}}"""),
            store = store,
            config = config,
        )
        assertTrue(alreadySigned is ActivitySignExecutor.Result.AlreadySigned, alreadySigned.toString())
        assertEquals(
            SignFailureStatus.RESOLVED,
            store.failures.getValue("activity_1").status,
        )
    }

    @Test
    @DisplayName("活动已经结束：记录的事实直接落成 EXPIRED，重启后不再算待处理")
    fun expiredActivityMarksFailureExpired() = runBlocking {
        val config = confirmedConfig()
        val store = InMemoryStateStore(config)

        execute(
            transport = transport(
                signinDetail = """{"code":200,"data":{"signinType":"GENERAL","leftSeconds":0}}""",
            ),
            store = store,
            config = config,
        )

        assertEquals(
            SignFailureStatus.EXPIRED,
            store.failures.getValue("activity_1").status,
        )
    }

    @Test
    @DisplayName("手动测试失败写 MANUAL_TEST，且永远不进入用户可见查询")
    fun manualTestFailureNeverVisible() = runBlocking {
        val config = confirmedConfig()
        val store = InMemoryStateStore(config)

        execute(
            transport = transport(allowStatus = "NOT_IN_SCOPE"),
            store = store,
            config = config,
            source = SignFailureSource.MANUAL_TEST,
        )

        assertEquals(
            SignFailureSource.MANUAL_TEST,
            store.failures.getValue("activity_1").source,
            "手动测试不是真的漏签，来源必须落成 MANUAL_TEST",
        )
        assertTrue(
            store.loadSignFailures(
                clock.currentLocalDateTime().toLocalDate(),
                clock.nowEpochMillis(),
            ).isEmpty(),
            "手动测试失败不得进入卡片 / 列表 / 通知 / 计数",
        )
    }

    // ------------------------------------------------------------ 旧告警抑制（#224）

    @Test
    @DisplayName("六类失败写成事实后不再单独发旧高优告警")
    fun recordedFailuresSuppressLegacyAlerts() = runBlocking {
        // 1) 去重查询无法判定：UNKNOWN_STATUS / DEDUP_UNKNOWN
        val unknownNotifier = RecordingNotifier()
        val unknownStore = InMemoryStateStore(confirmedConfig())
        execute(
            transport = transport(queryDetail = """{"code":200,"data":{}}"""),
            store = unknownStore,
            config = confirmedConfig(),
            notifier = unknownNotifier,
        )
        assertEquals(SignFailureReason.UNKNOWN_STATUS, unknownStore.failures.values.single().reason)
        assertTrue(
            unknownNotifier.alerts(AlertKind.DEDUP_UNKNOWN).isEmpty(),
            "六类失败仍发了旧告警：" + unknownNotifier.notifications,
        )

        // 2) 签到方式不在白名单：UNSUPPORTED_SIGN_TYPE / UNSUPPORTED_SIGN_TYPE
        val methodNotifier = RecordingNotifier()
        val methodConfig = confirmedConfig().copy(acceptTypes = setOf("NUMBER"))
        val methodStore = InMemoryStateStore(methodConfig)
        execute(
            transport = transport(),
            store = methodStore,
            config = methodConfig,
            notifier = methodNotifier,
        )
        assertEquals(
            SignFailureReason.UNSUPPORTED_SIGN_TYPE,
            methodStore.failures.values.single().reason,
        )
        assertTrue(
            methodNotifier.alerts(AlertKind.UNSUPPORTED_SIGN_TYPE).isEmpty(),
            "六类失败仍发了旧告警：" + methodNotifier.notifications,
        )

        // 3) 地点没绑定：UNCONFIGURED_ROOM / UNCONFIGURED_ROOM
        val roomNotifier = RecordingNotifier()
        val roomConfig = SignerConfig.builtIn() // 无已确认教室、兜底关闭 → UNMATCHED
        val roomStore = InMemoryStateStore(roomConfig)
        execute(
            transport = transport(),
            store = roomStore,
            config = roomConfig,
            course = course(room = "ZZ-999"),
            notifier = roomNotifier,
        )
        assertEquals(SignFailureReason.UNCONFIGURED_ROOM, roomStore.failures.values.single().reason)
        assertTrue(
            roomNotifier.alerts(AlertKind.UNCONFIGURED_ROOM).isEmpty(),
            "六类失败仍发了旧告警：" + roomNotifier.notifications,
        )

        // 4) 需要非空 code 却取不到：UNSUPPORTED_SIGN_TYPE / UNSUPPORTED_SIGN_TYPE
        val codeNotifier = RecordingNotifier()
        val codeConfig = confirmedConfig().copy(acceptTypes = setOf("NUMBER"))
        val codeStore = InMemoryStateStore(codeConfig)
        execute(
            transport = transport(
                signinDetail = """{"code":200,"data":{"signinType":"NUMBER","leftSeconds":600}}""",
            ),
            store = codeStore,
            config = codeConfig,
            notifier = codeNotifier,
        )
        assertEquals(
            SignFailureReason.UNSUPPORTED_SIGN_TYPE,
            codeStore.failures.values.single().reason,
        )
        assertTrue(
            codeNotifier.alerts(AlertKind.UNSUPPORTED_SIGN_TYPE).isEmpty(),
            "六类失败仍发了旧告警：" + codeNotifier.notifications,
        )
    }

    @Test
    @DisplayName("不属于六类的告警仍然单独发送")
    fun otherAlertsAreStillPosted() = runBlocking {
        // 数据缺陷：jasmc == jasdm → DATA_DEFECT
        val defectNotifier = RecordingNotifier()
        val defectStore = InMemoryStateStore(confirmedConfig())
        execute(
            transport = transport(),
            store = defectStore,
            config = confirmedConfig(),
            course = course(room = "BX-109", jasdm = "BX-109"),
            notifier = defectNotifier,
        )
        assertTrue(defectStore.failures.isEmpty())
        assertEquals(1, defectNotifier.alerts(AlertKind.DATA_DEFECT).size)

        // 签到详情拉不到：DETAIL_UNAVAILABLE
        val detailNotifier = RecordingNotifier()
        val detailStore = InMemoryStateStore(confirmedConfig())
        val detailMissing = FakePageTransport().apply {
            respondOk(SignerEndpoints.CHECK_ALLOW_SIGN, """{"code":200,"data":{"status":"IS_ALLOW"}}""")
            respondOk(SignerEndpoints.QUERY_SIGNIN_DETAIL, """{"code":200,"data":{"signStatus":0}}""")
            respond(SignerEndpoints.SIGNIN_DETAIL, RawProbeResponse(500, null))
        }
        execute(
            transport = detailMissing,
            store = detailStore,
            config = confirmedConfig(),
            notifier = detailNotifier,
        )
        assertTrue(detailStore.failures.isEmpty())
        assertEquals(1, detailNotifier.alerts(AlertKind.DETAIL_UNAVAILABLE).size)
    }

    @Test
    @DisplayName("传输失败但恢复成功：不写失败事实，只写原日事件并 Skipped")
    fun transportFailureWithRecoveredSessionDoesNotRecordFailure() = runBlocking {
        val transport = transport().apply {
            // 提交本身是弱网（-1）；瑞数预热能救回来，但不补发提交。
            respondTransportError(SignerEndpoints.SIGN)
            respondOk(
                SignerEndpoints.USER_INFO,
                """{"code":200,"data":{"usertype":"1","xh":"20240001"}}""",
            )
        }
        val store = InMemoryStateStore(confirmedConfig())

        val result = execute(transport = transport, store = store, config = confirmedConfig())

        assertTrue(result is ActivitySignExecutor.Result.Skipped, result.toString())
        assertTrue(store.failures.isEmpty(), "弱网 / 瑞数恢复不是签到失败，不能写失败事实")
        assertTrue(store.signed.isEmpty(), "没有业务结论不得写已签记录")
        assertEquals(1, store.eventsOf("sign_failed").size, "仍要留下原日事件")
    }

    @Test
    @DisplayName("有业务结论的拒绝：仍写失败事实")
    fun businessRejectionStillRecordsFailure() = runBlocking {
        val (store, result) = runWith(
            transport = transport(allowStatus = "IS_ALLOW", signBody = """{"code":500}"""),
        )

        assertTrue(result is ActivitySignExecutor.Result.Skipped, result.toString())
        assertEquals(
            SignFailureReason.UNKNOWN_SERVER_REASON,
            store.failures.values.single().reason,
        )
    }

    @Test
    @DisplayName("没写成失败事实时仍保留旧告警")
    fun suppressOnlyWhenRecorded() = runBlocking {
        // 既没有 leftSeconds，也没有可解析的课程时段 → recordFailure 不写事实。
        val config = confirmedConfig().copy(acceptTypes = setOf("NUMBER"))
        val store = InMemoryStateStore(config)
        val notifier = RecordingNotifier()
        execute(
            transport = transport(
                signinDetail = """{"code":200,"data":{"signinType":"GENERAL"}}""",
            ),
            store = store,
            config = config,
            course = course(kssj = "", jssj = ""),
            notifier = notifier,
        )

        assertTrue(store.failures.isEmpty(), "没有有效期就不该写事实")
        assertEquals(1, notifier.alerts(AlertKind.UNSUPPORTED_SIGN_TYPE).size)
    }
}
