package edu.swun.aci.campus.rooms

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionEmptyRoomSourceTest {

    private val date = LocalDate.of(2026, 12, 9)
    private val slot = SlotRange(1, 2)
    private val query = EmptyRoomQuery(Campus.AIRPORT, date, slot)

    private class FakeSession(
        private val readiness: SiteReadiness = SiteReadiness.Ready,
        private val handler: (SiteRequest) -> SiteResponse = { SiteResponse.Ok(200, null, null) },
    ) : CampusSession {
        val requests = mutableListOf<SiteRequest>()
        override suspend fun ensure(site: CampusSite): SiteReadiness = readiness
        override suspend fun call(site: CampusSite, request: SiteRequest): SiteResponse {
            requests.add(request)
            return handler(request)
        }
    }

    @Test
    fun `paginates and parses buildings and rooms into Fresh board`() = runBlocking {
        val page1 = Json.parseToJsonElement(
            """{"totalPage":2,"items":[{"cdmc":"BX-101","lh":"博学楼","xqmc":"航空港校区"},{"cdmc":"BX-202","lh":"博学楼","xqmc":"航空港校区"}]}""",
        ).jsonObject
        val page2 = Json.parseToJsonElement(
            """{"totalPage":2,"items":[{"cdmc":"MD-305","lh":"明德楼","xqmc":"航空港校区"}]}""",
        ).jsonObject

        var callCount = 0
        val session = FakeSession {
            callCount++
            if (callCount == 1) SiteResponse.Ok(200, page1, null) else SiteResponse.Ok(200, page2, null)
        }
        val source = SessionEmptyRoomSource(session, scrub = RedactedSummary::scrub, showCount = 2)
        val readout = CachedEmptyRoomsReadout(source, MemoryEmptyRoomCache())
        val now = Instant.parse("2026-12-09T02:00:00Z")

        val result = readout.emptyRooms(query, now)
        assertTrue(result is Readout.Fresh)
        val board = (result as Readout.Fresh).value
        assertEquals(3, board.roomCount)
        assertEquals(2, session.requests.size)
    }

    @Test
    fun `empty items returns Fresh empty board instead of Missing`() = runBlocking {
        val emptyJson = Json.parseToJsonElement("""{"totalPage":1,"items":[]}""").jsonObject
        val source = SessionEmptyRoomSource(
            FakeSession { SiteResponse.Ok(200, emptyJson, null) },
            scrub = RedactedSummary::scrub,
        )
        val readout = CachedEmptyRoomsReadout(source, MemoryEmptyRoomCache())
        val result = readout.emptyRooms(query, Instant.parse("2026-12-09T02:00:00Z"))
        assertTrue(result is Readout.Fresh)
        assertTrue((result as Readout.Fresh).value.isEmpty)
    }

    @Test
    fun `no credential maps to NotSynced and session expired maps to Failed SESSION`() = runBlocking {
        val notSyncedReadout = CachedEmptyRoomsReadout(
            SessionEmptyRoomSource(
                FakeSession(SiteReadiness.NeedsHuman(HumanReason.NO_CREDENTIAL, "none")),
                scrub = RedactedSummary::scrub,
            ),
            MemoryEmptyRoomCache(),
        )
        val missing = notSyncedReadout.emptyRooms(query, Instant.parse("2026-12-09T02:00:00Z"))
        assertEquals(Readout.Missing<EmptyRoomBoard>(ReadoutReason.NO_DATA), missing)

        val expiredReadout = CachedEmptyRoomsReadout(
            SessionEmptyRoomSource(
                FakeSession { SiteResponse.SessionExpired("expired") },
                scrub = RedactedSummary::scrub,
            ),
            MemoryEmptyRoomCache(),
        )
        val failed = expiredReadout.emptyRooms(query, Instant.parse("2026-12-09T02:00:00Z"))
        assertEquals(Readout.Failed<EmptyRoomBoard>(ReadoutReason.SESSION), failed)
    }

    @Test
    fun `stale cache preserved on transport failure and clock rollback handled safely`() = runBlocking {
        val pageJson = Json.parseToJsonElement(
            """{"totalPage":1,"items":[{"cdmc":"BX-101","lh":"博学楼","xqmc":"航空港校区"}]}""",
        ).jsonObject
        var shouldFail = false
        val source = SessionEmptyRoomSource(
            FakeSession {
                if (shouldFail) SiteResponse.TransportFailed("timeout") else SiteResponse.Ok(200, pageJson, null)
            },
            scrub = RedactedSummary::scrub,
        )
        val cache = MemoryEmptyRoomCache()
        val readout = CachedEmptyRoomsReadout(source, cache)
        val t0 = Instant.parse("2026-12-09T02:00:00Z")
        assertTrue(readout.emptyRooms(query, t0) is Readout.Fresh)

        // 时钟回拨（tRollback < t0）仍在 TTL 内且不崩溃
        val tRollback = t0.minusSeconds(60)
        assertTrue(readout.emptyRooms(query, tRollback) is Readout.Fresh)

        // 超过 TTL 且刷新失败时保留旧缓存并返回 Stale
        shouldFail = true
        val tStale = t0.plusSeconds(20 * 60)
        val stale = readout.emptyRooms(query, tStale)
        assertTrue(stale is Readout.Stale)
        assertEquals(1, (stale as Readout.Stale).value.roomCount)
    }

    @Test
    fun `redaction guard erases real session credentials with production scrubber`() = runBlocking {
        val leaked = "Cookie: JSESSIONID=" + "ABC123SECRET" +
            "; Authorization: Bearer " + "TOPSECRET999" +
            "; totpSecret=" + "JBSWY3DPEHPK3PXP"
        val source = SessionEmptyRoomSource(
            session = FakeSession { SiteResponse.TransportFailed(leaked) },
            scrub = RedactedSummary::scrub,
        )
        val fetch = source.fetch(query)
        assertTrue(fetch is EmptyRoomFetch.TransportFailed)
        val detail = (fetch as EmptyRoomFetch.TransportFailed).detail
        assertFalse(detail.contains("ABC123SECRET"))
        assertFalse(detail.contains("TOPSECRET999"))
        assertFalse(detail.contains("JBSWY3DPEHPK3PXP"))
        assertTrue(detail.contains(RedactedSummary.SESSION_PLACEHOLDER))
        assertTrue(detail.contains(RedactedSummary.TOKEN_PLACEHOLDER))
        assertTrue(detail.contains(RedactedSummary.TOTP_PLACEHOLDER))
    }

    @Test
    fun `academic year and term maps january to previous autumn and february to spring`() {
        assertEquals("2026" to "3", SessionEmptyRoomSource.academicYearAndTerm(LocalDate.of(2027, 1, 10)))
        assertEquals("2026" to "3", SessionEmptyRoomSource.academicYearAndTerm(LocalDate.of(2026, 12, 9)))
        assertEquals("2026" to "3", SessionEmptyRoomSource.academicYearAndTerm(LocalDate.of(2026, 8, 31)))
        assertEquals("2025" to "12", SessionEmptyRoomSource.academicYearAndTerm(LocalDate.of(2026, 2, 23)))
        assertEquals("2025" to "12", SessionEmptyRoomSource.academicYearAndTerm(LocalDate.of(2026, 7, 1)))
    }

    @Test
    fun `january query sends previous academic year and autumn term`() = runBlocking {
        val pageJson = Json.parseToJsonElement("""{"totalPage":1,"items":[]}""").jsonObject
        val session = FakeSession { SiteResponse.Ok(200, pageJson, null) }
        val source = SessionEmptyRoomSource(session, scrub = RedactedSummary::scrub)
        source.fetch(EmptyRoomQuery(Campus.AIRPORT, LocalDate.of(2027, 1, 10), slot))
        val fields = (session.requests.single().body as edu.swun.aci.signer.session.RequestBody.Form).fields
        assertEquals("2026", fields["xnm"])
        assertEquals("3", fields["xqm"])
    }
}
