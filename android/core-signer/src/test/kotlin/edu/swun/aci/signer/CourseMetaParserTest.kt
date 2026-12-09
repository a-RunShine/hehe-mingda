package edu.swun.aci.signer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * `queryCourseInfo` 的真实形状（2026-12-01 真机抓取）：
 * `{"code":200,"data":[{"kch","kcm","kxh","xf","xs","list":[{...}]}]}`。
 *
 * 这些用例锁三件事：真字段能取到、缺学分的课不产生 0 学分条目、同名多班只计一次。
 */
class CourseMetaParserTest {

    private fun body(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    @Test
    @DisplayName("真响应形态：分组里的 xf/xs 能解析成课程元数据")
    fun parsesGroupedResponse() {
        val metas = CourseMetaParser.parse(
            body(
                """
                {"code":200,"msg":"操作成功","data":[
                  {"kch":"56050497","kcm":"数字逻辑与数字电路实验","kxh":"04","xf":1,"xs":32,
                   "list":[{"kch":"56050497","kcm":"数字逻辑与数字电路实验","xf":1,"xs":32,"jasmc":"BS-355"}]},
                  {"kch":"11114530","kcm":"计算机组成原理","kxh":"01","xf":3,"xs":48,"list":[]}
                ]}
                """.trimIndent(),
            ),
        )
        assertEquals(2, metas.size)
        assertEquals(1.0, metas[0].credits)
        assertEquals(32, metas[0].hours)
        assertEquals("计算机组成原理", metas[1].kcm)
        assertEquals(3.0, metas[1].credits)
    }

    @Test
    @DisplayName("组里没有 xf：不产出条目，避免把「未知」写成 0 学分")
    fun skipsEntriesWithoutCredits() {
        val metas = CourseMetaParser.parse(
            body("""{"data":[{"kch":"1","kcm":"没有学分字段"},{"kch":"2","kcm":"有","xf":"2.5"}]}"""),
        )
        assertEquals(1, metas.size)
        assertEquals("2", metas[0].kch)
        assertEquals(2.5, metas[0].credits)
    }

    @Test
    @DisplayName("同一门课多个教学班：学分是课程级属性，取最大值不相加")
    fun sameCourseMultipleClassesCountsOnce() {
        val metas = CourseMetaParser.parse(
            body(
                """{"data":[
                    {"kch":"56050546","kcm":"软件工程学期实训(二)","xf":2.5},
                    {"kch":"56050546","kcm":"软件工程学期实训(二)","xf":2.5}
                ]}""",
            ),
        )
        assertEquals(1, metas.size)
        assertEquals(2.5, metas[0].credits)
        val byName = CourseMetaParser.creditsByCourseName(metas)
        assertEquals(2.5, byName["软件工程学期实训(二)"])
    }

    @Test
    @DisplayName("课名带班号后缀也能对上：(14) 之类不挡住匹配")
    fun stripsClassSuffixForNameIndex() {
        val metas = listOf(CourseMeta("11124430", "高等数学Ⅰ（上）(14)", 4.0, 65))
        val byName = CourseMetaParser.creditsByCourseName(metas)
        assertEquals(4.0, byName["高等数学Ⅰ（上）(14)"])
        assertEquals(4.0, byName["高等数学Ⅰ（上）"])
    }

    @Test
    @DisplayName("没有 data / data 为 null：返回空，不抛异常")
    fun toleratesMissingData() {
        assertTrue(CourseMetaParser.parse(null).isEmpty())
        assertTrue(CourseMetaParser.parse(body("""{"code":200}""")).isEmpty())
        assertTrue(CourseMetaParser.parse(body("""{"data":null}""")).isEmpty())
    }
}
