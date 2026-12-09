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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
class GyglxtPageSession(private val appContext: Context) {

    private var webView: WebView? = null
    private var channel: ProbeChannel? = null

    /** 页面加载的结局。登录被踢回 CAS 与页面加载失败必须分开。 */
    sealed class LoadResult {
        data object Ready : LoadResult()
        data object NeedsLogin : LoadResult()
        data class Failed(val detail: String) : LoadResult()
    }

    suspend fun ensureLoaded(): LoadResult = withContext(Dispatchers.Main) {
        if (webView != null) return@withContext LoadResult.Ready
        val view = WebView(MutableContextWrapper(appContext))
        WebViewProfile.apply(view)
        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        val channel = ProbeChannel()
        channel.install(view)
        val done = CompletableDeferred<Unit>()
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (!done.isCompleted) done.complete(Unit)
            }
        }
        view.webChromeClient = WebChromeClient()
        webView = view
        this@GyglxtPageSession.channel = channel
        view.loadUrl(GYGLXT_ENTRY)
        val finished = withTimeoutOrNull(LOAD_TIMEOUT_MS) { done.await() }
        if (finished == null) {
            release()
            return@withContext LoadResult.Failed("晚打卡页面加载超时")
        }
        val url = view.url.orEmpty()
        if (!isGyglxtHost(url)) {
            release()
            return@withContext if (looksLikeLogin(url)) {
                LoadResult.NeedsLogin
            } else {
                LoadResult.Failed("晚打卡页面被重定向到未知地址")
            }
        }
        Log.i(TAG, "晚打卡页面已加载：$url")
        LoadResult.Ready
    }

    /** 在当前页面上下文里跑一段脚本；结果经 [ProbeChannel] 的桥接回传。 */
    suspend fun evaluate(buildScript: (requestId: String) -> String): ProbeReply {
        val view = webView ?: return ProbeReply.Cancelled
        val channel = channel ?: return ProbeReply.Cancelled
        return withContext(Dispatchers.Main) { channel.request(view) { rid -> buildScript(rid) } }
    }

    /** 释放 WebView。服务一次运行结束就调，不把离屏页面留到下一次。 */
    suspend fun release() = withContext(Dispatchers.Main) {
        channel?.clear()
        val view = webView
        webView = null
        channel = null
        if (view != null) {
            view.loadUrl("about:blank")
            view.destroy()
        }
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

        /** 页面首帧 + 瑞数脚本就绪的等待上限。 */
        const val LOAD_TIMEOUT_MS: Long = 25_000L

        private const val TAG = "GyglxtPageSession"
    }
}
