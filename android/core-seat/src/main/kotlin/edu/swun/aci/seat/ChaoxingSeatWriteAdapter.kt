package edu.swun.aci.seat

import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 写适配器使用的一次 HTTP 请求（GET 选座页 / GET 旧版提交 / POST 新版签名提交）。 */
data class SeatHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val contentType: String? = null,
)

/** 写适配器的 HTTP 传输端口：生产用 `HttpURLConnection` + `CookieManager`，测试用假实现。 */
fun interface SeatHttpTransport {
    suspend fun execute(request: SeatHttpRequest): SeatHttpResponse
}

/** 选座页上识别出的提交格式。 */
sealed interface SeatSubmitPageFormat {
    /** 旧版流程：页面里有 `token: '...'`，用 GET 提交。 */
    data class Legacy(
        val token: String,
        val seatId: String? = null,
        val pageToken: String? = null,
    ) : SeatSubmitPageFormat

    /** 新版流程：页面里有 `submit_enc` 盐与 `wyToken` / `deptIdEnc`，用 POST 表单提交。 */
    data class Signed(
        val salt: String,
        val wyToken: String,
        val deptIdEnc: String,
        val captcha: String = "",
        val seatId: String? = null,
        val pageToken: String? = null,
    ) : SeatSubmitPageFormat

    /** Selected official page needs dynamic context or security interaction; never guess its fields. */
    data class RequiresOfficialInteraction(val reason: String) : SeatSubmitPageFormat

    data class Unrecognized(val reason: String) : SeatSubmitPageFormat
}

/**
 * 选座页 HTML 的提交格式解析：按页面内容判定旧版 token / 新版签名，绝不盲试两种提交。
 */
internal object ChaoxingSeatPageParser {

