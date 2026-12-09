package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 全屏登录页那条紧凑诊断条的文案（真机「卡在两个蓝点」时唯一可见的线索）。
 *
 * 判据来自现场：没有 `adb logcat`，用户只能读屏上这一行。所以它必须
 * **带状态码、带接口路径、带脱敏**，而且三种错误（HTTP 错误 / 网络错误 / 探针结果）
 * 的形态要能一眼区分 —— 把 412 显示成「加载失败」，等于什么都没说。
 */
class WebDiagnosticsTest {

    private val fakeName = "测试甲同学"
    private val fakeId = "2024" + "76543210"

    @Test
    @DisplayName("HTTP 错误行有状态码与路径，且查询串（含 ticket）被丢掉")
    fun httpErrorKeepsStatusAndPath() {
        val line = WebDiagnostics.httpErrorLine(
            412,
            "https://ktkq.swun.edu.cn/jwmobile/biz/user/info?ticket=ST-1234-abcd&x=1",
        )
        assertTrue(line.contains("412"), line)
        assertTrue(line.contains("/jwmobile/biz/user/info"), line)
        assertFalse(line.contains("ST-1234"), "ticket 是凭据，绝不能上屏：$line")
        assertFalse(line.contains("?"), line)
    }

    @Test
    @DisplayName("网络错误行带描述与路径：ERR_EMPTY_RESPONSE 是现场首开常态")
    fun networkErrorCarriesDescription() {
        val line = WebDiagnostics.networkErrorLine(
            -2,
            "net::ERR_EMPTY_RESPONSE",
            "https://authserver.swun.edu.cn/authserver/login?service=x",
        )
        assertTrue(line.contains("ERR_EMPTY_RESPONSE"), line)
        assertTrue(line.contains("/authserver/login"), line)
        // 与 HTTP 错误必须可区分：一个是「拿到了响应但码不对」，一个是「根本没拿到响应」
        assertFalse(line.contains("HTTP"), line)
    }

    @Test
    @DisplayName("探针结果行是四态线上值 + 耗时，与 Python 侧同名")
    fun probeLineUsesWireState() {
        val ok = WebDiagnostics.probeLine("ok", "", 812)
        assertEquals("探针 ok · 812ms", ok)

        val blocked = WebDiagnostics.probeLine("rushi_blocked", "HTTP 412 瑞数挑战未通过", 1_204)
        assertTrue(blocked.contains("rushi_blocked"), blocked)
        assertTrue(blocked.contains("1204ms"), blocked)
        assertTrue(blocked.contains("412"), blocked)
    }

    @Test
    @DisplayName("三条文案都过脱敏：姓名与学号不上屏")
    fun everyLineIsScrubbed() {
        val dirty = "xm=\"$fakeName\" xh=$fakeId"
        for (line in listOf(
            WebDiagnostics.httpErrorLine(500, "/jwmobile/x", dirty),
            WebDiagnostics.networkErrorLine(-1, dirty, "/jwmobile/x"),
            WebDiagnostics.probeLine("api_error", dirty, 10),
        )) {
            assertFalse(line.contains(fakeName), "泄露了姓名：$line")
            assertFalse(line.contains(fakeId), "泄露了学号：$line")
        }
    }

    @Test
    @DisplayName("长度被夹住：这一行必须塞得进 1~2 行，超长描述不能挤掉状态码")
    fun clampsLength() {
        val huge = "x".repeat(500)
        val line = WebDiagnostics.httpErrorLine(400, "/jwmobile/index", huge)
        assertEquals(WebDiagnostics.MAX_LINE_LENGTH, line.length)
        assertTrue(line.endsWith("…"), line)
        assertTrue(line.startsWith("HTTP 400"), line)
    }

    @Test
    @DisplayName("畸形 / 空 URL 不抛异常，给出可读兜底")
    fun malformedUrlNeverThrows() {
        assertTrue(WebDiagnostics.httpErrorLine(400, null).contains("HTTP 400"))
        assertTrue(WebDiagnostics.httpErrorLine(400, "").contains("<空地址>"), )
        // 非标准形态（没有 scheme）也不能炸
        assertTrue(WebDiagnostics.pathLabel("not a url").isNotEmpty())
        assertTrue(WebDiagnostics.pageLine(null, false).contains("未落教务域"))
    }

