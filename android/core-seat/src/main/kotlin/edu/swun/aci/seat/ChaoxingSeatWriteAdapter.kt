package edu.swun.aci.seat

import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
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

    /** Public third select page supplies an explicit department context and signature salt. */
    data class ThirdContext(val salt: String, val deptIdEnc: String, val fidEnc: String)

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

    /**
     * The official third-page client reads dynamic verification configuration before
     * posting. Only recognise its actual page and exact explicit context.
     * Missing deptIdEnc is distinct from the officially declared empty value.
     */
    fun parseThirdContext(html: String): ThirdContext? {
        val scripts = Regex("""(?is)<script\b[^>]*>(.*?)</script\s*>""").findAll(html).toList()
        val officialScript = Regex(
            """(?is)\bsrc\s*=\s*['"](?:https://office-static\.chaoxing\.com|//office-static\.chaoxing\.com)?/r/staticreserve/js/src/front/apps/seat/submit/third/seat_select_third\.js(?:\?[^'"]*)?['"]""",
        )
        val officialModule = Regex("""(?is)\brequire\s*\(\s*\[[^\]]*['"]submit/third/seat_select_third(?:\.js)?['"]""")
        if (scripts.none { officialScript.containsMatchIn(it.value) || officialModule.containsMatchIn(it.value) }) return null
        val inputs = hiddenInputs(html)
        val salt = thirdSalt(html) ?: return null
        fun declared(name: String): List<String>? {
            val literals = scriptLiteralAssignments(scripts.map { it.groupValues[1] }, name) ?: return null
            return (literals + listOfNotNull(inputs[name])).distinct()
        }
        val dept = declared("deptIdEnc")?.singleOrNull() ?: return null
        val captcha = declared("captcha") ?: return null
        val wyToken = declared("wyToken") ?: return null
        if (captcha.any { it.isNotEmpty() } || wyToken.any { it.isNotEmpty() }) return null
        // The same blank fidEnc ordinary room/info read was confirmed for these rooms.
        // If the page actually declares a context, pass that value rather than guessing.
        val fids = declared("fidEnc") ?: return null
        if (fids.size > 1) return null
        val fid = fids.singleOrNull() ?: ""
        return ThirdContext(salt, dept, fid)
    }

    /**
     * The actual third-page form has a hidden input with id=submit_enc and no name.
     * Accept that precise field (or the earlier named shape) only if unique and
     * nonempty; conflicting identifiers/values never establish a signing salt.
     */
    private fun thirdSalt(html: String): String? {
        var salt: String? = null
        for (tag in inputTag.findAll(html)) {
            val attrs = tagAttributes(tag.value)
            if (attrs == null) {
                if (tag.value.contains("submit_enc")) return null
                continue
            }
            val id = attrs["id"]
            val name = attrs["name"]
            if (id != "submit_enc" && name != "submit_enc") continue
            if ((id != null && id != "submit_enc") || (name != null && name != "submit_enc")) return null
            val type = attrs["type"]
            if ((name == null && !type.equals("hidden", ignoreCase = true)) ||
                (type != null && !type.equals("hidden", ignoreCase = true))
            ) return null
            val value = attrs["value"]?.takeIf { it.isNotBlank() } ?: return null
            if (salt != null) return null
            salt = value
        }
        return salt
    }

    /**
     * Recognise the page's real comma-delimited variable declarations and standalone
     * literal assignments, not mentions in comments, strings, or object properties.
     * A dynamic/conflicting direct assignment is uncertainty, not an empty value.
     */
    private fun scriptLiteralAssignments(scripts: List<String>, name: String): List<String>? {
        val assignment = Regex("""(?m)(?:^|[;,]|\b(?:var|let|const)\s+)\s*${Regex.escape(name)}\s*=(?!=|>)""")
        val mutation = Regex("""\b${Regex.escape(name)}\s*(?:\+=|-=|\*=|/=|%=|\+\+|--)""")
        val results = mutableListOf<String>()
        for (source in scripts) {
            val masked = maskJsStringsAndComments(source)
            if (mutation.containsMatchIn(masked)) return null
            for (match in assignment.findAll(masked)) {
                var i = match.range.last + 1
                while (i < source.length && source[i].isWhitespace()) i++
                val quote = source.getOrNull(i)?.takeIf { it == '\'' || it == '"' } ?: return null
                val start = ++i
                while (i < source.length && source[i] != quote) {
                    if (source[i] == '\\' || source[i] == '\n' || source[i] == '\r') return null
                    i++
                }
                if (i >= source.length) return null
                val value = source.substring(start, i++)
                var newline = false
                while (i < source.length && source[i].isWhitespace()) {
                    if (source[i] == '\n' || source[i] == '\r') newline = true
                    i++
                }
                if (i != source.length && source[i] !in setOf(',', ';') &&
                    !(newline && Regex("""(?:var|let|const)\s+""").find(source, i)?.range?.first == i)
                ) return null
                results += value
            }
        }
        return results
    }

    private fun maskJsStringsAndComments(source: String): String {
        val masked = source.toCharArray()
        fun erase(i: Int) {
            if (masked[i] != '\n' && masked[i] != '\r') masked[i] = ' '
        }
        var i = 0
        while (i < source.length) {
            when {
                source.startsWith("//", i) -> {
                    while (i < source.length && source[i] != '\n' && source[i] != '\r') erase(i++)
                }
                source.startsWith("/*", i) -> {
                    erase(i++)
                    erase(i++)
                    while (i < source.length && !source.startsWith("*/", i)) erase(i++)
                    if (i < source.length) {
                        erase(i++)
                        erase(i++)
                    }
                }
                source[i] in setOf('\'', '"', '`') -> {
                    val quote = source[i]
                    erase(i++)
                    while (i < source.length) {
                        val current = source[i]
                        erase(i++)
                        if (current == '\\' && i < source.length) {
                            erase(i++)
                        } else if (current == quote) break
                    }
                }
                else -> i++
            }
        }
        return String(masked)
    }

    /**
     * The ordinary third-page Vue client has one initially hidden static title:
     * number_validator_pop v-show=captchaShow > number_validator_top direct title + empty close span.
     * Public script initialises captchaShow=false and only changes it after the
     * official loadCaptcha call; rendered real page independently confirmed this
     * exact label is not visible. Only remove its single inert title from the
     * diagnostic scan, never the actual page or challenge contents.
     *
     * Both current official security flags are still required before submission.
     * Every other security marker retains the original stop behavior.
     */
    fun visiblePageMarkup(html: String): String {
        val markup = html
            .replace(Regex("""(?is)<!--.*?-->"""), "")
            .replace(Regex("""(?is)<script\b[^>]*>.*?</script\s*>"""), "")
            .replace(Regex("""(?is)<style\b[^>]*>.*?</style\s*>"""), "")
        val div = """<div\b(?:[^"'<>]|"[^"]*"|'[^']*')*>"""
        val span = """<span\b(?:[^"'<>]|"[^"]*"|'[^']*')*>"""
        val title = Regex("""(?is)($div)(\s*)($div)([^<>]*)($span)([^<>]*)(</span\s*>)([^<>]*)(</div\s*>)""")
        val matches = title.findAll(markup).filter { match ->
            val parent = tagAttributes(match.groupValues[1]) ?: return@filter false
            val child = tagAttributes(match.groupValues[3]) ?: return@filter false
            val spanAttrs = tagAttributes(match.groupValues[5]) ?: return@filter false
            if (parent.keys != setOf("class", "v-show") ||
                parent["class"]?.trim() != "number_validator_pop" || parent["v-show"] != "captchaShow" ||
                child.keys != setOf("class") || child["class"]?.trim() != "number_validator_top" ||
                spanAttrs.keys != setOf("class", "click") ||
                spanAttrs["class"].isNullOrBlank() || spanAttrs["click"].isNullOrBlank() ||
                match.groupValues[6].isNotBlank() ||
                Regex("""\bv-else(?:\s|=|>)""").containsMatchIn(match.groupValues[1] + match.groupValues[3])
            ) return@filter false
            // The independently rendered page has a direct title text node and an
            // empty span close control, not text inside the span itself.
            val before = match.groupValues[4].trim()
            val after = match.groupValues[8].trim()
            val content = when {
                before.isEmpty() -> after
                after.isEmpty() -> before
                else -> return@filter false
            }
            // The inspected official title includes three literal Chinese
            // characters before its translated label, in this exact inert template.
            val observedTitle = Regex("""\{\{\s*\${'$'}t\s*\(\s*(['"])[\u4e00-\u9fff]{3}安全验证\1\s*\)\s*\}\}""")
            val staticText = content == "安全验证" || observedTitle.matches(content) ||
                (content.startsWith("{{") && content.endsWith("}}") &&
                    Regex("""(['"])安全验证\1""").containsMatchIn(content))
            staticText && match.value.split("安全验证").size == 2
        }.toList()
        if (matches.size != 1) return markup
        val match = matches.single()
        return markup.replaceRange(match.range, match.value.replace("安全验证", ""))
    }

    private fun tagAttributes(tag: String): Map<String, String>? {
        val attrs = Regex("""([A-Za-z_:][\w:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
        val grouped = attrs.findAll(tag).groupBy { it.groupValues[1] }
        if (grouped.values.any { it.size != 1 }) return null
        return grouped.mapValues { (_, matches) ->
            val value = matches.single().groupValues
            value[2].ifEmpty { value[3].ifEmpty { value[4] } }
        }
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
            if (URI(selectUrl).rawPath == THIRD_SELECT_PATH) {
                // This is the school-confirmed third-page client. Do not guess its
                // dynamic verification parameters or mistake non-rendered template scripts
                // for a challenge. Check official configuration before any submission.
                if (ChaoxingRiskPageCheck.reason(ChaoxingSeatPageParser.visiblePageMarkup(pageResponse.body)) != null) {
                    return needsOfficialPage("官方选座页显示安全验证提示")
                }
                val context = ChaoxingSeatPageParser.parseThirdContext(pageResponse.body)
                    ?: return needsOfficialPage("官方第三方选座页的提交上下文无法核实")
                return submitOfficialThird(segment, context, selectUrl)
            }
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

    /**
     * The third-page client first reads room/info and risk/check/config. Empty
     * captcha and wyToken are the official values ONLY when both independently
     * successful configuration responses explicitly establish no verification.
     * No challenge is solved, suppressed, retried, or inferred from a template.
     */
    private suspend fun submitOfficialThird(
        segment: ReservationSegment,
        context: ChaoxingSeatPageParser.ThirdContext,
        selectUrl: String,
    ): SeatWriteResult {
        val roomResponse = http.execute(
            SeatHttpRequest(
                method = "POST",
                url = ChaoxingSeatEndpoints.ROOM_INFO,
                headers = commonHeaders(referer = selectUrl),
                body = "id=${segment.room.id}&toDay=${segment.date}&fidEnc=${encode(context.fidEnc)}&queryReserve=true",
                contentType = FORM_TYPE,
            ),
        )
        log("seat room security config status=${roomResponse.statusCode}")
        val roomData = verifiedData(roomResponse)
            ?: return needsOfficialPage("官方阅览室安全配置查询失败")
        val seatRoom = roomData["seatRoom"] as? JsonObject
            ?: return needsOfficialPage("官方阅览室身份无法核实")
        if ((seatRoom["id"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() != segment.room.id) {
            return needsOfficialPage("官方阅览室身份与确认方案不一致")
        }
        val config = roomData["seatConfig"] as? JsonObject
            ?: return needsOfficialPage("官方阅览室安全配置缺失")
        val security = config["securityVerify"] as? JsonPrimitive
        if (security == null || security.isString || security.contentOrNull != "0") {
            return needsOfficialPage("官方阅览室需人工验证或验证码状态无法核实")
        }
        val deptId = (config["deptId"] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { Regex("""[1-9]\d{0,15}""").matches(it) }
            ?: return needsOfficialPage("官方阅览室所属机构无法核实")
        // The official room read also prevents submitting a newly occupied slot.
        when (val parsed = SeatJsonParser.parseRoomInfo(roomResponse.body, segment.room.id, segment.date)) {
            is SeatJsonParser.RoomInfoParse.Ok -> if (!parsed.availability.isFree(
                    segment.seat, segment.startMinute, segment.endMinute,
                )
            ) return SeatWriteResult.BusinessError(null, "提交前复查发现该时段不可用")
            else -> return needsOfficialPage("官方阅览室本次可预约状态无法核实")
        }

        val riskResponse = http.execute(
            SeatHttpRequest(
                method = "POST",
                url = "$BASE/data/apps/seat/risk/check/config",
                headers = commonHeaders(referer = selectUrl),
                body = "appType=0&appId=${encode(deptId)}",
                contentType = FORM_TYPE,
            ),
        )
        log("seat risk configuration status=${riskResponse.statusCode}")
        val riskOpen = verifiedData(riskResponse)?.get("riskCheckOpen") as? JsonPrimitive
        if (riskOpen == null || riskOpen.isString || riskOpen.booleanOrNull != false) {
            return needsOfficialPage("官方风险验证已启用或配置状态无法核实")
        }
        return submitSigned(
            segment,
            SeatSubmitPageFormat.Signed(
                salt = context.salt,
                deptIdEnc = context.deptIdEnc,
                // Explicit securityVerify=0 and riskCheckOpen=false above establish
                // the ordinary official client sends both as empty values.
                wyToken = "",
                captcha = "",
            ),
            selectUrl,
            officialThird = true,
        )
    }

    private fun verifiedData(response: SeatHttpResponse): JsonObject? {
        if (response.statusCode != 200) return null
        val root = runCatching { Json.parseToJsonElement(response.body) }.getOrNull() as? JsonObject ?: return null
        val success = root["success"] as? JsonPrimitive ?: return null
        if (success.isString || success.booleanOrNull != true) return null
        return root["data"] as? JsonObject
    }

    private fun needsOfficialPage(reason: String): SeatWriteResult.NeedsHuman =
        SeatWriteResult.NeedsHuman(null, "$reason，请进入官方页面继续预约（未发送预约请求）")

    private suspend fun submitSigned(
        segment: ReservationSegment,
        format: SeatSubmitPageFormat.Signed,
        selectUrl: String,
        officialThird: Boolean = false,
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
        val result = classifyWriteResponse(response)
        if (!officialThird || result !is SeatWriteResult.Ok) return result
        val data = verifiedData(response)
        val payUrl = data?.get("payUrl") as? JsonPrimitive
        if (payUrl == null || !payUrl.isString || payUrl.contentOrNull != "" || data["seatReserve"] !is JsonObject) {
            // The official client has a separate payment navigation. Neither it nor
            // an incomplete positive envelope proves a reservation is confirmed.
            return SeatWriteResult.NeedsHuman(null, "官方预约可能需支付或人工核实，未确认已成功，请在官方页面查看")
        }
        return result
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
        private const val THIRD_SELECT_PATH = "/front/third/apps/seat/select"
        private val SELECT_PATHS = setOf(SELECT_PATH, THIRD_SELECT_PATH)
        private const val FORM_TYPE = "application/x-www-form-urlencoded; charset=UTF-8"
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
