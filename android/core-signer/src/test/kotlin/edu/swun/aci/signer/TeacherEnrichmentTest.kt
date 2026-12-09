package edu.swun.aci.signer

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 早间同步和整学期同步共用的请求体与教师补全。 */
class TeacherEnrichmentTest {

    @Test
    fun weekQueryOnlyHasTermAndWeek() {
        val parsed = Json.parseToJsonElement(SchedulePayloads.weekQuery("2026-2027-1", 13)) as JsonObject
        assertEquals(setOf("xnxqdm", "skzc"), parsed.keys)
        assertEquals("2026-2027-1", (parsed["xnxqdm"] as JsonPrimitive).content)
        assertEquals("13", (parsed["skzc"] as JsonPrimitive).content)
    }

    @Test
    fun jxblxDefaultsToOneOnlyWhenBlank() {
        val blank = Json.parseToJsonElement(
            SchedulePayloads.detailQuery(CourseScheduleItem(jxbid = "J", kbid = "K", jxblx = " ")),
        ) as JsonObject
        assertEquals("1", (blank["jxblx"] as JsonPrimitive).content)

        val kept = Json.parseToJsonElement(
            SchedulePayloads.detailQuery(CourseScheduleItem(jxbid = "J", kbid = "K", jxblx = "2")),
        ) as JsonObject
        assertEquals("2", (kept["jxblx"] as JsonPrimitive).content)
    }

    @Test
    fun blankTeacherDoesNotCountAsFailureOrStopTheCircuit() = runBlocking {
        val schedule = SemesterSchedule(
            (1..4).map { index ->
                CourseScheduleItem(kcm = "课$index", kbid = "KB$index", jxbid = "JX$index")
            },
        )
        val asked = ArrayList<String>()
        val result = TeacherEnrichment.apply(schedule, maxLookups = 10, memo = HashMap()) { item ->
            asked.add(item.jxbid)
            if (item.jxbid == "JX4") "张三" else ""
        }

        assertEquals(listOf("JX1", "JX2", "JX3", "JX4"), asked)
        assertEquals(0, result.failed)
        assertEquals(1, result.filled)
        assertEquals("张三", result.schedule.items().single { it.jxbid == "JX4" }.jsxm)
    }

    @Test
    fun threeConsecutiveFailuresStop() = runBlocking {
        val schedule = SemesterSchedule(
            (1..5).map { index ->
                CourseScheduleItem(kcm = "课$index", kbid = "KB$index", jxbid = "JX$index")
            },
        )
        val asked = ArrayList<String>()
        val result = TeacherEnrichment.apply(schedule, maxLookups = 10, memo = HashMap()) { item ->
            asked.add(item.jxbid)
            null
        }

        assertEquals(listOf("JX1", "JX2", "JX3"), asked)
        assertEquals(3, result.failed)
        assertEquals(0, result.filled)
    }
}
