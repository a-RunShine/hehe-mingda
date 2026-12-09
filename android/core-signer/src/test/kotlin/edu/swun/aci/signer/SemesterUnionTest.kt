package edu.swun.aci.signer

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 全学期课表并集（[CourseSchedulePlanner.unionWithCourseInfo]）的行为契约。
 *
 * 这一组只钉外部可观察的结果：并集之后每一条课表项的字段值、条目数与归属。
 * 其中「原有有效 kssj/jssj 不被改写」是本切片的硬约束 —— 任何合并分支（四键命中 /
 * jxbid 退化 / 组级 kch+kxh 回退 / info 独有新增）都不得改写已有边界。
 */
class SemesterUnionTest {

    private fun item(
        name: String = "高等数学",
        kbid: String = "KB-1",
        jxbid: String = "JXB-1",
        kssj: String = "08:30",
        jssj: String = "09:15",
        day: Int = 1,
        start: String = "1",
        end: String = "2",
        kch: String = "11124430",
        kxh: String = "01",
        teacher: String = "",
        weeks: String = "1-16周",
    ) = CourseScheduleItem(
        kcm = name,
        kbid = kbid,
        jxbid = jxbid,
        kssj = kssj,
        jssj = jssj,
        jasmc = "BX-202",
        skxq = day,
        ksjc = start,
        jsjc = end,
        kch = kch,
        kxh = kxh,
        zcmc = weeks,
        jsxm = teacher,
    )

    private fun info(vararg groups: Pair<String, String?>): Any =
        Json.parseToJsonElement(
            """{"list":[""" +
                groups.joinToString(",") { (list, _) -> list } +
                """]}""",
        )

    private fun merged(schedule: SemesterSchedule, courseInfo: Any?): UnionScheduleResult =
        CourseSchedulePlanner.unionWithCourseInfo(schedule, courseInfo)

    // ------------------------------------------------------------------ 边界保护

