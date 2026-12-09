package edu.swun.aci.app.web

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import edu.swun.aci.signer.CookieClearOutcome
import edu.swun.aci.signer.JwcUrl
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import kotlin.coroutines.resume

/**
 * 离屏 WebView 清业务会话：不访问教务服务器。
 *
 * 页面用本地响应挡在 `ktkq.swun.edu.cn`，CookieManager 与 localStorage 走系统实现。
 */
class OffscreenWebViewCookieClearTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var probe: OffscreenWebViewProbe? = null

    @After
    fun tearDown() {
        val current = probe
        probe = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            current?.destroy()
        }
        expire("Authorization")
        expire("RushiKeep")
    }

    @Test(timeout = 40_000)
    fun clearsStaleTokenAndAuthCookieButKeepsRushiCookie() = runBlocking {
        val seeded = evalOnJwc(
            "localStorage.setItem('EM_TOKEN','stale_token'); localStorage.getItem('EM_TOKEN')",
        )
        check(seeded?.contains("stale_token") == true) { "没能在教务域写下 EM_TOKEN：$seeded" }
        setCookie("https://ktkq.swun.edu.cn", "Authorization=abc")
        setCookie("https://ktkq.swun.edu.cn", "RushiKeep=stay")
        val before = cookieHeader()
        check(cookieNames(before).contains("Authorization")) { "Authorization 没有写上" }
        check(before.contains("RushiKeep=stay")) { "RushiKeep 没有写上" }

        val created = OffscreenWebViewProbe(context)
        probe = created
        try {
            withTimeout(15_000) {
                created.ensureCreatedForCookieClear()
                val outcome = created.clearAuthSessionPreservingRushi()
                check(outcome is CookieClearOutcome.Clean) { "期望清干净，实际 $outcome" }
            }
        } finally {
            withContext(Dispatchers.Main) { created.destroy() }
            probe = null
        }

        val left = evalOnJwc("localStorage.getItem('EM_TOKEN')")
        check(left == null || left == "null") { "EM_TOKEN 还在：$left" }
        val after = cookieHeader()
        check(!cookieNames(after).contains("Authorization")) { "Authorization 还在" }
        check(after.contains("RushiKeep=stay")) { "RushiKeep 被清掉了" }
    }

    @Test(timeout = 40_000)
    fun clearFromCasPageStillDropsEmToken() = runBlocking {
        val seeded = evalOnJwc(
            "localStorage.setItem('EM_TOKEN','stale_token'); localStorage.getItem('EM_TOKEN')",
        )
        check(seeded?.contains("stale_token") == true) { "没能在教务域写下 EM_TOKEN：$seeded" }

        val created = OffscreenWebViewProbe(context)
        probe = created
        try {
            withTimeout(20_000) {
                created.ensureCreatedForCookieClear()
                sitOnCas(created)
                val outcome = created.clearAuthSessionPreservingRushi()
                check(outcome is CookieClearOutcome.Clean) { "期望清干净，实际 $outcome" }
            }
        } finally {
            withContext(Dispatchers.Main) { created.destroy() }
            probe = null
        }

        val left = evalOnJwc("localStorage.getItem('EM_TOKEN')")
        check(left == null || left == "null") { "EM_TOKEN 还在：$left" }
    }

    private suspend fun sitOnCas(probe: OffscreenWebViewProbe) {
        val parked = park(probe, "authserver.swun.edu.cn", 2_000) { view ->
            view.stopLoading()
            view.loadDataWithBaseURL(
                "https://authserver.swun.edu.cn/authserver/login",
                "<!doctype html><html></html>",
                "text/html",
                "UTF-8",
                null,
            )
        }
        if (parked) return
        val flag = OffscreenWebViewProbe::class.java.getDeclaredField("interceptCookieClearOrigin")
        flag.isAccessible = true
        flag.set(probe, true)
        try {
            val loaded = park(probe, "authserver.swun.edu.cn", 8_000) { view ->
                view.stopLoading()
                view.loadUrl("https://authserver.swun.edu.cn/authserver/login")
            }
            check(loaded) { "没能把离屏页停到 authserver.swun.edu.cn" }
        } finally {
            flag.set(probe, false)
        }
    }

    private suspend fun park(
        probe: OffscreenWebViewProbe,
        host: String,
        timeoutMs: Long,
        load: (WebView) -> Unit,
    ): Boolean {
        withContext(Dispatchers.Main) { load(webViewOf(probe)) }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val url = withContext(Dispatchers.Main) { webViewOf(probe).url.orEmpty() }
            if (host in url) return true
            delay(30)
        }
        return false
    }

    private fun webViewOf(probe: OffscreenWebViewProbe): WebView {
        val field = OffscreenWebViewProbe::class.java.getDeclaredField("webView")
        field.isAccessible = true
        return field.get(probe) as WebView
    }

    private suspend fun evalOnJwc(script: String): String? = withContext(Dispatchers.Main) {
        val view = WebView(context)
        try {
            WebViewProfile.apply(view)
            view.layout(0, 0, 1080, 1920)
            val loaded = CompletableDeferred<Unit>()
            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse {
                    val requestUrl = request?.url?.toString()
                    val html = requestUrl == JwcUrl.JWC_MOBILE_ENTRY ||
                        (request?.isForMainFrame == true && JwcUrl.hostOf(requestUrl) == JwcUrl.JWC_HOST)
                    val body = if (html) "<!doctype html><html></html>".toByteArray() else ByteArray(0)
                    return WebResourceResponse(
                        if (html) "text/html" else "text/plain",
                        "UTF-8",
                        200,
                        "OK",
                        emptyMap<String, String>(),
                        ByteArrayInputStream(body),
                    )
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (JwcUrl.hostOf(url) == JwcUrl.JWC_HOST && !loaded.isCompleted) {
                        loaded.complete(Unit)
                    }
                }
            }
            view.loadUrl(JwcUrl.JWC_MOBILE_ENTRY)
            withTimeout(8_000) { loaded.await() }
            val result = CompletableDeferred<String?>()
            view.evaluateJavascript(script) { value ->
                if (!result.isCompleted) result.complete(value)
            }
            withTimeout(5_000) { result.await() }
        } finally {
            view.stopLoading()
            view.destroy()
        }
    }

    private suspend fun setCookie(url: String, value: String) {
        val accepted = withContext(Dispatchers.Main) {
            val manager = CookieManager.getInstance()
            manager.setAcceptCookie(true)
            withTimeout(3_000) {
                suspendCancellableCoroutine { continuation ->
                    manager.setCookie(url, value) { ok ->
                        if (continuation.isActive) continuation.resume(ok)
                    }
                }
            }.also { manager.flush() }
        }
        check(accepted) { "Cookie 没有写上" }
    }

    private suspend fun cookieHeader(): String = withContext(Dispatchers.Main) {
        CookieManager.getInstance().getCookie("https://ktkq.swun.edu.cn").orEmpty()
    }

    private fun cookieNames(header: String): Set<String> =
        header.split(';').mapNotNull { part ->
            val index = part.indexOf('=')
            if (index <= 0) null else part.substring(0, index).trim().ifEmpty { null }
        }.toSet()

    private fun expire(name: String) {
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val manager = CookieManager.getInstance()
                manager.setCookie(
                    "https://ktkq.swun.edu.cn/",
                    name + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/",
                )
                manager.flush()
            }
        } catch (_: Exception) {
            // 测试收尾。Cookie 子系统还没起来时不必让整组测试变红。
        }
    }
}
