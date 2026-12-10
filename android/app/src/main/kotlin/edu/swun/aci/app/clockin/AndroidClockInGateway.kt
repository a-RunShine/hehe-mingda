package edu.swun.aci.app.clockin

import android.content.Context
import android.util.Log
import edu.swun.aci.clockin.ClockInGateway
import edu.swun.aci.clockin.ClockInHumanReason
import edu.swun.aci.clockin.ClockInPoint
import edu.swun.aci.clockin.ClockInRecord
import edu.swun.aci.clockin.ClockInSessionExpired
import edu.swun.aci.clockin.ClockInStatusFacts
import edu.swun.aci.clockin.ClockInTriggerResult
import edu.swun.aci.clockin.ClockInWindow
import edu.swun.aci.clockin.ClockInWindowUnavailable
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.app.web.ProbeReply
import java.security.GeneralSecurityException
import java.time.LocalDate
import java.time.LocalTime
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * `ClockInGateway` 的 Android 适配器：在 gyglxt 页面上下文里查时段 / 状态 / 触发 / 核验。
 *
 * 提交链路分两段：页面脚本只准备动态学号与提交明文（见 [GyglxtScripts.prepareTrigger]，
 * 保持 `type: 'gcj02'` 与 `imgUrl: null`）；AES-128-ECB/PKCS7 加密在 Kotlin 侧用公寓
 * 系统前端公开固定常量完成（见 `CLOCK_IN_AES_KEY`，与 ADR-0013 一致；不是用户凭据，
 * 也不是 `listAll` 下发的 `interfaceParam`），密文再交由页面脚本提交。token 仍复用
 * 页面的 `localStorage`，适配器本身不存 token。适配器只负责
 * 「发脚本 → 解析回包 → 映射成模块的值」。
 *
 * **验证边界**：本适配器没有在真机业务会话下跑通过。`getClockTimeRange` 等接口的字段名
 * 在接口图谱里仍是未知（只有接口名），所以解析器按「字段名含 start/end、布尔名含
 * needclock/isclock」做保守提取；提取不到就返回 null / 让模块转 `WINDOW_NOT_PUBLISHED`
 * 或 `Failed`，**不猜一个时间**。
 */