    private val inputTag = Regex("""(?is)<input\b[^>]*>""")
    private val attribute = Regex("""([A-Za-z_:][\w:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")

    fun parse(html: String): SeatSubmitPageFormat {
        val inputs = hiddenInputs(html)
        val submitEnc = inputs["submit_enc"].orEmpty().ifBlank { jsValue(html, "submit_enc").orEmpty() }
        if (submitEnc.isNotBlank()) {
            val wyToken = inputs["wyToken"].orEmpty().ifBlank { jsValue(html, "wyToken").orEmpty() }
            val deptIdEnc = inputs["deptIdEnc"].orEmpty().ifBlank { jsValue(html, "deptIdEnc").orEmpty() }
            if (wyToken.isBlank() || deptIdEnc.isBlank()) {
                // The official page obtains wyToken from a dynamic security configuration.
                // An absent field does not establish that verification is disabled.
                return SeatSubmitPageFormat.RequiresOfficialInteraction(
                    "新版选座页提交参数或安全状态无法核实，请进入官方页面继续预约（未发送预约请求）",
                )
            }
            return SeatSubmitPageFormat.Signed(
                salt = submitEnc,
                wyToken = wyToken,
                deptIdEnc = deptIdEnc,
                captcha = inputs["captcha"].orEmpty(),
                seatId = optional(inputs, html, "seatId"),
                pageToken = optional(inputs, html, "pageToken"),
            )
        }
        val legacyToken = inputs["token"].orEmpty().ifBlank {
            Regex("""(?i)\btoken\s*[:=]\s*['"]([^'"]+)['"]""")
                .find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }
        if (legacyToken.isNotBlank()) {
            return SeatSubmitPageFormat.Legacy(
                token = legacyToken,
                seatId = optional(inputs, html, "seatId"),
                pageToken = optional(inputs, html, "pageToken"),
            )
        }
        return SeatSubmitPageFormat.Unrecognized("页面里没有可识别的 token 或签名盐 submit_enc")
    }

    private fun hiddenInputs(html: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        for (tag in inputTag.findAll(html)) {
            var name: String? = null
            var value = ""
            for (attr in attribute.findAll(tag.value)) {
                val key = attr.groupValues[1].lowercase()
                val raw = attr.groupValues[2].ifEmpty { attr.groupValues[3] }
                if (key == "name") name = raw.trim()
                if (key == "value") value = raw
            }
            val key = name ?: continue
            if (key.isNotBlank() && key !in map) map[key] = value
        }
        return map
    }

    private fun jsValue(html: String, name: String): String? =
        Regex("""(?i)(?:^|[^\w])${Regex.escape(name)}\s*[:=]\s*['"]([^'"]*)['"]""")
            .find(html)?.groupValues?.getOrNull(1)?.trim()

    private fun optional(inputs: Map<String, String>, html: String, name: String): String? =
        inputs[name].orEmpty().ifBlank { jsValue(html, name).orEmpty() }.trim().takeIf { it.isNotEmpty() }
}

/**
 * 新版签名：字段按键名字母序，每个写成 `[key=value]` 直接拼接，最后拼 `[salt]`，
 * 整体取 MD5 小写十六进制。例如：
 * `md5("[captcha=][day=2026-12-29]...[wyToken=...][<salt>]")`。
 */
internal object ChaoxingSeatSignature {

    val SIGNED_FIELDS: List<String> = listOf(
        "captcha", "day", "deptIdEnc", "endTime", "roomId", "seatNum", "startTime", "wyToken",
    )

    fun plaintext(fields: Map<String, String>, salt: String): String {
        val joined = SIGNED_FIELDS.sorted().joinToString("") { key -> "[$key=${fields[key].orEmpty()}]" }
        return joined + "[$salt]"
    }

    fun enc(fields: Map<String, String>, salt: String): String =
        md5Hex(plaintext(fields, salt))

    fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
}

/** 验证码 / 风控 / 异常安全页识别：命中即转 NeedsHuman，绝不换座或重试。 */
internal object ChaoxingSeatRisk {

    private val MARKERS = listOf(
        "验证码", "人机验证", "安全验证", "滑动验证", "请完成验证", "风控", "风险验证",
        "操作过于频繁", "访问过于频繁", "异常访问", "captcha", "verify_code",
    )

    fun reason(body: String?): String? {
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) return null
        val lower = text.lowercase()
        val hit = MARKERS.firstOrNull { marker ->
            lower.contains(marker.lowercase())
        } ?: return null
        return "需要完成安全验证（$hit），已停止自动预约"
    }
}

/** 选座页 HTML 里的风控 / 安全页识别：只认强的安全页标记，避免把选座页脚本里的 captcha 模板误判。 */
internal object ChaoxingRiskPageCheck {

    private val MARKERS = listOf(
        "人机验证", "安全验证", "滑动验证", "请完成验证", "风控", "风险验证",
        "异常访问", "访问存在异常",
    )

    fun reason(body: String?): String? {
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) return null
        val hit = MARKERS.firstOrNull { text.contains(it) } ?: return null
        return "选座页要求安全验证（$hit），已停止自动预约"
    }
}

/**
 * 超星座位写操作适配器（实现 [SeatWritePort] 的预约提交与取消）。
 *
 * 提交前先 GET 选座页识别提交格式：旧版页面走 GET `submit`，新版页面走 POST `submit`
 * 并计算签名；页面无法识别时直接返回 BusinessError，不乱发请求。响应按传输失败 /
 * 会话过期 / 验证码风控 / 业务拒绝显式分类。签到 / 签退只需预约编号与当前 Cookie，
 * 走公开契约 `GET /data/apps/seat/sign?id=` 与 `GET /data/apps/seat/signback?id=`。
 */
class ChaoxingSeatWriteAdapter(
    private val cookieHeader: () -> String?,
    private val http: SeatHttpTransport,
    private val log: (String) -> Unit = {},
) : SeatWritePort {

    override suspend fun reserve(segment: ReservationSegment): SeatWriteResult {
        if (cookieHeader().isNullOrBlank()) {
            return SeatWriteResult.SessionExpired("还没有登录超星，请先完成学校统一认证")
        }
        var selectUrl = selectPageUrl(segment.room.id, segment.date)
        var selectReferer: String? = null
        val visitedPaths = mutableSetOf(SELECT_PATH)
        // Only GET navigation to the observed official select path may redirect.
        // Actual reserve/cancel/attendance responses never use this loop.
        while (true) {
            val pageResponse = http.execute(
                SeatHttpRequest(
                    method = "GET",
                    url = selectUrl,
                    headers = commonHeaders(referer = selectReferer),
                ),
            )
            log("seat select status=${pageResponse.statusCode}")
            if (pageResponse.statusCode in SELECT_REDIRECT_CODES) {
                val target = safeSelectRedirect(selectUrl, pageResponse.location, segment)
                if (target != null) {
                    if (!visitedPaths.add(target.rawPath)) {
                        return SeatWriteResult.BusinessError(null, "官方选座页导航发生循环，未发送预约请求")
                    }
                    selectReferer = selectUrl
                    selectUrl = target.toString()
                    continue
                }
            }
            val pageFailure = pageSelectFailure(pageResponse)
            if (pageFailure != null) return pageFailure
            if (ChaoxingRiskPageCheck.reason(pageResponse.body) != null) {
                // A template may contain security strings even before verification is requested.
                // That is not proof of a real challenge, nor proof that it may be skipped.
                return SeatWriteResult.NeedsHuman(
                    null, "官方选座页面的安全状态需要人工确认，请进入官方页面继续预约（未发送预约请求）",
                )
            }

            return when (val format = ChaoxingSeatPageParser.parse(pageResponse.body)) {
                is SeatSubmitPageFormat.RequiresOfficialInteraction -> SeatWriteResult.NeedsHuman(null, format.reason)
                is SeatSubmitPageFormat.Unrecognized ->
                    SeatWriteResult.BusinessError(null, "选座页无法识别提交格式：" + format.reason)
                is SeatSubmitPageFormat.Legacy -> submitLegacy(segment, format, selectUrl)
                is SeatSubmitPageFormat.Signed -> submitSigned(segment, format, selectUrl)
            }
        }
    }

    override suspend fun cancel(reserveId: String): SeatWriteResult {
        if (cookieHeader().isNullOrBlank()) {
            return SeatWriteResult.SessionExpired("还没有登录超星，请先完成学校统一认证")
        }
        val id = reserveId.trim()
        if (id.isEmpty()) return SeatWriteResult.BusinessError(null, "预约编号为空")
        val url = "$BASE/data/apps/seat/cancel?id=${encode(id)}"
        val response = http.execute(
            SeatHttpRequest(method = "GET", url = url, headers = commonHeaders(referer = null)),
        )
        log("seat cancel status=${response.statusCode}")
        return classifyWriteResponse(response)
    }

    /**
     * 签到 / 暂离后回座：GET `/data/apps/seat/sign?id=<reserveId>`。
     *
     * 只带当前超星 Cookie 与座位操作页 Referer，不发任何页面 token 或签名参数。
     */
    override suspend fun checkIn(segment: ReservationSegment): SeatWriteResult =
        submitAttendanceSign(segment, path = SIGN_PATH, label = "签到")

    /**
     * 签退（退座）：GET `/data/apps/seat/signback?id=<reserveId>`。
     *
     * 与签到同契约：只需预约编号与当前 Cookie，不发页面 token / 签名。
     */
    override suspend fun checkOut(segment: ReservationSegment): SeatWriteResult =
        submitAttendanceSign(segment, path = SIGNBACK_PATH, label = "签退")

    private suspend fun submitAttendanceSign(
        segment: ReservationSegment,
        path: String,
        label: String,
    ): SeatWriteResult {
        if (cookieHeader().isNullOrBlank()) {
            return SeatWriteResult.SessionExpired("还没有登录超星，请先完成学校统一认证")
        }
        val id = segment.reserveId?.trim().orEmpty()
        if (id.isEmpty()) {
            return SeatWriteResult.BusinessError(null, "预约编号为空，无法$label")
        }
        val url = "$BASE$path${encode(id)}"
        val referer = operationPageUrl(segment.room.id, segment.seat)
        val response = http.execute(
            SeatHttpRequest(
                method = "GET",
                url = url,
                headers = commonHeaders(referer = referer),
            ),
        )
        log("seat $label status=${response.statusCode}")
        return classifyWriteResponse(response, extractId = false)
    }

    private suspend fun submitLegacy(
        segment: ReservationSegment,
        format: SeatSubmitPageFormat.Legacy,
        selectUrl: String,
    ): SeatWriteResult {
        val params = mutableListOf(
            "roomId=${segment.room.id}",
            "startTime=${encode(SeatRules.formatMinute(segment.startMinute))}",
            "endTime=${encode(SeatRules.formatMinute(segment.endMinute))}",
            "day=${segment.date}",
            "seatNum=${encode(segment.seat)}",
            "token=${encode(format.token)}",
        )
        format.seatId?.let { params += "seatId=${encode(it)}" }
        format.pageToken?.let { params += "pageToken=${encode(it)}" }
        val url = "$BASE/data/apps/seat/submit?" + params.joinToString("&")
        val response = http.execute(
            SeatHttpRequest(
                method = "GET",
                url = url,
                headers = commonHeaders(referer = selectUrl),
            ),
        )
        log("seat submit(legacy) status=${response.statusCode}")
        return classifyWriteResponse(response)
    }

    private suspend fun submitSigned(
        segment: ReservationSegment,
        format: SeatSubmitPageFormat.Signed,
        selectUrl: String,
    ): SeatWriteResult {
        val startText = SeatRules.formatMinute(segment.startMinute)
        val endText = SeatRules.formatMinute(segment.endMinute)
        val fields = mapOf(
            "captcha" to format.captcha,
            "day" to segment.date.toString(),
            "deptIdEnc" to format.deptIdEnc,
            "endTime" to endText,
            "roomId" to segment.room.id.toString(),
            "seatNum" to segment.seat,
            "startTime" to startText,
            "wyToken" to format.wyToken,
        )
        val enc = ChaoxingSeatSignature.enc(fields, format.salt)
        val form = linkedMapOf(
            "deptIdEnc" to format.deptIdEnc,
            "roomId" to segment.room.id.toString(),
            "startTime" to startText,
            "endTime" to endText,
            "day" to segment.date.toString(),
            "seatNum" to segment.seat,
            "captcha" to format.captcha,
            "wyToken" to format.wyToken,
            "enc" to enc,
        )
        format.seatId?.let { form["seatId"] = it }
        format.pageToken?.let { form["pageToken"] = it }
        val body = form.entries.joinToString("&") { (key, value) ->
            "${encode(key)}=${encode(value)}"
        }
        val response = http.execute(
            SeatHttpRequest(
                method = "POST",
                url = "$BASE/data/apps/seat/submit",
                headers = commonHeaders(referer = selectUrl),
                body = body,
                contentType = "application/x-www-form-urlencoded; charset=UTF-8",
            ),
        )
        log("seat submit(signed) status=${response.statusCode}")
        return classifyWriteResponse(response)
    }

    /** Validate the actual observed HTTPS navigation to the third-app select page.
     * Both paths have exactly the same confirmed room/date/backLevel values. No
     * write endpoint, extra query, cross-origin Cookie transfer, or loop is allowed.
     */
    private fun safeSelectRedirect(current: String, location: String?, segment: ReservationSegment): URI? {
        val raw = location?.takeIf { it.isNotBlank() } ?: return null
        val target = runCatching { URI(current).resolve(URI(raw)) }.getOrNull() ?: return null
        if (!target.scheme.equals("https", ignoreCase = true) ||
            !target.host.equals("office.chaoxing.com", ignoreCase = true) ||
            target.port !in setOf(-1, 443) ||
            target.rawUserInfo != null || target.rawFragment != null ||
            target.rawPath !in SELECT_PATHS
        ) return null
        val fields = target.rawQuery?.split('&') ?: return null
        val expected = mapOf("id" to segment.room.id.toString(), "day" to segment.date.toString(), "backLevel" to "2")
        if (fields.size != expected.size) return null
        val params = linkedMapOf<String, String>()
        for (field in fields) {
            val pair = field.split('=', limit = 2)
            if (pair.size != 2 || params.put(pair[0], pair[1]) != null) return null
        }
        if (params != expected) return null
        return target
    }

    private fun pageSelectFailure(response: SeatHttpResponse): SeatWriteResult? {
        if (response.statusCode == 0) {
            return SeatWriteResult.TransportFailed("网络连接失败，请检查网络后重试")
        }
        if (response.statusCode == 401 || response.statusCode == 403) {
            return SeatWriteResult.SessionExpired("超星登录已过期，请重新登录")
        }
        if (response.statusCode in 300..399) {
            val location = response.location.orEmpty()
            if (location.isBlank() || looksLikeLoginLocation(location) || redirectedAway(response)) {
                return SeatWriteResult.SessionExpired("超星登录已过期，请重新登录")
            }
            return SeatWriteResult.BusinessError(null, "选座页发生了意外跳转")
        }
        if (response.statusCode !in 200..299) {
            return SeatWriteResult.BusinessError(response.statusCode.toString(), "选座页返回 HTTP ${response.statusCode}")
        }
        if (looksLikeLoginHtml(response.body)) {
            return SeatWriteResult.SessionExpired("超星登录已过期，请重新登录")
        }
        return null
    }

    private fun classifyWriteResponse(response: SeatHttpResponse, extractId: Boolean = true): SeatWriteResult {
        if (response.statusCode == 0) {
            return SeatWriteResult.TransportFailed("网络连接失败，请检查网络后重试")
        }
        if (response.statusCode in 300..399) {
            val location = response.location.orEmpty()
            if (redirectedAway(response) || location.isBlank() || looksLikeLoginLocation(location)) {
                return SeatWriteResult.SessionExpired("超星登录已过期，请重新登录")
            }
        }
        val risk = ChaoxingRiskPageCheck.reason(response.body)
        if (risk != null) return SeatWriteResult.NeedsHuman(null, risk)
        return when (val envelope = SeatJsonParser.classify(response.body, response.statusCode)) {
            is SeatJsonParser.Envelope.SessionExpired ->
                SeatWriteResult.SessionExpired(envelope.message)
            is SeatJsonParser.Envelope.BusinessError -> {
                val messageRisk = ChaoxingSeatRisk.reason(envelope.message)
                if (messageRisk != null) {
                    SeatWriteResult.NeedsHuman(envelope.code, messageRisk)
                } else {
                    SeatWriteResult.BusinessError(envelope.code, envelope.message)
                }
            }
            SeatJsonParser.Envelope.Ok ->
                SeatWriteResult.Ok(if (extractId) extractReserveId(response.body) else null)
        }
    }

    private fun extractReserveId(body: String): String? {
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
        val keys = listOf("reserveId", "reserve_id", "id", "reserveNo")
        fun find(obj: JsonObject): String? = keys.firstNotNullOfOrNull { key ->
            (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }
        val data = root["data"]
        if (data is JsonObject) {
            // 真实成功响应：{"success":true,"data":{"seatReserve":{"id":...}}}
            val seatReserve = (data["seatReserve"] ?: data["seat_reserve"]) as? JsonObject
            if (seatReserve != null) find(seatReserve)?.let { return it }
            find(data)?.let { return it }
        }
        find(root)?.let { return it }
        if (data is JsonPrimitive) {
            val text = data.contentOrNull?.trim().orEmpty()
            if (text.isNotEmpty() && text.length <= 64 && !text.startsWith("{")) return text
        }
        val result = root["result"]
        if (result is JsonObject) find(result)?.let { return it }
        return null
    }

    private fun commonHeaders(referer: String?): Map<String, String> = buildMap {
        put("User-Agent", USER_AGENT)
        put("Accept", "application/json, text/plain, */*")
        put("X-Requested-With", "XMLHttpRequest")
        cookieHeader()?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
        if (referer != null) put("Referer", referer)
    }

    private fun redirectedAway(response: SeatHttpResponse): Boolean {
        if (response.statusCode !in 300..399) return false
        val host = runCatching { URI(response.location.orEmpty()).host }.getOrNull() ?: return false
        return !ChaoxingCookies.isAllowedHost(host)
    }

    private fun looksLikeLoginLocation(location: String): Boolean {
        val lower = location.lowercase()
        return lower.contains("passport") || lower.contains("login") || lower.contains("authserver")
    }

    private fun looksLikeLoginHtml(body: String): Boolean {
        val lower = body.lowercase()
        if (lower.isBlank()) return false
        val markers = listOf(
            "passport2.chaoxing.com", "authserver.swun.edu.cn", "统一身份认证", "请先登录", "用户登录",
        )
        if (markers.any { lower.contains(it) }) return true
        val hasPassword = lower.contains("password") || lower.contains("密码")
        val hasForm = lower.contains("<form")
        return hasPassword && hasForm && !lower.contains("seat")
    }

    companion object {
        private const val BASE = "https://office.chaoxing.com"
        private const val SELECT_PATH = "/front/apps/seat/select"
        private val SELECT_PATHS = setOf(SELECT_PATH, "/front/third/apps/seat/select")
        private val SELECT_REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private const val SIGN_PATH = "/data/apps/seat/sign?id="
        private const val SIGNBACK_PATH = "/data/apps/seat/signback?id="
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        fun selectPageUrl(roomId: Int, date: java.time.LocalDate): String =
            "$BASE/front/apps/seat/select?id=$roomId&day=$date&backLevel=2"

        fun operationPageUrl(roomId: Int, seatNum: String): String =
            "$BASE/front/apps/seat/code?id=$roomId&seatNum=${encode(seatNum)}"

        private fun encode(value: String): String =
            URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
    }
}
