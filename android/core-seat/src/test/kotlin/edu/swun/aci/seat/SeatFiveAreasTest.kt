package edu.swun.aci.seat

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatFiveAreasTest {

    private val date = LocalDate.of(2026, 12, 29)
    private val roomIds = listOf(11107, 9988, 12605, 12610, 12611)

    @Test
    fun `五区注册表覆盖1206座且roomId与座号范围正确`() {
        assertEquals(1206, SeatAreas.totalSeats)
        assertEquals(roomIds, SeatAreas.ALL.map { it.roomId })
        assertEquals(listOf(90, 312, 144, 120, 540), SeatAreas.ALL.map { it.capacity })
        for (area in SeatAreas.ALL) {
            assertEquals(area.capacity, area.points.size, area.shortName)
            assertEquals(area.seatNumbers.toSet(), area.points.map { it.seatNum }.toSet(), area.shortName)
            assertEquals(area.capacity, area.points.map { it.seatNum }.toSet().size, area.shortName)
        }
    }

    @Test
    fun `复合SeatKey按区域区分同号座位`() {
        val a = SeatKey(12605, "056")
        val b = SeatKey(12610, "056")
        assertFalse(a == b)
        assertEquals("2F连廊区 056", a.display)
        assertEquals("南馆2F-A 056", b.display)
    }

    @Test
    fun `旧版南馆B偏好迁移为全局候选并保持顺位`() {
        val raw = """
            {"schemaVersion":1,"enabled":true,"roomId":12611,"roomName":"南馆 2F-B",
             "candidateSeats":["399","001"],"studyStartMinute":480,"studyEndMinute":720}
        """.trimIndent()
        val loaded = assertInstanceOf(SeatPreferencesLoad.Loaded::class.java, SeatPreferencesCodec.decode(raw))
        assertTrue(loaded.preferences.enabled)
        assertEquals(
            listOf(SeatKey(12611, "399"), SeatKey(12611, "001")),
            loaded.preferences.resolvedCandidates(),
        )
    }

    @Test
    fun `五区全局候选保存后顺序不变_删除A区001不影响B区001`() {
        val candidates = listOf(
            SeatKey(12610, "001"),
            SeatKey(12611, "001"),
            SeatKey(9988, "128"),
        )
        val prefs = SeatPreferences(
            enabled = true,
            candidateSeats = emptyList(),
            studyPeriod = StudyPeriod(8 * 60, 16 * 60),
            candidates = candidates,
        )
        val encoded = SeatPreferencesCodec.encode(prefs)
        val loaded = assertInstanceOf(SeatPreferencesLoad.Loaded::class.java, SeatPreferencesCodec.decode(encoded))
        assertEquals(prefs, loaded.preferences)
        assertEquals(candidates, loaded.preferences.resolvedCandidates())

        val afterDelete = candidates - SeatKey(12610, "001")
        assertEquals(listOf(SeatKey(12611, "001"), SeatKey(9988, "128")), afterDelete)
        val saved = SeatPreferences(
            enabled = true,
            candidateSeats = emptyList(),
            studyPeriod = prefs.studyPeriod,
            candidates = afterDelete,
        )
        val reloaded = assertInstanceOf(
            SeatPreferencesLoad.Loaded::class.java,
            SeatPreferencesCodec.decode(SeatPreferencesCodec.encode(saved)),
        )
        assertEquals(afterDelete, reloaded.preferences.resolvedCandidates())
    }

    @Test
    fun `验收示例_今天08到16点甲全空乙10点到10点半被占`() {
        val garden = area("north-1f-zhulao", emptyMap())
        val arc = area("north-2f-arc", mapOf("002" to listOf(MinuteRange(10 * 60, 10 * 60 + 30))))
        val result = SeatFiveAreaPlanner.planToday(
            TodayQueryRequest(
                date = date,
                startMinute = 8 * 60,
                endMinute = 16 * 60,
                areaIds = listOf("north-1f-zhulao", "north-2f-arc"),
            ),
            listOf(garden, arc),
        )
        val first = result.full.first()
        assertEquals(SeatKey(11107, "001"), first.key)
        assertEquals(listOf(8 * 60 to 14 * 60, 14 * 60 to 16 * 60), first.segments.map { it.startMinute to it.endMinute })
        val arc002 = result.partial.first { it.key == SeatKey(9988, "002") }
        assertEquals(8 * 60, arc002.startMinute)
        assertEquals(10 * 60, arc002.endMinute)
        assertEquals(120, arc002.durationMinutes)
        assertFalse(result.full.any { it.key == SeatKey(9988, "002") })
    }

    @Test
    fun `早关的收藏座位归入从起点连续_首推真正覆盖全程的区域`() {
        val early = area("north-1f-zhulao", emptyMap()).copy(closeMinute = 16 * 60)
        val allDay = area("north-2f-arc", emptyMap())
        val favorite = SeatKey(early.roomId, "001")
        val result = SeatFiveAreaPlanner.planToday(
            TodayQueryRequest(
                date, endMinute = 18 * 60, startMinute = 8 * 60,
                areaIds = listOf(early.areaId, allDay.areaId), favoriteKeys = setOf(favorite),
            ),
            listOf(early, allDay),
        )
        assertEquals(SeatKey(allDay.roomId, "001"), result.full.first().key)
        assertTrue(result.full.none { it.key.roomId == early.roomId })
        val candidate = result.partial.first { it.key == favorite }
        assertEquals("08:00–16:00", candidate.timeRangeText)
        assertTrue(candidate.segments.all { it.endMinute <= 16 * 60 })
    }

    @Test
    fun `晚开的收藏座位只在稍后空闲组_首推真正覆盖全程的区域`() {
        val opensLater = area("north-1f-zhulao", emptyMap()).copy(openMinute = 9 * 60)
        val allDay = area("north-2f-arc", emptyMap())
        val favorite = SeatKey(opensLater.roomId, "001")
        val result = SeatFiveAreaPlanner.planToday(
            TodayQueryRequest(
                date, endMinute = 18 * 60, startMinute = 8 * 60,
                areaIds = listOf(opensLater.areaId, allDay.areaId), favoriteKeys = setOf(favorite),
            ),
            listOf(opensLater, allDay),
        )
        assertEquals(SeatKey(allDay.roomId, "001"), result.full.first().key)
        assertTrue((result.full + result.partial).none { it.key.roomId == opensLater.roomId })
        val candidate = result.later.first { it.key == favorite }
        assertEquals("09:00–18:00", candidate.timeRangeText)
        assertTrue(candidate.segments.all { it.startMinute >= 9 * 60 })
    }

    @Test
    fun `非整半小时开闭馆只推荐完整预约格`() {
        val room = area("north-1f-zhulao", emptyMap()).copy(openMinute = 8 * 60 + 10, closeMinute = 10 * 60 + 20)
        val result = SeatFiveAreaPlanner.planToday(
            TodayQueryRequest(date, endMinute = 12 * 60, startMinute = 8 * 60, areaIds = listOf(room.areaId)),
            listOf(room),
        )
        assertTrue(result.full.isEmpty())
        assertTrue(result.partial.isEmpty())
        assertEquals("08:30–10:00", result.later.first().timeRangeText)
    }

    @Test
    fun `首尾相接边界不冲突_起点被占另列稍后空闲且不拼接`() {
        val arc = area(
            "north-2f-arc",
            mapOf(
                "001" to listOf(MinuteRange(8 * 60, 9 * 60)), // 09:00 起点不受影响
                "002" to listOf(
                    MinuteRange(9 * 60, 10 * 60),
                    MinuteRange(11 * 60, 12 * 60),
                ),
            ),
        )
        val result = SeatFiveAreaPlanner.planToday(
            TodayQueryRequest(
                date = date,
                startMinute = 9 * 60,
                endMinute = 13 * 60,
                areaIds = listOf("north-2f-arc"),
            ),
            listOf(arc),
        )
        val seat001 = result.full.first { it.key == SeatKey(9988, "001") }
        assertEquals(9 * 60, seat001.startMinute)
        assertEquals(13 * 60, seat001.endMinute)
        val seat002 = result.later.first { it.key == SeatKey(9988, "002") }
        assertEquals(10 * 60, seat002.startMinute)
        assertEquals(11 * 60, seat002.endMinute)
    }

    @Test
    fun `现在先验证当前半小时_当前不可约时不把下个时段标为现在`() {
        assertEquals(
            SeatNowClock.Resolution.StartAt(13 * 60 + 30),
            SeatNowClock.resolve(13 * 60 + 10) { true },
        )
        assertEquals(
            SeatNowClock.Resolution.NotBookable("当前半小时不可预约，请选择具体开始时间"),
            SeatNowClock.resolve(13 * 60 + 10) { it != 13 * 60 },
        )
        assertEquals(
            SeatNowClock.Resolution.StartAt(13 * 60),
            SeatNowClock.resolve(13 * 60) { true },
        )

        // 当前半小时整区都被占用：即使 13:30 之后有空位，也不能把下个时段标成「现在可坐」
        val busy = SeatAreas.require("north-1f-zhulao").seatNumbers.associateWith {
            listOf(MinuteRange(13 * 60, 13 * 60 + 30))
        }
        val result = SeatFiveAreaPlanner.planToday(
            TodayQueryRequest(
                date = date,
                endMinute = 15 * 60,
                areaIds = listOf("north-1f-zhulao"),
                nowMinute = 13 * 60 + 10,
            ),
            listOf(area("north-1f-zhulao", busy)),
        )
        assertNotNull(result.nowNotBookableReason)
        assertTrue(result.full.isEmpty())
        assertTrue(result.partial.isEmpty())
        assertTrue(result.later.isEmpty())
    }

    @Test
    fun `一个区域未知时不计入空位且保留其他区域结果`() {
        val garden = area("north-1f-zhulao", emptyMap())
        val unknown = AreaDayAvailability.Unknown(
            "north-2f-arc",
            date,
            AreaUnknownReason.TRANSPORT_FAILED,
            "连接超时",
        )
        val result = SeatFiveAreaPlanner.planToday(
            TodayQueryRequest(
                date = date,
                startMinute = 8 * 60,
                endMinute = 10 * 60,
                areaIds = listOf("north-1f-zhulao", "north-2f-arc"),
            ),
            listOf(garden, unknown),
        )
        assertEquals(listOf("north-1f-zhulao"), result.knownAreas)
        assertEquals(1, result.unknownAreas.size)
        assertEquals("north-2f-arc", result.unknownAreas.single().areaId)
        assertTrue(result.all.all { it.key.roomId == 11107 })
    }

    @Test
    fun `验收示例_首选南馆B399只有5小时而圆弧128全程8小时则订圆弧`() {
        val southB = area(
            "south-2f-b",
            mapOf(
                "399" to listOf(
                    MinuteRange(8 * 60, 10 * 60),
                    MinuteRange(13 * 60, 16 * 60),
                ),
            ),
        )
        val arc = area("north-2f-arc", emptyMap())
        val candidates = listOf(SeatKey(12611, "399"), SeatKey(9988, "128"))
        val outcome = SeatFiveAreaPlanner.planReservation(
            date = date,
            studyPeriod = StudyPeriod(8 * 60, 16 * 60),
            candidates = candidates,
            availabilities = listOf(southB, arc),
        )
        val planned = assertInstanceOf(ReservationPlanOutcome.Planned::class.java, outcome)
        assertEquals(SeatKey(9988, "128"), planned.chosen)
        assertTrue(planned.fullCover)
        assertEquals(listOf(8 * 60 to 14 * 60, 14 * 60 to 16 * 60), planned.plan.segments.map { it.startMinute to it.endMinute })
    }

    @Test
    fun `验收示例_连廊056与南馆A056全程按跨区列表顺序选择且切换重启不变`() {
        val avail = listOf(area("corridor-2f", emptyMap()), area("south-2f-a", emptyMap()))
        val first = listOf(SeatKey(12610, "056"), SeatKey(12605, "056"))
        val second = listOf(SeatKey(12605, "056"), SeatKey(12610, "056"))

        val p1 = assertInstanceOf(
            ReservationPlanOutcome.Planned::class.java,
            SeatFiveAreaPlanner.planReservation(date, StudyPeriod(8 * 60, 12 * 60), first, avail),
        )
        val p2 = assertInstanceOf(
            ReservationPlanOutcome.Planned::class.java,
            SeatFiveAreaPlanner.planReservation(date, StudyPeriod(8 * 60, 12 * 60), second, avail),
        )
        assertEquals(SeatKey(12610, "056"), p1.chosen)
        assertEquals(SeatKey(12605, "056"), p2.chosen)
    }

    @Test
    fun `每段最多6小时且额度不足提前显示缺口`() {
        val arc = area("north-2f-arc", emptyMap())
        val candidate = listOf(SeatKey(9988, "001"))
        val full = assertInstanceOf(
            ReservationPlanOutcome.Planned::class.java,
            SeatFiveAreaPlanner.planReservation(date, StudyPeriod(8 * 60, 18 * 60), candidate, listOf(arc)),
        )
        assertEquals(2, full.plan.segments.size)
        assertEquals(6 * 60, full.plan.segments.first().durationMinutes)

        val limited = assertInstanceOf(
            ReservationPlanOutcome.Planned::class.java,
            SeatFiveAreaPlanner.planReservation(
                date, StudyPeriod(8 * 60, 18 * 60), candidate, listOf(arc), existingReservedCount = 3,
            ),
        )
        assertEquals(1, limited.plan.segments.size)
        assertFalse(limited.fullCover)
        assertTrue(limited.plan.uncovered.any {
            it.reason == UncoveredReason.OVER_SEGMENT_LIMIT && it.startMinute == 14 * 60 && it.endMinute == 18 * 60
        })

        val exhausted = assertInstanceOf(
            ReservationPlanOutcome.Planned::class.java,
            SeatFiveAreaPlanner.planReservation(
                date, StudyPeriod(8 * 60, 18 * 60), candidate, listOf(arc), existingReservedCount = 4,
            ),
        )
        assertTrue(exhausted.plan.segments.isEmpty())
        assertEquals(0, exhausted.remainingQuota)
        assertTrue(exhausted.plan.uncovered.any { it.reason == UncoveredReason.OVER_SEGMENT_LIMIT })
    }

    private fun area(id: String, used: Map<String, List<MinuteRange>>): AreaDayAvailability.Known {
        val area = SeatAreas.require(id)
        return AreaDayAvailability.Known(
            areaId = area.id,
            date = date,
            roomId = area.roomId,
            seatUsed = used,
        )
    }

    // ------------------------------------------------------------------
    // room/info 解析与未知状态
    // ------------------------------------------------------------------

    private val zone: ZoneId = SeatRules.SHANGHAI_ZONE
    private val dayStartMs: Long = date.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun roomInfoJson(
        day: String = date.toString(),
        isOpen: Int = 0,
        attributes: String = "[]",
        usedMap: String = "{}",
    ): String = """
        {"success":true,"data":{
          "seatRoom":{"id":9988,"capacity":312,"isOpen":$isOpen,"day":"$day"},
          "seatConfig":{"timeUnit":30,"reserveDuration":6},
          "seatAttributes":$attributes,
          "groupedReservesMap":$usedMap
        }}
    """.trimIndent()

    @Test
    fun `roomInfo解析毫秒占用区间_缺字段日期不符坏条目都判未知`() {
        val start = dayStartMs + (10 * 60) * 60_000L
        val end = dayStartMs + (11 * 60) * 60_000L
        val ok = SeatJsonParser.parseRoomInfo(
            roomInfoJson(usedMap = """{"002":[{"startTime":$start,"endTime":$end}]}"""),
            roomId = 9988,
            date = date,
        )
        val known = assertInstanceOf(SeatJsonParser.RoomInfoParse.Ok::class.java, ok).availability
        assertEquals(listOf(MinuteRange(10 * 60, 11 * 60)), known.seatUsed["002"])
        assertFalse(known.isFree("002", 10 * 60, 10 * 60 + 30))
        assertTrue(known.isFree("001", 10 * 60, 11 * 60))

        val missingMap = """{"success":true,"data":{"seatRoom":{"id":9988,"capacity":312,"isOpen":0},
            "seatConfig":{"timeUnit":30},"seatAttributes":[]}}"""
        val missing = assertInstanceOf(
            SeatJsonParser.RoomInfoParse.Unknown::class.java,
            SeatJsonParser.parseRoomInfo(missingMap, 9988, date),
        )
        assertEquals(AreaUnknownReason.OCCUPANCY_NOT_READY, missing.reason)

        val wrongDate = assertInstanceOf(
            SeatJsonParser.RoomInfoParse.Unknown::class.java,
            SeatJsonParser.parseRoomInfo(roomInfoJson(day = "2026-12-28"), 9988, date),
        )
        assertEquals(AreaUnknownReason.DATE_MISMATCH, wrongDate.reason)

        val badEntry = assertInstanceOf(
            SeatJsonParser.RoomInfoParse.Unknown::class.java,
            SeatJsonParser.parseRoomInfo(roomInfoJson(usedMap = """{"002":[{"startTime":"x"}]}"""), 9988, date),
        )
        assertEquals(AreaUnknownReason.MISSING_FIELD, badEntry.reason)
    }

    @Test
    fun `roomInfo关闭或不可预约标签都不可用且登录失效单独分类`() {
        val closed = assertInstanceOf(
            SeatJsonParser.RoomInfoParse.Ok::class.java,
            SeatJsonParser.parseRoomInfo(roomInfoJson(isOpen = 1), 9988, date),
        ).availability
        assertTrue(closed.closed)
        assertFalse(closed.isFree("001", 8 * 60, 9 * 60))

        val attr = assertInstanceOf(
            SeatJsonParser.RoomInfoParse.Ok::class.java,
            SeatJsonParser.parseRoomInfo(
                roomInfoJson(attributes = """[{"seatNum":"001","isReserve":0}]"""),
                9988,
                date,
            ),
        ).availability
        assertTrue("001" in attr.unusableSeats)
        assertFalse(attr.isFree("001", 8 * 60, 9 * 60))
        assertTrue(attr.isFree("002", 8 * 60, 9 * 60))

        val expired = assertInstanceOf(
            SeatJsonParser.RoomInfoParse.SessionExpired::class.java,
            SeatJsonParser.parseRoomInfo("""{"code":"401","msg":"未登录"}""", 9988, date),
        )
        assertTrue(expired.message.isNotBlank())
    }

    @Test
    fun `只读适配器用整房POST且无Cookie时不发请求`() = runTest {
        var postedUrl = ""
        var postedBody = ""
        val postedResult = ChaoxingSeatReadAdapter(
            cookieHeader = { "sess=test" },
            httpGet = { _, _ -> error("不应调用逐座 GET") },
            httpPost = { url, body, _ ->
                postedUrl = url
                postedBody = body
                SeatHttpResponse(200, roomInfoJson())
            },
        ).readAreaDay(SeatAreaDayRequest(9988, date))
        val posted = assertInstanceOf(RoomDayReadResult.Known::class.java, postedResult)
        assertTrue(postedUrl.endsWith("/data/apps/seat/room/info"))
        assertTrue(postedBody.contains("id=9988"))
        assertTrue(postedBody.contains("toDay=$date"))
        assertTrue(postedBody.contains("queryReserve=true"))
        assertEquals("north-2f-arc", posted.availability.areaId)

        var postCalls = 0
        val noCookie = ChaoxingSeatReadAdapter(
            cookieHeader = { null },
            httpGet = { _, _ -> error("no") },
            httpPost = { _, _, _ -> postCalls++; SeatHttpResponse(200, roomInfoJson()) },
        ).readAreaDay(SeatAreaDayRequest(9988, date))
        val unknown = assertInstanceOf(RoomDayReadResult.Unknown::class.java, noCookie)
        assertEquals(AreaUnknownReason.SESSION_EXPIRED, unknown.availability.reason)
        assertEquals(0, postCalls)
    }

    // ------------------------------------------------------------------
    // 自动预约 / 确认提交：部分成功、未知不重提、并发锁
    // ------------------------------------------------------------------

    private class MemoryPrefs(initial: String? = null) : SeatPreferencesPort {
        var raw: String? = initial
        override fun readRaw(): String? = raw
        override fun writeRaw(raw: String) { this.raw = raw }
        override fun clear() { raw = null }
    }

    private class MemoryLedger : SeatLedgerPort {
        val map = mutableMapOf<LocalDate, String>()
        override fun readRaw(date: LocalDate): String? = map[date]
        override fun writeRaw(date: LocalDate, raw: String) { map[date] = raw }
        fun load(date: LocalDate): SeatLedgerRecord? =
            (SeatLedgerCodec.decode(map[date]) as? SeatLedgerLoad.Loaded)?.record
    }

    private class FakeReadPort : SeatReadPort {
        var areaResults: (Int) -> RoomDayReadResult = { roomId ->
            val area = SeatAreas.requireByRoomId(roomId)
            RoomDayReadResult.Known(
                AreaDayAvailability.Known(area.id, LocalDate.of(2026, 12, 29), roomId),
            )
        }
        var gate: CompletableDeferred<Unit>? = null
        var areaReads = 0
        var reservationResult: SeatReservationsResult? = null
        var quotaResult: SeatReservationsResult? = null
        override suspend fun reservationsForQuota(date: LocalDate): SeatReservationsResult =
            quotaResult ?: SeatReservationsResult.Success(date, emptyList())
        override suspend fun readAreaDay(request: SeatAreaDayRequest): RoomDayReadResult {
            areaReads += 1
            gate?.await()
            return areaResults(request.roomId)
        }
        override suspend fun readDay(request: SeatDayRequest): SeatReadResult =
            SeatReadResult.TransportFailed("unexpected readDay")
        override suspend fun myReservations(date: LocalDate): SeatReservationsResult =
            reservationResult ?: SeatReservationsResult.Success(date, emptyList())
    }

    private class FakeWritePort : SeatWritePort {
        val reserveCalls = mutableListOf<ReservationSegment>()
        val reserveResults = ArrayDeque<SeatWriteResult>()
        override suspend fun reserve(segment: ReservationSegment): SeatWriteResult {
            reserveCalls += segment
            return reserveResults.removeFirstOrNull() ?: SeatWriteResult.Ok("R-${reserveCalls.size}")
        }
        override suspend fun cancel(reserveId: String): SeatWriteResult = SeatWriteResult.Ok(null)
        override suspend fun checkIn(segment: ReservationSegment): SeatWriteResult = SeatWriteResult.Ok(null)
        override suspend fun checkOut(segment: ReservationSegment): SeatWriteResult = SeatWriteResult.Ok(null)
    }

    private class RecordingNotifier : SeatNotifier {
        val notifications = mutableListOf<SeatNotification>()
        override suspend fun notify(notification: SeatNotification) { notifications += notification }
    }

    private fun globalPrefs(
        enabled: Boolean = true,
        candidates: List<SeatKey> = listOf(SeatKey(9988, "128")),
        start: Int = 8 * 60,
        end: Int = 18 * 60,
    ): String = SeatPreferencesCodec.encode(
        SeatPreferences(
            enabled = enabled,
            candidateSeats = emptyList(),
            studyPeriod = StudyPeriod(start, end),
            candidates = candidates,
        ),
    )

    private fun automationKit(
        prefs: String = globalPrefs(),
        read: FakeReadPort = FakeReadPort(),
        write: FakeWritePort = FakeWritePort(),
        ledger: MemoryLedger = MemoryLedger(),
        notifier: RecordingNotifier = RecordingNotifier(),
    ) = Triple(
        DefaultSeatAutomation(
            preferencesPort = MemoryPrefs(prefs),
            readPort = read,
            writePort = write,
            ledgerPort = ledger,
            notifier = notifier,
            clock = { LocalDateTime.of(2026, 12, 28, 18, 0, 0) },
        ),
        write to ledger,
        notifier,
    )

    @Test
    fun `18点占用表尚未返回时保持未知并在窗口内重新查询`() = runTest {
        val start = LocalDateTime.of(2026, 12, 28, 18, 0, 0)
        var now = start
        var queries = 0
        val missing = """{"success":true,"data":{"seatRoom":{"id":9988,"capacity":312,"isOpen":0},"seatConfig":{"timeUnit":30},"seatAttributes":[]}}"""
        val actual = ChaoxingSeatReadAdapter(
            cookieHeader = { "test-fixture" },
            httpGet = { _, _ -> SeatHttpResponse(500) },
            httpPost = { _, _, _ ->
                queries++
                SeatHttpResponse(200, if (queries == 1) missing else roomInfoJson())
            }, clock = { now },
        )
        val read = object : SeatReadPort by FakeReadPort() {
            override suspend fun readAreaDay(request: SeatAreaDayRequest) = actual.readAreaDay(request)
        }
        val write = FakeWritePort()
        val notifier = RecordingNotifier()
        val automation = DefaultSeatAutomation(
            preferencesPort = MemoryPrefs(globalPrefs(end = 12 * 60)),
            readPort = read, writePort = write, ledgerPort = MemoryLedger(), notifier = notifier,
            clock = { now }, sleeper = { now = now.plusNanos(it * 1_000_000L) },
        )
        val outcome = automation.runBooking(start)
        assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertTrue(queries >= 3)
        assertTrue(now > start)
        assertEquals(1, write.reserveCalls.size)
    }

    @Test
    fun `缺占用表到截止仍失败且不提交_之后手动确认可替换未预约计划`() = runTest {
        val start = LocalDateTime.of(2026, 12, 28, 18, 2, 59)
        var now = start
        var missing = true
        var queries = 0
        val actual = ChaoxingSeatReadAdapter(cookieHeader = { "test-fixture" },
            httpGet = { _, _ -> SeatHttpResponse(500) }, httpPost = { _, _, _ ->
                queries++
                SeatHttpResponse(200, roomInfoJson(usedMap = if (missing) "null" else "{}"))
            }, clock = { now })
        val read = object : SeatReadPort by FakeReadPort() {
            override suspend fun readAreaDay(request: SeatAreaDayRequest) = actual.readAreaDay(request)
        }
        val write = FakeWritePort()
        val ledger = MemoryLedger()
        val notifier = RecordingNotifier()
        val automation = DefaultSeatAutomation(preferencesPort = MemoryPrefs(globalPrefs(end = 12 * 60)), readPort = read,
            writePort = write, ledgerPort = ledger, notifier = notifier, clock = { now }, sleeper = { now = now.plusNanos(it * 1_000_000L) })
        assertInstanceOf(BookingRunOutcome.QueryFailed::class.java, automation.runBooking(start))
        assertTrue(write.reserveCalls.isEmpty())
        assertEquals(2, queries)
        assertEquals(start.plusSeconds(1), now)
        missing = false
        val key = SeatKey(9988, "128")
        val plan = DayPlan(date, key.area.room, key.seatNum, StudyPeriod(480, 720),
            listOf(ReservationSegment(date, key.area.room, key.seatNum, 480, 720)), emptyList())
        assertInstanceOf(BookingRunOutcome.Planned::class.java, automation.submitConfirmedPlan(plan, now))
        assertEquals(listOf(date), write.reserveCalls.map { it.date })
    }

    @Test
    fun `验收示例_第二段失败保留首段且不显示全程成功`() = runTest {
        val write = FakeWritePort().apply {
            reserveResults += SeatWriteResult.Ok("R-1")
            reserveResults += SeatWriteResult.BusinessError(null, "系统繁忙，请稍后再试")
        }
        val ledger = MemoryLedger()
        val (automation, _, notifier) = automationKit(write = write, ledger = ledger)
        val outcome = automation.runBooking(LocalDateTime.of(2026, 12, 28, 18, 0, 0))
        val planned = assertInstanceOf(BookingRunOutcome.Planned::class.java, outcome)
        assertEquals(2, planned.plan.segments.size)
        assertEquals(SegmentStatus.RESERVED, planned.plan.segments[0].status)
        assertEquals(SegmentStatus.FAILED, planned.plan.segments[1].status)
        val record = ledger.load(LocalDate.of(2026, 12, 29))!!
        assertEquals(SeatLedgerRunStatus.PARTIAL, record.status)
        assertFalse(record.message.orEmpty().contains("全部"))
        assertEquals(SeatNotificationKind.PARTIAL, notifier.notifications.single().kind)
    }

    @Test
    fun `提交前复查未知时不提交且不重提`() = runTest {
        val read = FakeReadPort()
        var phase = 0
        read.areaResults = { roomId ->
            val area = SeatAreas.requireByRoomId(roomId)
            if (phase++ == 0) {
                RoomDayReadResult.Known(AreaDayAvailability.Known(area.id, LocalDate.of(2026, 12, 29), roomId))
            } else {
                RoomDayReadResult.Unknown(
                    AreaDayAvailability.Unknown(
                        area.id,
                        LocalDate.of(2026, 12, 29),
                        AreaUnknownReason.TRANSPORT_FAILED,
                        "复查超时",
                    ),
                )
            }
        }
        val write = FakeWritePort()
        val ledger = MemoryLedger()
        val (automation, _, _) = automationKit(read = read, write = write, ledger = ledger)
        val outcome = automation.runBooking(LocalDateTime.of(2026, 12, 28, 18, 0, 0))
        assertTrue(outcome is BookingRunOutcome.Planned)
        assertTrue(write.reserveCalls.isEmpty())
        val record = ledger.load(LocalDate.of(2026, 12, 29))!!
        assertEquals(SeatLedgerRunStatus.FAILED, record.status)
        assertTrue(record.segments.all { it.status == SegmentStatus.FAILED })
        assertTrue(record.segments.any { it.failureReason.orEmpty().contains("结果未知") })
    }

    @Test
    fun `并发重复提交被并发锁挡住`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val read = FakeReadPort().apply { this.gate = gate }
        val write = FakeWritePort()
        val ledger = MemoryLedger()
        val (automation, _, _) = automationKit(read = read, write = write, ledger = ledger)
        val first = async { automation.runBooking(LocalDateTime.of(2026, 12, 28, 18, 0, 0)) }
        // 等第一次进入读阶段后再发起第二次
        while (read.areaReads == 0) kotlinx.coroutines.yield()
        val second = automation.runBooking(LocalDateTime.of(2026, 12, 28, 18, 0, 0))
        assertEquals(BookingRunOutcome.AlreadyRunning, second)
        gate.complete(Unit)
        val done = first.await()
        assertTrue(done is BookingRunOutcome.Planned)
        assertEquals(2, write.reserveCalls.size)
    }

    @Test
    fun `用户确认提交成功后再次提交不重复下单`() = runTest {
        val read = FakeReadPort()
        val write = FakeWritePort()
        val ledger = MemoryLedger()
        val (automation, _, _) = automationKit(read = read, write = write, ledger = ledger)
        val plan = DayPlan(
            date = date,
            room = SeatRooms.NORTH_2F_ARC,
            seat = "128",
            studyPeriod = StudyPeriod(8 * 60, 16 * 60),
            segments = listOf(
                ReservationSegment(date, SeatRooms.NORTH_2F_ARC, "128", 8 * 60, 14 * 60),
                ReservationSegment(date, SeatRooms.NORTH_2F_ARC, "128", 14 * 60, 16 * 60),
            ),
            uncovered = emptyList(),
        )
        val first = automation.submitConfirmedPlan(plan, LocalDateTime.of(2026, 12, 29, 8, 0))
        assertTrue(first is BookingRunOutcome.Planned)
        assertEquals(2, write.reserveCalls.size)
        read.quotaResult = SeatReservationsResult.Success(date, ledger.load(date)!!.segments.map {
            SeatReservationRecord(it.reserveId, it.seat, it.startMinute, it.endMinute, date, SeatReservationRecord.STATUS_PENDING, it.room.id)
        })
        val second = automation.submitConfirmedPlan(plan, LocalDateTime.of(2026, 12, 29, 8, 1))
        assertTrue(second is BookingRunOutcome.Planned)
        assertEquals(2, write.reserveCalls.size)
        assertEquals(SeatLedgerRunStatus.SUCCESS, ledger.load(date)!!.status)
    }

    private fun manualPlan(
        room: SeatRoom = SeatRooms.NORTH_2F_ARC,
        seat: String = "128",
        start: Int = 8 * 60,
        end: Int = 12 * 60,
    ): DayPlan = DayPlan(
        date, room, seat, StudyPeriod(start, end),
        listOf(ReservationSegment(date, room, seat, start, end)), emptyList(),
    )

    @Test
    fun `明确失败后重新确认同一座位和时段会真正复查提交而不是返回旧失败`() = runTest {
        val read = FakeReadPort()
        val write = FakeWritePort().apply {
            reserveResults += SeatWriteResult.BusinessError(null, "系统暂时繁忙")
            reserveResults += SeatWriteResult.Ok("R-retry")
        }
        val ledger = MemoryLedger()
        val (automation, _, _) = automationKit(read = read, write = write, ledger = ledger)
        val plan = manualPlan()
        val now = LocalDateTime.of(2026, 12, 29, 7, 30)
        val first = assertInstanceOf(BookingRunOutcome.Planned::class.java, automation.submitConfirmedPlan(plan, now))
        assertEquals(SegmentStatus.FAILED, first.plan.segments.single().status)
        assertTrue(ledger.load(date)!!.completed)
        val again = assertInstanceOf(BookingRunOutcome.Planned::class.java, automation.submitConfirmedPlan(plan, now.plusMinutes(1)))
        assertEquals(SegmentStatus.RESERVED, again.plan.segments.single().status)
        assertEquals("R-retry", again.plan.segments.single().reserveId)
        assertTrue(again.plan.uncovered.isEmpty())
        assertEquals(2, read.areaReads)
        assertEquals(2, write.reserveCalls.size)
        val saved = ledger.load(date)!!
        assertEquals(SeatLedgerRunStatus.SUCCESS, saved.status)
        assertTrue(saved.attempts.any { it.outcome == SeatAttemptOutcome.BUSINESS_REJECTED })
        assertTrue(saved.attempts.any { it.outcome == SeatAttemptOutcome.SUBMITTED })
    }

    @Test
    fun `提交前复查失败后重选另一座位不重发旧计划且额度未知时不执行新计划`() = runTest {
        val read = FakeReadPort().apply {
            areaResults = { roomId ->
                val area = SeatAreas.requireByRoomId(roomId)
                RoomDayReadResult.Known(AreaDayAvailability.Known(area.id, date, roomId, closed = true))
            }
        }
        val write = FakeWritePort()
        val ledger = MemoryLedger()
        val (automation, _, _) = automationKit(read = read, write = write, ledger = ledger)
        val now = LocalDateTime.of(2026, 12, 29, 7, 30)
        val first = assertInstanceOf(BookingRunOutcome.Planned::class.java, automation.submitConfirmedPlan(manualPlan(), now))
        assertEquals(SegmentStatus.FAILED, first.plan.segments.single().status)
        assertTrue(write.reserveCalls.isEmpty())
        val failed = ledger.load(date)!!
        val alternative = manualPlan(room = SeatRooms.NAN_GUAN_2F_B, seat = "075", start = 9 * 60)
        read.quotaResult = SeatReservationsResult.TransportFailed("额度查询失败")
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, automation.submitConfirmedPlan(alternative, now.plusMinutes(1)))
        assertEquals(failed, ledger.load(date))
        assertTrue(write.reserveCalls.isEmpty())
        read.quotaResult = null
        read.areaResults = { roomId ->
            val area = SeatAreas.requireByRoomId(roomId)
            RoomDayReadResult.Known(AreaDayAvailability.Known(area.id, date, roomId))
        }
        val result = assertInstanceOf(BookingRunOutcome.Planned::class.java, automation.submitConfirmedPlan(alternative, now.plusMinutes(2)))
        assertEquals(SegmentStatus.RESERVED, result.plan.segments.single().status)
        assertEquals("075", result.plan.seat)
        assertEquals(listOf(SeatRooms.NAN_GUAN_2F_B.id to "075"), write.reserveCalls.map { it.room.id to it.seat })
    }

    @Test
    fun `风控拦截后的再次确认仍要求人工处理而不是绕过或返回普通失败`() = runTest {
        val read = FakeReadPort()
        val write = FakeWritePort().apply { reserveResults += SeatWriteResult.NeedsHuman(null, "请完成安全验证") }
        val ledger = MemoryLedger()
        val (automation, _, _) = automationKit(read = read, write = write, ledger = ledger)
        val now = LocalDateTime.of(2026, 12, 29, 7, 30)
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, automation.submitConfirmedPlan(manualPlan(), now))
        val blocked = ledger.load(date)!!
        assertTrue(blocked.completed)
        val again = assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java,
            automation.submitConfirmedPlan(manualPlan(seat = "129"), now.plusMinutes(1)))
        assertTrue(again.reason.contains("验证"))
        assertEquals(1, write.reserveCalls.size)
        assertEquals(blocked, ledger.load(date))
    }

    @Test
    fun `待核验预约不得因重新选择而被替换或拼入新的未授权时段`() = runTest {
        val read = FakeReadPort().apply { reservationResult = SeatReservationsResult.TransportFailed("核验网络错误") }
        val write = FakeWritePort().apply { reserveResults += SeatWriteResult.TransportFailed("提交网络错误") }
        val ledger = MemoryLedger()
        val (automation, _, _) = automationKit(read = read, write = write, ledger = ledger)
        val now = LocalDateTime.of(2026, 12, 29, 7, 30)
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, automation.submitConfirmedPlan(manualPlan(), now))
        val pending = ledger.load(date)!!
        assertEquals(SegmentStatus.RESERVED_UNVERIFIED, pending.segments.single().status)
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java,
            automation.submitConfirmedPlan(manualPlan(seat = "129"), now.plusMinutes(1)))
        assertEquals(1, write.reserveCalls.size)
        assertEquals(pending, ledger.load(date))
    }

    @Test
    fun `传输失败后列表不完整时不得根据空页重复提交`() = runTest {
        val read = FakeReadPort().apply { reservationResult = SeatReservationsResult.Success(date, emptyList(), completePage = false) }
        val write = FakeWritePort().apply { reserveResults += SeatWriteResult.TransportFailed("提交网络错误") }
        val ledger = MemoryLedger()
        val (automation, _, _) = automationKit(read = read, write = write, ledger = ledger)
        val now = LocalDateTime.of(2026, 12, 29, 7, 30)
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, automation.submitConfirmedPlan(manualPlan(), now))
        assertEquals(SegmentStatus.RESERVED_UNVERIFIED, ledger.load(date)!!.segments.single().status)
        assertEquals(1, write.reserveCalls.size)
    }

    @Test
    fun `今日找座返回稍后空闲与未知区域并统计已有预约额度`() = runTest {
        val pref = globalPrefs(candidates = listOf(SeatKey(9988, "128")))
        val port = MemoryPrefs(pref)
        val read = FakeReadPort()
        val ledger = MemoryLedger()
        val desk = DefaultSeatDesk(
            preferencesPort = port,
            readPort = read,
            session = object : ChaoxingSessionPort {
                override fun hasCookie(): Boolean = true
                override fun clear(): ChaoxingClearOutcome = ChaoxingClearOutcome.Clean
            },
            ledgerPort = ledger,
            clock = { LocalDateTime.of(2026, 12, 29, 8, 0) },
        )
        val outcome = desk.queryToday(
            TodayQueryRequest(
                date = date,
                startMinute = 8 * 60,
                endMinute = 12 * 60,
                areaIds = listOf("north-2f-arc"),
                nowMinute = null,
            ),
        )
        val evaluated = assertInstanceOf(SeatTodayQueryOutcome.Evaluated::class.java, outcome)
        assertTrue(evaluated.result.full.isNotEmpty())
        // 已收藏的 128 在同为全程时排第一
        assertEquals(SeatKey(9988, "128"), evaluated.result.full.first().key)
        assertTrue(evaluated.result.full.first().favorite)
    }

    private fun manualDesk(read: FakeReadPort, write: FakeWritePort, ledger: MemoryLedger) = DefaultSeatDesk(
        MemoryPrefs(globalPrefs()), read, object : ChaoxingSessionPort {
            override fun hasCookie() = true
            override fun clear() = ChaoxingClearOutcome.Clean
        }, ledger, clock = { date.atTime(9, 56) }, writePort = write,
    )

    @Test
    fun `from public manual desk keep morning receipt and add two independent evening slots without duplicate writes`() = runTest {
        val read = FakeReadPort()
        val write = FakeWritePort()
        val ledger = MemoryLedger()
        val desk = manualDesk(read, write, ledger)
        val now = date.atTime(9, 56)
        val plans = listOf(manualPlan(start = 630, end = 840), manualPlan(seat = "129", start = 960, end = 1200),
            manualPlan(seat = "130", start = 1200, end = 1350))
        for (plan in plans) {
            val forecast = desk.queryToday(TodayQueryRequest(date, plan.studyPeriod.endMinute, plan.studyPeriod.startMinute))
            assertInstanceOf(SeatTodayQueryOutcome.Evaluated::class.java, forecast)
            val booked = assertInstanceOf(BookingRunOutcome.Planned::class.java, desk.submitConfirmedPlan(plan, now))
            assertEquals(plan.segments.map { it.startMinute }, booked.plan.segments.map { it.startMinute })
            assertTrue(booked.plan.segments.all { it.status == SegmentStatus.RESERVED })
        }
        assertEquals(3, write.reserveCalls.size)
        assertEquals(listOf(630,960,1200), ledger.load(date)!!.segments.map { it.startMinute })
        read.quotaResult = SeatReservationsResult.Success(date, ledger.load(date)!!.segments.map {
            SeatReservationRecord(it.reserveId, it.seat, it.startMinute, it.endMinute, date, SeatReservationRecord.STATUS_PENDING, it.room.id)
        })
        assertInstanceOf(BookingRunOutcome.Planned::class.java, desk.submitConfirmedPlan(plans.last(), now.plusMinutes(1)))
        assertEquals(3, write.reserveCalls.size)
        val overlap = manualPlan(seat = "131", start = 810, end = 930)
        assertInstanceOf(SeatTodayQueryOutcome.Failed::class.java, desk.queryToday(TodayQueryRequest(date, 930, 810)))
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, desk.submitConfirmedPlan(overlap, now))
        assertEquals(3, write.reserveCalls.size)
    }

    @Test
    fun `failed add returns only its failure and preserves prior attendance and receipts`() = runTest {
        val read = FakeReadPort(); val write = FakeWritePort(); val ledger = MemoryLedger()
        val desk = manualDesk(read, write, ledger); val now = date.atTime(9,56)
        val morning = manualPlan(start=630,end=840)
        desk.submitConfirmedPlan(morning, now)
        val keep = SeatAttendanceRecord(date, morning.seat, 630, 840, roomId = morning.room.id)
        val saved = ledger.load(date)!!.let { it.copy(attendance = listOf(keep)) }
        ledger.writeRaw(date,SeatLedgerCodec.encode(saved))
        // A local receipt alone no longer proves this duplicate is still effective at school.
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java,desk.submitConfirmedPlan(morning, now))
        assertEquals(1,write.reserveCalls.size)
        write.reserveResults += SeatWriteResult.BusinessError(null,"本次时段不可预约")
        val evening = manualPlan(seat="129",start=960,end=1200)
        val result = assertInstanceOf(BookingRunOutcome.Planned::class.java,desk.submitConfirmedPlan(evening, now))
        assertEquals(listOf(SegmentStatus.FAILED),result.plan.segments.map { it.status })
        val day = ledger.load(date)!!
        assertEquals(saved.segments.single(), day.segments.first())
        assertEquals(listOf(keep), day.attendance)
        assertEquals(2,write.reserveCalls.size)
        assertTrue(day.attempts.all { it.roomId != null })
    }

    @Test
    fun `official cancellation of 080 allows new room seat 077 without replaying old receipt`() = runTest {
        for (refreshAttendance in listOf(false, true)) for (rejectNew in listOf(false, true)) {
            val read = FakeReadPort(); val write = FakeWritePort(); val ledger = MemoryLedger()
            val desk = manualDesk(read, write, ledger); val now = date.atTime(9,56)
            val morning = manualPlan(seat="080",start=630,end=840)
            val first = assertInstanceOf(BookingRunOutcome.Planned::class.java,desk.submitConfirmedPlan(morning, now))
            val old = first.plan.segments.single()
            val cancelledAtSchool = SeatReservationRecord(old.reserveId,"080",630,840,date,
                SeatReservationRecord.STATUS_CANCELLED,old.room.id)
            val official = SeatReservationsResult.Success(date,listOf(cancelledAtSchool))
            read.quotaResult = official; read.reservationResult = official
            if (refreshAttendance) desk.refreshOfficialAttendance(date)
            assertEquals(if (refreshAttendance) SegmentStatus.CANCELLED else SegmentStatus.RESERVED,
                ledger.load(date)!!.segments.single().status)
            assertTrue(desk.loadReservationBook(date).activeSegments(date, 596).isEmpty())
            assertEquals(SeatRules.MAX_SIMULTANEOUS_RESERVATIONS, desk.loadReservationBook(date).remainingQuota(date))
            val evening = manualPlan(room = SeatRooms.NAN_GUAN_2F_B,seat="077",start=1020,end=1260)
            val result = assertInstanceOf(SeatTodayQueryOutcome.Evaluated::class.java,
                desk.queryToday(TodayQueryRequest(date,1260,1020)))
            assertTrue(result.result.full.any { it.key.roomId == evening.room.id && it.key.seatNum == "077" })
            if (rejectNew) write.reserveResults += SeatWriteResult.BusinessError(null,"校方不可预约")
            val next = assertInstanceOf(BookingRunOutcome.Planned::class.java,desk.submitConfirmedPlan(evening, now))
            assertEquals(2,write.reserveCalls.size)
            val requested = next.plan.segments.single()
            assertEquals("077", requested.seat)
            assertEquals(evening.room.id, requested.room.id)
            assertEquals(1020,requested.startMinute)
            assertEquals(1260,requested.endMinute)
            assertEquals(if (rejectNew) SegmentStatus.FAILED else SegmentStatus.RESERVED, requested.status)
            assertEquals(if (rejectNew) null else "R-2",requested.reserveId)
            val after = ledger.load(date)!!.segments
            assertEquals(listOf("080","077"),after.map { it.seat })
            assertEquals(old.reserveId,after.first().reserveId)
            assertTrue(desk.loadReservationBook(date).activeSegments(date,596).none { it.seat == "080" })
        }
    }

    @Test
    fun `external booking conflicts reject even on other seats and fresh official change at confirmation stops write`() = runTest {
        val read = FakeReadPort()
        val write = FakeWritePort()
        val desk = manualDesk(read, write, MemoryLedger())
        val row = SeatReservationRecord("outside", "081", 630, 840, date, SeatReservationRecord.STATUS_PENDING, 9988)
        read.quotaResult = SeatReservationsResult.Success(date, listOf(row))
        assertInstanceOf(SeatTodayQueryOutcome.Failed::class.java, desk.queryToday(TodayQueryRequest(date, 930, 810)))
        val ok = assertInstanceOf(SeatTodayQueryOutcome.Evaluated::class.java, desk.queryToday(TodayQueryRequest(date, 960, 840)))
        assertEquals(1, ok.result.existingReservedCount)
        read.quotaResult = SeatReservationsResult.Success(date, listOf(row, row.copy(reserveId = "late", startMinute = 930, endMinute = 990)))
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, desk.submitConfirmedPlan(manualPlan(start = 840, end = 960),date.atTime(9,56)))
        read.quotaResult = SeatReservationsResult.Success(date, emptyList(), completePage = false)
        val browse = assertInstanceOf(SeatTodayQueryOutcome.Evaluated::class.java, desk.queryToday(TodayQueryRequest(date, 1200, 960)))
        assertTrue(browse.result.all.isNotEmpty())
        assertTrue(browse.result.accountCheckIssue != null)
        assertTrue(browse.result.all.all { it.segments.isEmpty() })
        assertInstanceOf(BookingRunOutcome.NeedsHuman::class.java, desk.submitConfirmedPlan(manualPlan(start = 960, end = 1200),date.atTime(9,56)))
        assertTrue(write.reserveCalls.isEmpty())
    }
}
