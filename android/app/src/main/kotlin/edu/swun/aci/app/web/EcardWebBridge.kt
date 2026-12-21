package edu.swun.aci.app.web

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import edu.swun.aci.campus.ecard.EcardBalanceHtmlParser
import edu.swun.aci.campus.ecard.EcardBillParser
import edu.swun.aci.campus.ecard.EcardMenuEntry
import edu.swun.aci.campus.ecard.EcardMenuParser
import edu.swun.aci.campus.ecard.EcardPaymentCode
import edu.swun.aci.campus.ecard.EcardPaymentCodeParser
import edu.swun.aci.campus.ecard.EcardSource
import edu.swun.aci.campus.ecard.EcardSummary
import edu.swun.aci.campus.ecard.EcardTransaction
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.RequestBody
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

data class EcardAccountContext(
    val userId: String = "",
    val userName: String = "",
    val realName: String = "",
    val schoolId: String = "",
    val campusType: String = "",
)

/**
 * Android 端一卡通只读桥接适配器：
 * - 复用 [NativeGatewayCampusSession] 调用 `getYktMenu.htm`；
 * - 使用受控离屏 WebView 严格限制域名白名单（`ykth5.swun.edu.cn`、`app.swun.edu.cn`），
 *   自动过瑞数 412、读取 `window.timestamp` 并跳转 `function.do`；
 * - 仅允许只读操作：余额 HTML 提取与 `POST /bill/fun_bill.do`（`date=null`）；
 * - 账号切换或退出时仅清理 `ykth5.swun.edu.cn` 作用域 Cookie（严禁 `removeAllCookies()`）。
 */
