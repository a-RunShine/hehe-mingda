package edu.swun.aci.app.data

import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.bus.BusFetch
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayBusCompletenessTest {
    private class FixtureSession(private val handler: (SiteRequest) -> SiteResponse) : CampusSession {
        override suspend fun ensure(site: CampusSite) = SiteReadiness.Ready
        override suspend fun call(site: CampusSite, request: SiteRequest) = handler(request)
    }
    private fun ok(raw: String) = SiteResponse.Ok(200, Json.parseToJsonElement(raw).jsonObject, null)

    private fun cascade(secondDirection: SiteResponse): GatewayBusScheduleSource {
        var times = 0
        return GatewayBusScheduleSource(FixtureSession { request ->
            when (request.path) {
                GatewayBusScheduleSource.PATH_BUS_TYPES -> ok("""{"busTypeList":[{"id":1,"typeName":"工作日"}]}""")
                GatewayBusScheduleSource.PATH_BUS_STATION -> ok("""{"stationList":[{"id":10,"otherId":20,"startStation":"武侯校区","endStation":"航空港校区"}]}""")
                else -> if (++times == 1) ok("""{"busTimeList":[{"startTime":"08:00"}]}""") else secondDirection
            }
        })
    }

    @Test fun successfulOneDirectionCannotHideAnotherDirectionsSessionFailure() = runBlocking {
        val result = cascade(SiteResponse.SessionExpired("fixture")).fetch()
        assertEquals(ReadoutReason.SESSION, (result as BusFetch.Failure).reason)
    }

    @Test fun malformedDirectionListCannotBeCachedAsCompleteSchedule() = runBlocking {
        val result = cascade(ok("""{"other":[]}""")).fetch()
        assertEquals(ReadoutReason.CORRUPT, (result as BusFetch.Failure).reason)
    }

    @Test fun malformedKnownDirectionTimeCannotSilentlyDisappear() = runBlocking {
        val result = cascade(ok("""{"busTimeList":[{"unexpected":true}]}""")).fetch()
        assertEquals(ReadoutReason.CORRUPT, (result as BusFetch.Failure).reason)
    }

    @Test fun fallbackKnownRouteWithMissingTimeCannotUndercount() = runBlocking {
        val payload = ok("""{"list":[{"startTime":"08:00","lineName":"航空港-武侯","busType":"工作日"},{"lineName":"航空港-武侯","busType":"工作日"}]}""")
        val result = GatewayBusScheduleSource(FixtureSession { payload }).fetch()
        assertEquals(ReadoutReason.CORRUPT, (result as BusFetch.Failure).reason)
    }

    @Test fun unrelatedServiceCanStillBeFilteredAndRealEmptyResponseRemainsExplicitNoData() = runBlocking {
        val payload = ok("""{"list":[{"startTime":"08:00","lineName":"航空港-武侯","busType":"工作日"},{"startTime":"08:30","lineName":"南门-北门","busType":"工作日"},{"startTime":"09:00","lineName":"航空港-武侯","busType":"教职工班车"}]}""")
        val result = GatewayBusScheduleSource(FixtureSession { payload }).fetch() as BusFetch.Ok
        assertEquals(1, result.schedule.days.single().times.size)
        val empty = GatewayBusScheduleSource(FixtureSession { ok("""{"list":[]}""") }).fetch()
        assertTrue(empty is BusFetch.NoData)
    }
}
