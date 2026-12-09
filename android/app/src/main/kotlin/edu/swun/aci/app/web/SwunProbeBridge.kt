package edu.swun.aci.app.web

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import edu.swun.aci.signer.HealthResult
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.PageProbeScript
import edu.swun.aci.signer.PageTransport
import edu.swun.aci.signer.ProbeEnvelope
import edu.swun.aci.signer.ProbeReport
import edu.swun.aci.signer.RawProbeResponse
import edu.swun.aci.signer.ScheduleQueryProbe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * 探针结果的 JS 桥接对象 —— **前台全屏页与后台离屏 WebView 共用的那一个**。
 *
 * 为什么必须共用：真机排查时最常见的结论是「前台手动登录能看见数据，后台离屏探针
 * 却一直超时」。如果两边的桥接是两份实现，这个差异永远归因不清 —— 它可能是会话、
 * 可能是 UA、也可能只是某个桥接方法名拼错了一个字母。共用同一个类之后，「探针能不能
 * 回传」在两处有同一个答案，剩下的差异才轮到会话/UA。
 *
 * 通道是 [PageProbeScript.BRIDGE_NAME] 的 `JavascriptInterface`，**不是**
 * `evaluateJavascript` 的返回值：注入的脚本是 async 函数，返回值是 Promise，
 * evaluateJavascript 会把它序列化成 `"{}"`。靠返回值拿结果的实现每一轮都静默失败。
 */
class SwunProbeBridge(private val onPayload: (requestId: String, payloadJson: String) -> Unit) {

    /**
     * 桥接方法。名字必须与 [PageProbeScript.BRIDGE_METHOD] 一致（脚本里按常量拼）。
     *
     * 回调发生在 WebView 的 JS 线程，统一投回主线程：等待表的增删都在主线程，
     * 这样不存在「回调先到、映射还没填」或反之的竞争。
     */
    @JavascriptInterface
    fun onProbeResult(requestId: String?, payloadJson: String?) {
        if (requestId.isNullOrEmpty() || payloadJson == null) return
        Handler(Looper.getMainLooper()).post { onPayload(requestId, payloadJson) }
    }
}

/**
 * 一次探针请柬的结局。四种必须分开，因为处置不同：
 *  - [Payload]：桥接真的回调了（内容是待解析的 JSON 文本），可以分类；
 *  - [Timeout]：脚本可能根本没跑（about:blank / JS 被拦）或桥接没注册，可等下一轮；
 *  - [Redirected]：等的时候页面**又起了一次导航**（瑞数二次刷新），结论没成立，
 *    应当等新页 finishing 后**立刻重试**而不是干等满 25 秒；
 *  - [Cancelled]：WebView 正在销毁，这一轮已经不属于任何人了。
 */
sealed class ProbeReply {

    data class Payload(val json: String) : ProbeReply()

    data class Timeout(val seconds: Long) : ProbeReply()

    /** 页面在等回传期间又导航了：旧页上下文连同注入的脚本一起被换掉。 */
    data class Redirected(val fromUrl: String?) : ProbeReply()

    /** WebView 被销毁 / 通道被清空。 */
    data object Cancelled : ProbeReply()
}

/**
 * 注入探针脚本并等待桥接回传的通道。**每个 WebView 一份**，但两处调用点共用同一套实现。
 *
 * 四条职责，都是「错一次就会静默失败」的地方：
 *  1. `install` 必须**在第一次 loadUrl 之前**调用（脚本一加载完就会回调）；
 *  2. 每次请求换一个 requestId，等待表在 `finally` 里清理（泄漏一次就是一份内存）；
 *  3. 超时用协程 `withTimeoutOrNull`，**不用** CountDownLatch 阻塞主线程；
 *  4. [abortForRedirect] 把「页面正在刷新」从「超时」里分出来 —— 这是 2026-11-27 真机
 *     `预热 api_error · 探针回传超时（25 秒）` 的根因：瑞数 412 挑战完成后的二次刷新
 *     会把刚注入的脚本一起冲掉，而旧实现在这里只有「等满 25 秒」一个出口。
 */
class ProbeChannel(private val timeoutMs: Long = DEFAULT_TIMEOUT_MS) {