class EcardWebBridge(
    private val context: Context,
    private val nativeSession: NativeGatewayCampusSession = NativeGatewayCampusSession(context),
    private val accountProvider: () -> EcardAccountContext,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val pageTimeoutMillis: Long = DEFAULT_PAGE_TIMEOUT_MS,
) : EcardSource {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun fetchMenu(): Result<List<EcardMenuEntry>> {
        val readiness = nativeSession.ensure(CampusSite.NATIVE_GATEWAY)
        if (readiness !is SiteReadiness.Ready) {
            return Result.failure(IllegalStateException("原生网关会话未就绪"))
        }
        val account = resolveAccount().getOrElse { return Result.failure(it) }
        val paramJson = buildJsonObject {
            put("schoolId", account.schoolId)
            put("userId", account.userId)
            put("userName", account.userName)
            put("realName", account.realName)
            put("campusType", account.campusType.ifBlank { DEFAULT_CAMPUS_TYPE })
        }.toString()

        val response = nativeSession.call(
            site = CampusSite.NATIVE_GATEWAY,
            request = SiteRequest(
                path = MENU_API_PATH,
                body = RequestBody.Json(paramJson),
                idempotent = true,
            ),
        )
        return when (response) {
            is SiteResponse.Ok -> Result.success(EcardMenuParser.parse(response.raw.orEmpty()))
            is SiteResponse.SessionExpired -> Result.failure(IllegalStateException("原生网关登录已过期"))
            is SiteResponse.ShieldBlocked -> Result.failure(IllegalStateException("原生网关访问受限"))
            is SiteResponse.BusinessError -> Result.failure(IllegalStateException("一卡通菜单接口返回业务错误"))
            is SiteResponse.SignedRejected -> Result.failure(IllegalStateException("一卡通菜单请求被拒绝"))
            is SiteResponse.TransportFailed -> Result.failure(
                IllegalStateException("一卡通菜单请求失败：${RedactedSummary.scrub(response.detail)}"),
            )
        }
    }

    override suspend fun fetchBalance(menuUrl: String): Result<EcardSummary> {
        if (!isAllowedUrl(menuUrl)) {
            return Result.failure(IllegalArgumentException("不支持的一卡通域名"))
        }
        val account = resolveAccount().getOrElse { return Result.failure(it) }
        val accoId = account.userName.trim()
        val schoolId = account.schoolId.trim()
        if (accoId.isEmpty()) {
            return Result.failure(IllegalStateException("缺少学号信息，无法查询余额"))
        }
        if (schoolId.isEmpty()) {
            return Result.failure(IllegalStateException("缺少学校信息，无法查询余额"))
        }
        val htmlResult = runOffscreenScript(
            menuUrl = menuUrl,
            menuId = "data",
            accoId = accoId,
            schoolId = schoolId,
            extractJs = """(function(){var f=document.getElementById('dataForm');return f?f.outerHTML:(document.documentElement?document.documentElement.outerHTML:'');})()""",
        )
        val html = htmlResult.getOrElse { return Result.failure(it) }
        val summary = EcardBalanceHtmlParser.parse(html, fetchedAtMillis = nowMillis())
            ?: return Result.failure(IllegalStateException("未能从页面解析一卡通余额"))
        return Result.success(summary)
    }

    override suspend fun fetchTransactions(menuUrl: String): Result<List<EcardTransaction>> {
        if (!isAllowedUrl(menuUrl)) {
            return Result.failure(IllegalArgumentException("不支持的一卡通域名"))
        }
        val account = resolveAccount().getOrElse { return Result.failure(it) }
        val accoId = account.userName.trim()
        val schoolId = account.schoolId.trim()
        if (accoId.isEmpty()) {
            return Result.failure(IllegalStateException("缺少学号信息，无法查询账单"))
        }
        if (schoolId.isEmpty()) {
            return Result.failure(IllegalStateException("缺少学校信息，无法查询账单"))
        }
        val billJsonResult = runOffscreenScript(
            menuUrl = menuUrl,
            menuId = "bill",
            accoId = accoId,
            schoolId = schoolId,
            extractJs = """
                (function(){
                  var xhr=new XMLHttpRequest();
                  xhr.open('POST','/bill/fun_bill.do',false);
                  xhr.setRequestHeader('Content-Type','application/x-www-form-urlencoded; charset=UTF-8');
                  xhr.send('date=null');
                  return xhr.status>=200&&xhr.status<300?xhr.responseText:'';
                })()
            """.trimIndent(),
        )
        val raw = billJsonResult.getOrElse { return Result.failure(it) }
        return EcardBillParser.parse(raw)
    }

    override suspend fun fetchPaymentCode(menuUrl: String): Result<EcardPaymentCode> {
        if (!isAllowedUrl(menuUrl)) {
            return Result.failure(IllegalArgumentException("不支持的一卡通域名"))
        }
        val account = resolveAccount().getOrElse { return Result.failure(it) }
        val accoId = account.userName.trim()
        val schoolId = account.schoolId.trim()
        if (accoId.isEmpty()) {
            return Result.failure(IllegalStateException("缺少学号信息，无法获取付款码"))
        }
        if (schoolId.isEmpty()) {
            return Result.failure(IllegalStateException("缺少学校信息，无法获取付款码"))
        }
        val menuId = resolveMenuId(menuUrl, fallback = "qrcode")
        val rawResult = runOffscreenScript(
            menuUrl = menuUrl,
            menuId = menuId,
            accoId = accoId,
            schoolId = schoolId,
            extractJs = """
                (function(){
                  var xhr=new XMLHttpRequest();
                  xhr.open('POST','/qrcode/queryCardInfo.do',false);
                  xhr.setRequestHeader('Content-Type','application/x-www-form-urlencoded; charset=UTF-8');
                  xhr.send('');
                  return xhr.status>=200&&xhr.status<300?xhr.responseText:'';
                })()
            """.trimIndent(),
        )
        val raw = rawResult.getOrElse { return Result.failure(it) }
        return EcardPaymentCodeParser.parse(raw, fetchedAtMillis = nowMillis())
    }

    private suspend fun resolveAccount(): Result<EcardAccountContext> {
        val base = accountProvider().let {
            it.copy(
                userName = it.userName.trim(),
                userId = it.userId.trim(),
                schoolId = it.schoolId.trim(),
                campusType = it.campusType.trim().ifBlank { DEFAULT_CAMPUS_TYPE },
            )
        }
        if (base.schoolId.isNotEmpty() && base.userId.isNotEmpty()) {
            return Result.success(base)
        }

        val cacheKey = base.userName
        cachedProfile?.let { (cachedKey, profile) ->
            if (cachedKey == cacheKey && profile.schoolId.isNotEmpty()) {
                return Result.success(mergeAccount(base, profile))
            }
            if (cachedKey != cacheKey) {
                cachedProfile = null
            }
        }

        val readiness = nativeSession.ensure(CampusSite.NATIVE_GATEWAY)
        if (readiness !is SiteReadiness.Ready) {
            return Result.failure(IllegalStateException("原生网关会话未就绪"))
        }

        val response = nativeSession.call(
            site = CampusSite.NATIVE_GATEWAY,
            request = SiteRequest(
                path = SKIP_LOGIN_API_PATH,
                body = RequestBody.Json("""{"campusType":1}"""),
                idempotent = true,
            ),
        )
        val raw = when (response) {
            is SiteResponse.Ok -> response.raw.orEmpty()
            is SiteResponse.SessionExpired ->
                return Result.failure(IllegalStateException("原生网关登录已过期"))
            is SiteResponse.ShieldBlocked ->
                return Result.failure(IllegalStateException("原生网关访问受限"))
            is SiteResponse.BusinessError ->
                return Result.failure(IllegalStateException("获取一卡通账户信息失败"))
            is SiteResponse.SignedRejected ->
                return Result.failure(IllegalStateException("获取一卡通账户信息被拒绝"))
            is SiteResponse.TransportFailed ->
                return Result.failure(
                    IllegalStateException("获取一卡通账户信息失败：${RedactedSummary.scrub(response.detail)}"),
                )
        }
        val parsed = parseSkipLoginProfile(raw)
            ?: return Result.failure(IllegalStateException("未能解析一卡通学校信息"))
        val merged = mergeAccount(base, parsed)
        if (merged.schoolId.isEmpty()) {
            return Result.failure(IllegalStateException("缺少学校信息，无法查询一卡通"))
        }
        cachedProfile = cacheKey to parsed
        return Result.success(merged)
    }

    private fun mergeAccount(
        base: EcardAccountContext,
        resolved: EcardAccountContext,
    ): EcardAccountContext = base.copy(
        userId = base.userId.ifBlank { resolved.userId },
        schoolId = base.schoolId.ifBlank { resolved.schoolId },
        campusType = base.campusType.ifBlank {
            resolved.campusType.ifBlank { DEFAULT_CAMPUS_TYPE }
        },
    )

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun runOffscreenScript(
        menuUrl: String,
        menuId: String,
        accoId: String,
        schoolId: String,
        extractJs: String,
    ): Result<String> = withContext(Dispatchers.Main) {
        var webView: WebView? = null
        try {
            val view = WebView(context.applicationContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
            }
            webView = view

            val result = withTimeoutOrNull(pageTimeoutMillis) {
                loadAndExtract(
                    webView = view,
                    menuUrl = menuUrl,
                    menuId = menuId,
                    accoId = accoId,
                    schoolId = schoolId,
                    extractJs = extractJs,
                )
            } ?: return@withContext Result.failure(IllegalStateException("一卡通页面加载超时"))
            result
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Result.failure(
                IllegalStateException("一卡通桥接异常：${RedactedSummary.scrub(e.javaClass.simpleName)}"),
            )
        } finally {
            WebViewLifecycle.release(webView)
        }
    }

    private suspend fun loadAndExtract(
        webView: WebView,
        menuUrl: String,
        menuId: String,
        accoId: String,
        schoolId: String,
        extractJs: String,
    ): Result<String> = suspendCancellableCoroutine { cont ->
        var phase = BridgePhase.MENU
        var settled = false

        fun finish(res: Result<String>) {
            if (settled) return
            settled = true
            if (cont.isActive) cont.resume(res)
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val target = request?.url?.toString() ?: return false
                return !isAllowedUrl(target)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val current = view ?: return
                val currentUrl = url.orEmpty()
                if (currentUrl.isEmpty() || currentUrl == "about:blank") return

                when (phase) {
                    BridgePhase.MENU -> {
                        current.evaluateJavascript("String(window.timestamp || '')") { raw ->
                            val ts = decodeJsString(raw).trim()
                            if (ts.isEmpty()) {
                                // 瑞数 412 挑战页尚未跳回真实 menu.do，等待下一次 onPageFinished。
                                return@evaluateJavascript
                            }
                            phase = BridgePhase.FUNCTION
                            val target = buildFunctionUrl(
                                expire = ts,
                                accoId = accoId,
                                schoolId = schoolId,
                                menuId = menuId,
                            )
                            current.loadUrl(target)
                        }
                    }

                    BridgePhase.FUNCTION -> {
                        if (!currentUrl.contains("/menu/function.do")) return
                        current.evaluateJavascript(extractJs) { raw ->
                            val decoded = decodeJsString(raw)
                            if (decoded.isBlank()) {
                                finish(Result.failure(IllegalStateException("一卡通页面返回为空")))
                            } else {
                                finish(Result.success(decoded))
                            }
                        }
                    }
                }
            }
        }

        cont.invokeOnCancellation { settled = true }
        webView.loadUrl(menuUrl)
    }

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching {
            val element = json.parseToJsonElement(raw)
            (element as? JsonPrimitive)?.contentOrNull ?: raw
        }.getOrElse { raw.trim('"') }
    }

    private enum class BridgePhase { MENU, FUNCTION }

    companion object {
        const val ECARD_HOST = "ykth5.swun.edu.cn"
        const val GATEWAY_HOST = "app.swun.edu.cn"
        const val MENU_API_PATH = "/interface_ddm/rest/http/ykt/getYktMenu.htm"
        const val SKIP_LOGIN_API_PATH = "/baseCampus/login/skipLogin.do"
        const val DEFAULT_CAMPUS_TYPE = "1"
        const val DEFAULT_PAGE_TIMEOUT_MS = 25_000L

        private val ALLOWED_HOSTS = setOf(ECARD_HOST, GATEWAY_HOST)
        private val profileJson = Json { ignoreUnknownKeys = true }

        @Volatile
        private var cachedProfile: Pair<String, EcardAccountContext>? = null

        fun clearSessionCache() {
            cachedProfile = null
        }

        /**
         * 从 `/baseCampus/login/skipLogin.do` 响应 JSON 中提取 `curSchoolId`（或 `schoolInfo.schoolId`）、
         * `infoId`/`userId` 以及可选 `campusType`。缺失学校 ID 时返回 `null`。
         */
        fun parseSkipLoginProfile(raw: String): EcardAccountContext? {
            if (raw.isBlank()) return null
            val root = runCatching {
                profileJson.parseToJsonElement(raw).jsonObject
            }.getOrNull() ?: return null

            val candidateObjects = listOfNotNull(
                root,
                root["data"] as? JsonObject,
                root["obj"] as? JsonObject,
            )
            var schoolId = ""
            var userId = ""
            var campusType = ""

            for (obj in candidateObjects) {
                if (schoolId.isEmpty()) {
                    schoolId = obj.stringOrEmpty("curSchoolId")
                        .ifEmpty { (obj["schoolInfo"] as? JsonObject)?.stringOrEmpty("schoolId").orEmpty() }
                        .ifEmpty { obj.stringOrEmpty("schoolId") }
                }
                if (userId.isEmpty()) {
                    userId = obj.stringOrEmpty("infoId")
                        .ifEmpty { obj.stringOrEmpty("userId") }
                }
                if (campusType.isEmpty()) {
                    campusType = obj.stringOrEmpty("campusType")
                }
            }
            if (schoolId.isEmpty()) return null
            return EcardAccountContext(
                userId = userId,
                schoolId = schoolId,
                campusType = campusType.ifBlank { DEFAULT_CAMPUS_TYPE },
            )
        }

        private fun JsonObject.stringOrEmpty(key: String): String =
            (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

        fun isAllowedUrl(url: String): Boolean {
            val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase() ?: return false
            return host in ALLOWED_HOSTS
        }

        fun resolveMenuId(menuUrl: String, fallback: String): String {
            val uri = runCatching { Uri.parse(menuUrl) }.getOrNull() ?: return fallback
            return uri.getQueryParameter("menu")?.trim()?.takeIf { it.isNotEmpty() } ?: fallback
        }

        fun buildFunctionUrl(
            expire: String,
            accoId: String,
            schoolId: String,
            menuId: String,
        ): String {
            fun enc(v: String) = URLEncoder.encode(v, Charsets.UTF_8.name())
            return "https://$ECARD_HOST/menu/function.do" +
                "?expire=${enc(expire)}" +
                "&stu_code=${enc(accoId)}" +
                "&acco_id=${enc(accoId)}" +
                "&school_id=${enc(schoolId)}" +
                "&menu=${enc(menuId)}"
        }

        /**
         * 仅清理 `ykth5.swun.edu.cn` 作用域下的 Cookie（符合 ADR-0012，严禁 `removeAllCookies()`）。
         */
        fun clearEcardCookies() {
            val manager = CookieManager.getInstance()
            val origin = "https://$ECARD_HOST"
            val rawCookies = manager.getCookie(origin).orEmpty()
            if (rawCookies.isNotBlank()) {
                for (pair in rawCookies.split(';')) {
                    val name = pair.substringBefore('=').trim()
                    if (name.isEmpty()) continue
                    manager.setCookie(origin, "$name=; Max-Age=0; path=/; Secure")
                }
            }
            manager.flush()
        }
    }
}
