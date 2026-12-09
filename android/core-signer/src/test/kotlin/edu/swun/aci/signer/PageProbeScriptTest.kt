package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 同源探针的 JS 契约（GET 两段 + 只读 POST 课表）。
 *
 * 重点不是「脚本能跑」，而是：
 *  1. GET 脚本只发只读请求（GET + credentials:include），没有任何写操作；
 *  2. **POST 只出现在课表探针那一条**，且请求体与 `cloud/login.py:270` 逐字对齐；
 *  3. 它把 `{status, json, raw, exc}` 原样回传，不在 JS 里做任何判断；
 *  4. **回传走 JavascriptInterface 桥接，不靠 evaluateJavascript 的返回值**；
 *  5. 任何进入 JS 的字符串都必须转义 —— 否则一个带引号的参数就能拆坏整段脚本。
 */
class PageProbeScriptTest {

    private val requestId = "probe-1-test"
    private fun script() = PageProbeScript.buildFetchAllScript(PageProbeScript.defaultCalls(), requestId)
    private fun scheduleScript() =
        PageProbeScript.buildScheduleQueryScript("2026-2027-1", 13, requestId)

    @Test
    @DisplayName("默认探针是 user/info 与 schedule/school/time 两条")
    fun defaultCalls() {
        val calls = PageProbeScript.defaultCalls()
        assertEquals(2, calls.size)
        assertEquals("user", calls[0].first)
        assertEquals("/jwmobile/biz/user/info", calls[0].second)
        assertEquals("cal", calls[1].first)
        assertEquals("schedule/school/time", calls[1].second)
    }

    @Test
    @DisplayName("user/info 走绝对路径；其余自动拼 /jwmobile/biz/v410/ 前缀")
    fun pathPrefixingRuleIsInScript() {
        val script = script()
        assertTrue(script.contains("/jwmobile/biz/v410/"), "缺少 v410 前缀规则")
        assertTrue(script.contains("indexOf('/jwmobile/')===0"), "缺少绝对路径判定")
        assertTrue(script.contains("/jwmobile/biz/user/info"))
        assertTrue(script.contains("schedule/school/time"))
    }

    @Test
    @DisplayName("GET 脚本只发只读 GET 且带 credentials:include（瑞数签名靠同源 cookie）")
    fun scriptIsReadOnlyAndSameOrigin() {
        val script = script()
        assertTrue(script.contains("credentials:'include'"))
        assertTrue(script.contains("method:'GET'"))
        for (forbidden in listOf("POST", "PUT", "DELETE", "setInterval", "setTimeout", "submit(")) {
            assertFalse(script.contains(forbidden), "GET 探针脚本里不该出现 $forbidden")
        }
    }

    @Test
    @DisplayName("课表探针是只读 POST：Content-Type=application/json，body 只有 xnxqdm+skzc")
    fun scheduleQueryIsReadOnlyPostWithJsonBody() {
        val script = scheduleScript()
        assertTrue(script.contains("method:'POST'"), "课表探针必须是 POST")
        assertTrue(script.contains("headers:{'Content-Type':'application/json'}"), "缺 JSON 内容类型")
        assertTrue(script.contains("body:JSON.stringify({xnxqdm:term,skzc:week})"), "请求体与 cloud/login.py:270 不一致")
        assertTrue(script.contains("/jwmobile/biz/v410/"), "课表探针没走 v410 前缀")
        assertTrue(script.contains("schedule/querySchedule"), "端点写错了")
        assertTrue(script.contains("credentials:'include'"), "POST 也必须带同源 cookie，否则瑞数签名不成立")
        for (forbidden in listOf("PUT", "DELETE", "setInterval", "setTimeout")) {
            assertFalse(script.contains(forbidden), "课表探针里出现 $forbidden：它必须严格只读")
        }
        assertEquals(1, Regex("method:'POST'").findAll(script).count(), "POST 次数不是 1")
    }

    @Test
    @DisplayName("课表探针取到的 term/week 真的被拼进了脚本（换一组值脚本必须跟着变）")
    fun scheduleQueryCarriesContextValues() {
        val other = PageProbeScript.buildScheduleQueryScript("2025-2026-2", 7, "rid-2")
        assertTrue(other.contains(PageProbeScript.escapeJsString("2025-2026-2")), "term 没有进脚本")
        assertTrue(other.contains(",7,"), "week 没有进脚本")
        assertFalse(other.contains(PageProbeScript.escapeJsString("2026-2027-1")), "term 串到了别的值")
    }