    @Test
    @DisplayName("课表探针行带学期/周次/条数：全屏页中间空白的第一现场证据")
    fun scheduleLineCarriesCounts() {
        val outcome = ScheduleQueryProbe.Outcome(
            HealthState.OK,
            "课表 2026-2027-1 第13周 · 本周 12 条（理论 10/调课 2）",
        )
        val line = WebDiagnostics.scheduleLine(outcome)
        assertTrue(line.contains("2026-2027-1"), line)
        assertTrue(line.contains("第13周"), line)
        assertTrue(line.contains("12 条"), line)
        assertTrue(line.length <= WebDiagnostics.MAX_LINE_LENGTH, line)
    }

    @Test
    @DisplayName("JS 控制台 ERROR 行：带来源与行号，正文脱敏且截断")
    fun consoleErrorLineIsScrubbedAndClamped() {
        val line = WebDiagnostics.consoleErrorLine(
            "Uncaught TypeError: cannot read xm=\"$fakeName\" xh=$fakeId",
            "https://ktkq.swun.edu.cn/static/js/index.js",
            42,
        )
        assertTrue(line.startsWith("JS ERROR"), line)
        assertTrue(line.contains("index.js"), line)
        assertTrue(line.contains(":42"), line)
        assertFalse(line.contains(fakeName), "控制台消息泄露姓名：$line")
        assertFalse(line.contains(fakeId), "控制台消息泄露学号：$line")
        assertTrue(line.length <= WebDiagnostics.MAX_LINE_LENGTH, line)
    }

    @Test
    @DisplayName("控制台 ERROR 行对空消息/缺失来源不抛异常")
    fun consoleErrorLineToleratesMissingFields() {
        val line = WebDiagnostics.consoleErrorLine(null, null, 0)
        assertEquals("JS ERROR", line)
    }

    @Test
    @DisplayName("当前页状态行说明「是否已落教务域」——这正是缺 Cookie 与 WAF 的分界")
    fun pageLineDistinguishesJwc() {
        val inside = WebDiagnostics.pageLine("https://ktkq.swun.edu.cn/jwmobile/index", true)
        assertTrue(inside.contains("https://ktkq.swun.edu.cn"), inside)
        assertTrue(inside.contains("已在教务域"), inside)
        assertFalse(inside.contains("/jwmobile/index"), "状态行只留域，避免刷屏：$inside")

        val outside = WebDiagnostics.pageLine(CasLoginContract.CAS_LOGIN_URL, false)
        assertTrue(outside.contains("未落教务域"), outside)
    }

    @Test
    @DisplayName("多行诊断条：probeLine 非空时绝不遮盖 scheduleLine 与 consoleLine")
    fun composeLinesKeepsProbeScheduleAndConsoleTogether() {
        val lines = WebDiagnostics.composeLines(
            errorLine = "",
            probeLine = "探针 ok · 271ms",
            scheduleLine = "课表 2026-2027-1 第13周 · 本周 12 条（理论 10/调课 2）",
            consoleLine = "JS ERROR · index.js:42 · TypeError",
            pageLine = "当前 https://ktkq.swun.edu.cn · 已在教务域",
        )
        assertEquals(3, lines.size, "三类动态信号必须同屏显示：$lines")
        assertTrue(lines[0].startsWith("探针 ok"), lines[0])
        assertTrue(lines[1].startsWith("课表 2026-2027-1"), lines[1])
        assertTrue(lines[2].startsWith("JS ERROR"), lines[2])
    }

    @Test
    @DisplayName("多行诊断条：动态信号都为空时退回 pageLine；全空返回空列表")
    fun composeLinesFallsBackToPageLineOnlyWhenQuiet() {
        assertEquals(
            listOf("当前 https://ktkq.swun.edu.cn · 已在教务域"),
            WebDiagnostics.composeLines("", "", "", "", "当前 https://ktkq.swun.edu.cn · 已在教务域"),
        )
        assertEquals(
            emptyList<String>(),
            WebDiagnostics.composeLines("", " ", "", "", ""),
        )
    }
}
