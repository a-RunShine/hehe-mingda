package edu.swun.aci.signer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** querySchedule 解析的宽容度：星期字段写成浮点串时不能静默掉进「哪天都不是」。 */
class ScheduleJsonSkxqTest {

    private fun parse(weekday: String): CourseScheduleItem {
        val body = Json.parseToJsonElement(
            """
            {"code":200,"data":{"theorySchedule":[
              {"kcm":"高等数学","kbid":"KB-1","jxbid":"JXB-1","ksjc":"1","jsjc":"2","skxq":$weekday,
               "zcmc":"1-16周"}
            ],"changeSchedule":[]}}
            """.trimIndent(),
        ) as JsonObject
        val parsed = ScheduleJson.parseSchedule(body)
        assertTrue(parsed is ScheduleJson.ScheduleParseResult.Parsed, parsed.toString())
        return (parsed as ScheduleJson.ScheduleParseResult.Parsed).schedule.theorySchedule.single()
    }

    @Test
    @DisplayName("skxq 写成 4 / \"4\" / 4.0 / \"4.0\" 都解析成 4")
    fun lenientWeekday() {
        for (raw in listOf("4", "\"4\"", "4.0", "\"4.0\"", "\" 4 \"")) {
            assertEquals(4, parse(raw).skxq, "skxq=" + raw)
        }
    }

    @Test
    @DisplayName("skxq 是坏值时落 0（不猜），并且不影响同一份课表的其他字段")
    fun malformedWeekdayFallsBackToZero() {
        val item = parse("\"周三\"")
        assertEquals(0, item.skxq)
        assertEquals("高等数学", item.kcm)
        assertEquals("1-16周", item.zcmc)
    }

    @Test
    @DisplayName("querySchedule 带回 jsxm 时解析进领域模型（不带也平稳留空）")
    fun teacherFieldIsOptional() {
        val withTeacher = Json.parseToJsonElement(
            """
            {"code":200,"data":{"theorySchedule":[
              {"kcm":"课","kbid":"KB","jxbid":"JXB","skxq":1,"jsxm":"张三"}
            ],"changeSchedule":[]}}
            """.trimIndent(),
        ) as JsonObject
        val parsed = ScheduleJson.parseSchedule(withTeacher) as ScheduleJson.ScheduleParseResult.Parsed
        assertEquals("张三", parsed.schedule.theorySchedule.single().jsxm)

        val without = Json.parseToJsonElement(
            """
            {"code":200,"data":{"theorySchedule":[{"kcm":"课","kbid":"KB","jxbid":"JXB","skxq":1}],
             "changeSchedule":[]}}
            """.trimIndent(),
        ) as JsonObject
        val plain = ScheduleJson.parseSchedule(without) as ScheduleJson.ScheduleParseResult.Parsed
        assertEquals("", plain.schedule.theorySchedule.single().jsxm)
    }
}
