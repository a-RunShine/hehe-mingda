package edu.swun.aci.app.web

import android.content.Context
import android.content.MutableContextWrapper
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebViewClient
import edu.swun.aci.signer.AuthSessionCookies
import edu.swun.aci.signer.CasLoginContract
import edu.swun.aci.signer.CasPageScript
import edu.swun.aci.signer.CookieClearOutcome
import edu.swun.aci.signer.CredentialLoad
import edu.swun.aci.signer.HealthResult
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.JwcUrl
import edu.swun.aci.signer.PageProbeScript
import edu.swun.aci.signer.PageTransport
import edu.swun.aci.signer.ProbeReport
import edu.swun.aci.signer.RawProbeResponse
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.ReloginOutcome
import edu.swun.aci.signer.ReloginResult
import edu.swun.aci.signer.SessionCookiePlan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * 无 Activity 的离屏 [WebView] 探针 —— Slice 0 要验证的最高风险链路。
 *
 * 三个必须成立的机制（技术栈报告 §2.2）：
 *  1. **同进程共享 CookieManager / DomStorage**。离屏 WebView 不另建数据目录，它读的
 *     就是 UI 登录页写进去的那一份 —— 这是「手动 CAS 登录一次、后台一直复用」的前提。
 *  2. **绝不调用 [WebView.pauseTimers]**。它是全局静态效果，会冻死同进程所有 WebView
 *     的 JS 定时器；UI Activity 退到后台时调一下，后台探针当场卡死。本工程任何地方
 *     都不许出现它。
 *  3. **节拍由 Kotlin 协程驱动**。锁屏时 Chromium 会把 JS 的 setTimeout/setInterval
 *     压到分钟级，所以 JS 里只有「单次 fetch」，没有定时器。
 *
 * WebSettings 与 UA 刻意**不在这里写第二份**：全部来自 [WebViewProfile]。
 * 前台全屏登录页与这里的配置一旦分叉，「前台能看见、后台探不通」就再也归因不清
 * （真机反馈的两个蓝点正是这个形态）。桥接回传同理走共享的 [ProbeChannel]。
 *
 * 线程模型：WebView 的**创建与销毁必须在主线程**（Android 硬约束），所以本类所有
 * suspend 方法都以 [Dispatchers.Main] 收口；等待一律用协程挂起（[delay] /
 * [CompletableDeferred]），**不用 CountDownLatch 阻塞主线程** —— 阻塞主线程会让
 * 本应用 UI 直接 ANR，而探针要跑整整一分钟。
 */
class OffscreenWebViewProbe(private val appContext: Context) {

    private var webView: WebView? = null

    /** 与前台全屏页共用的桥接通道（同一个类，不同的实例）。 */
    private val probeChannel = ProbeChannel()

    /**
     * 本代次的页面加载信号。**不是对象字段的共享单例**：
     * 每次 [loadAndAwait] 都换一个新的 deferred，并且带自增代次。
     * 旧 WebView（`destroy()` 里的 about:blank）或中途 302/412 的回调会被代次挡掉。
     */
    private var pageDone: CompletableDeferred<Unit>? = null

    /** 当前 `pageDone` 属于第几代导航（-`1` = 没有在等）。 */
    @Volatile
    private var pageDoneGen: Int = -1

    /**
     * 这一轮只接受这个 host 的 `onPageFinished`。
     * 空表示不限制：正常预热允许页面真的跳到 CAS。
     */
    @Volatile
    private var pageDoneExpectedHost: String? = null
    @Volatile
    private var lastPageStartedAtMs: Long = 0L
    @Volatile
    private var lastPageFinishedAtMs: Long = 0L
    @Volatile
    private var lastPageFinishedUrl: String? = null
    private val navigationGen = AtomicInteger(0)
    private val destroyed = AtomicBoolean(false)

    /**
     * 清业务会话时把教务入口挡在本地，避免未登录或弱网把页面 302 到 CAS、
     * 撞上瑞数 412，或干等满 30 秒。只在清理那一下为 true，预热探针仍走网络。
     */
    @Volatile
    private var interceptCookieClearOrigin: Boolean = false

    val isCreated: Boolean get() = webView != null

    /**
     * 创建离屏 WebView、加载教务首页完成瑞数握手，再预热探一轮。
     *
     * 为什么用 `MutableContextWrapper(applicationContext)`：WebView 持有 Context 引用，
     * 传 Activity 会泄漏；传裸 applicationContext 在部分 ROM 上又拿不到正确资源主题，
     * `MutableContextWrapper` 是两者之间的标准折中。
     */
    suspend fun createAndWarmUp(entryUrl: String = JwcUrl.JWC_MOBILE_ENTRY): HealthResult =
        withContext(Dispatchers.Main) {
            ensureCreatedAndWarmed(entryUrl)
            warmUpThenProbe()
        }

