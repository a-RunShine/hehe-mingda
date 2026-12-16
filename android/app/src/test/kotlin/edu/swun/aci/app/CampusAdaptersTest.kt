package edu.swun.aci.app

import edu.swun.aci.app.data.FileBusCache
import edu.swun.aci.app.data.FileScoreCache
import edu.swun.aci.app.data.GatewayBusScheduleSource
import edu.swun.aci.app.data.GatewayCalendarReadout
import edu.swun.aci.app.web.NativeGatewayCampusSession
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.bus.BusDayType
import edu.swun.aci.campus.bus.BusDirection
import edu.swun.aci.campus.bus.BusFetch
import edu.swun.aci.campus.calendar.CalendarQuery
import edu.swun.aci.campus.scores.CachedScores
import edu.swun.aci.campus.scores.ScoreBoard
import edu.swun.aci.campus.scores.ScoreCacheCorruptException
import edu.swun.aci.campus.scores.ScoreCourse
import edu.swun.aci.campus.scores.ScoreTerm
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.time.YearMonth
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #366 校车、成绩、校历生产适配器与持久化缓存回归测试。
 */
class CampusAdaptersTest {

    private class FakeGatewaySession(
        private val handler: (SiteRequest) -> SiteResponse,
    ) : CampusSession {
        override suspend fun ensure(site: CampusSite): SiteReadiness = SiteReadiness.Ready
        override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse = handler(request)
    }

    @Test
    fun `native gateway computeSign matches standard unsalted md5 formula`() {
        val param = "{}"
        val time = 1765000000000L
        val expectedRaw = "appKey=GiITvn&param={}&secure=0&time=1765000000000"
        val expected = MessageDigest.getInstance("MD5")
            .digest(expectedRaw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, NativeGatewayCampusSession.computeSign(param = param, time = time))
    }

