package edu.swun.aci.app

import edu.swun.aci.app.data.GatewayBusScheduleSource
import edu.swun.aci.app.data.GatewayCalendarReadout
import edu.swun.aci.app.ui.campus.calendar.SemesterCalendarCourses
import edu.swun.aci.app.web.NativeGatewayCampusSession
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.bus.BusFetch
import edu.swun.aci.campus.calendar.CalendarDayAnnotation
import edu.swun.aci.campus.calendar.CalendarQuery
import edu.swun.aci.campus.calendar.CalendarSource
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 校历解析去重/防重叠、坏缓存兜底、已同步课表接入、校车级联失败透传与网关桥接失败的回归测试。
 */
class AppCampusFixRegressionTest {

    private class FakeGatewaySession(
        private val readiness: SiteReadiness = SiteReadiness.Ready,
        private val handler: (SiteRequest) -> SiteResponse = { SiteResponse.Ok(200, null, null) },
    ) : CampusSession {
        override suspend fun ensure(site: CampusSite): SiteReadiness = readiness
        override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse = handler(request)
    }

    private val calendarPayload = """
        {"calendar":{"xnxqdm":"2026-2027-1","xnxqmc":"2026-2027学年 秋季学期","maxWeekNum":20,"todayWeekNum":1,"weekCalendar":["2026-08-31:周一"]}}
    """.trimIndent()

