package edu.swun.aci.app.clockin

import android.content.Context
import android.content.MutableContextWrapper
import android.net.Uri
import android.util.Log
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import edu.swun.aci.app.web.ProbeChannel
import edu.swun.aci.app.web.ProbeReply
import edu.swun.aci.app.web.WebViewProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 晚打卡页面会话抽象，便于在 JVM 单测中替换离屏 WebView。 */
internal interface ClockInPageSession {
    suspend fun ensureLoaded(): GyglxtPageSession.LoadResult
    suspend fun refreshSsoSession(): GyglxtPageSession.LoadResult
    suspend fun evaluate(buildScript: (requestId: String) -> String): ProbeReply
    suspend fun release()
}

/**
 * 晚打卡专用页面会话：一个离屏 WebView，加载 gyglxt 页面并在页面上下文里发请求。
 *
 * 为什么必须是**页面上下文**而不是自己拼 HTTP：业务 token 由页面写入 localStorage、
 * 由页面自己的请求拦截器加进请求头；瑞数动态参数也挂在页面环境里。自己拼一套就会
 * 变成「格式对了但过不了盾」的 400/412（ADR-0013、接口图谱 §3.2）。
 *
 * 账户会话与 UI 登录页共用同一个 `CookieManager`，所以「登录一次、晚打卡复用」
 * 成立；本类不碰 Cookie 清理，也不改定位权限。
 */
class GyglxtPageSession(private val appContext: Context) : ClockInPageSession {

    private var webView: WebView? = null
    private var channel: ProbeChannel? = null

    /** 页面加载的结局。登录被踢回 CAS 与页面加载失败必须分开。 */
    sealed class LoadResult {
        data object Ready : LoadResult()
        data object NeedsLogin : LoadResult()
        data class Failed(val detail: String) : LoadResult()
    }

    override suspend fun ensureLoaded(): LoadResult = withContext(Dispatchers.Main) {
        if (webView != null) return@withContext LoadResult.Ready
        val view = createWebView()
        val firstLoad = loadUrlAndWait(view, GYGLXT_ENTRY, "晚打卡页面加载超时")
        if (firstLoad !is LoadResult.Ready) return@withContext firstLoad
        if (hasStoredToken(view)) {
            Log.i(TAG, "晚打卡页面已加载（已有 token）：${view.url.orEmpty()}")
            return@withContext LoadResult.Ready
        }
        Log.i(TAG, "晚打卡页面缺少 token，尝试通过统一认证换取公寓系统会话")
        refreshSsoSession()
    }

    /** 通过公寓系统单点登录入口（复用当前 CAS 会话）刷新页面 token。 */
    override suspend fun refreshSsoSession(): LoadResult = withContext(Dispatchers.Main) {
        val view = webView ?: createWebView()
        val ssoLoad = loadUrlAndWait(view, GYGLXT_SSO_ENTRY, "公寓系统单点登录超时")
        if (ssoLoad !is LoadResult.Ready) {
            Log.w(TAG, "公寓系统单点登录失败：$ssoLoad")
            return@withContext ssoLoad
        }
        val settled = awaitSettledToken(view)
        if (settled !is LoadResult.Ready) return@withContext settled
        val hasToken = hasStoredToken(view)
        if (hasToken) {
            Log.i(TAG, "公寓系统单点登录换取 token 成功：${view.url.orEmpty()}")
        } else {
            Log.w(TAG, "公寓系统单点登录跳转后仍未检测到 token：${view.url.orEmpty()}")
        }
        LoadResult.Ready
    }

    /** 在当前页面上下文里跑一段脚本；结果经 [ProbeChannel] 的桥接回传。 */
    override suspend fun evaluate(buildScript: (requestId: String) -> String): ProbeReply {
        val view = webView ?: return ProbeReply.Cancelled
        val channel = channel ?: return ProbeReply.Cancelled
        return withContext(Dispatchers.Main) { channel.request(view) { rid -> buildScript(rid) } }
    }

