package edu.swun.aci.app

import edu.swun.aci.app.data.ScheduleBrowsingSource
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SemesterSync
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ScheduleBrowsingSourceTest {
    private fun result(name: String) = SemesterSync.Outcome(
        SemesterSchedule(theorySchedule = listOf(CourseScheduleItem(kcm = name))), 20, 1, 0, 0,
    )

    @Test fun futureUsesAcademicOnlyAndHistoricUsesAttendance() = runBlocking {
        val calls = mutableListOf<String>()
        var active = "2026-2027-1"
        val source = ScheduleBrowsingSource(
            activeTerm = { active },
            academic = { term, weeks -> calls += "academic:$term:$weeks"; result("academic") },
            attendance = { term, weeks -> calls += "attendance:$term:$weeks"; result("attendance") },
        )
        assertEquals("academic", source.load("2026-2027-2", 20).schedule.items().single().kcm)
        assertEquals("attendance", source.load("2025-2026-2", 20).schedule.items().single().kcm)
        active = "2026-2027-2"
        assertEquals("academic", source.load("2027-2028-1", 24).schedule.items().single().kcm)
        active = ""
        assertEquals("academic", source.load("2026-2027-2", 20).schedule.items().single().kcm)
        assertEquals(listOf("academic:2026-2027-2:20", "attendance:2025-2026-2:20", "academic:2027-2028-1:24", "academic:2026-2027-2:20"), calls)
    }

    @Test fun failedAcademicRequestMustNotBecomeEmptyAttendanceResult() = runBlocking {
        val failure = SemesterSync.Outcome(SemesterSchedule(), 20, 0, 0, 0,
            (1..20).map { SemesterSync.WeekFailure(it, HealthState.SESSION_EXPIRED, "expired") })
        val source = ScheduleBrowsingSource(
            activeTerm = { "2026-2027-1" },
            academic = { _, _ -> failure },
            attendance = { _, _ -> error("future semester is not in attendance") },
        )
        assertSame(failure, source.load("2026-2027-2", 20))
    }
}