    @Test
    @DisplayName("四键命中：已有 kssj/jssj 原样保留，绝不被 info 改写")
    fun fullKeyMatchNeverRewritesBoundaries() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(item(kssj = "10:25", jssj = "11:10", start = "3", end = "4")),
        )
        val payload = Json.parseToJsonElement(
            """
            {"list":[{"kbid":"KB-1","jxbid":"JXB-1","skxq":1,"ksjc":"3","jsjc":"4",
                      "kssj":"2026-08-26 10:25:00","jssj":"2026-08-26 12:00:00"}]}
            """.trimIndent(),
        )

        val result = merged(schedule, payload)
        val only = result.schedule.theorySchedule.single()

        assertEquals("10:25", only.kssj, "左边界不该被改写")
        assertEquals("11:10", only.jssj, "右边界不该被改写（契约：只补空字段）")
        assertTrue(result.added.isEmpty())
    }

    @Test
    @DisplayName("jxbid 退化命中与组级 kch+kxh 回退同样不改写边界")
    fun fallbackBranchesNeverRewriteBoundaries() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                item(name = "线性代数", kbid = "KB-OLD", jxbid = "JXB-1", kssj = "08:30", jssj = "09:15"),
                item(
                    name = "接口开发", kbid = "", jxbid = "", kch = "56050565", kxh = "01",
                    kssj = "19:00", jssj = "19:45", start = "9", end = "11",
                ),
            ),
        )
        val payload = Json.parseToJsonElement(
            """
            {"courseList":[
              {"kch":"56050565","kxh":"01","list":[
                 {"skxq":1,"ksjc":"9","jsjc":"11","kssj":"19:00","jssj":"21:25"}]},
              {"list":[{"kbid":"KB-NEW","jxbid":"JXB-1","skxq":1,"ksjc":"1","jsjc":"2",
                        "kssj":"08:30","jssj":"10:05"}]}
            ]}
            """.trimIndent(),
        )

        val result = merged(schedule, payload)
        val linear = result.schedule.theorySchedule.single { it.kcm == "线性代数" }
        val api = result.schedule.theorySchedule.single { it.kcm == "接口开发" }

        assertEquals("09:15", linear.jssj, "jxbid 退化命中也不得改右边界")
        assertEquals("19:45", api.jssj, "组级 kch+kxh 回退命中也不得改右边界")
        assertTrue(result.added.isEmpty(), "两条都该被认出来，不该重复追加：" + result.added)
    }

    @Test
    @DisplayName("空边界才补：原 kssj/jssj 缺失时用 info 补齐")
    fun fillsOnlyMissingBoundaries() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(item(kssj = "", jssj = "")),
        )
        val payload = Json.parseToJsonElement(
            """
            {"list":[{"kbid":"KB-1","jxbid":"JXB-1","skxq":1,"ksjc":"1","jsjc":"2",
                      "kssj":"08:30","jssj":"10:05"}]}
            """.trimIndent(),
        )

        val result = merged(schedule, payload)
        val only = result.schedule.theorySchedule.single()
        assertEquals("08:30", only.kssj)
        assertEquals("10:05", only.jssj)
    }

    // ------------------------------------------------------------------ 去重

    @Test
    @DisplayName("kbid 缺失的退化键：两条同键旧课不塌缩、不复制、不吞课")
    fun degenerateKeyDoesNotCollapseDistinctRows() {
        val first = item(name = "课一", kbid = "", jxbid = "JX-A", kssj = "08:30", jssj = "09:15")
        val second = item(name = "课二", kbid = "", jxbid = "JX-B", kssj = "08:30", jssj = "09:15")
        val schedule = SemesterSchedule(theorySchedule = listOf(first, second))

        val result = merged(schedule, null)
        val courses = result.schedule.theorySchedule

        assertEquals(2, courses.size, "两条不同课不能塌成一条")
        assertEquals(listOf("课一", "课二"), courses.map { it.kcm })
        assertTrue(result.added.isEmpty())
    }

    @Test
    @DisplayName("已匹配的 info 明细不会被二次追加；info 独有条目只追加一次")
    fun matchedSlotsAreNotAppendedTwice() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(item(name = "数字逻辑", kbid = "KB-1", jxbid = "JXB-1")),
        )
        val payload = Json.parseToJsonElement(
            """
            {"list":[
              {"kbid":"KB-1","jxbid":"JXB-1","skxq":1,"ksjc":"1","jsjc":"2","kssj":"08:30","jssj":"09:15"},
              {"kbid":"KB-9","jxbid":"JXB-9","skxq":3,"ksjc":"9","jsjc":"10","kssj":"19:00","jssj":"20:35",
               "kcm":"接口开发","kch":"56050565","kxh":"01","jsxm":"李四","zcmc":"1-16周"}
            ]}
            """.trimIndent(),
        )

        val result = merged(schedule, payload)
        assertEquals(2, result.schedule.theorySchedule.size)
        assertEquals(1, result.added.size)
        assertEquals("接口开发", result.added.single().kcm)
        assertTrue(result.schedule.theorySchedule.none { it.kbid == "KB-9" && it.kcm.isBlank() })
    }

    @Test
    @DisplayName("同一个键出现两条同内容明细：只追加一条")
    fun duplicateInfoSlotsAppendOnce() {
        val payload = Json.parseToJsonElement(
            """
            {"list":[
              {"kbid":"KB-9","jxbid":"JXB-9","skxq":3,"ksjc":"9","jsjc":"10","kssj":"19:00","jssj":"19:45","kcm":"接口开发"},
              {"kbid":"KB-9","jxbid":"JXB-9","skxq":3,"ksjc":"9","jsjc":"10","kssj":"19:00","jssj":"19:45","kcm":"接口开发"}
            ]}
            """.trimIndent(),
        )

        val result = merged(SemesterSchedule(), payload)
        assertEquals(1, result.schedule.theorySchedule.size, "同键同内容只该追加一条")
    }

    // ------------------------------------------------------------------ 字段口径

    @Test
    @DisplayName("组级 kch/kxh 回退：明细缺课号时从 group 取，落进并集条目的 kch/kxh")
    fun groupLevelCourseCodeFallback() {
        val payload = Json.parseToJsonElement(
            """
            {"list":[{"kch":"56050565","kxh":"02","kcm":"接口开发","list":[
                {"kbid":"KB-9","jxbid":"JXB-9","skxq":3,"ksjc":"9","jsjc":"11",
                 "kssj":"19:00","jssj":"21:25","jasmc":"BS-224"}]}]}
            """.trimIndent(),
        )

        val result = merged(SemesterSchedule(), payload)
        val added = result.schedule.theorySchedule.single()
        assertEquals("56050565", added.kch, "明细没带课号，必须从 group 回退")
        assertEquals("02", added.kxh, "明细没带课序号，必须从 group 回退")
        assertEquals("接口开发", added.kcm)
        assertEquals(3, added.skxq)
    }

    @Test
    @DisplayName("skxq 的浮点字符串与浮点数都按宽松整型解析；非法值不猜")
    fun lenientWeekdayParsing() {
        val payload = Json.parseToJsonElement(
            """
            {"list":[
              {"kbid":"KB-1","skxq":"4.0","ksjc":"1","jsjc":"2","kcm":"A"},
              {"kbid":"KB-2","skxq":6.0,"ksjc":"1","jsjc":"2","kcm":"B"},
              {"kbid":"KB-3","skxq":"周三","ksjc":"1","jsjc":"2","kcm":"C"}
            ]}
            """.trimIndent(),
        )

        val result = merged(SemesterSchedule(), payload)
        val byName = result.schedule.theorySchedule.associateBy { it.kcm }
        assertEquals(4, byName.getValue("A").skxq)
        assertEquals(6, byName.getValue("B").skxq)
        assertEquals(0, byName.getValue("C").skxq, "解析不出来就不猜，落 0（不参与周过滤）")
    }

    @Test
    @DisplayName("jsxm：空才补、已有不覆盖；缺失时平稳留空")
    fun teacherBackfillIsFillEmptyOnly() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                item(name = "有老师", kbid = "KB-1", teacher = "王五"),
                item(name = "没老师", kbid = "KB-2", teacher = ""),
            ),
        )
        val payload = Json.parseToJsonElement(
            """
            {"list":[
              {"kbid":"KB-1","kcm":"有老师","jsxm":"张三"},
              {"kbid":"KB-2","kcm":"没老师","jsxm":"李四"},
              {"kbid":"KB-3","kcm":"info独有","jsxm":""}
            ]}
            """.trimIndent(),
        )

        val result = merged(schedule, payload)
        assertEquals("王五", result.schedule.theorySchedule.single { it.kcm == "有老师" }.jsxm)
        assertEquals("李四", result.schedule.theorySchedule.single { it.kcm == "没老师" }.jsxm)
        assertEquals("", result.schedule.theorySchedule.single { it.kcm == "info独有" }.jsxm)
        assertEquals(1, result.teacherFilled, "只有一处是真正补上的")
    }

    @Test
    @DisplayName("调课表归属保留：原 changeSchedule 条目仍在 change，新增归 theory")
    fun keepsTheoryAndChangeSplit() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(item(name = "正课", kbid = "KB-1")),
            changeSchedule = listOf(item(name = "调课", kbid = "KB-2", day = 5)),
        )
        val payload = Json.parseToJsonElement(
            """
            {"list":[{"kbid":"KB-3","kcm":"新增","skxq":2,"ksjc":"1","jsjc":"2","kssj":"08:30","jssj":"09:15"}]}
            """.trimIndent(),
        )

        val result = merged(schedule, payload)
        assertEquals(listOf("正课", "新增"), result.schedule.theorySchedule.map { it.kcm })
        assertEquals(listOf("调课"), result.schedule.changeSchedule.map { it.kcm })
    }

    @Test
    @DisplayName("空 / 坏 courseInfo 不改变原课表（并集要能安全退化）")
    fun malformedInfoLeavesScheduleUntouched() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(item(name = "正课", kbid = "KB-1")),
            changeSchedule = listOf(item(name = "调课", kbid = "KB-2")),
        )
        val emptyArray = Json.parseToJsonElement("[]")
        val bareString = Json.parseToJsonElement("\"\"")
        for (payload in listOf<Any?>(null, emptyArray, bareString)) {
            val result = merged(schedule, payload)
            assertEquals(schedule, result.schedule, "payload=" + payload)
            assertTrue(result.added.isEmpty())
            assertFalse(result.schedule.items().isEmpty())
        }
    }
}
