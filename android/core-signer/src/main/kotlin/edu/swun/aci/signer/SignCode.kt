package edu.swun.aci.signer

/** 签到提交 `code` 及其来源。 */
data class SignCode(val code: String, val source: Source) {
    /** 区分 GENERAL（合法空码）与 UNKNOWN（缺码或未知类型，调用方应拒签）。 */
    enum class Source { DETAIL_CODE, ACTIVITY_ID, TOTP, NUMCODE, GENERAL, UNKNOWN }

    /** `code` 为空是否合法（仅 GENERAL 合法）。 */
    val isCodeExpectedEmpty: Boolean get() = source == Source.GENERAL
}

/** 签到码解析（纯函数，时间由 [epochSeconds] 传入）。 */
object SignCodeResolver {

    fun resolve(
        signinType: String?,
        detail: Map<String, Any?>,
        activityId: String,
        epochSeconds: Long,
    ): SignCode = when (signinType?.trim()?.uppercase()) {
        "GENERAL" -> SignCode("", SignCode.Source.GENERAL)
        "SCAN" -> {
            val detailCode = detail["code"]?.toString()?.trim().orEmpty()
            if (detailCode.isNotEmpty()) {
                SignCode(detailCode, SignCode.Source.DETAIL_CODE)
            } else {
                SignCode(activityId, SignCode.Source.ACTIVITY_ID)
            }
        }
        "NUMBER" -> resolveNumber(detail, epochSeconds)
        else -> SignCode("", SignCode.Source.UNKNOWN)
    }

    /** NUMBER 码优先级：动态 TOTP > 静态 numcode；非法 refreshInterval 按 0 处理。 */
    private fun resolveNumber(detail: Map<String, Any?>, epochSeconds: Long): SignCode {
        val secret = detail["totpSecret"]?.toString()?.trim().orEmpty()
        val interval = parseInterval(detail["refreshInterval"])
        if (secret.isNotEmpty() && interval > 0.0) {
            return SignCode(Totp.generate(secret, interval.toInt(), epochSeconds), SignCode.Source.TOTP)
        }
        val numcode = detail["numcode"]?.toString()?.trim().orEmpty()
        if (numcode.isNotEmpty()) return SignCode(numcode, SignCode.Source.NUMCODE)
        if (secret.isNotEmpty()) {
            return SignCode(Totp.generate(secret, 30, epochSeconds), SignCode.Source.TOTP)
        }
        return SignCode("", SignCode.Source.UNKNOWN)
    }

    private fun parseInterval(value: Any?): Double {
        if (value == null || value is Boolean) return 0.0
        val text = value.toString().trim()
        val parsed = text.toDoubleOrNull() ?: return 0.0
        return if (parsed.isFinite()) parsed else 0.0
    }
}

/** RFC 6238 TOTP（HMAC-SHA1，4 位零填充，跳过非 base32 字符以对齐 Python）。 */
object Totp {

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /** 生成 4 位数字码；[secret] 为空返回空串（与 Python 一致）。 */
    fun generate(secret: String?, periodSeconds: Int = 30, epochSeconds: Long = 0L): String {
        if (secret.isNullOrEmpty()) return ""
        val period = if (periodSeconds > 0) periodSeconds else 30
        val counter = epochSeconds / period
        val key = base32Decode(secret)
        if (key.isEmpty()) return ""
        val message = ByteArray(8) { index ->
            (counter ushr (56 - 8 * index)).toByte()
        }
        val mac = javax.crypto.Mac.getInstance("HmacSHA1")
        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA1"))
        val digest = mac.doFinal(message)
        val offset = digest[digest.size - 1].toInt() and 0x0F
        val binary = ((digest[offset].toInt() and 0x7F) shl 24) or
            ((digest[offset + 1].toInt() and 0xFF) shl 16) or
            ((digest[offset + 2].toInt() and 0xFF) shl 8) or
            (digest[offset + 3].toInt() and 0xFF)
        return (binary % 10000).toString().padStart(4, '0')
    }

    /** base32 解码：忽略 `=` 填充、空白与字母表之外的字符（与 Python 的 `.find(ch)` 同口径）。 */
    internal fun base32Decode(secret: String): ByteArray {
        val normalized = secret.uppercase().replace("=", "").trim()
        val bits = StringBuilder()
        for (ch in normalized) {
            val index = ALPHABET.indexOf(ch)
            if (index < 0) continue
            bits.append(index.toString(2).padStart(5, '0'))
        }
        val byteCount = bits.length / 8
        val out = ByteArray(byteCount)
        for (i in 0 until byteCount) {
            out[i] = bits.substring(8 * i, 8 * (i + 1)).toInt(2).toByte()
        }
        return out
    }
}

/** `signin/sign` 提交体与 `checkAllowSign` 查询串构造（保序以利契约比对）。 */
object SignRequestBuilder {

    fun build(
        activityId: String,
        code: String,
        coords: SignCoordinates,
        deviceId: String,
    ): Map<String, Any> = linkedMapOf(
        "activityId" to activityId,
        "accuracy" to coords.accuracy,
        "latitude" to coords.latitude,
        "longitude" to coords.longitude,
        "code" to code,
        "mac" to deviceId,
    )

    /** `signin/checkAllowSign?...` 查询串（参数名与顺序对齐 Python）。 */
    fun checkAllowSignQuery(
        course: CourseScheduleItem,
        week: Int,
        coords: SignCoordinates? = null,
        activityId: String? = null,
    ): String {
        val builder = StringBuilder()
        builder.append(SignerEndpoints.CHECK_ALLOW_SIGN).append("?teachClassId=").append(course.jxbid)
        builder.append("&scheduleId=").append(course.kbid)
        builder.append("&week=").append(week)
        builder.append("&weekDay=").append(course.skxq)
        builder.append("&startNode=").append(course.ksjc)
        builder.append("&endNode=").append(course.jsjc)
        if (coords != null) {
            builder.append("&accuracy=").append(coords.accuracy)
            builder.append("&latitude=").append(formatNumber(coords.latitude))
            builder.append("&longitude=").append(formatNumber(coords.longitude))
        }
        if (!activityId.isNullOrEmpty()) {
            builder.append("&activityId=").append(activityId)
        }
        return builder.toString()
    }

    /** 整数去 `.0`，其余保留最短表示，保证双端逐字一致。 */
    private fun formatNumber(value: Double): String =
        if (value == Math.floor(value) && !value.isInfinite()) {
            value.toLong().toString()
        } else {
            value.toString()
        }
}
