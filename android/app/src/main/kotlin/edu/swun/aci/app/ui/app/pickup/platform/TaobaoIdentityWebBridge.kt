package edu.swun.aci.app.ui.app.pickup.platform

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import edu.swun.aci.app.ui.app.pickup.BarcodeRect
import edu.swun.aci.app.ui.app.pickup.OfficialIdentityCodeState
import edu.swun.aci.app.ui.app.pickup.OfficialParcelExtraction
import edu.swun.aci.app.ui.app.pickup.OfficialPickupWebBridge
import edu.swun.aci.app.ui.app.pickup.PickupCodePolicy
import edu.swun.aci.app.ui.app.pickup.PickupNavigationDecision
import edu.swun.aci.app.ui.app.pickup.PickupOfficialConfig
import edu.swun.aci.app.ui.app.pickup.WaitingPickupSnapshot
import edu.swun.aci.app.web.WebViewProfile
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONTokener
import kotlin.coroutines.resume

/**
 * 淘宝官方身份码 H5 的受控 WebView 桥梁（#12）。
 *
 * 它只做一件事：把官方页面**自己画出来**的条码图片原样投影成
 * [OfficialIdentityCodeState.Ready] 的字节。不解析数字、不做 OCR、不按数字重画条码。
 *
 * 安全边界（ADR 0017）：
 *  - 登录、滑块风控全部留在官方页面，App 不碰账号与验证码；
 *  - 只放行 HTTPS 固定域名，外部 scheme（`taobao://`、`intent://` 等）一律拦截；
 *  - 图片字节只在内存里流转，不写文件、不进日志；
 *  - 页面暂停只暂停这一个 WebView，绝不调用全局 `pauseTimers()`；
 *  - 离开页面由 [release] 停止加载并销毁渲染实例。
 *
 * WebView 必须由宿主页面通过 [ensureWebView] 交给 `AndroidView` 挂载；没有挂载时
 * 不创建，避免在组合之外偷偷起一个渲染实例。
 */
class TaobaoIdentityWebBridge(context: Context) : OfficialPickupWebBridge {

    private val context: Context = context
    private val handler = Handler(Looper.getMainLooper())

    private val _identityCode =
        MutableStateFlow<OfficialIdentityCodeState>(OfficialIdentityCodeState.Loading)
    override val identityCode: StateFlow<OfficialIdentityCodeState> =
        _identityCode.asStateFlow()

    private var webView: WebView? = null
    private var active: Boolean = true
    private var released: Boolean = false
    private var pageLoadedAtMillis: Long = 0L

    /** 只用于避免同一张条码每 2 秒重复解码与重组；不落盘、不出内存。 */
    private var lastReadyBytes: ByteArray? = null

    // ---------------------------------------------------------------- #14 待取页同步

    /**
     * 手动同步时临时加载待取页的 WebView。
     *
     * 与身份码投影 WebView 分开：同步要刷新到 `m-end-school-tab/home`，若复用同一个
     * 实例，正在展示的条码会被待取页顶掉。这里按需创建、提取完立即销毁。
     */
    private var waitingWebView: WebView? = null
    private var waitingHost: ViewGroup? = null
    private var waitingContinuation: CancellableContinuation<OfficialParcelExtraction>? = null
    private var waitingNoiseSeen: Boolean = false
    private var waitingStableEmptyCount: Int = 0
    private var waitingStartedAtMillis: Long = 0L

    private val waitingTimeoutRunnable = Runnable {
        finishWaitingExtraction(OfficialParcelExtraction.Failed("waiting-page-timeout"))
    }

    private val waitingProbeRunnable = object : Runnable {
        override fun run() {
            val view = waitingWebView ?: return
            if (released || waitingContinuation == null) return
            view.evaluateJavascript(PickupOfficialConfig.waitingExtractionProbeScript) { raw ->
                handleWaitingProbe(decodeJsString(raw))
            }
        }
    }

    private val probeRunnable = object : Runnable {
        override fun run() {
            val view = webView ?: return
            if (released || !active) return
            view.evaluateJavascript(PickupOfficialConfig.projectionProbeScript) { raw ->
                handleProbeResult(raw)
            }
            scheduleProbe(PickupOfficialConfig.PROBE_INTERVAL_MILLIS)
        }
    }

    /**
     * 创建或取回受控 WebView；只在 `AndroidView.factory` 里调用（主线程）。
     *
     * 先在离屏容器里挂载、再让页面按官方自己的节奏刷新；卡片读的是 [identityCode]。
     */
    fun ensureWebView(): WebView {
        webView?.let { return it }
        val view = createWebView()
        webView = view
        released = false
        active = true
        scheduleProbe(PickupOfficialConfig.PROBE_INTERVAL_MILLIS)
        return view
    }