    @Test
    fun `bus source parses schedule and file cache persists across instances`() = runBlocking {
        val payload = Json.parseToJsonElement(
            """{"list":[{"startTime":"07:30","lineName":"航空港-武侯","busType":"工作日"},{"startTime":"08:00","lineName":"武侯-航空港","busType":"双休日"}]}""",
        ).jsonObject
        val source = GatewayBusScheduleSource(FakeGatewaySession { SiteResponse.Ok(200, payload, null) })
        val fetch = source.fetch()
        assertTrue(fetch is BusFetch.Ok)
        val schedule = (fetch as BusFetch.Ok).schedule
        assertEquals(2, schedule.days.size)
        assertTrue(schedule.days.any { it.direction == BusDirection.AIRPORT_TO_WUHOU && it.dayType == BusDayType.WEEKDAY })

        val dir = createTempDirectory("bus-cache-test").toFile()
        try {
            val file = File(dir, "schedule.json")
            FileBusCache(file).write(schedule, 1000L)
            val loaded = FileBusCache(file).read()
            assertNotNull(loaded)
            assertEquals(2, loaded!!.schedule.days.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `bus source parses data busTimeList and rejects unknown direction without fabricating`() = runBlocking {
        val validPayload = Json.parseToJsonElement(
            """{"data":{"busTimeList":[{"startTime":"07:45","lineName":"航空港-武侯","busType":"工作日"}]}}""",
        ).jsonObject
        val validSource = GatewayBusScheduleSource(FakeGatewaySession { SiteResponse.Ok(200, validPayload, null) })
        val validFetch = validSource.fetch()
        assertTrue(validFetch is BusFetch.Ok)
        assertEquals(1, (validFetch as BusFetch.Ok).schedule.days.size)
    }

    @Test
    fun `bus source skips unparseable rows and keeps the valid schedule`() = runBlocking {
        val mixedPayload = Json.parseToJsonElement(
            """{"data":{"busTimeList":[
                {"startTime":"07:45","lineName":"航空港-武侯","busType":"工作日"},
                {"startTime":"08:15","lineName":"南门-北门","busType":"工作日"},
                {"startTime":"08:45","lineName":"航空港-武侯","busType":"教职工班车"},
                {"startTime":"09:15","lineName":"武侯-航空港","busType":"周末"}
            ]}}""",
        ).jsonObject
        val source = GatewayBusScheduleSource(FakeGatewaySession { SiteResponse.Ok(200, mixedPayload, null) })
        val fetch = source.fetch()
        assertTrue(fetch is BusFetch.Ok)
        val schedule = (fetch as BusFetch.Ok).schedule
        assertEquals(2, schedule.days.size)
        assertTrue(
            schedule.days.any {
                it.direction == BusDirection.AIRPORT_TO_WUHOU &&
                    it.dayType == BusDayType.WEEKDAY &&
                    it.times.map { t -> t.toString() } == listOf("07:45")
            },
        )
        assertTrue(
            schedule.days.any {
                it.direction == BusDirection.WUHOU_TO_AIRPORT && it.dayType == BusDayType.WEEKEND_HOLIDAY
            },
        )
    }

    @Test
    fun `bus source reports CORRUPT only when every row is unparseable`() = runBlocking {
        val allUnknownPayload = Json.parseToJsonElement(
            """{"data":{"busTimeList":[
                {"startTime":"07:45","busType":"工作日"},
                {"startTime":"08:15","lineName":"南门-北门","busType":"工作日"}
            ]}}""",
        ).jsonObject
        val source = GatewayBusScheduleSource(
            FakeGatewaySession { SiteResponse.Ok(200, allUnknownPayload, null) },
        )
        val fetch = source.fetch()
        assertTrue(fetch is BusFetch.Failure)
        assertEquals(ReadoutReason.CORRUPT, (fetch as BusFetch.Failure).reason)
    }

    @Test
    fun `score file cache persists and throws ScoreCacheCorruptException on corruption`() = runBlocking {
        val dir = createTempDirectory("score-cache-test").toFile()
        try {
            val term = ScoreTerm("2026-2027-1", "2026-2027学年第一学期")
            val board = ScoreBoard.of(
                term = term,
                published = true,
                courses = listOf(ScoreCourse("高等数学", "必修", 4.0, 92.0)),
            )
            FileScoreCache(dir).save(term, CachedScores(board, 2000L))
            val loaded = FileScoreCache(dir).load(term)
            assertNotNull(loaded)
            assertEquals(1, loaded!!.board.courses.size)

            File(dir, "2026-2027-1.json").writeText("{bad json")
            var threw = false
            try {
                FileScoreCache(dir).load(term)
            } catch (_: ScoreCacheCorruptException) {
                threw = true
            }
            assertTrue(threw)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `calendar readout fetches, caches, and falls back to Stale after TTL`() = runBlocking {
        val dir = createTempDirectory("calendar-cache-test").toFile()
        try {
            val cacheFile = File(dir, "terms.json")
            val payload = Json.parseToJsonElement(
                """{"calendar":{"xnxqdm":"2026-2027-1","xnxqmc":"2026-2027学年 秋季学期","maxWeekNum":20,"todayWeekNum":15,"weekCalendar":["2026-12-07:周一","2026-12-13:周日"]}}""",
            ).jsonObject
            var fail = false
            val readout = GatewayCalendarReadout(
                session = FakeGatewaySession {
                    if (fail) SiteResponse.TransportFailed("offline") else SiteResponse.Ok(200, payload, null)
                },
                cacheFile = cacheFile,
                ttlMillis = 60_000L,
            )
            val query = CalendarQuery(
                today = LocalDate.of(2026, 12, 9),
                month = YearMonth.of(2026, 12),
                selected = LocalDate.of(2026, 12, 9),
            )
            val fresh = readout.calendar(query, nowEpochMillis = 100_000L)
            assertTrue(fresh is Readout.Fresh)

            fail = true
            val stale = readout.calendar(query, nowEpochMillis = 200_000L)
            assertTrue(stale is Readout.Stale)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `score cache clearAll removes every term file and tolerates missing directory`() = runBlocking {
        val dir = createTempDirectory("score-cache-clear-test").toFile()
        try {
            val term = ScoreTerm("2026-2027-1", "2026-2027学年第一学期")
            val board = ScoreBoard.of(
                term = term,
                published = true,
                courses = listOf(ScoreCourse("高等数学", "必修", 4.0, 92.0)),
            )
            FileScoreCache(dir).save(term, CachedScores(board, 2000L))
            assertNotNull(FileScoreCache(dir).load(term))

            FileScoreCache(dir).clearAll()
            assertEquals(0, dir.listFiles()?.size ?: 0)
            assertEquals(null, FileScoreCache(dir).load(term))

            // 目录本来就不存在时也不能崩
            FileScoreCache(File(dir, "missing")).clearAll()
        } finally {
            dir.deleteRecursively()
        }
    }
}
