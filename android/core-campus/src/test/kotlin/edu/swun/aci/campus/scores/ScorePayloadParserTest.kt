package edu.swun.aci.campus.scores

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 成绩来源载荷的解析（#353）。
 *
 * 解析是 board 之前的最后一道「来源」接缝：接口字段可以变，但「没出分是 null 而不是 0」、
 * 「没有成绩列表就不是空成绩」这两条语义不能变。测试直接喂 JSON，不经过网络。
 *
 * 字段名同时接受正方常见写法（`kcmc` / `xf` / `cj`）与网关驼峰写法（`courseName` /
 * `credit` / `score`），因为真实接口尚未抓包定稿；两种写法的语义必须一致。
 */
class ScorePayloadParserTest {

    private val term = ScoreTerm("2026-2027-1", "2026-2027 第一学期")

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    @Test
    fun `驼峰字段解析出已公布课程`() {
        val fetch = ScorePayloadParser.parse(
            term,
            json(
                """
                {
                  "published": true,
                  "items": [
                    {"courseName":"高等数学 A","courseType":"必修","credit":5,"score":92},
                    {"courseName":"数据结构","courseType":"必修","credit":4,"score":89}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val ok = assertInstanceOf(ScoreFetch.Ok::class.java, fetch)
        assertEquals(true, ok.published)
        assertEquals(2, ok.courses.size)
        assertEquals(ScoreCourse("高等数学 A", "必修", 5.0, 92.0), ok.courses[0])
        assertEquals(ScoreCourse("数据结构", "必修", 4.0, 89.0), ok.courses[1])
    }

    @Test
    fun `正方字段名与数字字符串同样能解析`() {
        val fetch = ScorePayloadParser.parse(
            term,
            json(
                """
                {
                  "published": true,
                  "data": {
                    "items": [
                      {"kcmc":"大学物理","kclb":"必修","xf":"3.5","cj":"88"}
                    ]
                  }
                }
                """.trimIndent(),
            ),
        )

        val ok = assertInstanceOf(ScoreFetch.Ok::class.java, fetch)
        assertEquals(ScoreCourse("大学物理", "必修", 3.5, 88.0), ok.courses.single())
    }

    @Test
    fun `空串或横线分数是未出分_null 而不是 0`() {
        val fetch = ScorePayloadParser.parse(
            term,
            json(
                """
                {
                  "published": true,
                  "items": [
                    {"courseName":"计算机网络","credit":3,"score":""},
                    {"courseName":"体育","credit":1,"score":"-"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val ok = assertInstanceOf(ScoreFetch.Ok::class.java, fetch)
        assertNull(ok.courses[0].score)
        assertNull(ok.courses[1].score)
    }

    @Test
    fun `明确未公布且成绩列表为空时是 Ok 空概览而不是 Missing`() {
        val fetch = ScorePayloadParser.parse(
            term,
            json("""{"published":false,"items":[]}"""),
        )

        val ok = assertInstanceOf(ScoreFetch.Ok::class.java, fetch)
        assertEquals(false, ok.published)
        assertEquals(emptyList<ScoreCourse>(), ok.courses)
    }

    @Test
    fun `缺少成绩列表时返回 NoData`() {
        assertInstanceOf(
            ScoreFetch.NoData::class.java,
            ScorePayloadParser.parse(term, json("""{"published":true}""")),
        )
        assertInstanceOf(
            ScoreFetch.NoData::class.java,
            ScorePayloadParser.parse(term, null),
        )
    }

    @Test
    fun `整条载荷都不是预期结构时返回 NoData 而不是空成绩`() {
        val fetch = ScorePayloadParser.parse(
            term,
            json("""{"code":500,"message":"服务暂不可用"}"""),
        )

        assertInstanceOf(ScoreFetch.NoData::class.java, fetch)
    }

    @Test
    fun `缺少课程名的条目被跳过_全部坏条目时返回 NoData`() {
        val partial = ScorePayloadParser.parse(
            term,
            json(
                """
                {"published":true,"items":[
                  {"courseName":"高等数学 A","credit":5,"score":92},
                  {"credit":4,"score":80}
                ]}
                """.trimIndent(),
            ),
        )
        val ok = assertInstanceOf(ScoreFetch.Ok::class.java, partial)
        assertEquals(1, ok.courses.size)

        val allBad = ScorePayloadParser.parse(
            term,
            json("""{"published":true,"items":[{"credit":4,"score":80}]}"""),
        )
        assertInstanceOf(ScoreFetch.NoData::class.java, allBad)
    }

    @Test
    fun `等级制成绩保留为已出分而不是被丢弃`() {
        val fetch = ScorePayloadParser.parse(
            term,
            json(
                """
                {
                  "published": true,
                  "items": [
                    {"courseName":"体育","credit":1,"score":"优"},
                    {"courseName":"形势与政策","credit":1,"score":"合格"},
                    {"courseName":"军事理论","credit":2,"score":"不合格"},
                    {"courseName":"英语口语","credit":2,"score":"A"},
                    {"courseName":"实验","credit":1,"score":"-"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val ok = assertInstanceOf(ScoreFetch.Ok::class.java, fetch)
        assertEquals(5, ok.courses.size)
        assertEquals("优", ok.courses[0].grade)
        assertNull(ok.courses[0].score)
        assertTrue(ok.courses[0].isScored)
        assertEquals("合格", ok.courses[1].grade)
        assertEquals("不合格", ok.courses[2].grade)
        assertEquals("A", ok.courses[3].grade)
        // 横线仍然是未出分，不是等级。
        assertNull(ok.courses[4].grade)
        assertNull(ok.courses[4].score)
        assertFalse(ok.courses[4].isScored)
    }
}