    /** 等待中的请求：requestId -> (回传通道, 发出时的页面 URL)。 */
    private val pendingProbes = HashMap<String, Pending>()
    private val requestSeq = AtomicInteger(0)

    /**
     * 本通道挂载的那个 WebView。
     *
     * 为什么必须有：onPageStarted 是**每个** WebView 各自回调的，而离屏探针在
     * destroy() 时还会让旧 View 跑一次 about:blank 导航。旧 View 的回调若被当成
     * 「本轮页面刷新」，每一轮都会白重试一次（表现为探针永远 api_error）。
     */
    private var owner: WebView? = null

    private class Pending(val deferred: CompletableDeferred<ProbeReply>, val fromUrl: String?)

    private val bridge = SwunProbeBridge { requestId, payloadJson ->
        deliver(requestId, payloadJson)
    }

    /** 把桥接对象挂到 WebView 上。同一实例重复调用是幂等的（同名接口会被替换）。 */
    fun install(view: WebView) {
        owner = view
        view.addJavascriptInterface(bridge, PageProbeScript.BRIDGE_NAME)
    }

    /**
     * 在当前页跑一轮完整探针：GET 两段 + （上下文齐了才发的）只读 POST 课表。
     *
     * 返回 [ProbeReport] 而不是裸 [HealthResult]：课表结论与「页面刷新过」都必须能
     * 上屏 / 进日志，而它们不能压进同一个四态里（那会让「接口坏了」与「页面在刷新」
     * 变成同一个字符串，调用方无法分别处置）。
     */
    suspend fun probeOnce(view: WebView, requireUser: Boolean = true): ProbeReport {
        val reply = request(view) { requestId ->
            PageProbeScript.buildFetchAllScript(PageProbeScript.defaultCalls(), requestId)
        }
        if (reply is ProbeReply.Redirected) {
            return ProbeReport(
                HealthResult(HealthState.API_ERROR, "页面在探针回传前又刷新了一次（瑞数二次导航）"),
                redirected = true,
            )
        }
        val envelope = envelopeOf(reply)
            ?: return ProbeReport(unusableReply(reply))
        val base = ProbeEnvelope.combine(envelope, requireUser)
        return ProbeReport(base, scheduleOf(view, envelope, base))
    }

    /**
     * 只跑一轮**聚合**探针，丢掉课表细节。保留给「自动重登后复探」这类只关心四态的调用点。
     */
    suspend fun runOnce(view: WebView, requireUser: Boolean = true): HealthResult =
        probeOnce(view, requireUser).result

    /**
     * 单次任意端点请求 —— [PageTransport.fetch] 的实现底座。
     *
     * 与 [probeOnce] 共用 [request]：requestId 的唯一生成点必须只有一处，否则两端的
     * 等待表会错位（2026-11-27 真机 25 秒超时的形态）。
     */
    suspend fun fetchRaw(
        view: WebView,
        path: String,
        method: String = "GET",
        bodyJson: String? = null,
    ): RawProbeResponse {
        val reply = request(view) { requestId ->
            PageProbeScript.buildApiCallScript(path, method, bodyJson, requestId)
        }
        return rawResponseOf(reply)
    }

    /**
     * 收到 `onPageStarted` 时调用：把当前等待中的探针标记为「页面刷新中」。
     *
     * 为什么不是直接丢弃等待表：丢弃会让 `deferred.await()` 永远挂到超时。必须
     * **complete 一个显式结局**，让等待方立刻醒来并按新页重试。
     *
     * @param view 发起导航的那个 WebView；不是本通道的主人就一律忽略（旧 View 的
     *             回调不属于本轮，误判会让每一轮都白重试一次）。
     * @param ownerUrl 该 WebView 当前承载的页面 URL。
     */
    fun abortForRedirect(view: WebView, ownerUrl: String?) {
        if (owner !== view) return
        abortAllForRedirect(ownerUrl)
    }

    internal fun abortAllForRedirect(ownerUrl: String?) {
        val snapshot = pendingProbes.entries.toList()
        for ((id, pending) in snapshot) {
            pending.deferred.complete(ProbeReply.Redirected(ownerUrl))
            pendingProbes.remove(id)
        }
    }

    /** 是否还有等待中的探针（`onPageStarted` 用它决定要不要打扰）。 */
    fun hasPending(): Boolean = pendingProbes.isNotEmpty()

