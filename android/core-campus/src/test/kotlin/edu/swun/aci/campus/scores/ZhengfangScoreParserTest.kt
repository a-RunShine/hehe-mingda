package edu.swun.aci.campus.scores

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ZhengfangScoreParserTest {

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `真实正方字段全部解析且保留学期与课程性质`() {
        val fetch = ZhengfangScoreParser.parse(
            json(
                """
                {"totalResult":2,"items":[
                  {"kch":"A001","kcmc":"高等数学","kcxzmc":"专业必修课","xf":"4.0","cj":"92","jd":"4.2",
                   "ksxz":"正常考试","sfzf":"0","cjzf":"0","xnmmc":"2024-2025","xqmmc":"1"},
                  {"kch":"B002","kcmc":"大学体育","kcxzmc":"通识选修课","xf":"1","cj":"优秀","jd":"",
                   "ksxz":"正常考试","sfzf":"0","xnmmc":"2024-2025学年","xqmmc":"第二学期"}
                ]}
                """.trimIndent(),
            ),
        )
        val ok = assertInstanceOf(ZhengfangScoreFetch.Ok::class.java, fetch)
        assertEquals(2, ok.courses.size)
        val first = ok.courses[0]
        assertEquals("A001", first.courseCode)
        assertEquals("高等数学", first.name)
        assertEquals("专业必修课", first.category)
        assertEquals(4.0, first.credits)
        assertEquals(92.0, first.score)
        assertEquals(4.2, first.gpa)
        assertEquals("正常考试", first.examNature)
        assertFalse(first.invalidated)
        assertEquals("2024-2025-1", first.termId)
        assertEquals("2024-2025 第1学期", first.termName)

        val second = ok.courses[1]
        assertEquals("优秀", second.grade)
        assertNull(second.score)
        assertEquals("2024-2025-2", second.termId)
    }

    @Test
    fun `作废成绩被标记`() {
        val fetch = ZhengfangScoreParser.parse(
            json(
                """{"items":[{"kch":"C1","kcmc":"课程一","kcxzmc":"专业必修课","xf":"2","cj":"80","sfzf":"1"},
                {"kch":"C2","kcmc":"课程二","kcxzmc":"专业必修课","xf":"2","cj":"80","cjzf":"1"}]}""",
            ),
        )
        val ok = assertInstanceOf(ZhengfangScoreFetch.Ok::class.java, fetch)
        assertTrue(ok.courses[0].invalidated)
        assertTrue(ok.courses[1].invalidated)
    }

    @Test
    fun `缺少成绩列表是 NoData_空列表是正常空数据`() {
        assertInstanceOf(
            ZhengfangScoreFetch.NoData::class.java,
            ZhengfangScoreParser.parse(json("""{"code":500,"message":"err"}""")),
        )
        assertInstanceOf(
            ZhengfangScoreFetch.NoData::class.java,
            ZhengfangScoreParser.parse(null),
        )
        val empty = assertInstanceOf(
            ZhengfangScoreFetch.Ok::class.java,
            ZhengfangScoreParser.parse(json("""{"totalResult":0,"items":[]}""")),
        )
        assertTrue(empty.courses.isEmpty())
    }

    @Test
    fun `全部条目缺课程名时返回 NoData`() {
        assertInstanceOf(
            ZhengfangScoreFetch.NoData::class.java,
            ZhengfangScoreParser.parse(json("""{"items":[{"kch":"X","xf":"2","cj":"90"}]}""")),
        )
    }

    @Test
    fun `毕业要求只取正数_缺失或零返回 null`() {
        val parsed = ZhengfangRequirementParser.parse(
            json("""{"jxzxjh":{"zdbyxf":"160.5","items":[{"kcxzmc":"专业必修课","zdxf":"60"}]}}"""),
        )
        assertEquals(160.5, parsed.minTotalCredits)
        assertEquals(60.0, parsed.categoryMinCredits["专业必修课"])

        val missing = ZhengfangRequirementParser.parse(json("""{"zdbyxf":"0","items":[]}"""))
        assertNull(missing.minTotalCredits)
        assertTrue(missing.categoryMinCredits.isEmpty())
        val nullPayload = ZhengfangRequirementParser.parse(null)
        assertNull(nullPayload.minTotalCredits)
    }
}