    @Test
    @DisplayName("回传结构就是 {status, json, raw, exc}，与 classify_probe_response 的输入一致")
    fun returnsRawProbeShape() {
        for (script in listOf(script(), scheduleScript())) {
            for (key in listOf("status", "json", "raw", "exc")) {
                assertTrue(script.contains("$key:"), "回传结构缺 $key")
            }
            assertTrue(script.contains("status:-1"), "fetch 抛异常时必须回传 status=-1")
            assertTrue(script.contains("slice(0,300)"), "raw 必须截断到 300 字符（与 Python 侧一致）")
        }
    }

    @Test
    @DisplayName("两条脚本的回传结构必须逐字相同（同一条桥接、同一份分类器）")
    fun bothScriptsShareTheSameEnvelope() {
        assertEquals(
            sharedEnvelopeOf(script()),
            sharedEnvelopeOf(scheduleScript()),
            "GET 与 POST 的 fetch 包装分叉了：同一份分类器会在两条路径上判出不同结论",
        )
    }

    @Test
    @DisplayName("结果经 SwunProbeBridge.onProbeResult(requestId, json) 回传，而不是 evaluateJavascript 的返回值")
    fun resultIsDeliveredThroughJavascriptInterface() {
        val script = script()
        assertTrue(
            script.contains("window." + PageProbeScript.BRIDGE_NAME + "." + PageProbeScript.BRIDGE_METHOD),
            "脚本没有走桥接回调：结果是 Promise，evaluateJavascript 拿不到它的值",
        )
        assertTrue(script.contains("rid"), "桥接回调必须带回 requestId，否则并发探针互相认领")
        assertTrue(script.contains(PageProbeScript.escapeJsString(requestId)), "requestId 没有注入脚本")
        for (s in listOf(script, scheduleScript())) {
            assertTrue(
                s.trimEnd().endsWith("void 0"),
                "脚本的完成值不是 undefined：evaluateJavascript 会回传一个 Promise 的序列化结果",
            )
        }
    }

    @Test
    @DisplayName("JS 字符串转义：引号/反斜杠/换行/尖括号全部被中和")
    fun escapeJsString() {
        assertEquals("'abc'", PageProbeScript.escapeJsString("abc"))
        assertEquals("'a\\'b'", PageProbeScript.escapeJsString("a'b"))
        assertEquals("'a\\\\b'", PageProbeScript.escapeJsString("a\\b"))
        assertEquals("'a\\nb'", PageProbeScript.escapeJsString("a\nb"))
        assertEquals("'a\\u003cb'", PageProbeScript.escapeJsString("a<b"))
        assertEquals("'a\\u003eb'", PageProbeScript.escapeJsString("a>b"))
        assertEquals("'a\\u0026b'", PageProbeScript.escapeJsString("a&b"))
    }

    @Test
    @DisplayName("恶意名字不能逃出字符串：拼接后的脚本里不出现裸引号")
    fun maliciousNameCannotBreakOut() {
        val evil = "x'); fetch('/evil'); ('"
        val script = PageProbeScript.buildFetchAllScript(listOf(evil to "/jwmobile/biz/user/info"), requestId)
        assertFalse(script.contains("x');"), "名字里的单引号没被转义，脚本被拆坏了")
        assertTrue(script.contains(PageProbeScript.escapeJsString(evil)))
    }

    @Test
    @DisplayName("requestId 里的引号也不能拆坏脚本（它同样是拼进去的源码）")
    fun maliciousRequestIdCannotBreakOut() {
        val evil = "x');alert(1);//"
        for (script in listOf(
            PageProbeScript.buildFetchAllScript(PageProbeScript.defaultCalls(), evil),
            PageProbeScript.buildScheduleQueryScript("2026-2027-1", 13, evil),
        )) {
            assertFalse(script.contains("x');"), "requestId 里的单引号没被转义，脚本被拆坏了")
            assertTrue(script.contains(PageProbeScript.escapeJsString(evil)))
        }
    }

    @Test
    @DisplayName("term 里的引号同样不能拆坏课表探针脚本")
    fun maliciousTermCannotBreakOut() {
        val evil = "'); alert(1); ('"
        val script = PageProbeScript.buildScheduleQueryScript(evil, 13, requestId)
        // 判据：恶意串的**原文**不能出现在脚本里（转义形态 \' 是合法且必须的，
        // 断言「不含单引号」会把正确实现判红）。
        assertFalse(script.contains(evil), "term 原文出现在脚本里：单引号没被转义，脚本可以被拆坏")
        assertTrue(script.contains(PageProbeScript.escapeJsString(evil)))
    }

    @Test
    @DisplayName("\u2028/\u2029 也转义（它们在 JS 里是换行符，会截断字符串）")
    fun lineSeparatorsAreEscaped() {
        assertEquals("'a\\u2028b'", PageProbeScript.escapeJsString("a\u2028b"))
        assertEquals("'a\\u2029b'", PageProbeScript.escapeJsString("a\u2029b"))
    }