    override fun reload() {
        if (released) return
        val view = webView ?: return
        resetProjection()
        view.reload()
    }

    override fun onHostPaused() {
        active = false
        handler.removeCallbacks(probeRunnable)
        webView?.onPause()
    }

    override fun onHostResumed() {
        if (released) return
        active = true
        webView?.onResume()
        scheduleProbe(0L)
    }

    override fun release() {
        if (released) return
        released = true
        active = false
        handler.removeCallbacksAndMessages(null)
        cancelWaitingExtraction()
        lastReadyBytes = null

        val view = webView ?: return
        webView = null
        // 顺序与离屏探针一致：停加载 → about:blank → 移除子视图 → 销毁。
        view.stopLoading()
        view.loadUrl("about:blank")
        view.removeAllViews()
        view.clearHistory()
        view.destroy()
        _identityCode.value = OfficialIdentityCodeState.Loading
    }

    /**
     * 手动同步：用同一份淘宝登录态加载校园待取页，读取页面已渲染的文本后提取待取包裹。
     *
     * 只做一次加载与提取，不后台轮询；提取完立即销毁临时 WebView。登录、滑块与页面
     * 内容都留在官方页面内，App 不读取 Cookie、不打印正文。
     */
    override suspend fun extractPendingParcels(): OfficialParcelExtraction =
        withContext(Dispatchers.Main.immediate) {
            if (released) {
                return@withContext OfficialParcelExtraction.Failed("bridge-released")
            }
            suspendCancellableCoroutine<OfficialParcelExtraction> { continuation ->
                startWaitingExtraction(continuation)
            }
        }

