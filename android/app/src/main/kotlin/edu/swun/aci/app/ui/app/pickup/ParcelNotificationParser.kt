package edu.swun.aci.app.ui.app.pickup

/** 从一条通知里解析出的一条待取包裹；不保留通知原文。 */
data class ParsedParcel(
    val platform: ParcelPlatform,
    val pickupCode: String,
    val station: String?,
    val courier: String?,
)

sealed interface PickupParseResult {
    data class Parsed(val parcels: List<ParsedParcel>) : PickupParseResult

    /** 全是空白：不是错误，只是还没粘贴内容。 */
    data object Empty : PickupParseResult

    /** 有文字但没有可识别的取件码：调用方应提示用户检查粘贴内容，且不写任何记录。 */
    data object Unrecognized : PickupParseResult
}

/**
 * 快递通知文本的本地解析（淘宝 / 菜鸟常见格式）。
 *
 * 只认「取件码 / 取货码 / 提货码」标签后面的码，不从自由文本里猜数字——
 * 订单号、手机号、运单号都可能是长数字串，猜错会把脏数据写进包裹记录。
 *
 * 当前只产出淘宝平台；`platform` 字段保留给后续平台扩展，界面第一版只展示淘宝。
 */
object ParcelNotificationParser {

    /**
     * 单次解析接受的文本上限。
     *
     * 外部系统分享 / 剪贴板文本的用户不可控：几 MB 的复制内容既要防正则回溯，
     * 也要防无意义的内存占用。超过上限的通知不可能是单条取件短信，协调器会
     * 明确返回「太长」而不是静默截断；解析器自身也再截一刀，保证直接调用安全。
     */
    const val MAX_TEXT_LENGTH = 8_000

    private const val CODE_LABEL = "(?:取件码|取货码|提货码)"

    /**
     * 取件码形态：1~4 位数字，可带最多 3 段 `-` 分隔（例如 `1-2-3456`、`0000`）。
     * 前后用数字边界挡住「13 位订单号里截 4 位」这种误识别。
     */
    private const val CODE_BODY =
        "(?<!\\d)\\d{1,4}(?:\\s*-\\s*\\d{1,4}){0,3}(?!\\d)"

    /** 一条通知里多个取件码之间的常见分隔：顿号、逗号、分号或「和 / 及 / 与」。 */
    private const val CODE_SEPARATOR = "\\s*(?:、|，|,|；|;|和|及|与)\\s*"

    /**
     * 标签后面允许一串取件码：`取件码：1-2-3456、7-8-9012`。
     *
     * 只从**标签之后**取码，不从自由文本里猜数字；列表延续也必须紧跟分隔符，
     * 因此「取件码：0000，请于 2026-12-10 前领取」里的日期不会被当成第二个码。
     */
    private val CODE_PATTERN = Regex(
        "$CODE_LABEL\\s*(?:为|是|[:：])?\\s*$CODE_BODY(?:$CODE_SEPARATOR$CODE_BODY)*",
    )

    /** 从匹配到的「标签 + 码列表」里逐个抠出候选码。 */
    private val CODE_ONLY = Regex(CODE_BODY)

    // 驿站 / 快递公司 / 码合法性只有一份真相，见 [ParcelTextRules]；这里只留
    // 通知文本特有的「标签 + 码列表」正则（上下文是整段 prose，与待取页卡片不同）。

    fun parse(text: String): PickupParseResult {
        if (text.isBlank()) return PickupParseResult.Empty

        // 先截到上限再跑正则：超大文本不会拖慢界面，也不会被当成多包裹通知。
        val bounded = if (text.length > MAX_TEXT_LENGTH) text.take(MAX_TEXT_LENGTH) else text
        val seen = linkedSetOf<String>()
        val parcels = mutableListOf<ParsedParcel>()
        for (match in CODE_PATTERN.findAll(bounded)) {
            for (candidate in CODE_ONLY.findAll(match.value)) {
                val code = validCode(candidate.value) ?: continue
                if (!seen.add(code)) continue
                parcels += ParsedParcel(
                    platform = ParcelPlatform.TAOBAO,
                    pickupCode = code,
                    station = stationOf(bounded),
                    courier = courierOf(bounded),
                )
            }
        }
        return if (parcels.isEmpty()) {
            PickupParseResult.Unrecognized
        } else {
            PickupParseResult.Parsed(parcels)
        }
    }

    /** 位数太少/太多或混入非数字字符的候选码不算识别成功。 */
    private fun validCode(raw: String): String? = ParcelTextRules.validPickupCode(raw)

    private fun stationOf(text: String): String? = ParcelTextRules.stationOf(text)

    private fun courierOf(text: String): String? = ParcelTextRules.courierOf(text)
}
