package edu.swun.aci.app

import android.webkit.WebSettings
import edu.swun.aci.app.web.UaMarkerPreference
import edu.swun.aci.app.web.WebViewProfile
import edu.swun.aci.signer.UserAgentPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 前台全屏登录页与离屏探针的**共享** WebSettings 配置。
 *
 * 为什么这条要能在 JVM 上跑：真机反馈的两个蓝点，死因里有一半是「配置缺一项」——
 * 第三方 cookie 没开（CAS 回跳后业务域没有会话）、`useWideViewPort` 没开（移动端页面
 * 按桌面宽度排版）、`databaseEnabled` 没开（登录中间态写不进去）。这些错误在真机上
 * 只表现为「一直在转」，所以必须有一条不需要真机的断言把它们钉住。
 *
 * 注意只测 [WebViewProfile.manifest]（纯数据），不测 [WebViewProfile.apply]：
 * 后者必须拿到真实 WebView 才能跑，属于真机验收的范围。
 */
class WebViewProfileTest {

    private val defaultUa =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8; wv) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"

    @Test
    fun `九个必需开关一次全开_缺一项就会卡在加载中`() {
        val manifest = WebViewProfile.manifest(defaultUa, removeWvMarker = true)
        assertTrue("瑞数签名脚本要靠 JS", manifest.javaScriptEnabled)
        assertTrue("EM_TOKEN 存在 localStorage", manifest.domStorageEnabled)
        assertTrue("登录中间态写 WebSQL/IndexedDB", manifest.databaseEnabled)
        assertTrue("不开就按桌面宽度排版", manifest.useWideViewPort)
        assertTrue("不开就显示成缩小的桌面版", manifest.loadWithOverviewMode)
        assertEquals(
            "混合内容必须是兼容模式（放行被动内容、阻止主动内容），不能 ALWAYS_ALLOW",
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE,
            manifest.mixedContentMode,
        )
        assertTrue("CookieManager.acceptCookie", manifest.acceptCookie)
        assertTrue(
            "CAS 在 authserver 域发 cookie、业务在 ktkq 域读，不开第三方 cookie 就永远回退登录",
            manifest.acceptThirdPartyCookies,
        )
        // 这一份 manifest 是显式传 removeWvMarker = true 构造的，所以这里断言它被如实
        // 传递；「默认值应该是 false」由「默认开关是保留原UA」那条钉住。
        assertTrue(manifest.removeWvMarker)
    }

    @Test
    fun `UA 按开关处理_并与纯函数逐字一致`() {
        val removed = WebViewProfile.manifest(defaultUa, removeWvMarker = true)
        assertFalse(removed.userAgent, removed.userAgent.contains("; wv)"))
        assertEquals(UserAgentPolicy.stripWebViewMarker(defaultUa), removed.userAgent)

        // 切回原 UA 对照：必须与 WebView 给的默认值一模一样，不能顺手改别的
        val kept = WebViewProfile.manifest(defaultUa, removeWvMarker = false)
        assertEquals(defaultUa, kept.userAgent)
        assertTrue(kept.userAgent.contains("; wv)"))
    }

    @Test
    fun `默认开关是保留原UA_且默认值只有一处`() {
        // 默认值是真机实测结论（含 ; wv) 的系统 UA 已 4/4 全绿），改它等于改所有用户的
        // 默认行为，所以必须有显式测试钉住，而不是只写在注释里。
        assertFalse(UaMarkerPreference.DEFAULT_REMOVE_WV_MARKER)
    }

    @Test
    fun `空 UA 不写进设置_而不是写一个空字符串`() {
        // 写空 UA 会让部分 WAF 直接 400，比不改更糟；调用方据此跳过赋值。
        assertEquals("", WebViewProfile.manifest(null, removeWvMarker = true).userAgent)
        assertEquals("", WebViewProfile.manifest("", removeWvMarker = false).userAgent)
    }

    @Test
    fun `文件访问与多窗口保持关闭_登录页不需要它们`() {
        val manifest = WebViewProfile.manifest(defaultUa, removeWvMarker = true)
        assertFalse("allowFileAccess 会把本地文件暴露给页面", manifest.allowFileAccess)
        assertFalse(manifest.allowContentAccess)
        assertFalse("多窗口会让 CAS 弹窗跑到系统浏览器里，Cookie 就不共享了", manifest.supportMultipleWindows)
    }
}