    /** 丢弃所有等待中的请求（WebView 即将销毁时调）。等待方会拿到 [ProbeReply.Cancelled]。 */
    fun clear() {
        val snapshot = pendingProbes.values.toList()
        pendingProbes.clear()
        for (pending in snapshot) pending.deferred.complete(ProbeReply.Cancelled)
    }

    /**
     * 只负责「生成唯一 requestId + 构造脚本 + 发脚本 + 等回传」，解析交给 [probeOnce]。
     *
     * 必须接收 `buildScript: (requestId) -> String` 而不是成品脚本字符串：
     * 2026-11-27 真机 25 秒超时的根因就是调用方与 `request()` 各调了一次 [nextRequestId]，
     * 注入 JS 里的 rid 与 `pendingProbes` 里的键永远错位，桥接回传全部被静默丢弃。
     * 由本方法唯一生成并向下传递，从结构上杜绝两端 `requestId` 分叉。
     */
    suspend fun request(view: WebView, buildScript: (requestId: String) -> String): ProbeReply =
        dispatch(
            fromUrl = view.url,
            buildScript = buildScript,
            evaluate = { script -> view.evaluateJavascript(script, null) },
        )

    internal suspend fun dispatch(
        fromUrl: String?,
        buildScript: (requestId: String) -> String,
        evaluate: (String) -> Unit,
    ): ProbeReply {
        val requestId = nextRequestId()
        val script = buildScript(requestId)
        val deferred = CompletableDeferred<ProbeReply>()
        pendingProbes[requestId] = Pending(deferred, fromUrl)
        return try {
            evaluate(script)
            withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: ProbeReply.Timeout(timeoutMs / 1000)
        } finally {
            // 超时 / 取消 / 正常返回都要清理：这一项持有 WebView 回调闭包。
            pendingProbes.remove(requestId)
        }
    }

    /** 供桥接回调与 JVM 单测投递回传；找不到对应 pending 返回 false。 */
    internal fun deliver(requestId: String, payloadJson: String): Boolean {
        val pending = pendingProbes[requestId] ?: return false
        return pending.deferred.complete(ProbeReply.Payload(payloadJson))
    }

    // ---------------- 内部工具 ----------------

    /**
     * 两段 GET 都通过后追加一次只读 POST 课表探针。
     *
     * 三个前置条件缺一不可：
     *  1. 基础探针本身 OK（会话/上下文都不通时，再发 POST 只会换个地方报错）；
     *  2. term 与 week 都拿到了（缺一个就 `skipped`，绝不回退成第 1 周）；
     *  3. 回传期间没有再次导航（同样按 redirect 处理）。
     */
    private suspend fun scheduleOf(
        view: WebView,
        envelope: Map<String, Any?>,
        base: HealthResult,
    ): ScheduleQueryProbe.Outcome? {
        if (base.state != HealthState.OK) return null
        val context = ScheduleQueryProbe.contextOf(envelope)
        if (!context.ready) return ScheduleQueryProbe.skipped(context)
        val reply = request(view) { requestId ->
            PageProbeScript.buildScheduleQueryScript(
                term = context.term.orEmpty(),
                week = context.week ?: 0,
                requestId = requestId,
            )
        }
        if (reply is ProbeReply.Redirected) {
            return ScheduleQueryProbe.Outcome(
                HealthState.API_ERROR,
                "课表探针跳过 · 页面在回传前刷新了一次",
                "querySchedule 回传前页面刷新",
            )
        }
        val scheduleEnvelope = envelopeOf(reply)
            ?: return ScheduleQueryProbe.Outcome(
                HealthState.API_ERROR,
                "课表探针 api_error · " + unusableReply(reply).detail,
                unusableReply(reply).detail,
            )
        return ScheduleQueryProbe.evaluate(scheduleEnvelope, context)
    }

    /** 回传 -> Map；超时 / 非 JSON 一律 null（由调用方转成对应的显式失败）。 */
    private fun envelopeOf(reply: ProbeReply): Map<String, Any?>? {
        if (reply !is ProbeReply.Payload) return null
        return try {
            toMap(JSONObject(reply.json))
        } catch (e: Exception) {
            null
        }
    }

