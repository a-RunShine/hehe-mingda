package edu.swun.aci.app.ui.app.pickup

/**
 * 取件通知与待取页共用的取件码 / 驿站 / 快递公司解析规则（纯 Kotlin）。
 *
 * [ParcelNotificationParser]（短信/分享文本）与 [PickupOfficialConfig]（待取页
 * 卡片与正文）各有一套标签正则（上下文不同：通知是整段 prose，卡片是渲染块），
 * 但「码长什么样」「快递公司有哪些」「驿站后缀有哪些」必须只有一份真相，否则
 * 两边改版时必然漂移。这里收拢三样东西：
 *
 *  - 快递公司名单 [courierOf]；
 *  - 取件码合法性 [validPickupCode]（规范化 + 4–12 位数字）；
 *  - 驿站名提取 [stationOf]（动词锚定 → 「驿站：xxx」→ 裸驿站块，依次降级）。
 *
 * 样本全部用虚构站点与占位码，不含真实姓名、手机号或订单号。
 */
object ParcelTextRules {

    /** 快递公司名单；通知解析与待取页解析共用，改名只改这一处。 */
    val COURIER_NAMES: List<String> = listOf(
        "顺丰", "圆通", "中通", "申通", "韵达", "极兔", "邮政", "EMS", "京东", "丹鸟",
        "德邦", "百世", "天天", "宅急送", "丰网",
    )

    private val VERB_ANCHORED_STATION = Regex(
        "(?:(?:已)?放至|(?:已)?放到|(?:已)?放在|(?:已)?存放至|(?:已)?到达|(?:已)?到|至)\\s*" +
            "([\\u4e00-\\u9fa5A-Za-z0-9·（）()\\-]{2,24}?" +
            "(?:快递驿站|驿站|快递柜|服务站|网点|站点|寄存点|代收点))",
    )

    private val COLON_STATION = Regex(
        "(?:驿站|网点|站点|寄存点|代收点)\\s*[:：]\\s*([^\\s，,。；;]{2,24})",
    )

    private val BARE_STATION = Regex(
        "([\\u4e00-\\u9fa5A-Za-z0-9·（）()\\-]{2,24}?" +
            "(?:快递驿站|驿站|快递柜|服务站|网点|站点|寄存点|代收点))",
    )

    fun courierOf(text: String): String? =
        COURIER_NAMES.firstOrNull { text.contains(it, ignoreCase = true) }

    /**
     * 取件码合法性：去掉空白转大写后，只剩数字与连字符，且数字共 4–12 位。
     *
     * 订单号、手机号这类长数字串在这里被挡掉，不会写进包裹记录。
     */
    fun validPickupCode(raw: String): String? {
        val normalized = ParcelCodes.normalize(raw)
        if (normalized.any { !(it.isDigit() || it == '-') }) return null
        val digits = normalized.count { it.isDigit() }
        return if (digits in 4..12) normalized else null
    }

    /**
     * 驿站名提取：动词锚定（「放至南苑快递驿站」）优先，其次「驿站：xxx」形式，
     * 最后才认裸驿站块。顺序固定，先命中的赢，调用方不再各写一份。
     */
    fun stationOf(text: String): String? {
        for (pattern in listOf(VERB_ANCHORED_STATION, COLON_STATION, BARE_STATION)) {
            val value = pattern.find(text)?.groupValues?.getOrNull(1)?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }
}