    /** 释放 WebView。服务一次运行结束就调，不把离屏页面留到下一次。 */
    override suspend fun release() = withContext(Dispatchers.Main) {
        channel?.clear()
        val view = webView
        webView = null
        channel = null
        if (view != null) {
            view.loadUrl("about:blank")
            view.destroy()
        }
    }

    private fun createWebView(): WebView {
        val view = WebView(MutableContextWrapper(appContext))
        WebViewProfile.apply(view)
        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        val probeChannel = ProbeChannel()
        probeChannel.install(view)
        view.webChromeClient = WebChromeClient()
        webView = view
        channel = probeChannel
        return view
    }

    private suspend fun loadUrlAndWait(
        view: WebView,
        targetUrl: String,
        timeoutMessage: String,
    ): LoadResult {
        val done = CompletableDeferred<Unit>()
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (!done.isCompleted) done.complete(Unit)
            }
        }
        view.loadUrl(targetUrl)
        val finished = withTimeoutOrNull(LOAD_TIMEOUT_MS) { done.await() }
        if (finished == null) {
            release()
            return LoadResult.Failed(timeoutMessage)
        }
        return checkCurrentHost(view.url.orEmpty())
    }

    private suspend fun awaitSettledToken(view: WebView): LoadResult {
        val deadline = System.currentTimeMillis() + SSO_TOKEN_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            val hostCheck = checkCurrentHost(view.url.orEmpty())
            if (hostCheck !is LoadResult.Ready) return hostCheck
            if (hasStoredToken(view)) return LoadResult.Ready
            delay(TOKEN_POLL_INTERVAL_MS)
        }
        return checkCurrentHost(view.url.orEmpty())
    }

    private suspend fun checkCurrentHost(url: String): LoadResult {
        if (isGyglxtHost(url)) return LoadResult.Ready
        release()
        return if (looksLikeLogin(url)) {
            LoadResult.NeedsLogin
        } else {
            LoadResult.Failed("晚打卡页面被重定向到未知地址")
        }
    }

    private suspend fun hasStoredToken(view: WebView): Boolean {
        val result = CompletableDeferred<String>()
        view.evaluateJavascript(
            "(function(){try{return localStorage.getItem('token')||localStorage.getItem('TOKEN')||'';}catch(e){return '';}})()",
        ) { raw ->
            if (!result.isCompleted) result.complete(raw.orEmpty())
        }
        val raw = withTimeoutOrNull(1_000L) { result.await() }.orEmpty().trim()
        val unquoted = raw.removeSurrounding("\"")
        return unquoted.isNotBlank() && !unquoted.equals("null", ignoreCase = true)
    }

    private fun isGyglxtHost(url: String?): Boolean {
        val host = runCatching { Uri.parse(url).host }.getOrNull() ?: return false
        return host.endsWith(GYGLXT_HOST, ignoreCase = true)
    }

    private fun looksLikeLogin(url: String?): Boolean {
        val text = url.orEmpty().lowercase()
        return text.contains("cas") || text.contains("login") || text.contains("authserver")
    }

    companion object {
        const val GYGLXT_HOST: String = "gyglxt.swun.edu.cn"
        const val GYGLXT_ENTRY: String = "https://gyglxt.swun.edu.cn/wxweb/"
        const val GYGLXT_SSO_ENTRY: String = "https://gyglxt.swun.edu.cn/appcas/ssoMobileLogin.jsp"

        /** 页面首帧 + 瑞数脚本就绪的等待上限。 */
        const val LOAD_TIMEOUT_MS: Long = 25_000L

        /** 单点登录跳回 SPA 后等待 token 写入 localStorage 的上限。 */
        private const val SSO_TOKEN_WAIT_MS: Long = 3_000L
        private const val TOKEN_POLL_INTERVAL_MS: Long = 150L

        private const val TAG = "GyglxtPageSession"
    }
}
