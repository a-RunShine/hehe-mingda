package edu.swun.aci.signer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** `user/info` 解析：真实形态、半残形态、脏数据，三条都必须是「可预期」而不是崩。 */
class StudentProfileParserTest {

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `标准 data 包装能拿到姓名与学号`() {
        val p = StudentProfileParser.parse(
            json("""{"code":200,"data":{"xm":"测试同学","xh":"209900000001","usertype":"90001"}}"""),
        )!!
        assertEquals("测试同学", p.name)
        assertEquals("209900000001", p.studentId)
        assertNull(p.className, "夹具里没有班级字段就不能凭空造一个")
        assertEquals("测", p.initial)
        assertEquals("209900000001", p.subtitle)
    }

    @Test
    fun `平铺结构也能解析`() {
        val p = StudentProfileParser.parse(json("""{"xm":"王五","xh":"202400000002"}"""))!!
        assertEquals("王五", p.name)
    }

    @Test
    fun `data 里没有身份键时退回根对象`() {
        val p = StudentProfileParser.parse(
            json("""{"data":{"term":"2026-2027-1"},"xm":"赵六"}"""),
        )!!
        assertEquals("赵六", p.name)
    }

    @Test
    fun `user-info 的 className 就是行政班，专业名不能拿来当班级`() {
        val p = StudentProfileParser.parse(
            json(
                """{"code":200,"data":{"xm":"测试同学","xh":"209900000001","className":"软件工程2401",
                "zymc":"软件工程","yxmc":"计算机科学与工程学院","xznj":"2025","avatar":"","usertype":"90001"}}""",
            ),
        )!!
        assertEquals("测试同学", p.name)
        assertEquals("209900000001", p.studentId)
        assertEquals("软件工程2401", p.className)
        assertEquals("209900000001 · 软件工程2401", p.subtitle)
    }

    @Test
    fun `className 空白、null 字面量和超长都留空，不猜班级`() {
        val blank = StudentProfileParser.parse(
            json("""{"data":{"xm":"测试同学","className":"   "}}"""),
        )!!
        assertNull(blank.className)
        val literal = StudentProfileParser.parse(
            json("""{"data":{"xm":"测试同学","className":"null"}}"""),
        )!!
        assertNull(literal.className)
        val tooLong = StudentProfileParser.parse(
            json("""{"data":{"xm":"测试同学","className":"${"班".repeat(25)}"}}"""),
        )!!
        assertNull(tooLong.className)
        val spaced = StudentProfileParser.parse(
            json("""{"data":{"xm":"测试同学","className":"  软件工程  2401  "}}"""),
        )!!
        assertEquals("软件工程 2401", spaced.className)
    }

    @Test
    fun `班级候选键按顺序取第一个，bjmc 排在 className 前面`() {
        val p = StudentProfileParser.parse(
            json("""{"data":{"xm":"测试同学","bjmc":"软件工程2402","className":"软件工程2401"}}"""),
        )!!
        assertEquals("软件工程2402", p.className)
    }

    @Test
    fun `班级命中候选键`() {
        val p = StudentProfileParser.parse(
            json("""{"data":{"xm":"测试同学","xh":"209900000001","bjmc":"软件工程2401"}}"""),
        )!!
        assertEquals("软件工程2401", p.className)
        assertEquals("209900000001 · 软件工程2401", p.subtitle)
    }

    @Test
    fun `缺姓名就是取不到_不是空名字`() {
        assertNull(StudentProfileParser.parse(json("""{"data":{"xh":"209900000001"}}""")))
    }

    @Test
    fun `空白与 null 字面量都当没有姓名`() {
        assertNull(StudentProfileParser.parse(json("""{"data":{"xm":"   "}}""")))
        assertNull(StudentProfileParser.parse(json("""{"data":{"xm":"null"}}""")))
    }

    @Test
    fun `姓名里的空白被压掉_不会把行撑乱`() {
        val p = StudentProfileParser.parse(json("""{"data":{"xm":"测 试 同 学"}}"""))!!
        assertEquals("测试同学", p.name)
    }

    @Test
    fun `姓名里的控制字符与尖括号被滤掉`() {
        val p = StudentProfileParser.parse(json("""{"data":{"xm":"测<试>\n同\u0007学"}}"""))!!
        assertEquals("测试同学", p.name)
    }

    @Test
    fun `超长姓名判为无效`() {
        val longName = "测".repeat(13)
        assertNull(StudentProfileParser.parse(json("""{"data":{"xm":"$longName"}}""")))
    }

    @Test
    fun `纯标点不是姓名`() {
        assertNull(StudentProfileParser.parse(json("""{"data":{"xm":"——"}}""")))
    }

    @Test
    fun `学号里的短横线与空格被清洗`() {
        val p = StudentProfileParser.parse(
            json("""{"data":{"xm":"测试同学","xh":"2099-0000 0001"}}"""),
        )!!
        assertEquals("209900000001", p.studentId)
    }

    @Test
    fun `结构异常不抛异常`() {
        assertNull(StudentProfileParser.parse(null))
        assertNull(StudentProfileParser.parse(json("""{"data":[1,2,3]}""")))
        assertNull(StudentProfileParser.parse(json("""{"data":"字符串"}""")))
        assertEquals("测试同学", StudentProfileParser.parse(json("""{"data":[1],"xm":"测试同学"}"""))!!.name)
    }

    @Test
    fun `数字型学号也能读`() {
        val p = StudentProfileParser.parse(json("""{"data":{"xm":"测试同学","xh":209900000001}}"""))!!
        assertEquals("209900000001", p.studentId)
    }

    @Test
    fun `只有姓名时副行为空而不是冒号`() {
        val p = StudentProfileParser.parse(json("""{"xm":"测试同学"}"""))!!
        assertTrue(p.subtitle.isEmpty())
    }
}
