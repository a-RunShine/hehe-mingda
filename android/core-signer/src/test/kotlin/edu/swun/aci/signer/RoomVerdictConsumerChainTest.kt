package edu.swun.aci.signer

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * #205：签到链只读 [RoomVerdict] 后，对外可观察的行为必须与改造前一致。
 *
 * 这些断言只读外部结果 —— 跳过事件、告警种类与文案、深链、提交坐标、待配名单 ——
 * 因此改读哪一侧都能过；它们锁的是「行为冻结」，不是实现细节。
 */
class RoomVerdictConsumerChainTest {

    // ------------------------------------------------------------ 拒签分支

    @Test
    @DisplayName("待配教室：跳过事件与失败事实保持，旧告警不再单独发（#224）")
    fun pendingRoomSkipRecordsFailureWithoutLegacyAlert() = runBlocking {
        // TY-101 不在内置 15 栋里，早间同步会把它并成待配教室；课在 10:25 开始，时钟要落在窗内。
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            unknownLocation = true,
            clockLocal = java.time.LocalDateTime.of(2026, 11, 26, 10, 30),
        )
        harness.orchestrator.morningSync()
        harness.notifier.notifications.clear()
        harness.respondSigning(activityId = "activity_pending")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()

        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "待配教室绝不盲签")
        val event = harness.store.eventsOf("fallback_blocked").single()
        assertEquals(
            "地点 TY-101（TY-101）还没有手动绑定，已拒绝签到。请到「教学楼位置」地图选点。",
            event.detail,
        )
        assertTrue(
            harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).isEmpty(),
            "六类失败已由日级合并通知承载，不能再单独发旧告警",
        )
        val failure = harness.store.failures.values.single()
        assertEquals(SignFailureReason.UNCONFIGURED_ROOM, failure.reason)
        assertEquals("TY-101", failure.roomName)
    }

    @Test
    @DisplayName("旧教室表未确认：跳过事件与失败事实保持，旧告警不再单独发（#224）")
    fun unconfirmedLegacyRoomSkipRecordsFailureWithoutLegacyAlert() = runBlocking {
        val unconfirmed = SignerConfig(
            dutyEnabled = true,
            rooms = listOf(
                RoomRule.Configured(
                    jasmc = "ASLX1109",
                    latitude = 30.5684,
                    longitude = 103.9708,
                    accuracy = 30,
                    verified = true,
                ),
            ),
            confirmedRooms = emptySet(),
            allowFallback = false,
        )
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            config = unconfirmed,
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"工程训练","kbid":"KB-A","jxbid":"JXB-A","kssj":"08:30","jssj":"10:05",
                 "jasmc":"ASLX1109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        harness.orchestrator.morningSync()
        harness.notifier.notifications.clear()
        harness.respondSigning(activityId = "activity_legacy")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()

        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "未确认的旧教室绝不盲签")
        val event = harness.store.eventsOf("room_unconfirmed").single()
        assertEquals(
            "地点 ASLX1109还没有手动绑定，已拒绝签到。请到「教学楼位置」地图选点。",
            event.detail,
        )
        assertTrue(
            harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).isEmpty(),
            "六类失败已由日级合并通知承载，不能再单独发旧告警",
        )
        val failure = harness.store.failures.values.single()
        assertEquals(SignFailureReason.UNCONFIGURED_ROOM, failure.reason)
        assertEquals("ASLX1109", failure.roomName)
    }

    @Test
    @DisplayName("空白地点 + 兜底关闭：跳过事件与失败事实保持，旧告警不再单独发（#224）")
    fun fallbackDisabledSkipRecordsFailureWithoutLegacyAlert() = runBlocking {
        // 空白地点不会进待配（空地点未匹配），因此会走到「未匹配且兜底关闭」。
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"空地点课","kbid":"KB-F","jxbid":"JXB-F","kssj":"08:30","jssj":"10:05",
                 "jasmc":"","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(allowFallback = false),
        )
        harness.orchestrator.morningSync()
        harness.notifier.notifications.clear()
        harness.respondSigning(activityId = "activity_unmatched")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()

        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "兜底关闭绝不盲签")
        val event = harness.store.eventsOf("fallback_blocked").single()
        assertEquals(
            "地点  还未匹配，已拒绝签到。请到「教学楼位置」地图选点。已登记地点：" +
                SampleRooms.rooms.joinToString("、") { it.jasmc } + "。",
            event.detail,
        )
        assertTrue(
            harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).isEmpty(),
            "六类失败已由日级合并通知承载，不能再单独发旧告警",
        )
        val failure = harness.store.failures.values.single()
        assertEquals(SignFailureReason.UNCONFIGURED_ROOM, failure.reason)
        assertTrue(failure.detail.contains("room=UNMATCHED"), failure.detail)
    }

    // ------------------------------------------------------------ checkAllowSign 探针

    @Test
    @DisplayName("可签地点：探针坐标与真实提交坐标来自同一份判定")
    fun probeCoordinatesMatchSubmittedCoordinates() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay()
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_probe")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()

        assertTrue(step is DutyStep.Signed, "实际：" + step)
        val probe = harness.transport.callsTo(SignerEndpoints.CHECK_ALLOW_SIGN).single()
        val submitted = harness.transport.callsTo(SignerEndpoints.SIGN).single()
        val latitude = submitted.bodyField("latitude")!!
        val longitude = submitted.bodyField("longitude")!!
        assertTrue(probe.path.contains("&latitude=" + latitude + "&"), probe.path)
        assertTrue(probe.path.contains("&longitude=" + longitude + "&"), probe.path)
    }

    @Test
    @DisplayName("拒签地点：探针不带坐标（与真实提交一起被同一份判定拒绝）")
    fun rejectedLocationProbeCarriesNoCoordinates() = runBlocking {
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            unknownLocation = true,
            clockLocal = java.time.LocalDateTime.of(2026, 11, 26, 10, 30),
        )
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_probe_rejected")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()

        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        val probe = harness.transport.callsTo(SignerEndpoints.CHECK_ALLOW_SIGN).single()
        assertFalse(probe.path.contains("latitude="), probe.path)
        assertFalse(probe.path.contains("longitude="), probe.path)
    }

    // ------------------------------------------------------------ 早间同步待配名单

    @Test
    @DisplayName("待配名单：待配 / 旧未确认取展示名，未匹配取课表原名，空白不产生空条目")
    fun morningPendingNamesFollowVerdictDisplayNames() = runBlocking {
        val config = SignerConfig(
            dutyEnabled = true,
            rooms = listOf(
                RoomRule.Configured(
                    jasmc = "ASLX1109",
                    latitude = 30.5684,
                    longitude = 103.9708,
                    accuracy = 30,
                    verified = true,
                ),
            ),
            confirmedRooms = emptySet(),
            allowFallback = false,
        )
        val harness = AttendanceOrchestrationTest.Harness.classDay(
            config = config,
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"工程训练","kbid":"KB-A","jxbid":"JXB-A","kssj":"08:30","jssj":"09:15",
                 "jasmc":"ASLX1109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                {"kcm":"新楼课程","kbid":"KB-B","jxbid":"JXB-B","kssj":"09:20","jssj":"10:05",
                 "jasmc":"TY-101","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"},
                {"kcm":"空地点课","kbid":"KB-C","jxbid":"JXB-C","kssj":"10:25","jssj":"11:10",
                 "jasmc":"","skxq":4,"ksjc":"5","jsjc":"6","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )

        harness.orchestrator.morningSync()

        val body = harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).single().body
        assertTrue(body.contains("TY-101、ASLX1109"), body)
        assertFalse(body.contains("、、"), "空白地点不该产生空条目：" + body)
        assertFalse(body.contains("地点列表为空"), body)
    }
}