class AndroidClockInGateway internal constructor(
    private val session: ClockInPageSession,
    private val logger: (String) -> Unit = { msg -> Log.w(TAG, msg) },
) : ClockInGateway {

    constructor(context: Context) : this(GyglxtPageSession(context.applicationContext))

    private var ssoRefreshAttempted = false

    override suspend fun readiness(): SiteReadiness = when (val loaded = session.ensureLoaded()) {
        GyglxtPageSession.LoadResult.Ready -> SiteReadiness.Ready
        GyglxtPageSession.LoadResult.NeedsLogin -> SiteReadiness.NeedsHuman(
            HumanReason.SESSION_EXPIRED,
            "登录过期，需要完成一次校园登录",
        )
        is GyglxtPageSession.LoadResult.Failed -> SiteReadiness.NeedsHuman(
            HumanReason.PAGE_CONTRACT_BROKEN,
            loaded.detail,
        )
    }

    override suspend fun window(today: LocalDate): ClockInWindow? {
        val payload = evaluateWithSsoRetry(
            actionName = "时段查询",
            buildScript = GyglxtScripts::window,
            onMissingPayload = {
                logger("时段查询超时或页面已刷新")
                throw ClockInWindowUnavailable("时段查询超时或页面已刷新")
            },
        )
        val code = codeOf(payload) ?: run {
            logger("时段回包缺少业务 code")
            throw ClockInWindowUnavailable("时段回包缺少业务 code")
        }
        if (code != 0) {
            val msg = messageOf(payload)
            logger("时段查询失败：code=$code, msg=$msg")
            throw ClockInWindowUnavailable("时段查询返回 code=$code（$msg）")
        }
        // code == 0 但解析不到时段 = 服务端明确说今天没有时段（周末 / 节假日）。
        return parseWindow(payload)
    }

    override suspend fun status(): ClockInStatusFacts {
        val payload = evaluateWithSsoRetry(
            actionName = "晚打卡状态查询",
            buildScript = GyglxtScripts::status,
            onMissingPayload = {
                logger("晚打卡状态查询超时")
                throw IllegalStateException("晚打卡状态查询超时")
            },
        )
        val code = codeOf(payload)
        if (code != null && code != 0) {
            val msg = messageOf(payload)
            logger("晚打卡状态查询失败：code=$code, msg=$msg")
            throw IllegalStateException("晚打卡状态查询失败：code=$code（$msg）")
        }
        return parseStatus(payload) ?: run {
            logger("晚打卡状态字段不可识别")
            throw IllegalStateException("晚打卡状态字段不可识别")
        }
    }

    private suspend inline fun evaluateWithSsoRetry(
        actionName: String,
        noinline buildScript: (requestId: String) -> String,
        onMissingPayload: () -> Nothing,
    ): JSONObject {
        val first = payloadOf(session.evaluate(buildScript)) ?: onMissingPayload()
        if (!isUnauthorized(first)) return first
        if (!ssoRefreshAttempted) {
            ssoRefreshAttempted = true
            logger("$actionName 返回 401，尝试通过统一认证换取公寓系统会话")
            when (val refreshed = session.refreshSsoSession()) {
                GyglxtPageSession.LoadResult.Ready -> {
                    val second = payloadOf(session.evaluate(buildScript)) ?: onMissingPayload()
                    if (!isUnauthorized(second)) return second
                }
                GyglxtPageSession.LoadResult.NeedsLogin -> {
                    logger("$actionName 换取公寓系统会话失败：统一认证已过期")
                    throw ClockInSessionExpired("统一认证已过期，需要重新登录")
                }
                is GyglxtPageSession.LoadResult.Failed -> {
                    logger("$actionName 换取公寓系统会话失败：${refreshed.detail}")
                    throw ClockInSessionExpired("换取公寓系统会话失败：${refreshed.detail}")
                }
            }
        }
        logger("$actionName 仍返回 401，公寓系统会话无效")
        throw ClockInSessionExpired("$actionName 返回 401，需要重新登录")
    }

    private fun isUnauthorized(payload: JSONObject): Boolean =
        payload.optInt("status", 200) == 401 || codeOf(payload) == 401

    override suspend fun triggerCheckIn(point: ClockInPoint): ClockInTriggerResult {
        val prepPayload = try {
            evaluateWithSsoRetry(
                actionName = "准备提交参数",
                buildScript = { rid -> GyglxtScripts.prepareTrigger(rid, point) },
                onMissingPayload = {
                    logger("提交参数准备超时或页面已刷新")
                    return ClockInTriggerResult.TransportFailed("提交脚本超时或页面已刷新")
                },
            )
        } catch (expired: ClockInSessionExpired) {
            return ClockInTriggerResult.Rejected(
                ClockInHumanReason.SESSION_EXPIRED,
                expired.message.orEmpty().ifBlank { "提交前会话已失效，需要重新登录" },
            )
        }
        val prepError = prepPayload.optString("error").takeIf { it.isNotBlank() }
        if (prepError != null) {
            val detail = prepPayload.optString("detail").ifBlank { prepError }
            logger("提交参数准备失败：$detail")
            return if (prepError.contains("page_contract_broken")) {
                ClockInTriggerResult.Rejected(ClockInHumanReason.PAGE_CONTRACT_BROKEN, detail)
            } else {
                ClockInTriggerResult.TransportFailed(detail)
            }
        }
        val personId = prepPayload.optString("personId")
        val clockTime = prepPayload.optString("clockTime")
        val plain = prepPayload.optString("plain")
        if (personId.isBlank() || clockTime.isBlank() || plain.isBlank()) {
            logger("提交参数缺失：personIdBlank=${personId.isBlank()}")
            return ClockInTriggerResult.Rejected(
                ClockInHumanReason.PAGE_CONTRACT_BROKEN,
                "缺少提交所需的学号或明文载荷",
            )
        }
        val encryptedData = try {
            encryptAesEcbPkcs7(plain, CLOCK_IN_AES_KEY)
        } catch (error: GeneralSecurityException) {
            logger("提交载荷加密失败：${error.javaClass.simpleName}")
            return ClockInTriggerResult.Rejected(
                ClockInHumanReason.PAGE_CONTRACT_BROKEN,
                "AES 密钥格式无效",
            )
        }

        val reply = session.evaluate { rid ->
            GyglxtScripts.submitEncrypted(rid, personId, clockTime, encryptedData)
        }
        val payload = payloadOf(reply)
            ?: return ClockInTriggerResult.TransportFailed("提交脚本超时或页面已刷新")
        val error = payload.optString("error").takeIf { it.isNotBlank() }
        if (error != null) {
            val detail = payload.optString("detail").ifBlank { error }
            return if (error.contains("page_contract_broken")) {
                ClockInTriggerResult.Rejected(ClockInHumanReason.PAGE_CONTRACT_BROKEN, detail)
            } else {
                ClockInTriggerResult.TransportFailed(detail)
            }
        }
        val httpStatus = payload.optInt("status", 200)
        if (httpStatus == 401) {
            return ClockInTriggerResult.Rejected(
                ClockInHumanReason.SESSION_EXPIRED,
                "提交返回 401，需要重新登录",
            )
        }
        if (httpStatus == 403 || httpStatus == 412) {
            return ClockInTriggerResult.Rejected(
                ClockInHumanReason.SHIELD_BLOCKED,
                "提交被盾牌拦截（HTTP $httpStatus）",
            )
        }
        if (httpStatus >= 400) {
            return ClockInTriggerResult.TransportFailed("提交返回 HTTP $httpStatus")
        }
        val code = codeOf(payload) ?: return ClockInTriggerResult.TransportFailed("回包缺少业务 code")
        if (code == 401) {
            logger("提交返回 code=401，需要重新登录")
            return ClockInTriggerResult.Rejected(
                ClockInHumanReason.SESSION_EXPIRED,
                "提交返回 401，需要重新登录",
            )
        }
        return if (code == 0) {
            ClockInTriggerResult.Accepted
        } else {
            ClockInTriggerResult.BusinessRejected(code, messageOf(payload))
        }
    }

    override suspend fun verifyRecord(today: LocalDate): ClockInRecord? {
        val payload = try {
            evaluateWithSsoRetry(
                actionName = "晚打卡记录核验",
                buildScript = GyglxtScripts::verify,
                onMissingPayload = {
                    logger("晚打卡记录核验超时或页面已刷新")
                    return null
                },
            )
        } catch (expired: ClockInSessionExpired) {
            logger("晚打卡记录核验会话失效（" + expired.message.orEmpty() + "）")
            return null
        }
        val status = payload.optJSONObject("status")
        val facts = status?.let { parseStatus(it) }
        if (facts?.isClock == true) {
            return ClockInRecord(clockAt = null, pointName = null)
        }
        val real = payload.optJSONObject("real")
        val code = real?.let { codeOf(it) }
        val hasRecord = real != null && code == 0 && containsClockRecord(real)
        return if (hasRecord) ClockInRecord(clockAt = null, pointName = null) else null
    }

    suspend fun release() = session.release()

    // ------------------------------------------------------------ 解析

    private fun payloadOf(reply: ProbeReply): JSONObject? = when (reply) {
        is ProbeReply.Payload -> runCatching { JSONObject(reply.json) }.getOrNull()
        ProbeReply.Cancelled -> null
        is ProbeReply.Redirected -> null
        is ProbeReply.Timeout -> null
    }

    /** 业务 code：优先顶层，其次 `data.code`，最后递归找第一个数字 code。 */
    private fun codeOf(payload: JSONObject): Int? {
        findInt(payload, "code")?.let { return it }
        payload.optJSONObject("json")?.let { inner ->
            findInt(inner, "code")?.let { return it }
        }
        payload.optJSONObject("real")?.let { inner ->
            findInt(inner, "code")?.let { return it }
        }
        return null
    }

    private fun messageOf(payload: JSONObject): String {
        findString(payload, "msg")?.let { return it }
        findString(payload, "message")?.let { return it }
        return "业务返回非 0"
    }

    private fun parseStatus(payload: JSONObject): ClockInStatusFacts? {
        val body = payload.optJSONObject("json") ?: payload
        val need = findBoolean(body, "isneedclock") ?: findBoolean(body, "needclock")
        val done = findBoolean(body, "isclock") ?: findBoolean(body, "clocked")
        if (need == null || done == null) return null
        return ClockInStatusFacts(isNeedClock = need, isClock = done)
    }

    private fun parseWindow(payload: JSONObject): ClockInWindow? {
        val body = payload.optJSONObject("json") ?: payload
        val start = findTimeByKey(body, listOf("start", "begin"))
        val end = findTimeByKey(body, listOf("end", "stop", "finish"))
        if (start != null && end != null) return ClockInWindow(start, end)
        // 字段名不可识别时，退而求其次：把回包里所有 HH:mm(:ss) 取最早与最晚。
        val times = mutableListOf<LocalTime>()
        collectTimes(body, times)
        if (times.size < 2) return null
        val startFallback = times.minOrNull() ?: return null
        val endFallback = times.maxOrNull() ?: return null
        if (!endFallback.isAfter(startFallback)) return null
        return ClockInWindow(startFallback, endFallback)
    }

    private fun containsClockRecord(json: JSONObject): Boolean {
        val data = json.opt("data")
        return when (data) {
            is JSONArray -> data.length() > 0
            is JSONObject -> data.length() > 0
            is String -> data.isNotBlank()
            null -> false
            else -> true
        }
    }

    private fun findInt(json: JSONObject, key: String): Int? {
        for (name in json.keys()) {
            if (name.equals(key, ignoreCase = true)) {
                val value = json.opt(name)
                return when (value) {
                    is Int -> value
                    is Long -> value.toInt()
                    is Number -> value.toInt()
                    is String -> value.toIntOrNull()
                    else -> null
                }
            }
        }
        for (name in json.keys()) {
            when (val value = json.opt(name)) {
                is JSONObject -> findInt(value, key)?.let { return it }
                is JSONArray -> for (i in 0 until value.length()) {
                    (value.opt(i) as? JSONObject)?.let { findInt(it, key)?.let { found -> return found } }
                }
                else -> Unit
            }
        }
        return null
    }

    private fun findString(json: JSONObject, key: String): String? {
        for (name in json.keys()) {
            if (name.equals(key, ignoreCase = true)) {
                val text = json.optString(name)
                if (text.isNotBlank()) return text
            }
        }
        for (name in json.keys()) {
            when (val value = json.opt(name)) {
                is JSONObject -> findString(value, key)?.let { return it }
                is JSONArray -> for (i in 0 until value.length()) {
                    (value.opt(i) as? JSONObject)?.let { findString(it, key)?.let { found -> return found } }
                }
                else -> Unit
            }
        }
        return null
    }

    private fun findBoolean(json: JSONObject, normalizedKey: String): Boolean? {
        for (name in json.keys()) {
            val normalized = name.lowercase().replace("_", "")
            if (normalized == normalizedKey) {
                return when (val value = json.opt(name)) {
                    is Boolean -> value
                    is Number -> value.toInt() != 0
                    is String -> value.equals("true", ignoreCase = true) || value == "1"
                    else -> null
                }
            }
        }
        for (name in json.keys()) {
            when (val value = json.opt(name)) {
                is JSONObject -> findBoolean(value, normalizedKey)?.let { return it }
                is JSONArray -> for (i in 0 until value.length()) {
                    (value.opt(i) as? JSONObject)?.let { findBoolean(it, normalizedKey)?.let { found -> return found } }
                }
                else -> Unit
            }
        }
        return null
    }

    private fun findTimeByKey(json: JSONObject, keyParts: List<String>): LocalTime? {
        for (name in json.keys()) {
            val normalized = name.lowercase()
            if (keyParts.none { normalized.contains(it) }) continue
            val text = json.optString(name)
            parseTime(text)?.let { return it }
        }
        for (name in json.keys()) {
            when (val value = json.opt(name)) {
                is JSONObject -> findTimeByKey(value, keyParts)?.let { return it }
                is JSONArray -> for (i in 0 until value.length()) {
                    (value.opt(i) as? JSONObject)?.let { findTimeByKey(it, keyParts)?.let { found -> return found } }
                }
                else -> Unit
            }
        }
        return null
    }

    private fun collectTimes(json: JSONObject, out: MutableList<LocalTime>) {
        for (name in json.keys()) {
            when (val value = json.opt(name)) {
                is String -> parseTime(value)?.let { out.add(it) }
                is JSONObject -> collectTimes(value, out)
                is JSONArray -> for (i in 0 until value.length()) {
                    val item = value.opt(i)
                    if (item is String) parseTime(item)?.let { out.add(it) }
                    if (item is JSONObject) collectTimes(item, out)
                }
                else -> Unit
            }
        }
    }

    private fun parseTime(raw: String): LocalTime? {
        val match = TIME.find(raw) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour > 23 || minute > 59) return null
        return LocalTime.of(hour, minute)
    }

    private fun encryptAesEcbPkcs7(plain: String, aesKey: String): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        val keySpec = SecretKeySpec(aesKey.toByteArray(Charsets.UTF_8), "AES")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec)
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }

    private companion object {
        const val TAG = "AndroidClockInGateway"
        const val CLOCK_IN_AES_KEY = "appcoChangeLocat"
        val TIME = Regex("(\\d{1,2}):(\\d{2})")
    }
}
