package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 屏内「最近运行日志」的纯函数：脱敏、限量、编解码。
 *
 * 这些断言对应真机上的三个具体需求（用户没有 `adb logcat`）：
 *  1. 解锁后能看到最近几轮的四态与耗时 —— 但**看不到**姓名/学号/Cookie；
 *  2. 只保留最近 30 条，不会因为跑了一整晚而无限增长；
 *  3. 存储里的字符串坏了，界面仍然打得开（跳过坏行，不抛异常）。
 */
class RecentRunLogTest {

    private val fakeName = "测试甲同学"
    private val fakeId = "2024" + "76543210"

    @Test
    @DisplayName("写入前一定脱敏：姓名与学号变成占位符")
    fun normalizesIdentity() {
        val text = RecentRunLog.normalizeText("第 1 轮 api_error xm=\"$fakeName\" xh=$fakeId")
        assertFalse(text.contains(fakeName), text)
        assertFalse(text.contains(fakeId), text)
        assertTrue(text.contains(RedactedSummary.NAME_PLACEHOLDER), text)
        assertTrue(text.contains(RedactedSummary.ID_PLACEHOLDER), text)
        // 状态码之类的短数字不能被误伤，否则日志失去诊断价值
        assertTrue(RecentRunLog.normalizeText("HTTP 412 rushi_blocked").contains("412"))
    }

    @Test
    @DisplayName("换行被压平：一条记录不能变成多条")
    fun flattensNewlines() {
        val text = RecentRunLog.normalizeText("第一行\n第二行\r\n第三行")
        assertFalse(text.contains("\n"), text)
        assertTrue(text.contains("第一行 第二行 第三行"), text)
        // 编码后必须仍然只有一行（否则 decode 会把一条拆成三条）
        val encoded = RecentRunLog.encode(listOf(RunLogEntry("12:00:00", text)))
        assertEquals(1, encoded.split('\n').size)
    }

    @Test
    @DisplayName("超长正文被截断并留省略号，不是静默丢内容")
    fun truncatesLongText() {
        val long = "x".repeat(RecentRunLog.MAX_TEXT_LENGTH + 50)
        val text = RecentRunLog.normalizeText(long)
        assertEquals(RecentRunLog.MAX_TEXT_LENGTH, text.length)
        assertTrue(text.endsWith("…"), text)
    }

    @Test
    @DisplayName("只保留最近 30 条，且丢的是最旧的")
    fun keepsLastThirty() {
        var entries = emptyList<RunLogEntry>()
        for (index in 1..40) {
            entries = RecentRunLog.append(entries, RunLogEntry("12:00:%02d".format(index % 60), "第 $index 轮"))
        }
        assertEquals(RecentRunLog.MAX_ENTRIES, entries.size)
        assertTrue(entries.last().text.endsWith("第 40 轮"), entries.last().text)
        assertTrue(entries.first().text.endsWith("第 11 轮"), entries.first().text)
        // 上限常量本身就是契约：改小会让「30 条」这句界面文案变成谎话
        assertEquals(30, RecentRunLog.MAX_ENTRIES)
    }

    @Test
    @DisplayName("append 会再过一遍脱敏，不信任调用方")
    fun appendScrubsAgain() {
        // 即使调用方直接塞带姓名的正文（绕过 normalizeText），落库形态仍是脱敏的
        val entries = RecentRunLog.append(
            emptyList(),
            RunLogEntry("12:00:00", "xm=\"$fakeName\""),
        )
        assertFalse(entries.single().text.contains(fakeName), entries.single().text)
    }

    @Test
    @DisplayName("编解码往返不丢条目")
    fun encodeDecodeRoundTrip() {
        val entries = listOf(
            RunLogEntry("12:00:01", "预热 ok"),
            RunLogEntry("12:00:16", "第 1 轮 ok 耗时 812ms"),
            RunLogEntry("12:31:00", "第 2 轮 http 412"),
        )
        assertEquals(entries, RecentRunLog.decode(RecentRunLog.encode(entries)))
    }

    @Test
    @DisplayName("畸形存储跳过而不是抛异常，且不超过上限")
    fun decodeToleratesGarbage() {
        assertEquals(emptyList<RunLogEntry>(), RecentRunLog.decode(null))
        assertEquals(emptyList<RunLogEntry>(), RecentRunLog.decode(""))
        // 没有分隔符 / 空正文的行一律丢掉，好行保留
        val raw = "12:00:00\u0001好行\n坏行没有分隔符\n12:00:01\u0001"
        assertEquals(listOf(RunLogEntry("12:00:00", "好行")), RecentRunLog.decode(raw))
        // 超过上限的存量也裁到 30 条
        val many = (1..50).joinToString("\n") { "12:00:00\u0001第 $it 轮" }
        assertEquals(RecentRunLog.MAX_ENTRIES, RecentRunLog.decode(many).size)
    }

    @Test
    @DisplayName("界面渲染把时间与正文拼成一行")
    fun rendersOneLine() {
        assertEquals("12:00:00 · 第 1 轮 ok", RecentRunLog.render(RunLogEntry("12:00:00", "第 1 轮 ok")))
        // 没有时间时不能留下一个孤零零的分隔符
        assertEquals("只有正文", RecentRunLog.render(RunLogEntry("", "只有正文")))
    }

    @Test
    @DisplayName("带日期的条目编解码往返不丢日期")
    fun roundTripKeepsDate() {
        val entries = listOf(
            RunLogEntry("08:00:01", "预热 ok", date = "2026-12-03"),
            RunLogEntry("08:00:16", "第 1 轮 ok 耗时 812ms", date = "2026-12-03"),
        )
        assertEquals(entries, RecentRunLog.decode(RecentRunLog.encode(entries)))
    }

    @Test
    @DisplayName("旧版两段式编码仍能解码，日期为空")
    fun decodesLegacyTwoPartLine() {
        // 升级前的存量：HH:mm:ss\u0001正文，没有日期字段。
        val legacy = "12:00:00\u0001第 1 轮 ok"
        assertEquals(listOf(RunLogEntry("12:00:00", "第 1 轮 ok", date = null)), RecentRunLog.decode(legacy))
        // 红证明：带日期的行解析出的 clock 不带日期前缀（否则轨迹行会重复显示日期）。
        val dated = RecentRunLog.decode("2026-12-03|12:00:00\u0001第 1 轮 ok").single()
        assertEquals("12:00:00", dated.clock)
        assertEquals("2026-12-03", dated.date)
    }
}
