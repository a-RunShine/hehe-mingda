package edu.swun.aci.app.ui.app.pickup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 取件码调试页的纯策略。
 *
 * 这里只测「页面能不能做某件事」——真正的 WebView 登录与出码必须真机验证。
 * 导航白名单与 60 秒重载最容易在改版时被顺手放宽，所以每条都单独钉住。
 */
class PickupCodePolicyTest {

    @Test
    fun `默认身份码页是淘宝_菜鸟页仍可切换`() {
        assertEquals(PickupIdentityPage.TAOBAO, PickupCodePolicy.DEFAULT_IDENTITY_PAGE)
        assertEquals(
            PickupCodePolicy.TAOBAO_IDENTITY_URL,
            PickupCodePolicy.identityUrl(PickupCodePolicy.DEFAULT_IDENTITY_PAGE),
        )
        assertEquals(
            PickupCodePolicy.CAINIAO_IDENTITY_URL,
            PickupCodePolicy.identityUrl(PickupIdentityPage.CAINIAO),
        )
        assertEquals(
            PickupNavigationDecision.ALLOW,
            PickupCodePolicy.navigationDecision(PickupCodePolicy.TAOBAO_WAITING_PICKUP_URL),
        )
    }

    @Test
    fun `组合取件码站点码为空时_地址不携带站点参数`() {
        assertEquals(
            CombinedPickupUrlResult.Ready(PickupCodePolicy.COMBINED_PICKUP_URL_BASE),
            PickupCodePolicy.combinedPickupUrl(""),
        )
        // 只有空格也按空值处理：允许验证无参数页面。
        assertEquals(
            CombinedPickupUrlResult.Ready(PickupCodePolicy.COMBINED_PICKUP_URL_BASE),
            PickupCodePolicy.combinedPickupUrl("   "),
        )
    }

    @Test
    fun `组合取件码站点码非数字时拒绝`() {
        val rejected = listOf("abc", "12a34", "-1", "12 34", "１２３")
        for (input in rejected) {
            assertEquals(
                input,
                CombinedPickupUrlResult.RejectedNonNumeric,
                PickupCodePolicy.combinedPickupUrl(input),
            )
        }
    }

    @Test
    fun `组合取件码正常数字拼到地址末尾`() {
        // 测试用占位数字，不是任何真实站点码。
        val result = PickupCodePolicy.combinedPickupUrl("  0000  ")
        assertEquals(
            CombinedPickupUrlResult.Ready(
                PickupCodePolicy.COMBINED_PICKUP_URL_BASE + "&stationCode=0000",
            ),
            result,
        )
        // 拼接后的地址仍必须落在导航白名单内。
        assertEquals(
            PickupNavigationDecision.ALLOW,
            PickupCodePolicy.navigationDecision((result as CombinedPickupUrlResult.Ready).url),
        )
    }

    @Test
    fun `允许菜鸟淘宝及其登录域名的HTTPS导航`() {
        val allowed = listOf(
            PickupCodePolicy.CAINIAO_IDENTITY_URL,
            PickupCodePolicy.TAOBAO_IDENTITY_URL,
            "https://cnlogin.cainiao.com/login",
            "https://login.taobao.com/member/login.jhtml",
            "https://passport.alipay.com/mini/scan.htm",
            "https://gw.alicdn.com/static/app.js",
        )
        for (url in allowed) {
            assertEquals(url, PickupNavigationDecision.ALLOW, PickupCodePolicy.navigationDecision(url))
        }
    }

    @Test
    fun `拦截非HTTPS与外部scheme`() {
        assertEquals(
            PickupNavigationDecision.BLOCK_INSECURE,
            PickupCodePolicy.navigationDecision("http://page.cainiao.com/identity-code"),
        )
        val external = listOf(
            "intent://scan/#Intent;scheme=taobao;end",
            "taobao://m.taobao.com/tbopen/index.html",
            "alipays://platformapi/startapp",
            "file:///sdcard/cookie.txt",
            "content://com.example/secret",
            "javascript:alert(1)",
            "about:blank",
        )
        for (url in external) {
            assertEquals(url, PickupNavigationDecision.BLOCK_EXTERNAL_SCHEME, PickupCodePolicy.navigationDecision(url))
        }
    }