    /**
     * **只**做建 WebView + 加载首页 + 首帧缓冲，不做预热探针。
     *
     * 单独成一段是为了让 Slice 2 的页面传输能「建好就走单次 fetch」，而不是被迫吞下
     * [warmUpThenProbe] 的重试预算（那会让协调器的预算与这里的预算叠成两份）。
     */
    suspend fun ensureCreatedAndWarmed(entryUrl: String = JwcUrl.JWC_MOBILE_ENTRY) {
        withContext(Dispatchers.Main) {
            destroy()
            destroyed.set(false)

            val view = WebView(MutableContextWrapper(appContext))
            // 配置与 UA 是共享的（见 WebViewProfile）：必须在第一次 loadUrl 之前落地，
            // 加载后再改只能靠重载生效，而重载会把瑞数握手丢掉。
            WebViewProfile.apply(view)
            // 离屏 WebView **没有可见窗口**，系统默认会把它的渲染进程降到低优先级，
            // 切到后台/锁屏时直接冻结 —— 表现就是「探活通知停在某一轮不再更新」。
            // 钉成 IMPORTANT 且不因不可见而放弃（waivedWhenNotVisible=false）之后，
            // 渲染器在整个值守窗口里保持可运行。API 26+ 才有这个能力（minSdk 就是 26）。
            view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            // 桥接必须**在第一次 loadUrl 之前**注册：脚本一加载完就会回调。
            probeChannel.install(view)
            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    if (!interceptCookieClearOrigin) return null
                    val requestUrl = request?.url?.toString()
                    val entryDocument = requestUrl == JwcUrl.JWC_MOBILE_ENTRY ||
                        (request?.isForMainFrame == true && JwcUrl.hostOf(requestUrl) == JwcUrl.JWC_HOST)
                    return if (entryDocument) {
                        WebResourceResponse(
                            "text/html",
                            "UTF-8",
                            200,
                            "OK",
                            emptyMap<String, String>(),
                            ByteArrayInputStream("<!doctype html><html></html>".toByteArray()),
                        )
                    } else {
                        WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            200,
                            "OK",
                            emptyMap<String, String>(),
                            ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                }

                /**
                 * 页面**又重新起了一次导航**：瑞数 412 挑战完成后会先回一次
                 * `onPageFinished`，紧接着自己再刷新一次。
                 *
                 * 若不在这里中止等待，探针脚本会随旧页的 JS 上下文一起被二次刷新冲掉，
                 * 桥接回调永远不来 —— `deferred.await()` 干等满超时，并被误报成
                 * 「瑞数拦截」。处置：把等待中的探针结束成「页面刷新中」，让
                 * warmUpThenProbe 立刻按新页重试。
                 */
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    val started = view ?: return
                    if (started !== this@OffscreenWebViewProbe.webView) return
                    if (JwcUrl.isNavigable(url)) {
                        lastPageStartedAtMs = System.currentTimeMillis()
                    }
                    if (!probeChannel.hasPending()) return
                    Log.i(TAG, "页面在探针回传前重新导航（瑞数二次刷新），中止本轮等待")
                    probeChannel.abortForRedirect(started, url)
                }

                /**
                 * 渲染进程被低内存回收时返回 true，避免宿主进程被系统连带杀掉。
                 *
                 * 旧 WebView 已不可再用：清空引用、丢弃等待中的探针并尽力销毁，
                 * 下一次 ensureCreatedAndWarmed() 会按需重建并重新预热。
                 */
                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?,
                ): Boolean {
                    Log.w(TAG, "离屏 WebView 渲染进程终止（didCrash=" + detail?.didCrash() + "），清理后待重建")
                    handleRenderProcessGone(view)
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    // 四道收敛，缺一条都会出现「提前 resolve」：
                    //  1. 实例：旧 WebView（destroy() 里的 about:blank）的回调不属于本轮；
                    //  2. 代次：同一个 WebView 上的上一次导航也可能晚到；
                    //  3. URL：about:blank / 空 URL 不是「加载完成」；
                    //  4. 主机：清票据时只认教务域，认证页残留的完成回调不能提前结束等待。
                    if (view !== this@OffscreenWebViewProbe.webView) return
                    if (!JwcUrl.isNavigable(url)) return
                    lastPageFinishedUrl = url
                    lastPageFinishedAtMs = System.currentTimeMillis()
                    val gen = navigationGen.get()
                    if (gen != pageDoneGen) return
                    val requiredHost = pageDoneExpectedHost
                    if (requiredHost != null && !requiredHost.equals(JwcUrl.hostOf(url), ignoreCase = true)) {
                        return
                    }
                    pageDone?.complete(Unit)
                }
            }
            view.webChromeClient = WebChromeClient()
            webView = view

            loadAndAwait(view, entryUrl, expectedHostOnly = interceptCookieClearOrigin)
            // 首次探针前留一段短缓冲（[WARMUP_SETTLE_MS]）。
            // 为什么不能紧贴着 onPageFinished 就注入：瑞数 412 挑战在首个 finished
            // 之后还会自己再刷新一次。紧贴注入的脚本会撞上那次重载、连上下文一起被冲掉，
            // 表现为「预热超时 25 秒，而紧接着的第一轮只要 271ms」的灵异现象。
            // 这笔延迟同时给瑞数脚本留出首帧后的异步任务时间（它靠那个建握手）。
            // 清业务会话时页面是本地挡下来的，不必等瑞数首帧，也不该空等这 1.5 秒。
            if (!interceptCookieClearOrigin) {
                delay(WARMUP_SETTLE_MS)
            }
            // 首页加载本身可能失败（ERR_EMPTY_RESPONSE 是现场常态），不把它当死因：
            // 真正的判定交给调用方（预热探针 / 单次 fetch）。
        }
    }

    /**
     * 为清业务会话准备一个已经停在教务域的视图。
     *
     * `EM_TOKEN` 在教务域的 localStorage 里。停在空白页上删不到它，
     * 所以这里先打开 [JwcUrl.JWC_MOBILE_ENTRY]，再交给 [clearBusinessCookiesOnly]。
     * 那一步会在教务域删掉 `EM_TOKEN`，然后才切走页面、只清业务会话 Cookie。
     *
     * 这次加载走离线拦截。未登录或弱网时，真去打开教务首页会被带到 CAS、
     * 撞上瑞数，或超时停在教务域外面；清理还没开始就会被判成没清干净。
     */
    suspend fun ensureCreatedForCookieClear() {
        interceptCookieClearOrigin = true
        try {
            ensureCreatedAndWarmed(JwcUrl.JWC_MOBILE_ENTRY)
        } finally {
            interceptCookieClearOrigin = false
        }
    }

    /**
     * 同源只读探活：一轮，只要四态。**不清 cookie、不自动重登**，那是 [clearSessionAndRelogin] 的事。
     *
     * 结果经 [PageProbeScript.BRIDGE_NAME] 的 `JavascriptInterface` 回传，**不读**
     * `evaluateJavascript` 的返回值：那段脚本是一个 async 函数，返回值是 Promise，
     * `evaluateJavascript` 会把它序列化成 `{}`。靠返回值拿结果的实现每一轮都
     * 静默失败（表现为 `api_error: 探针回传缺少 user 段`）。
     */
    suspend fun probe(requireUser: Boolean = true): HealthResult = probeDetailed(requireUser).result

    /**
     * 同源只读探活：一轮，附带课表探针结论与「页面刷新过」信号。
     *
     * 为什么还要单独一个入口而不是把 [probe] 改成返回它：每轮探活与自动重登后的复探只关心
     * 四态，但「课表 N 条」与「本页刷新过」必须能上屏、能进最近运行日志 ——
     * 压进同一个四态字符串，调用方就无法分别处置（CODING_STANDARDS 第 2 条）。
     */
    suspend fun probeDetailed(requireUser: Boolean = true): ProbeReport = withContext(Dispatchers.Main) {
        val view = webView
            ?: return@withContext ProbeReport(
                HealthResult(HealthState.API_ERROR, "离屏 WebView 尚未创建"),
            )
        probeChannel.probeOnce(view, requireUser)
    }

    /**
     * 单次任意端点请求（[PageTransport.fetch] 的实现）。**不做任何重试**：
     * 重试预算归协调器，这里多一层会让两处预算叠成两份。
     */
    suspend fun fetch(
        path: String,
        method: String = "GET",
        bodyJson: String? = null,
    ): RawProbeResponse = withContext(Dispatchers.Main) {
        val view = webView
            ?: return@withContext RawProbeResponse(
                status = PageTransport.TRANSPORT_FAILURE_STATUS,
                body = null,
                raw = "离屏 WebView 尚未创建",
            )
        probeChannel.fetchRaw(view, path, method, bodyJson)
    }

    /**
     * 同上下文重载教务首页预热瑞数。**单次**，不内置重试循环。
     *
     * 返回 false 的两种情形必须区分处置：WebView 没建（调用顺序问题）与加载超时
     * （网络问题），所以后者仍会走完 loadAndAwait 的日志。
     */
    suspend fun reloadJwcIndex(): Boolean = withContext(Dispatchers.Main) {
        val view = webView ?: return@withContext false
        loadAndAwait(view, JwcUrl.JWC_MOBILE_ENTRY)
        delay(WARMUP_SETTLE_MS)
        true
    }

    /** 选择性清业务与 CAS 票据 Cookie（保留瑞数通行证），回读验证由 [clearBusinessCookiesOnly] 负责。 */
    suspend fun clearAuthSessionPreservingRushi(): CookieClearOutcome =
        withContext(Dispatchers.Main) {
            val view = webView
                ?: return@withContext CookieClearOutcome.Residual(
                    names = emptySet(),
                    locations = listOf("离屏 WebView 尚未创建，未执行清理"),
                )
            clearBusinessCookiesOnly(view)
        }

    /**
     * 用受控凭据做**唯一一次** CAS 表单提交（renew=true），并在跳回教务域后等待落地。
     *
     * 拆出来的理由：`clearSessionAndRelogin` 的「清票据」与「提交表单」是两件事，
     * 协调器需要分别调用它们（清票据失败就不该提交表单）。
     */
    suspend fun attemptSingleCasRenewLogin(username: String, password: String): ReloginResult =
        withContext(Dispatchers.Main) {
            val view = webView
                ?: return@withContext ReloginResult(
                    ReloginOutcome.NOT_READY,
                    "离屏 WebView 尚未创建",
                )
            if (!openCasFormWithRetry(view)) {
                return@withContext ReloginResult(
                    ReloginOutcome.PAGE_CONTRACT_BROKEN,
                    "CAS 登录页在 " + CasLoginContract.DEFAULT_MAX_OPEN_ATTEMPTS + " 次尝试后仍未出现表单",
                )
            }
            submitCasFormAndAwaitLanding(view, username, password)
        }

    /**
     * 预热后在**同一个 WebView 上下文**里探一轮，最多重试 [CasLoginContract.MAX_WARMUP_RETRIES] 次。
     *
     * 为什么是重载而不是新建 WebView：瑞数握手是「页面上下文里跑出来的签名」。
     * 新建一个 WebView 等于丢掉刚建立好的握手，重开只会再被拦一次（ADR-0004）。
     *
     * **两条重试理由共用一个预算**，因为处置完全相同（同上下文重载 + 短缓冲）：
     *  1. `rushi_blocked`：瑞数挑战真的瞬时失败了；
     *  2. `redirected`：探针发出后页面又刷新了一次（瑞数 412 的二次导航）。
     *     这**不是**失败，只是「这一轮问的是一张正在被换掉的页面」——
     */
    suspend fun warmUpThenProbe(): HealthResult = warmUpThenProbeDetailed().result

    /**
     * 预热后在**同一个 WebView 上下文**里探一轮（含课表探针），最多重试
     * [CasLoginContract.MAX_WARMUP_RETRIES] 次。
     *
     * 离屏冷启与「自动重登后复探」共用这一条重试路径：CAS 刚跳回教务域时页面常会再走一次
     * 瑞数二次刷新，单次无重试的 `probe()` 会立刻撞上 `redirected` 并提前报异常。
     */
    suspend fun warmUpThenProbeDetailed(): ProbeReport = withContext(Dispatchers.Main) {
        var last = probeDetailed()
        var attempts = 0
        while ((last.result.state == HealthState.RUSHI_BLOCKED || last.redirected) &&
            attempts < CasLoginContract.MAX_WARMUP_RETRIES
        ) {
            attempts++
            Log.i(
                TAG,
                (if (last.redirected) "页面二次刷新" else "检测到瞬时瑞数拦截") +
                    "，同上下文重载预热（第 $attempts/${CasLoginContract.MAX_WARMUP_RETRIES} 次）",
            )
            val view = webView ?: break
            loadAndAwait(view, JwcUrl.JWC_MOBILE_ENTRY)
            // 加载完再给瑞数脚本一点初始化时间：它就是靠首帧后的异步任务建握手的。
            delay(WARMUP_SETTLE_MS)
            last = probeDetailed()
        }
        last
    }

    /**
     * CAS 自动重登刚返回教务域后的复探。
     *
     * 为什么不能直接用 [warmUpThenProbeDetailed]（2026-11-27 真机 22:18:37）：
     * 刚从 CAS 跳回教务域时，`Authorization` / `EM_TOKEN` 换票跳转或瑞数二次刷新
     * 可能晚于第一次页面加载，导致首探直接吃一次瞬时 `code=401`（`session_expired`）。
     * 因为本方法只在 CAS 表单已提交并跳回教务域之后调用，`CASTGC` 此时是新的，
     * 在 [CasLoginContract.MAX_WARMUP_RETRIES] 预算内同上下文重载一次即可收口，
     * 全程绝不再次触碰 CAS 表单。
     */
    suspend fun warmUpPostReloginAndProbe(): ProbeReport = withContext(Dispatchers.Main) {
        var last = probeDetailed()
        var attempts = 0
        while (shouldRetryPostRelogin(last) && attempts < CasLoginContract.MAX_WARMUP_RETRIES) {
            attempts++
            Log.i(
                TAG,
                "自动重登后复探尚未就绪（state=${last.result.state.wire}, redirected=${last.redirected}），" +
                    "同上下文重载等待（第 $attempts/${CasLoginContract.MAX_WARMUP_RETRIES} 次）",
            )
            val view = webView ?: break
            loadAndAwait(view, JwcUrl.JWC_MOBILE_ENTRY)
            awaitPostCasLanding(view)
            last = probeDetailed()
        }
        last
    }

    private fun shouldRetryPostRelogin(report: ProbeReport): Boolean =
        report.redirected ||
            report.result.state == HealthState.RUSHI_BLOCKED ||
            report.result.state == HealthState.SESSION_EXPIRED

    /**
     * 选择性清业务 Cookie + `localStorage.EM_TOKEN`，然后带 `renew=true` 做**一次** CAS 表单提交。
     *
     * 三条红线：
     *  1. **绝不清瑞数通行证**：只清 [AuthSessionCookies.NAMES] 里的 6 个。清多了会让
     *     下一次请求直接 400 空体 —— 本来重新登录一次就好，变成死局。
     *  2. **绝不调用 `removeAllCookies()`**：同上。
     *  3. **表单只提交一次**：被拒即熔断返回 `cred_rejected`。每多提交一次就多一次
     *     密码错误计数，部分 CAS 会据此锁号。
     *
     * 另外两条这次补上的判据：
     *  4. 清完之后**回读验证**这 6 个名字确实消失；有残留就返回显式失败，绝不静默当成功；
     *  5. 「清 Cookie」本身也失败时（例如 CookieManager 拒绝写入），同样显式失败。
     */
    suspend fun clearSessionAndRelogin(load: CredentialLoad): ReloginResult =
        withContext(Dispatchers.Main) {
            if (webView == null) {
                return@withContext ReloginResult(
                    ReloginOutcome.NOT_READY,
                    "离屏 WebView 尚未创建",
                )
            }
            val credential = when (load) {
                is CredentialLoad.Absent -> return@withContext ReloginResult(
                    ReloginOutcome.NO_CREDENTIAL,
                    "尚未保存测试凭据（请在应用内填写并加密保存后再试）",
                )
                is CredentialLoad.Corrupt -> return@withContext ReloginResult(
                    ReloginOutcome.CREDENTIAL_CORRUPT,
                    "本地加密凭据已损坏或主密钥失效（" + load.reason + "），请重新保存",
                )
                is CredentialLoad.Present -> load.credential
            }

            when (val cleared = clearAuthSessionPreservingRushi()) {
                is CookieClearOutcome.Residual -> return@withContext ReloginResult(
                    ReloginOutcome.COOKIE_RESIDUAL,
                    "选择性清 Cookie 后回读仍有残留：" + cleared.names.joinToString(",") +
                        (if (cleared.locations.isEmpty()) "" else "（位置：" + cleared.locations.joinToString(",") + "）") +
                        " —— 自动重登前提不成立，已中止",
                )
                CookieClearOutcome.Clean -> Unit
            }

            // 已经清干净了，现在强制 CAS 弹出登录表单（有限重试在共享方法里）。
            attemptSingleCasRenewLogin(credential.username, credential.password)
        }

    /** 打开 CAS 表单 → 填一次 → 等跳回教务域；失败判据与成功出口的相对位置是硬的。 */
    private suspend fun submitCasFormAndAwaitLanding(
        view: WebView,
        username: String,
        password: String,
    ): ReloginResult {
        lastPageFinishedUrl = null
        lastPageStartedAtMs = 0L
        lastPageFinishedAtMs = 0L
        when (val submit = CasFormSubmitter(view).fillAndSubmitOnce(username, password)) {
            is SubmitOutcome.Submitted -> Unit
            is SubmitOutcome.MissingElements -> return ReloginResult(
                ReloginOutcome.PAGE_CONTRACT_BROKEN,
                "CAS 表单元素缺失（" + submit.detail + "）",
            )
            is SubmitOutcome.ValueNotSticky -> return ReloginResult(
                ReloginOutcome.PAGE_CONTRACT_BROKEN,
                "填进去的值被页面回填清空（" + submit.detail + "），未点击提交",
            )
        }

        // 提交后**先给浏览器启动导航的时间**，再开始判「被拒」。
        // 2026-11-27 真机：18:24:47 提交，18:25:14 就报 cred_rejected —— 而凭据是
        // 完全正确的。第 0ms 扫的是**提交前那张旧页**的 DOM：CAS 表单还挂在上面，
        // 里面静态躺着 display:none 的验证码占位节点，于是当场误熔断并清空了正确凭据。
        delay(SUBMIT_POLL_MS)
        val deadline = System.currentTimeMillis() + CasLoginContract.SUBMIT_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            // 顺序是硬的：**先看成功出口**，再看失败判据。
            // 反过来的代价是「跳转已经发生、DOM 还是旧页」的那一小段时间里被判成
            // 凭据被拒，而失败处置是清凭据 + 停用自动重登。宁可多等一轮，
            // 也不能把一次成功的自动重登写成熔断。
            if (JwcUrl.isJwcUrl(view.url)) {
                // 已离 CAS 域并进入教务域名：先等 `/jwmobile/auth/index` 换票跳转和
                // 落地页初始化完成再刷盘，不能在刚起跳那一瞬盲睡 1.5s 就宣布成功。
                awaitPostCasLanding(view)
                CookieManager.getInstance().flush()
                return ReloginResult.success()
            }
            detectReject(view)?.let { reason ->
                return ReloginResult(
                    ReloginOutcome.CRED_REJECTED,
                    reason,
                )
            }
            delay(SUBMIT_POLL_MS)
        }
        // 一直在 CAS 域：绝大多数是密码错 / 风控静默拦截，同样不重试。
        return ReloginResult(
            ReloginOutcome.CRED_REJECTED,
            "CAS 表单提交后超时未跳回教务域",
        )
    }

    /**
     * 只清那 6 个 cookie，并删掉 `localStorage.EM_TOKEN`，**然后回读验证**。
     *
     * 四个必须同时成立的细节：
     *  1. **枚举域**：教务（含 auth/biz）与 CAS 全部入口都要问。
     *  2. **Path**：`/jwmobile` 与 `/jwmobile/`（带尾斜杠）、`/authserver` 与 `/authserver/`
     *     在 Chromium cookie 键里是不相等的两条路径，必须全写（2026-11-27 22:18:46 真机暴露 `route,Authorization` 残留）。
     *  3. **Domain**：host-only、`.swun.edu.cn` 与目标主机名三档各写一次，并等待 `setCookie` 回调落完再 `flush()`。
     *  4. **隔离在 `about:blank` 清**：22:18:43 之前页面处于 `401 + CASTGC` 态，预热挂着的 `ktkq` SPA 会
     *     在后台发起 SSO 跳转并在清理期间写回 `route` / `Authorization`。必须在教务域删掉 `EM_TOKEN` 后、
     *     清 Cookie 前先把视图停载并切到 `about:blank`，彻底切断并发回写。
     */
    private suspend fun clearBusinessCookiesOnly(view: WebView): CookieClearOutcome {
        // 先停掉页面上的异步加载，再在教务域 origin 内清理 EM_TOKEN；随后立刻切走 `about:blank`，
        // 避免清 Cookie 与回读期间旧页面仍在跑 SSO 跳转写回 route / Authorization。
        // 视图若正停在 CAS、空白页或错误页，先在本地把教务入口拉回来，再删 EM_TOKEN。
        view.stopLoading()
        if (!SessionCookiePlan.shouldClearLocalStorage(view.url)) {
            try {
                interceptCookieClearOrigin = true
                loadAndAwait(view, JwcUrl.JWC_MOBILE_ENTRY, expectedHostOnly = true)
            } finally {
                interceptCookieClearOrigin = false
            }
        }
        val currentUrl = view.url
        var onJwcOrigin = false
        var localStorageCleared = false
        if (SessionCookiePlan.shouldClearLocalStorage(currentUrl)) {
            onJwcOrigin = true
            val removed = evaluate(
                view,
                "(function(){try{localStorage.removeItem(" +
                    PageProbeScript.escapeJsString(AuthSessionCookies.LOCAL_STORAGE_EM_TOKEN) +
                    ");return 'ok'}catch(e){return 'err'}})()",
                EVAL_TIMEOUT_MS,
            )
            localStorageCleared = unquoteJsString(removed) == "ok"
            if (!localStorageCleared) {
                Log.w(TAG, "EM_TOKEN 删除没有得到 ok（" + JwcUrl.safeOriginLabel(currentUrl) + "）")
            }
        } else {
            Log.i(TAG, "当前页不在教务域，EM_TOKEN 无法在教务域清理（" + JwcUrl.safeOriginLabel(currentUrl) + "）")
        }
        view.stopLoading()
        view.loadUrl("about:blank")
        delay(CLEAR_SETTLE_MS)

        val cookieManager = CookieManager.getInstance()
        val headers = SessionCookiePlan.ENUMERATION_URLS.map { cookieManager.getCookie(it) }
        val present = SessionCookiePlan.residualNames(headers, AuthSessionCookies.NAMES)

        for (name in present) {
            for (url in SessionCookiePlan.CLEAR_TARGET_URLS) {
                val scopes = SessionCookiePlan.domainScopesFor(url)
                for (path in SessionCookiePlan.CLEAR_PATHS) {
                    for (scope in scopes) {
                        setCookieAwait(
                            cookieManager,
                            url,
                            SessionCookiePlan.expiryCookieValue(name, path, scope),
                        )
                    }
                }
            }
        }
        cookieManager.flush()

        val after = SessionCookiePlan.ENUMERATION_URLS.map { cookieManager.getCookie(it) }
        val residual = SessionCookiePlan.residualNames(after, AuthSessionCookies.NAMES)
        val locations = if (residual.isNotEmpty()) {
            val found = SessionCookiePlan.residualLocations(
                SessionCookiePlan.ENUMERATION_URLS,
                after,
                AuthSessionCookies.NAMES,
            )
            Log.w(TAG, "选择性清 Cookie 后仍有残留：" + found.joinToString(","))
            found
        } else {
            emptyList()
        }
        return SessionCookiePlan.finishClearOutcome(
            onJwcOrigin = onJwcOrigin,
            localStorageCleared = localStorageCleared,
            cookieResidual = residual,
            cookieLocations = locations,
            originLabel = JwcUrl.safeOriginLabel(currentUrl),
        )
    }

    /** 等 `CookieManager.setCookie` 异步线程真正提交写入后再继续，防止还没写完就 `getCookie`。 */
    private suspend fun setCookieAwait(
        cookieManager: CookieManager,
        url: String,
        value: String,
    ): Boolean = withTimeoutOrNull(COOKIE_OP_TIMEOUT_MS) {
        suspendCancellableCoroutine { continuation ->
            cookieManager.setCookie(url, value) { accepted ->
                if (continuation.isActive) continuation.resume(accepted)
            }
        }
    } ?: false

    /**
     * 等待 CAS 跳转完成到最终业务页面（离开 `/jwmobile/auth/` 并经历一次 [WARMUP_SETTLE_MS] 静默）。
     */
    private suspend fun awaitPostCasLanding(view: WebView) {
        val settleDeadline = System.currentTimeMillis() + POST_CAS_SETTLE_MAX_MS
        while (System.currentTimeMillis() < settleDeadline) {
            val current = view.url
            val finished = lastPageFinishedUrl
            val settledUrl = CasLoginContract.isLandingSettled(current) &&
                CasLoginContract.isLandingSettled(finished)
            val navFinished = lastPageStartedAtMs == 0L || lastPageFinishedAtMs >= lastPageStartedAtMs
            val quietMs = System.currentTimeMillis() - lastPageFinishedAtMs
            if (settledUrl && navFinished && quietMs >= WARMUP_SETTLE_MS) {
                return
            }
            delay(LANDING_POLL_MS)
        }
    }

    /** 打开 CAS 表单，按 [CasLoginContract.DEFAULT_MAX_OPEN_ATTEMPTS] 做有限重试。 */
    private suspend fun openCasFormWithRetry(view: WebView): Boolean {
        for (attempt in 1..CasLoginContract.DEFAULT_MAX_OPEN_ATTEMPTS) {
            loadAndAwait(view, CasLoginContract.CAS_FORCE_LOGIN_URL)
            val ready = evaluate(
                view,
                "(function(){return document.querySelector(" +
                    PageProbeScript.escapeJsString(CasLoginContract.SUBMIT_SELECTOR) +
                    ")||document.querySelector(" +
                    PageProbeScript.escapeJsString(CasLoginContract.USERNAME_SELECTOR) +
                    ")?'ready':'missing'})()",
                EVAL_TIMEOUT_MS,
            )
            if (unquoteJsString(ready) == "ready") return true
            Log.i(TAG, "CAS 表单未就绪（第 $attempt/${CasLoginContract.DEFAULT_MAX_OPEN_ATTEMPTS} 次）")
            if (attempt < CasLoginContract.DEFAULT_MAX_OPEN_ATTEMPTS) {
                delay(CasLoginContract.OPEN_RETRY_DELAY_MS)
            }
        }
        return false
    }

    /**
     * 提交后判「凭据被拒」：报错文案 / 人机校验。判据与 cloud/login.py 的 _reject_reason 一致。
     *
     * **两条判据都必须先问「这个节点是否真的可见」**（[CasPageScript]）。
     *
     * 2026-11-27 真机：一次凭据完全正确的自动重登在提交后被判成
     * `cred_rejected · CAS 要求人机校验（命中 #captchaImg,#captcha,[id*=captcha]）`，
     * 于是清空了正确凭据。根因就是这里只判 `document.querySelector(...)` 有没有命中 ——
     * 而 SWUN 移动端 CAS 页**静态**带着 display:none 的 #captchaImg / #captcha /
     * #showErrorTip 占位节点。判定必须落到「真的渲染出来了」，不是「HTML 里有这个 id」。
     *
     * 顺带一条：判断本身不能带上「第 0 毫秒」的假设。调用方已经在提交后先等一个
     * [SUBMIT_POLL_MS] 再进循环，并且循环里**先看成功出口**再看这里。
     */
    private suspend fun detectReject(view: WebView): String? {
        val tip = evaluate(
            view,
            CasPageScript.buildErrorTipScript(CasLoginContract.ERROR_TIP_SELECTOR),
            EVAL_TIMEOUT_MS,
        )
        val tipText = unquoteJsString(tip)
        if (CasLoginContract.hasErrorTip(tipText)) {
            return "CAS 返回错误提示：" + RedactedSummary.scrub(tipText).take(80)
        }
        val present = evaluate(
            view,
            CasPageScript.buildCaptchaVisibilityScript(CasLoginContract.CAPTCHA_SELECTORS),
            EVAL_TIMEOUT_MS,
        )
        val hits = unquoteJsString(present).split("|").filter { it.isNotBlank() }
        if (CasLoginContract.hasCaptcha(hits)) {
            return "CAS 要求人机校验（命中 " + hits.joinToString(",") + "）"
        }
        return null
    }

    /** 渲染进程终止后的清理：只释放当前实例，下一次按需由 ensureCreatedAndWarmed 重建。 */
    private fun handleRenderProcessGone(gone: WebView?) {
        if (gone != null && gone !== webView) return
        val view = webView
        webView = null
        navigationGen.incrementAndGet()
        pageDone = null
        pageDoneGen = -1
        pageDoneExpectedHost = null
        probeChannel.clear()
        destroyed.set(true)
        if (view == null) return
        try {
            view.stopLoading()
            view.removeAllViews()
            view.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "渲染进程终止后清理 WebView 异常：" + e.javaClass.simpleName)
        }
    }

    /**
     * 销毁离屏 WebView。顺序是硬的，不能调换：
     * `stopLoading → loadUrl("about:blank") → removeAllViews → flush → destroy`。
     *
     * 为什么不直接 destroy：正在加载的页面在 destroy 时会触发渲染进程侧的竞态，
     * 表现为偶发崩溃，或「下一个 WebView 拿不到焦点」。先停、再清空、再销毁。
     */
    fun destroy() {
        val view = webView ?: return
        webView = null
        navigationGen.incrementAndGet()
        pageDone = null
        pageDoneGen = -1
        pageDoneExpectedHost = null
        probeChannel.clear()
        if (destroyed.getAndSet(true)) return
        runOnMainIfNeeded {
            try {
                view.stopLoading()
                view.loadUrl("about:blank")
                view.removeAllViews()
                CookieManager.getInstance().flush()
            } catch (e: Exception) {
                Log.w(TAG, "释放离屏 WebView 时出现异常（继续销毁）：" + e.javaClass.simpleName)
            } finally {
                try {
                    view.destroy()
                } catch (e: Exception) {
                    Log.w(TAG, "destroy 失败：" + e.javaClass.simpleName)
                }
                // 注意：这里**没有** pauseTimers()，全工程严禁调用它。
            }
        }
    }

    // 内部工具

    /**
     * 加载一个 URL 并等它真正完成。
     *
     * 两道收敛（评审 P1-1 的两个必现路径）：
     *  1. **代次**：`pageDone` 是本次调用的**局部**信号，`navigationGen` 自增。
     *     旧 WebView（`destroy()` 里的 about:blank）的回调属于上一代，直接丢掉——
     *     否则 `createAndWarmUp` 会在新页面还没加载完时就返回，随后的 `probe()`
     *     跑在 about:blank（空 origin）上，fetch 必抛异常、被判成 rushi_blocked。
     *  2. **URL**：`about:blank` / 空 URL 不算完成；302/412 的中间跳转页也不算——
     *     不收敛的话，`clearSessionAndRelogin` 会立刻去 `querySelector`，拿到 'missing'。
     */
    private suspend fun loadAndAwait(
        view: WebView,
        url: String,
        expectedHostOnly: Boolean = false,
    ) {
        val gen = navigationGen.incrementAndGet()
        val done = CompletableDeferred<Unit>()
        val expectedHost = JwcUrl.hostOf(url)
        pageDone = done
        pageDoneGen = gen
        pageDoneExpectedHost = if (expectedHostOnly) expectedHost else null
        try {
            view.loadUrl(url)
            withTimeoutOrNull(PAGE_LOAD_TIMEOUT_MS) {
                done.await()
            }
        } finally {
            if (gen == navigationGen.get() && pageDone === done) {
                pageDone = null
                pageDoneGen = -1
                pageDoneExpectedHost = null
            }
        }
        if (expectedHost != null && JwcUrl.hostOf(view.url) != expectedHost) {
            Log.i(
                TAG,
                "页面仍停在 " + JwcUrl.safeOriginLabel(view.url) + "（期望 host=" + expectedHost + "）",
            )
        }
    }

    private suspend fun evaluate(view: WebView, script: String, timeoutMs: Long): String? =
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                view.evaluateJavascript(script) { value ->
                    if (continuation.isActive) continuation.resume(value)
                }
            }
        }

    private fun runOnMainIfNeeded(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            android.os.Handler(Looper.getMainLooper()).post(block)
        }
    }


    /** evaluateJavascript 回传的是 JS 字面量：字符串带引号、且内部转义过。 */
    private fun unquoteJsString(raw: String?): String {
        val trimmed = (raw ?: "").trim()
        if (trimmed.length < 2) return ""
        if (!trimmed.startsWith("\"") || !trimmed.endsWith("\"")) return trimmed
        val body = trimmed.substring(1, trimmed.length - 1)
        val out = StringBuilder()
        var i = 0
        while (i < body.length) {
            val ch = body[i]
            if (ch == '\\' && i + 1 < body.length) {
                when (val next = body[i + 1]) {
                    'n' -> { out.append('\n'); i += 2 }
                    'r' -> { out.append('\r'); i += 2 }
                    't' -> { out.append('\t'); i += 2 }
                    '"' -> { out.append('"'); i += 2 }
                    '\\' -> { out.append('\\'); i += 2 }
                    'u' -> {
                        if (i + 5 < body.length) {
                            val code = body.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                out.append(code.toChar())
                                i += 6
                            } else {
                                out.append(next); i += 2
                            }
                        } else {
                            out.append(next); i += 2
                        }
                    }
                    else -> { out.append(next); i += 2 }
                }
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }

    private companion object {
        const val TAG = "OffscreenWebViewProbe"
        const val PAGE_LOAD_TIMEOUT_MS = 30_000L
        const val EVAL_TIMEOUT_MS = 20_000L
        const val SUBMIT_POLL_MS = 500L
        const val LANDING_POLL_MS = 300L
        const val WARMUP_SETTLE_MS = 1_500L
        const val CLEAR_SETTLE_MS = 150L
        const val COOKIE_OP_TIMEOUT_MS = 2_000L
        const val POST_CAS_SETTLE_MAX_MS = 10_000L
    }
}