    // ---------------- 单次通用 API 探针（[PageTransport.fetch] 的注入源） ----------------

    private fun apiScript(
        path: String,
        method: String = "GET",
        bodyJson: String? = null,
        rid: String = requestId,
    ) = PageProbeScript.buildApiCallScript(path, method, bodyJson, rid)

    @Test
    @DisplayName("单次探针的 URL 归一：/jwmobile/ 开头原样，其余补 v410 前缀")
    fun apiUrlRule() {
        assertEquals("/jwmobile/biz/user/info", PageProbeScript.apiUrl("/jwmobile/biz/user/info"))
        assertEquals("/jwmobile/biz/v410/signin/detail", PageProbeScript.apiUrl("signin/detail"))
        assertEquals(
            "/jwmobile/biz/v410/signin/checkAllowSign?activityId=x",
            PageProbeScript.apiUrl("signin/checkAllowSign?activityId=x"),
            "带查询串的相对路径也必须整体接到前缀之后",
        )
        // 前缀是拼在**前面**，不是替换：`jwmobile` 不带斜杠不算绝对路径。
        assertEquals("/jwmobile/biz/v410/jwmobile/x", PageProbeScript.apiUrl("jwmobile/x"))
    }

    @Test
    @DisplayName("单次探针把归一后的绝对 URL 写进脚本（不在 JS 里再判一次前缀）")
    fun apiScriptCarriesNormalizedUrl() {
        val script = apiScript("signin/detail")
        assertTrue(script.contains(PageProbeScript.escapeJsString("/jwmobile/biz/v410/signin/detail")))
        assertFalse(script.contains("indexOf('/jwmobile/')===0"), "前缀判定不该复制进第二条脚本")
        assertTrue(script.contains("credentials:'include'"), "任何端点都必须带同源 cookie")
        assertTrue(script.trimEnd().endsWith("void 0"), "evaluateJavascript 不能拿到 Promise 的序列化值")
    }

    @Test
    @DisplayName("GET 单次探针不带 Content-Type 与 body")
    fun apiScriptGetHasNoBody() {
        val script = apiScript("schedule/school/time")
        assertTrue(script.contains("method:'GET'"))
        assertFalse(script.contains("Content-Type"), "GET 不该带 JSON 内容类型")
        assertFalse(script.contains("body:"), "GET 不该带 body")
    }

    @Test
    @DisplayName("POST 单次探针带 JSON 内容类型与逐字不变的 body")
    fun apiScriptPostCarriesJsonBody() {
        val body = """{"kbid":"1","week":13}"""
        val script = apiScript("lesson/queryCurrentLesson", "POST", body)
        assertTrue(script.contains("method:'POST'"))
        assertTrue(script.contains("headers:{'Content-Type':'application/json'}"))
        assertTrue(script.contains(PageProbeScript.escapeJsString(body)), "body 必须原样进脚本")
    }

    @Test
    @DisplayName("body 里的引号不能拆坏单次探针脚本")
    fun apiScriptEscapesBody() {
        val evil = """{"a":"');alert(1);//"}"""
        val script = apiScript("signin/sign", "POST", evil)
        assertFalse(script.contains(evil), "body 原文出现在脚本里：单引号没被转义")
        assertTrue(script.contains(PageProbeScript.escapeJsString(evil)))
    }

    @Test
    @DisplayName("method 与 requestId 同样是拼进去的源码，必须转义")
    fun apiScriptEscapesMethodAndRequestId() {
        val evilMethod = "GE'; fetch('/evil'); //"
        val script = apiScript("signin/detail", evilMethod)
        assertFalse(script.contains("GE');"), "method 里的单引号没被转义")
        assertTrue(script.contains(PageProbeScript.escapeJsString(evilMethod)))
        val evilRid = "x');alert(1);//"
        assertTrue(apiScript("signin/detail", rid = evilRid).contains(PageProbeScript.escapeJsString(evilRid)))
    }

    @Test
    @DisplayName("单次探针与批量探针共用同一份回传结构（同一份分类器）")
    fun apiScriptSharesTheSameEnvelope() {
        assertEquals(sharedEnvelopeOf(script()), sharedEnvelopeOf(apiScript("signin/detail")))
        assertTrue(apiScript("signin/detail").contains("status:-1"), "fetch 抛异常必须回传 -1")
        assertTrue(apiScript("signin/detail").contains("slice(0,300)"))
    }

    /** 从脚本里截出回传结构那一段，用于逐字比对。 */
    private fun sharedEnvelopeOf(script: String): String {
        val start = script.indexOf("return {status:")
        assertTrue(start >= 0, "脚本里找不到回传结构：$script")
        val end = script.indexOf("};}", start)
        assertTrue(end > start, "回传结构没有闭合")
        return script.substring(start, end)
    }
}