    @Test
    fun `拦截白名单之外的HTTPS且不按字符串包含放行`() {
        val blocked = listOf(
            "https://example.com/",
            "https://evilcainiao.com/",
            "https://cainiao.com.evil.example/",
            "https://taobao.com.cn/",
        )
        for (url in blocked) {
            assertEquals(url, PickupNavigationDecision.BLOCK_HOST_NOT_ALLOWED, PickupCodePolicy.navigationDecision(url))
        }
    }

    @Test
    fun `空地址与畸形地址按无效拦截`() {
        assertEquals(PickupNavigationDecision.BLOCK_INVALID, PickupCodePolicy.navigationDecision(null))
        // 有 https 前缀但没有主机
        assertEquals(PickupNavigationDecision.BLOCK_INVALID, PickupCodePolicy.navigationDecision("https:///path"))
    }

    @Test
    fun `离开不足60秒不重载_达到60秒才重载`() {
        assertFalse(PickupCodePolicy.shouldReloadOnResume(1_000L, 1_000L + 59_999L))
        assertTrue(PickupCodePolicy.shouldReloadOnResume(1_000L, 1_000L + 60_000L))
        assertTrue(PickupCodePolicy.shouldReloadOnResume(1_000L, 1_000L + 90_000L))
    }

    @Test
    fun `没有暂停记录或时钟回退时不重载`() {
        assertFalse(PickupCodePolicy.shouldReloadOnResume(null, 120_000L))
        // 可注入时钟回拨不应该触发一次无意义的重载。
        assertFalse(PickupCodePolicy.shouldReloadOnResume(120_000L, 60_000L))
    }

    @Test
    fun `驿收发已安装才拉起App_未安装走安装提示`() {
        assertEquals(YishoufaLaunch.OPEN_APP, PickupCodePolicy.yishoufaLaunch(installed = true))
        assertEquals(YishoufaLaunch.NEED_INSTALL, PickupCodePolicy.yishoufaLaunch(installed = false))
    }

    @Test
    fun `调试构建或debuggable应用才显示入口_release不可见`() {
        assertTrue(PickupCodePolicy.entryVisible(debugBuild = true, applicationDebuggable = false))
        assertTrue(PickupCodePolicy.entryVisible(debugBuild = false, applicationDebuggable = true))
        assertTrue(PickupCodePolicy.entryVisible(debugBuild = true, applicationDebuggable = true))
        assertFalse(PickupCodePolicy.entryVisible(debugBuild = false, applicationDebuggable = false))
    }

    @Test
    fun `Cookie清理只认菜鸟淘宝阿里域名`() {
        assertTrue(PickupCodePolicy.isPickupCookieHost("page.cainiao.com"))
        assertTrue(PickupCodePolicy.isPickupCookieHost("login.taobao.com"))
        assertTrue(PickupCodePolicy.isPickupCookieHost("passport.alipay.com"))
        assertTrue(PickupCodePolicy.isPickupCookieHost("CAINIAO.COM"))
        assertFalse(PickupCodePolicy.isPickupCookieHost("example.com"))
        assertFalse(PickupCodePolicy.isPickupCookieHost("evilcainiao.com"))
        assertFalse(PickupCodePolicy.isPickupCookieHost(null))
        assertEquals("cainiao.com", PickupCodePolicy.registrableDomain("page.cainiao.com"))
        assertNull(PickupCodePolicy.registrableDomain("example.com"))
    }

    @Test
    fun `过期Cookie串只带名字不带原值_可以附加Domain`() {
        val plain = PickupCodePolicy.expiredCookie("_tb_token_")
        assertTrue(plain.startsWith("_tb_token_=;"))
        assertTrue(plain.contains("Expires=Thu, 01 Jan 1970 00:00:00 GMT"))
        assertTrue(plain.contains("Path=/"))
        assertFalse(plain.contains("secret-value"))

        val withDomain = PickupCodePolicy.expiredCookie("cookie2", ".taobao.com")
        assertTrue(withDomain.endsWith("; Domain=.taobao.com"))
    }

    @Test
    fun `系统分享只在入口可见时接收纯文本`() {
        assertEquals(
            SharedTextDecision.Accept("取件码：0000，请到南区驿站取件。"),
            PickupCodePolicy.sharedTextDecision(
                isSendAction = true,
                mimeType = "text/plain",
                text = "取件码：0000，请到南区驿站取件。",
                entryVisible = true,
            ),
        )
    }

