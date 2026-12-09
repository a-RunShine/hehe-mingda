package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 红队：姓名可以显示在「我的」页，但**不许**出现在任何会被别人看到的通道里。
 *
 * 这里守的是脱敏这一侧 —— 只要上游把 `user/info` 原文塞进 detail / 通知 / 账本，
 * [RedactedSummary] 就必须把姓名、学号、班级全部换成占位符。
 */
class StudentProfileRedTeamTest {

    private val name = "测试同学"
    private val studentId = "209900000001"
    private val className = "软件工程2401"

    private val rawBody = """{"code":200,"data":{"xm":"$name","xh":"$studentId","bjmc":"$className","usertype":"90001"}}"""

    @Test
    fun `原文过 scrub 后三样身份都不可见`() {
        val out = RedactedSummary.scrub(rawBody)
        assertFalse(out.contains(name), "姓名漏了：$out")
        assertFalse(out.contains(studentId), "学号漏了：$out")
        assertFalse(out.contains(className), "班级漏了：$out")
        assertTrue(out.contains(RedactedSummary.NAME_PLACEHOLDER))
        assertTrue(out.contains(RedactedSummary.ID_PLACEHOLDER))
        assertTrue(out.contains(RedactedSummary.CLASS_PLACEHOLDER))
    }

    @Test
    fun `结构化 redact 给三种键各自的占位符`() {
        val plain = mapOf(
            "data" to mapOf(
                "xm" to name,
                "xh" to studentId,
                "bjmc" to className,
            ),
        )
        @Suppress("UNCHECKED_CAST")
        val out = RedactedSummary.redact(plain) as Map<String, Any?>
        val data = out["data"] as Map<*, *>
        assertTrue(data["xm"] == RedactedSummary.NAME_PLACEHOLDER)
        assertTrue(data["xh"] == RedactedSummary.ID_PLACEHOLDER)
        assertTrue(data["bjmc"] == RedactedSummary.CLASS_PLACEHOLDER)
    }

    @Test
    fun `摘要自检能发现被拼进文本的姓名`() {
        val dirty = """同步成功：{"xm":"$name"} 的课表"""
        assertTrue(RedactedSummary.leaksIdentity(dirty, listOf(name)))
        assertFalse(RedactedSummary.leaksIdentity(RedactedSummary.scrub(dirty), listOf(name)))
    }

    @Test
    fun `姓名跨字段拼接后仍被各自打码`() {
        val out = RedactedSummary.scrub("""xm=$name&bjmc=$className&xh=$studentId""")
        assertFalse(out.contains(name))
        assertFalse(out.contains(className))
        assertFalse(out.contains(studentId))
    }
}