    private fun startWaitingExtraction(
        continuation: CancellableContinuation<OfficialParcelExtraction>,
    ) {
        if (released) {
            continuation.resumeWith(
                Result.success(OfficialParcelExtraction.Failed("bridge-released")),
            )
            return
        }
        if (waitingContinuation != null) {
            continuation.resumeWith(
                Result.success(OfficialParcelExtraction.Failed("sync-already-running")),
            )
            return
        }
        waitingContinuation = continuation
        waitingNoiseSeen = false
        waitingStableEmptyCount = 0
        waitingStartedAtMillis = SystemClock.elapsedRealtime()
        continuation.invokeOnCancellation { handler.post { cancelWaitingExtraction() } }

        // WebView 创建或加载抛异常时不能把 continuation 晾在一边：
        // 清掉挂起状态并如实失败，否则下一次同步永远卡在 "sync-already-running"。
        try {
            val view = createWaitingWebView()
            waitingWebView = view
            attachOffscreen(view)
            view.loadUrl(PickupOfficialConfig.TAOBAO_WAITING_PICKUP_URL)
            handler.postDelayed(waitingTimeoutRunnable, WAITING_TIMEOUT_MILLIS)
        } catch (e: Exception) {
            if (e is CancellationException) {
                waitingContinuation = null
                cleanupWaitingExtraction()
                throw e
            }
            val pending = waitingContinuation
            waitingContinuation = null
            cleanupWaitingExtraction()
            if (pending != null && pending.isActive) {
                pending.resume(OfficialParcelExtraction.Failed("waiting-page-create-failed"))
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWaitingWebView(): WebView = WebView(context).apply {
        WebViewProfile.apply(this)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                // 与身份码页同一套 HTTPS + 固定域名 allowlist；外部 scheme 不交给系统。
                return PickupCodePolicy.navigationDecision(request.url.toString()) !=
                    PickupNavigationDecision.ALLOW
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (released || waitingContinuation == null) return
                // 官方页面的核心列表通常晚于 onPageFinished；留一点渲染时间再探测。
                handler.removeCallbacks(waitingProbeRunnable)
                handler.postDelayed(waitingProbeRunnable, WAITING_SETTLE_MILLIS)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (request?.isForMainFrame == true) {
                    finishWaitingExtraction(
                        OfficialParcelExtraction.Failed("waiting-page-load-failed"),
                    )
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                val status = errorResponse?.statusCode ?: return
                if (request?.isForMainFrame == true && status >= 400) {
                    finishWaitingExtraction(
                        OfficialParcelExtraction.Failed("waiting-page-http-error"),
                    )
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?,
            ): Boolean {
                // 渲染进程崩溃：App 不跟随崩溃；结束这次同步并如实失败，
                // 由调用方决定是否让用户重试或回官方网页。
                finishWaitingExtraction(
                    OfficialParcelExtraction.Failed("waiting-renderer-gone"),
                )
                return true
            }
        }

        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                // 只做标记判断，不回显任何控制台内容：页面日志可能带取件码或账号信息。
                if (PickupOfficialConfig.containsSecondaryNoise(
                        consoleMessage?.message().orEmpty(),
                    )
                ) {
                    waitingNoiseSeen = true
                }
                return true
            }
        }
    }

    private fun handleWaitingProbe(result: String?) {
        if (released || waitingContinuation == null) return
        if (result == null || result == PickupOfficialConfig.PROBE_PENDING) {
            // 页面还没渲染好：稳定性计数清零，继续轮询直到超时。
            waitingStableEmptyCount = 0
            val elapsed = SystemClock.elapsedRealtime() - waitingStartedAtMillis
            if (elapsed >= WAITING_READY_TIMEOUT_MILLIS) {
                finishWaitingExtraction(
                    OfficialParcelExtraction.Failed("waiting-page-timeout"),
                )
            } else {
                handler.postDelayed(
                    waitingProbeRunnable,
                    PickupOfficialConfig.PROBE_INTERVAL_MILLIS,
                )
            }
            return
        }

        when {
            result == PickupOfficialConfig.PROBE_LOGIN ->
                finishWaitingExtraction(OfficialParcelExtraction.LoginRequired)

            result == PickupOfficialConfig.PROBE_CHALLENGE ->
                finishWaitingExtraction(OfficialParcelExtraction.ChallengeRequired)

            result.startsWith(PickupOfficialConfig.PROBE_SNAPSHOT) -> {
                val snapshot = PickupOfficialConfig.parseWaitingSnapshot(
                    result.removePrefix(PickupOfficialConfig.PROBE_SNAPSHOT),
                )
                handleWaitingSnapshot(snapshot)
            }

            result.startsWith(PickupOfficialConfig.PROBE_ERROR) ->
                finishWaitingExtraction(
                    OfficialParcelExtraction.Failed("waiting-script-error"),
                )

            else -> finishWaitingExtraction(
                OfficialParcelExtraction.Failed("waiting-probe-unknown"),
            )
        }
    }

    /**
     * 待取页快照 → 同步结果。
     *
     * 明确空态（命中「暂无待取」）立即下结论；推断空（只有通用关键词，多半是
     * 首个探针的页面骨架）必须攒够连续稳定性才下结论，否则继续 2s 轮询，
     * 等包裹出现或超时 settled。
     */
    private fun handleWaitingSnapshot(snapshot: WaitingPickupSnapshot) {
        when (snapshot) {
            is WaitingPickupSnapshot.Parsed -> {
                waitingStableEmptyCount = 0
                finishWaitingExtraction(snapshot.toExtraction(waitingNoiseSeen))
            }

            is WaitingPickupSnapshot.Empty -> {
                if (snapshot.explicit) {
                    waitingStableEmptyCount = 0
                    finishWaitingExtraction(snapshot.toExtraction(waitingNoiseSeen))
                    return
                }
                waitingStableEmptyCount += 1
                val elapsed = SystemClock.elapsedRealtime() - waitingStartedAtMillis
                when {
                    PickupOfficialConfig.shouldConcludeEmpty(
                        waitingStableEmptyCount,
                        elapsed,
                    ) -> finishWaitingExtraction(
                        OfficialParcelExtraction.Extracted(
                            parcels = emptyList(),
                            secondaryNoiseIgnored = snapshot.noiseIgnored || waitingNoiseSeen,
                        ),
                    )

                    elapsed >= WAITING_READY_TIMEOUT_MILLIS -> finishWaitingExtraction(
                        OfficialParcelExtraction.Failed("waiting-page-timeout"),
                    )

                    else -> handler.postDelayed(
                        waitingProbeRunnable,
                        PickupOfficialConfig.PROBE_INTERVAL_MILLIS,
                    )
                }
            }

            is WaitingPickupSnapshot.Failed -> {
                waitingStableEmptyCount = 0
                finishWaitingExtraction(snapshot.toExtraction(waitingNoiseSeen))
            }
        }
    }

    private fun WaitingPickupSnapshot.toExtraction(
        consoleNoise: Boolean,
    ): OfficialParcelExtraction = when (this) {
        is WaitingPickupSnapshot.Parsed -> OfficialParcelExtraction.Extracted(
            parcels = parcels,
            secondaryNoiseIgnored = noiseIgnored || consoleNoise,
        )

        is WaitingPickupSnapshot.Empty -> OfficialParcelExtraction.Extracted(
            parcels = emptyList(),
            secondaryNoiseIgnored = noiseIgnored || consoleNoise,
        )

        is WaitingPickupSnapshot.Failed -> OfficialParcelExtraction.Failed(reason)
    }

    /** 结束一次同步：先销毁临时 WebView，再把结果交回协调器。 */
    private fun finishWaitingExtraction(outcome: OfficialParcelExtraction) {
        val continuation = waitingContinuation ?: return
        waitingContinuation = null
        cleanupWaitingExtraction()
        // 协程可能已被取消；只在仍活跃时恢复，避免二次恢复。
        if (continuation.isActive) continuation.resume(outcome)
    }

    /** 页面销毁 / 协程取消：结束挂起的同步并清理临时 WebView。 */
    private fun cancelWaitingExtraction() {
        val continuation = waitingContinuation
        waitingContinuation = null
        cleanupWaitingExtraction()
        if (continuation != null && continuation.isActive) {
            continuation.resume(OfficialParcelExtraction.Failed("bridge-released"))
        }
    }

    private fun cleanupWaitingExtraction() {
        handler.removeCallbacks(waitingProbeRunnable)
        handler.removeCallbacks(waitingTimeoutRunnable)
        val view = waitingWebView ?: return
        waitingWebView = null
        waitingHost?.removeView(view)
        waitingHost = null
        view.stopLoading()
        view.loadUrl("about:blank")
        view.removeAllViews()
        view.clearHistory()
        view.destroy()
    }

    /** 临时 WebView 需要一个窗口宿主才会稳定执行脚本；挂在 decorView 上但不可见。 */
    private fun attachOffscreen(view: WebView) {
        val parent = context.findPickupActivity()?.window?.decorView as? ViewGroup ?: return
        view.visibility = View.INVISIBLE
        try {
            parent.addView(view, ViewGroup.LayoutParams(1, 1))
            waitingHost = parent
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            waitingHost = null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView = WebView(context).apply {
        // 配置只有一份来源；这里只补身份码投影需要的显式收紧。
        WebViewProfile.apply(this)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            // 身份码页不需要混合内容；主动内容一律不放开。
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // target=_blank 不另开窗口，导航收回当前 WebView。
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        // 这个实例只负责投影，不接收输入：避免离屏页面抢焦点或弹出软键盘。
        isFocusable = false
        isFocusableInTouchMode = false

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                val decision = PickupCodePolicy.navigationDecision(request.url.toString())
                // 外部 scheme 与白名单外的主机不交给系统，也不留在页面里。
                return decision != PickupNavigationDecision.ALLOW
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                resetProjection()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                pageLoadedAtMillis = SystemClock.elapsedRealtime()
                lastReadyBytes = null
                _identityCode.value = OfficialIdentityCodeState.Loading
                scheduleProbe(0L)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (request?.isForMainFrame == true) {
                    failProjection("official-page-load-failed")
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?,
            ) {
                val status = errorResponse?.statusCode ?: return
                if (request?.isForMainFrame == true && status >= 400) {
                    failProjection("official-page-http-error")
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?,
            ): Boolean {
                // 渲染进程崩溃：App 不跟随崩溃；安全拆掉已死的渲染实例，
                // 卡片回落到官方网页，不展示空白或过期条码。
                handler.removeCallbacks(probeRunnable)
                pageLoadedAtMillis = 0L
                lastReadyBytes = null
                val dead = webView
                webView = null
                if (dead != null) {
                    try {
                        dead.stopLoading()
                        dead.loadUrl("about:blank")
                        dead.removeAllViews()
                        dead.clearHistory()
                        dead.destroy()
                    } catch (_: Exception) {
                        // 已死的实例拆不动也无妨：状态已置失败，不再碰它。
                    }
                }
                _identityCode.value =
                    OfficialIdentityCodeState.ProjectionFailed("网页渲染进程意外退出")
                return true
            }
        }
        // 官方页面的脚本弹窗照常工作；多窗口已关闭，不实现 onCreateWindow。
        webChromeClient = WebChromeClient()
        loadUrl(PickupCodePolicy.TAOBAO_IDENTITY_URL)
    }

    private fun resetProjection() {
        pageLoadedAtMillis = 0L
        lastReadyBytes = null
        handler.removeCallbacks(probeRunnable)
        _identityCode.value = OfficialIdentityCodeState.Loading
    }

    private fun failProjection(reason: String) {
        pageLoadedAtMillis = 0L
        handler.removeCallbacks(probeRunnable)
        _identityCode.value = OfficialIdentityCodeState.ProjectionFailed(reason)
    }

    private fun scheduleProbe(delayMillis: Long) {
        handler.removeCallbacks(probeRunnable)
        if (released || !active) return
        handler.postDelayed(probeRunnable, delayMillis)
    }

    private fun handleProbeResult(raw: String?) {
        if (released) return
        val result = decodeJsString(raw) ?: return
        when {
            result == PickupOfficialConfig.PROBE_LOGIN -> {
                _identityCode.value = OfficialIdentityCodeState.LoginRequired
            }

            result == PickupOfficialConfig.PROBE_CHALLENGE -> {
                _identityCode.value = OfficialIdentityCodeState.ChallengeRequired
            }

            result == PickupOfficialConfig.PROBE_PENDING -> {
                val loadedAt = pageLoadedAtMillis
                if (loadedAt > 0L &&
                    SystemClock.elapsedRealtime() - loadedAt >=
                    PickupOfficialConfig.READY_TIMEOUT_MILLIS
                ) {
                    _identityCode.value =
                        OfficialIdentityCodeState.ProjectionFailed("official-barcode-not-found")
                }
            }

            result.startsWith(PickupOfficialConfig.PROBE_READY) -> {
                val bytes = decodeImageDataUrl(
                    result.removePrefix(PickupOfficialConfig.PROBE_READY),
                )
                publishBarcodeBytes(bytes)
            }

            result.startsWith(PickupOfficialConfig.PROBE_RECT) -> {
                // 跨域图片读不出像素：从 WebView 已渲染的像素里裁同一块。
                // 不额外发请求、不做 OCR、不按数字重画条码。
                val rect = PickupOfficialConfig.parseBarcodeRect(
                    result.removePrefix(PickupOfficialConfig.PROBE_RECT),
                )
                publishBarcodeBytes(rect?.let { cropWebViewRect(it) })
            }

            result.startsWith(PickupOfficialConfig.PROBE_ERROR) -> {
                _identityCode.value =
                    OfficialIdentityCodeState.ProjectionFailed("projection-script-error")
            }
        }
    }

    /** 同一张图不重复推送，避免卡片每 2 秒重新解码一遍。 */
    private fun publishBarcodeBytes(bytes: ByteArray?) {
        when {
            // 跨域且当前视口裁不出来：如实失败，不碰数字、不重画。
            bytes == null || bytes.isEmpty() ->
                _identityCode.value =
                    OfficialIdentityCodeState.ProjectionFailed(
                        "official-barcode-cross-origin-unavailable",
                    )

            lastReadyBytes?.contentEquals(bytes) == true -> Unit

            else -> {
                lastReadyBytes = bytes
                _identityCode.value = OfficialIdentityCodeState.Ready(bytes)
            }
        }
    }

    /**
     * 按官方视口矩形从当前 WebView 像素里裁条码。
     *
     * 视口不可用（宽高为 0）或裁剪失败时返回 null，调用方回落到
     * 「官方条码跨域且当前不可裁剪」的诚实失败。
     */
    private fun cropWebViewRect(rect: BarcodeRect): ByteArray? {
        val view = webView ?: return null
        if (view.width <= 0 || view.height <= 0) return null
        return try {
            val full = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(full))
            var left = (rect.left * rect.dpr).toInt()
            var top = (rect.top * rect.dpr).toInt()
            var width = (rect.width * rect.dpr).toInt()
            var height = (rect.height * rect.dpr).toInt()
            if (width <= 0 || height <= 0) return null
            left = left.coerceIn(0, full.width - 1)
            top = top.coerceIn(0, full.height - 1)
            width = width.coerceAtMost(full.width - left)
            height = height.coerceAtMost(full.height - top)
            if (width <= 0 || height <= 0) return null
            val cropped = Bitmap.createBitmap(full, left, top, width, height)
            val out = java.io.ByteArrayOutputStream()
            if (!cropped.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
            out.toByteArray().takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    private fun decodeJsString(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return try {
            JSONTokener(raw).nextValue() as? String
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    private fun decodeImageDataUrl(value: String): ByteArray? {
        if (!value.startsWith("data:image/")) return null
        val marker = value.indexOf(";base64,")
        if (marker < 0) return null
        return try {
            Base64.decode(value.substring(marker + ";base64,".length), Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private companion object {
        /** 单次同步的总超时：页面/网络一直没有可用结果时如实失败。 */
        const val WAITING_TIMEOUT_MILLIS = 25_000L

        /** 页面加载完成后留出的渲染时间，再开始轮询提取。 */
        const val WAITING_SETTLE_MILLIS = 1_200L

        /** 页面已加载但正文一直没渲染好时，多久后报超时。 */
        const val WAITING_READY_TIMEOUT_MILLIS = 18_000L
    }
}