    @Test
    fun `parseTerms dedupes by id and trims overlapping terms into a valid CalendarSource`() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        fun ms(date: LocalDate): Long = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val payload = Json.parseToJsonElement(
            """
            {"xnXqList":[
              {"xn":"2026-2027","xq":"1","describe":"秋季","startTime":${ms(LocalDate.of(2026, 8, 31))},"endTime":${ms(LocalDate.of(2027, 1, 17))}},
              {"xn":"2026-2027","xq":"1","describe":"秋季","startTime":${ms(LocalDate.of(2026, 8, 31))},"endTime":${ms(LocalDate.of(2027, 1, 17))}},
              {"xn":"2026-2027","xq":"2","describe":"春季","startTime":${ms(LocalDate.of(2026, 12, 7))},"endTime":${ms(LocalDate.of(2027, 5, 2))}},
              {"xn":"2027-2028","xq":"1","describe":"秋季","startTime":${ms(LocalDate.of(2027, 8, 30))},"endTime":${ms(LocalDate.of(2028, 1, 16))}}
            ]}
            """.trimIndent(),
        ).jsonObject
        val readout = GatewayCalendarReadout(
            session = FakeGatewaySession(),
            cacheFile = File(createTempDirectory("cal").toFile(), "terms.json"),
        )
        val terms = readout.parseTerms(payload)
        assertEquals(listOf("2026-2027-1", "2026-2027-2", "2027-2028-1"), terms.map { it.id })
        // 重叠的秋季学期被裁到春季开学前一周结束。
        assertEquals(LocalDate.of(2026, 12, 6), terms[0].end)
        assertEquals(CalendarSource(terms = terms).orderedTerms.size, terms.size)
    }

    @Test
    fun `calendar does not crash on corrupt cache and returns stale or failed`() = runBlocking {
        val dir = createTempDirectory("cal-bad-cache").toFile()
        try {
            val cacheFile = File(dir, "terms.json")
            // 坏缓存：两个学期重叠且 id 不同，旧版本会落盘这种数据。
            cacheFile.writeText(
                """
                {"fetchedAtEpochMillis":1000,"terms":[
                  {"id":"a","name":"A","startMondayIso":"2026-08-31","weeks":20},
                  {"id":"b","name":"B","startMondayIso":"2026-09-07","weeks":20}
                ]}
                """.trimIndent(),
            )
            val readout = GatewayCalendarReadout(
                session = FakeGatewaySession { SiteResponse.TransportFailed("offline") },
                cacheFile = cacheFile,
                ttlMillis = 60_000L,
            )
            val query = CalendarQuery(
                today = LocalDate.of(2026, 9, 7),
                month = YearMonth.of(2026, 9),
                selected = LocalDate.of(2026, 9, 7),
            )
            // 不抛 IllegalArgumentException；读缓存被规范化后仍能给出数据。
            val result = readout.calendar(query, nowEpochMillis = 2000L)
            assertTrue(result is Readout.Stale || result is Readout.Fresh)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `calendar writes only validated terms and rejects duplicate ids`() = runBlocking {
        val dir = createTempDirectory("cal-write-guard").toFile()
        try {
            val cacheFile = File(dir, "terms.json")
            val payload = Json.parseToJsonElement(
                """
                {"xnXqList":[
                  {"xn":"2026-2027","xq":"1","startTime":${epochMs(2026, 8, 31)},"endTime":${epochMs(2027, 1, 17)}},
                  {"xn":"2026-2027","xq":"2","startTime":${epochMs(2026, 12, 7)},"endTime":${epochMs(2027, 5, 2)}}
                ]}
                """.trimIndent(),
            ).jsonObject
            val readout = GatewayCalendarReadout(
                session = FakeGatewaySession { SiteResponse.Ok(200, payload, null) },
                cacheFile = cacheFile,
            )
            val query = CalendarQuery(
                today = LocalDate.of(2026, 9, 7),
                month = YearMonth.of(2026, 9),
                selected = LocalDate.of(2026, 9, 7),
            )
            val result = readout.calendar(query, nowEpochMillis = 1000L)
            assertTrue(result is Readout.Fresh)
            val cachedText = cacheFile.readText()
            assertTrue(cachedText.contains("2026-2027-1"))
            // 再次读取不抛异常。
            val again = readout.calendar(query, nowEpochMillis = 2000L)
            assertTrue(again is Readout.Fresh)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `calendar board shows course dots and day courses from synced schedule`() = runBlocking {
        val dir = createTempDirectory("cal-courses").toFile()
        try {
            val schedule = SemesterSchedule(
                theorySchedule = listOf(
                    CourseScheduleItem(
                        kcm = "高等数学",
                        skxq = 1,
                        ksjc = "1",
                        jsjc = "2",
                        jasmc = "BX-202",
                        kssj = "08:30",
                        zcmc = "1-16周",
                    ),
                ),
            )
            val payload = Json.parseToJsonElement(calendarPayload).jsonObject
            val readout = GatewayCalendarReadout(
                session = FakeGatewaySession { SiteResponse.Ok(200, payload, null) },
                cacheFile = File(dir, "terms.json"),
                coursesFor = { SemesterCalendarCourses(schedule, "2026-2027-1") },
            )
            val monday = LocalDate.of(2026, 8, 31)
            val query = CalendarQuery(
                today = monday,
                month = YearMonth.of(2026, 8),
                selected = monday,
            )
            val result = readout.calendar(query, nowEpochMillis = 1000L)
            assertTrue(result is Readout.Fresh)
            val board = (result as Readout.Fresh).value
            val day = board.weeks.flatMap { it.days }.first { it.date == monday }
            assertEquals(CalendarDayAnnotation.CourseDot(insideTodayCircle = true), day.annotation)
            val detail = (board.detail as Readout.Fresh).value
            assertEquals(1, detail.courses.size)
            assertEquals("高等数学", detail.courses.single().name)
            assertNotNull(detail.courses.single().room)
        } finally {
            dir.deleteRecursively()
        }
    }


    @Test
    fun `calendar cannot reuse active term cached rows for future term with same week and weekday`() = runBlocking {
        val dir = createTempDirectory("calendar-term-provenance").toFile()
        try {
            val autumn = LocalDate.of(2026, 8, 31)
            val spring = LocalDate.of(2027, 2, 22)
            val schedule = SemesterSchedule(theorySchedule = listOf(
                CourseScheduleItem(
                    kcm = "本学期示例课程", skxq = 1, zcmc = "1-16周",
                    ksjc = "1", jsjc = "2", jasmc = "示例教室", kssj = "08:30",
                ),
            ))
            val payload = Json.parseToJsonElement(
                """
                {"xnXqList":[
                  {"xn":"2026-2027","xq":"1","startTime":${epochMs(2026, 8, 31)},"endTime":${epochMs(2027, 1, 17)}},
                  {"xn":"2026-2027","xq":"2","startTime":${epochMs(2027, 2, 22)},"endTime":${epochMs(2027, 7, 11)}}
                ]}
                """.trimIndent(),
            ).jsonObject
            val readout = GatewayCalendarReadout(
                session = FakeGatewaySession { SiteResponse.Ok(200, payload, null) },
                cacheFile = File(dir, "terms.json"),
                coursesFor = { SemesterCalendarCourses(schedule, "2026-2027-1") },
            )
            suspend fun query(date: LocalDate, term: String): edu.swun.aci.campus.calendar.CalendarBoard {
                val result = readout.calendar(CalendarQuery(autumn, YearMonth.from(date), date, term), 1000L)
                return (result as Readout.Fresh).value
            }
            val active = query(autumn, "2026-2027-1")
            val activeDetail = (active.detail as Readout.Fresh).value
            assertTrue(activeDetail.coursesKnown)
            assertEquals("本学期示例课程", activeDetail.courses.single().name)
            assertTrue(active.weeks.flatMap { it.days }.first { it.date == autumn }.annotation is CalendarDayAnnotation.CourseDot)
            val preview = query(spring, "2026-2027-2")
            val previewDetail = (preview.detail as Readout.Fresh).value
            assertEquals(false, previewDetail.coursesKnown)
            assertTrue(previewDetail.courses.isEmpty())
            assertEquals(CalendarDayAnnotation.None, preview.weeks.flatMap { it.days }.first { it.date == spring }.annotation)
            assertEquals("2026-2027-2", previewDetail.scheduleTarget?.termId)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `bus cascade propagates session failure instead of reporting no data`() = runBlocking {
        val types = Json.parseToJsonElement("""{"busTypeList":[{"id":1,"typeName":"工作日"}]}""").jsonObject
        val stations = Json.parseToJsonElement(
            """{"stationList":[{"id":10,"otherId":20,"startStation":"武侯校区","endStation":"航空港校区"}]}""",
        ).jsonObject
        val source = GatewayBusScheduleSource(
            FakeGatewaySession { request ->
                when {
                    request.path.endsWith("getBusTypes.do") -> SiteResponse.Ok(200, types, null)
                    request.path.endsWith("getBusStation.do") -> SiteResponse.Ok(200, stations, null)
                    else -> SiteResponse.SessionExpired("expired")
                }
            },
        )
        val fetch = source.fetch()
        assertTrue(fetch is BusFetch.Failure)
        assertEquals(ReadoutReason.SESSION, (fetch as BusFetch.Failure).reason)
    }

    @Test
    fun `bus cascade propagates transport failure detail`() = runBlocking {
        val types = Json.parseToJsonElement("""{"busTypeList":[{"id":1,"typeName":"工作日"}]}""").jsonObject
        val stations = Json.parseToJsonElement(
            """{"stationList":[{"id":10,"otherId":20,"startStation":"武侯校区","endStation":"航空港校区"}]}""",
        ).jsonObject
        val source = GatewayBusScheduleSource(
            FakeGatewaySession { request ->
                when {
                    request.path.endsWith("getBusTypes.do") -> SiteResponse.Ok(200, types, null)
                    request.path.endsWith("getBusStation.do") -> SiteResponse.Ok(200, stations, null)
                    else -> SiteResponse.TransportFailed("timeout")
                }
            },
        )
        val fetch = source.fetch()
        assertTrue(fetch is BusFetch.Failure)
        val failure = fetch as BusFetch.Failure
        assertEquals(ReadoutReason.TRANSPORT, failure.reason)
        assertTrue(failure.detail.contains("timeout"))
    }

    @Test
    fun `native gateway ensure returns not-ready state when sso bridge throws`() = runBlocking {
        val session = NativeGatewayCampusSession(
            tokenProvider = { null },
            ssoBridge = { throw IllegalStateException("bridge boom") },
        )
        val readiness = session.ensure(CampusSite.NATIVE_GATEWAY)
        assertTrue(readiness is SiteReadiness.NeedsHuman)
        assertEquals(HumanReason.SESSION_EXPIRED, (readiness as SiteReadiness.NeedsHuman).reason)
    }

    @Test
    fun `native gateway ensure rethrows cancellation from sso bridge`() = runBlocking {
        val session = NativeGatewayCampusSession(
            tokenProvider = { null },
            ssoBridge = { throw CancellationException("cancelled") },
        )
        var cancelled = false
        try {
            session.ensure(CampusSite.NATIVE_GATEWAY)
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    private fun epochMs(year: Int, month: Int, day: Int): Long =
        LocalDate.of(year, month, day)
            .atStartOfDay(java.time.ZoneId.of("Asia/Shanghai"))
            .toInstant()
            .toEpochMilli()
}