    /** 把一个「不可用回传」翻成四态：超时 / 刷新 / 取消 三者的话术不能混。 */
    private fun unusableReply(reply: ProbeReply): HealthResult = when (reply) {
        is ProbeReply.Timeout -> HealthResult(
            HealthState.API_ERROR,
            "探针回传超时（" + reply.seconds + " 秒内没有收到桥接回调）",
        )
        is ProbeReply.Redirected -> HealthResult(
            HealthState.API_ERROR,
            "页面在探针回传前又刷新了一次（瑞数二次导航）",
        )
        ProbeReply.Cancelled -> HealthResult(HealthState.API_ERROR, "探针通道已关闭（WebView 正在销毁）")
        is ProbeReply.Payload -> HealthResult(HealthState.API_ERROR, "桥接回传不是合法 JSON")
    }

    /** [ProbeReply] -> [RawProbeResponse]：四种「不可用回传」各成一态，绝不并成一个 -1。 */
    internal fun rawResponseOf(reply: ProbeReply): RawProbeResponse = when (reply) {
        is ProbeReply.Payload -> parseRawProbePayload(reply.json)
        is ProbeReply.Redirected -> RawProbeResponse(
            status = PageTransport.TRANSPORT_FAILURE_STATUS,
            body = null,
            raw = "页面在请求回传前触发二次导航",
            redirected = true,
        )
        is ProbeReply.Timeout -> RawProbeResponse(
            status = PageTransport.TRANSPORT_FAILURE_STATUS,
            body = null,
            raw = "探针回传超时（" + reply.seconds + " 秒内没有收到桥接回调）",
            exc = "timeout",
        )
        ProbeReply.Cancelled -> RawProbeResponse(
            status = PageTransport.TRANSPORT_FAILURE_STATUS,
            body = null,
            raw = "探针通道已关闭（WebView 正在销毁）",
            exc = "cancelled",
        )
    }

    private fun nextRequestId(): String =
        "probe-" + requestSeq.incrementAndGet() + "-" + System.nanoTime()

    companion object {
        /** 与离屏探针同一口径：单轮上限 25 秒（锁屏时首帧可能很慢）。 */
        const val DEFAULT_TIMEOUT_MS: Long = 25_000L
    }
}

/**
 * 桥接回传 JSON -> [RawProbeResponse]。internal 是为了能在 JVM 单测里直接喂样本。
 *
 * 两条判据必须分开：**能拿到状态码的业务响应**与**拿不到状态码的传输失败**。
 * 把前者压成 -1 会让 412 与超时变成同一件事；把后者硬塞 200 会让弱网络被当成业务结论。
 */
internal fun parseRawProbePayload(payloadJson: String): RawProbeResponse {
    val obj = try {
        Json.parseToJsonElement(payloadJson) as? JsonObject
    } catch (e: Exception) {
        null
    } ?: return RawProbeResponse(
        status = PageTransport.TRANSPORT_FAILURE_STATUS,
        body = null,
        raw = "桥接回传不是合法 JSON",
        exc = payloadJson.take(120),
    )
    val status = (obj["status"] as? JsonPrimitive)?.content?.toIntOrNull()
        ?: return RawProbeResponse(
            status = PageTransport.TRANSPORT_FAILURE_STATUS,
            body = null,
            raw = "桥接回传缺少 status",
            exc = payloadJson.take(120),
        )
    // json 只认对象：JS 侧对数组 / 基本类型已置 null，这里再挡一次是不让
    // 「200 + 数组」被分类器当成正常业务体。
    return RawProbeResponse(
        status = status,
        body = obj["json"] as? JsonObject,
        raw = obj.stringOrNull("raw"),
        exc = obj.stringOrNull("exc"),
    )
}

/** 取字符串字段；JSON null / 数字一律 null（JsonNull 也是 JsonPrimitive，必须按 isString 挡）。 */
private fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** 桥接回传的 JSON -> Kotlin 结构。递归转成 Map/List，交给纯函数 [ProbeEnvelope]。 */
internal fun toMap(json: JSONObject): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    for (key in json.keys()) {
        out[key] = when (val value = json.get(key)) {
            is JSONObject -> toMap(value)
            is org.json.JSONArray -> (0 until value.length()).map { index ->
                val item = value.get(index)
                if (item is JSONObject) toMap(item) else item
            }
            JSONObject.NULL -> null
            else -> value
        }
    }
    return out
}
