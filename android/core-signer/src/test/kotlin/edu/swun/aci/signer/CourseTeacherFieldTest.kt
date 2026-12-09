package edu.swun.aci.signer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 教师姓名只认 `queryScheduleDetail` 的 `teacherInfo[].xm`，不从别的键猜。 */
class CourseTeacherFieldTest {

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    @Test
    @DisplayName("queryScheduleDetail 的 teacherInfo[].xm 才是教师来源；多人去重后用「、」连")
    fun readsTeacherFromScheduleDetail() {
        val body = obj(
            """
            {"code":200,"data":{
              "scheduleInfo":{"kch":"56050497","kxh":"04","kcm":"数字逻辑与数字电路实验"},
              "studentNum":"0",
              "teacherInfo":[
                {"jsh":"T1","xm":"张三"},
                {"jsh":"T2","xm":" 李四 "},
                {"jsh":"T3","xm":"张三"},
                {"jsh":"T4","xm":"  "},
                {"notTeacher":true}
              ]
            }}
            """.trimIndent(),
        )
        assertEquals("张三、李四", ScheduleJson.teacherNames(body))

        val empty = obj("""{"code":200,"data":{"scheduleInfo":{},"teacherInfo":[]}}""")
        assertEquals("", ScheduleJson.teacherNames(empty))

        val missing = obj("""{"code":500,"data":null}""")
        assertEquals("", ScheduleJson.teacherNames(missing))
    }
}
