package edu.swun.aci.app.web

import android.content.Context
import android.webkit.CookieManager
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * 校园只读站点统一单点登录桥接（#365 / #366）：
 *  - 当用户已完成统一身份认证（`CookieManager` 已有 `authserver.swun.edu.cn` 的 `CASTGC`），
 *    自动换取 `jwxt.swun.edu.cn` 的 `JSESSIONID` 与 `app.swun.edu.cn` 的原生网关 `token`；
 *  - 换取失败或 `CASTGC` 失效时返回 `false`，交由上层保持诚实的 `SESSION_EXPIRED` 提示，不吞异常崩溃。
 */
class CampusSsoBridge(
    private val cookieProvider: (String) -> String? = { url ->
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
    },
    private val cookieSetter: (String, String) -> Unit = { url, cookie ->
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setCookie(url, cookie)
            cm.flush()
        }
    },
    private val tokenProvider: () -> String? = { null },
    private val tokenSaver: (String) -> Unit = {},
    private val httpExecutor: suspend (HttpStep) -> HttpResult = ::defaultHttpExecutor,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {

    constructor(context: Context) : this(
        tokenProvider = {
            context.getSharedPreferences(NativeGatewayCampusSession.PREFS_NAME, Context.MODE_PRIVATE)
                .getString(NativeGatewayCampusSession.KEY_TOKEN, null)
        },
        tokenSaver = { token ->
            context.getSharedPreferences(NativeGatewayCampusSession.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(NativeGatewayCampusSession.KEY_TOKEN, token)
                .apply()
        },
    )

    data class HttpStep(
        val url: String,
        val method: String = "GET",
        val headers: Map<String, String> = emptyMap(),
        val body: String? = null,
    )

    data class HttpResult(
        val statusCode: Int,
        val location: String? = null,
        val setCookies: List<String> = emptyList(),
        val body: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 利用 CAS `CASTGC` 自动换取 `jwxt.swun.edu.cn` 的 `JSESSIONID`。
     *
     * @param forceRefresh 为 `true` 时忽略已落盘的 `JSESSIONID`，按 `CASTGC` 重新换取一次。
     *   会话过期后由 [JwxtCampusSession] 在收到 `SessionExpired` 时调用，避免「拿着过期
     *   凭据永远不再重建」。
     */
    suspend fun ensureJwxtSession(forceRefresh: Boolean = false): Boolean {
        if (!forceRefresh) {
            val existing = cookieProvider(JWXT_COOKIE_URL).orEmpty()
            if (existing.contains("JSESSIONID=", ignoreCase = true)) return true
        }

        val casCookie = readCasCookie()
        if (!casCookie.contains("CASTGC=", ignoreCase = true)) {
            logInfo("jwxt bridge skipped: missing CASTGC")
            return false
        }

        return try {
            var obtainedJsession = false
            followRedirects(
                entryUrl = JWXT_CAS_ENTRY_URL,
                casCookie = casCookie,
                onHop = { hop ->
                    logInfo("jwxt hop host=${hop.host} code=${hop.result.statusCode} next=${hop.nextUrl != null} cookies=${hop.cookiePairs.size}")
                    if (hop.host.endsWith("jwxt.swun.edu.cn")) {
                        for (pair in hop.cookiePairs) {
                            cookieSetter(JWXT_COOKIE_URL, pair)
                            cookieSetter("https://jwxt.swun.edu.cn/", pair)
                            if (pair.startsWith("JSESSIONID=", ignoreCase = true)) {
                                obtainedJsession = true
                            }
                        }
                    }
                },
            )
            val ready = obtainedJsession || cookieProvider(JWXT_COOKIE_URL).orEmpty().contains("JSESSIONID=", ignoreCase = true)
            logInfo("jwxt bridge result=$ready")
            ready
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            logInfo("jwxt bridge error=${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * 利用 CAS `CASTGC` 换取 `app.swun.edu.cn` ticket，并调用原生网关登录接口写入 `token`。
     *
     * @param forceRefresh 为 `true` 时忽略已落盘的 `token`，重新走一遍 CAS 登录换取。
     */
    suspend fun ensureNativeGatewayToken(forceRefresh: Boolean = false): Boolean {
        if (!forceRefresh) {
            val existing = tokenProvider()?.trim().orEmpty()
            if (existing.isNotEmpty()) return true
        }

        val casCookie = readCasCookie()
        if (!casCookie.contains("CASTGC=", ignoreCase = true)) {
            logInfo("native bridge skipped: missing CASTGC")
            return false
        }

        val casOnly = casCookie.split(';')
            .map { it.trim() }
            .filter { it.startsWith("CASTGC=", ignoreCase = true) }
            .joinToString("; ")
            .ifBlank { casCookie }

        return try {
            var mobileCode: String? = extractMobileCode(NATIVE_CAS_ENTRY_URL)
            if (mobileCode == null) {
                followRedirects(
                    entryUrl = NATIVE_CAS_ENTRY_URL,
                    casCookie = casOnly,
                    onHop = { hop ->
                        val found = hop.nextUrl?.let(::extractMobileCode)
                            ?: extractMobileCode(hop.result.body)
                        mobileCode = mobileCode ?: found
                    },
                    stopWhen = { mobileCode != null },
                )
            }
            if (mobileCode.isNullOrBlank()) {
                logInfo("native bridge failed: no mobile_code")
                return false
            }

            val formBody = "mobileCode=" + java.net.URLEncoder.encode(mobileCode, "UTF-8")
            val loginResult = httpExecutor(
                HttpStep(
                    url = NATIVE_LOGIN_URL,
                    method = "POST",
                    headers = mapOf(
                        "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
                        "Accept" to "application/json",
                    ),
                    body = formBody,
                ),
            )
            logInfo("native login code=${loginResult.statusCode}")
            if (loginResult.statusCode !in 200..299 || loginResult.body.isBlank()) {
                return false
            }
            val root = runCatching { json.parseToJsonElement(loginResult.body).jsonObject }.getOrNull()
                ?: return false
            val token = extractNativeToken(root)
            if (token == null) {
                logInfo("native login rejected errorCode=${root.str("errorCode")}")
                return false
            }
            logInfo("native login hasToken=true")
            tokenSaver(token)
            true
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            logInfo("native bridge error=${e.javaClass.simpleName}")
            false
        }
    }

    private fun extractMobileCode(urlOrText: String): String? {
        val match = MOBILE_CODE_RE.find(urlOrText) ?: return null
        return match.groupValues[1].takeIf { it.isNotBlank() }
    }

    private fun extractNativeToken(root: JsonObject): String? {
        val data = root["data"] as? JsonObject
        val candidates = listOf(
            root.str("appToken"),
            root.str("mobileToken"),
            root.str("token"),
            data?.str("appToken"),
            data?.str("mobileToken"),
            data?.str("token"),
        )
        return candidates.firstOrNull { !it.isNullOrBlank() }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    /** 一跳重定向的结果：请求 URL、所属 host、响应、可落盘的 Cookie 键值对、下一跳 URL。 */
    private data class Hop(
        val url: String,
        val host: String,
        val result: HttpResult,
        val cookiePairs: List<String>,
        val nextUrl: String?,
    )

    /**
     * 从 [entryUrl] 开始跟随 3xx 重定向，维护一份进程内 CookieJar（第一跳先种入 CAS Cookie）。
     *
     * 两个 `ensure*` 方法原先是两份逐行相同的循环，差别只在「拿到响应后做什么」，
     * 抽到这里后由 [onHop] 承接：JWXT 把 jwxt 域的 Set-Cookie 同步给 `CookieManager`，
     * 原生网关从重定向 URL 里抽 ticket。[stopWhen] 让调用方在拿到需要的东西后提前收手。
     */
    private suspend fun followRedirects(
        entryUrl: String,
        casCookie: String,
        onHop: (Hop) -> Unit = {},
        stopWhen: (Hop) -> Boolean = { false },
    ): List<Hop> {
        val jar = linkedMapOf<String, LinkedHashMap<String, String>>()
        seedCookieHeader(jar, CAS_HOST, casCookie)

        val hops = mutableListOf<Hop>()
        var currentUrl = entryUrl
        for (hop in 0 until MAX_REDIRECTS) {
            val host = runCatching { URL(currentUrl).host.lowercase() }.getOrNull() ?: break
            val headers = buildMap {
                put(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
                )
                cookieHeaderFor(jar, host)?.let { put("Cookie", it) }
            }
            val result = httpExecutor(HttpStep(url = currentUrl, method = "GET", headers = headers))
            val pairs = mutableListOf<String>()
            for (rawSetCookie in result.setCookies) {
                val pair = rawSetCookie.substringBefore(';').trim()
                if (pair.isNotEmpty()) {
                    addCookiePair(jar, host, pair)
                    pairs += pair
                }
            }
            val nextUrl = if (result.statusCode in 300..399 && !result.location.isNullOrBlank()) {
                val resolved = URL(URL(currentUrl), result.location).toString()
                if (resolved.startsWith("http://") && resolved.contains(".swun.edu.cn")) {
                    "https://" + resolved.removePrefix("http://")
                } else {
                    resolved
                }
            } else {
                null
            }
            val hopResult = Hop(currentUrl, host, result, pairs, nextUrl)
            hops += hopResult
            onHop(hopResult)
            if (nextUrl == null || stopWhen(hopResult)) break
            currentUrl = nextUrl
        }
        return hops
    }

    private fun seedCookieHeader(
        jar: MutableMap<String, LinkedHashMap<String, String>>,
        host: String,
        header: String,
    ) {
        header.split(';').map { it.trim() }.filter { it.contains('=') }.forEach { pair ->
            addCookiePair(jar, host, pair)
        }
    }

    private fun addCookiePair(
        jar: MutableMap<String, LinkedHashMap<String, String>>,
        host: String,
        pair: String,
    ) {
        val eq = pair.indexOf('=')
        if (eq <= 0) return
        val name = pair.substring(0, eq).trim()
        val value = pair.substring(eq + 1).trim()
        if (name.isEmpty()) return
        jar.getOrPut(host) { linkedMapOf() }[name] = value
    }

    private fun cookieHeaderFor(
        jar: Map<String, LinkedHashMap<String, String>>,
        host: String,
    ): String? {
        val map = jar[host] ?: return null
        if (map.isEmpty()) return null
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun readCasCookie(): String {
        val merged = linkedMapOf<String, String>()
        for (url in CAS_COOKIE_URLS) {
            val raw = cookieProvider(url).orEmpty()
            if (raw.isBlank()) continue
            for (part in raw.split(';')) {
                val trimmed = part.trim()
                val eq = trimmed.indexOf('=')
                if (eq <= 0) continue
                val name = trimmed.substring(0, eq).trim()
                val value = trimmed.substring(eq + 1).trim()
                if (name.isNotEmpty() && !merged.containsKey(name)) {
                    merged[name] = value
                }
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun logInfo(msg: String) {
        runCatching { android.util.Log.i("CampusSsoBridge", msg) }
    }

    companion object {
        private const val CAS_HOST = "authserver.swun.edu.cn"
        const val CAS_COOKIE_URL = "https://authserver.swun.edu.cn"
        private val CAS_COOKIE_URLS = listOf(
            "https://authserver.swun.edu.cn/authserver/login",
            "https://authserver.swun.edu.cn/authserver/",
            "https://authserver.swun.edu.cn/",
            CAS_COOKIE_URL,
        )
        const val JWXT_COOKIE_URL = "https://jwxt.swun.edu.cn/jwglxt/"
        const val JWXT_CAS_ENTRY_URL =
            "https://authserver.swun.edu.cn/authserver/login?service=https%3A%2F%2Fjwxt.swun.edu.cn%2Fsso%2Fjziotlogin"
        const val NATIVE_CAS_ENTRY_URL =
            "https://authserver.swun.edu.cn/authserver/mobile/auth?appId=953598782195335168"
        const val NATIVE_LOGIN_URL = "https://app.swun.edu.cn/casCampusWma/wisWma/187/login"
        private const val MAX_REDIRECTS = 8
        private val MOBILE_CODE_RE = Regex("""[?&#](?:mobile_code|mobileCode)=([^&#\s"']+)""")

        private suspend fun defaultHttpExecutor(step: HttpStep): HttpResult = withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(step.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    requestMethod = step.method
                    for ((k, v) in step.headers) {
                        setRequestProperty(k, v)
                    }
                    if (step.body != null) {
                        doOutput = true
                    }
                }
                if (step.body != null) {
                    conn.outputStream.use { it.write(step.body.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                val setCookies = conn.headerFields.entries
                    .firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }
                    ?.value
                    .orEmpty()
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                HttpResult(statusCode = code, location = location, setCookies = setCookies, body = body)
            } catch (c: CancellationException) {
                throw c
            } catch (_: IOException) {
                HttpResult(statusCode = 0)
            } finally {
                conn?.disconnect()
            }
        }
    }
}