    @Test
    fun `release入口不可见时忽略分享_即使文本可识别`() {
        assertEquals(
            SharedTextDecision.Ignore,
            PickupCodePolicy.sharedTextDecision(
                isSendAction = true,
                mimeType = "text/plain",
                text = "取件码：0000",
                entryVisible = false,
            ),
        )
    }

    @Test
    fun `非分享动作_非纯文本_空的分享内容一律忽略`() {
        val ignored = listOf(
            PickupCodePolicy.sharedTextDecision(true, "text/plain", null, entryVisible = false),
            PickupCodePolicy.sharedTextDecision(false, "text/plain", "取件码：0000", true),
            PickupCodePolicy.sharedTextDecision(true, null, "取件码：0000", true),
            PickupCodePolicy.sharedTextDecision(true, "image/png", "取件码：0000", true),
            PickupCodePolicy.sharedTextDecision(true, "text/html", "取件码：0000", true),
            PickupCodePolicy.sharedTextDecision(true, "text/plain", null, true),
            PickupCodePolicy.sharedTextDecision(true, "text/plain", "  \n ", true),
        )
        assertEquals(List(ignored.size) { SharedTextDecision.Ignore }, ignored)
    }

    @Test
    fun `超长分享文本明确拒绝_恰好到上限仍接收`() {
        val atLimit = "取".repeat(ParcelNotificationParser.MAX_TEXT_LENGTH)
        assertEquals(
            SharedTextDecision.Accept(atLimit),
            PickupCodePolicy.sharedTextDecision(
                isSendAction = true,
                mimeType = "text/plain",
                text = atLimit,
                entryVisible = true,
            ),
        )

        val tooLong = atLimit + "多一位"
        assertEquals(
            SharedTextDecision.RejectedTooLong,
            PickupCodePolicy.sharedTextDecision(
                isSendAction = true,
                mimeType = "text/plain",
                text = tooLong,
                entryVisible = true,
            ),
        )
    }

    @Test
    fun `上游地址与白名单的唯一来源是OfficialConfig_别名保持一致`() {
        assertEquals(PickupOfficialConfig.TAOBAO_IDENTITY_URL, PickupCodePolicy.TAOBAO_IDENTITY_URL)
        assertEquals(PickupOfficialConfig.CAINIAO_IDENTITY_URL, PickupCodePolicy.CAINIAO_IDENTITY_URL)
        assertEquals(
            PickupOfficialConfig.TAOBAO_WAITING_PICKUP_URL,
            PickupCodePolicy.TAOBAO_WAITING_PICKUP_URL,
        )
        assertEquals(
            PickupOfficialConfig.COMBINED_PICKUP_URL_BASE,
            PickupCodePolicy.COMBINED_PICKUP_URL_BASE,
        )
        assertEquals(PickupOfficialConfig.YISHOUFA_PACKAGE, PickupCodePolicy.YISHOUFA_PACKAGE)
        assertEquals(PickupOfficialConfig.COOKIE_PROBE_URLS, PickupCodePolicy.cookieProbeUrls())
    }

    @Test
    fun `投影失败原因给出中文前缀并附原代号`() {
        assertEquals(
            "官方页面上没找到条码，可能改版了（official-barcode-not-found）",
            PickupCodePolicy.identityFailureHint("official-barcode-not-found"),
        )
        assertEquals(
            "官方条码跨域且当前不可裁剪（official-barcode-cross-origin-unavailable）",
            PickupCodePolicy.identityFailureHint("official-barcode-cross-origin-unavailable"),
        )
        assertEquals(
            "网页渲染进程意外退出",
            PickupCodePolicy.identityFailureHint("网页渲染进程意外退出"),
        )
        assertEquals(
            "官方页面投影失败（weird-code）",
            PickupCodePolicy.identityFailureHint("weird-code"),
        )
    }

    @Test
    fun `Cookie探测入口覆盖两个主页面与登录主机`() {
        val urls = PickupCodePolicy.cookieProbeUrls()
        assertTrue(urls.any { it.contains("page.cainiao.com") })
        assertTrue(urls.any { it.contains("login.taobao.com") })
        assertTrue(urls.any { it.contains("passport.alipay.com") })
        // 探测地址本身也必须落在导航白名单内，避免清理时跳出取件域名。
        for (url in urls) {
            assertEquals(url, PickupNavigationDecision.ALLOW, PickupCodePolicy.navigationDecision(url))
        }
    }
}
