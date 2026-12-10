package edu.swun.aci.app.ui.app.pickup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 淘宝官方身份码页与校园待取页的配置：候选选择器、页面状态标记与探测脚本。
 *
 * 为什么单独一处：上游页面改版时，要改的只有这里的类名 / 文案标记；协调器、卡片与
 * 大码页都不需要动。生成脚本也用固定模板，不拼接任何用户输入。
 *
 * 边界（ADR 0017）：
 *  - 只读取官方页面**已经画出来**的条码 `<img>` / `<canvas>` 像素，原样交给卡片；
 *  - 不解析条码数字、不做 OCR、不按数字重画条码；
 *  - 身份码探测只回传状态与图片字节，不回传页面正文、登录态或码值文本；
 *  - 待取页同步只回传页面已渲染的文本快照，由纯 Kotlin 解析；App 不读 Cookie、
 *    不解析任何淘宝接口、不把整页原文交给界面。
 */
object PickupOfficialConfig {

    /**
     * 官方页面里条码节点的候选选择器。
     *
     * 真机验证门未通过前，这里按「类名 / 无障碍文案」保守列出；宁可投影失败回落到
     * 全屏官方网页，也不要把页面上别的图片误当成身份码。
     */
    val BARCODE_SELECTORS: List<String> = listOf(
        "[class*='identity'] img",
        "[class*='identity'] canvas",
        "[class*='Identity'] img",
        "[class*='Identity'] canvas",
        "[class*='barcode'] img",
        "[class*='barcode'] canvas",
        "[class*='Barcode'] img",
        "[class*='Barcode'] canvas",
        "img[alt*='身份码']",
        "canvas[data-role='barcode']",
    )

    /** 未登录时官方页面正文会出现的提示。 */
    val LOGIN_MARKERS: List<String> = listOf(
        "请登录",
        "登录淘宝",
        "账号登录",
        "立即登录",
    )

    /**
     * 滑块 / 安全验证提示。
     *
     * 刻意不放「验证码」三个字：淘宝登录页本身就有短信验证码输入框，那属于正常登录，
     * 不是风控；误判会让用户被反复推去官方网页。
     */
    val CHALLENGE_MARKERS: List<String> = listOf(
        "滑动验证",
        "拖动滑块",
        "请按住滑块",
        "安全验证",
    )

    /** 探测脚本的返回前缀；`READY|` 后面直接跟图片 data URL。 */
    const val PROBE_READY = "READY|"
    const val PROBE_LOGIN = "LOGIN"
    const val PROBE_CHALLENGE = "CHALLENGE"
    const val PROBE_PENDING = "PENDING"
    const val PROBE_ERROR = "ERROR|"

    /** 页面加载完成后轮询条码的间隔；沿用官方页面自身刷新，不额外触发刷新。 */
    const val PROBE_INTERVAL_MILLIS = 2_000L

    /** 页面已加载但一直找不到条码时，多久后如实报投影失败。 */
    const val READY_TIMEOUT_MILLIS = 30_000L

    /**
     * 注入官方页面的探测脚本。
     *
     * 返回：
     *  - `READY|<data-url>`：找到官方画出的条码；
     *  - `CHALLENGE` / `LOGIN`：命中风控或登录提示；
     *  - `PENDING`：页面还没准备好；
     *  - `ERROR|<name>`：脚本自身异常（例如跨域画布）。
     */
    val projectionProbeScript: String = buildString {
        append("(function(){")
        append("try{")
        append("var body=(document.body&&document.body.innerText)||'';")
        append("function hit(m){for(var i=0;i<m.length;i++){if(body.indexOf(m[i])>=0)return true;}return false;}")
        append("var selectors=[")
        append(BARCODE_SELECTORS.joinToString(",") { jsString(it) })
        append("];")
        append("for(var s=0;s<selectors.length;s++){")
        append("var nodes=document.querySelectorAll(selectors[s]);")
        append("for(var n=0;n<nodes.length;n++){")
        append("var el=nodes[n];var tag=(el.tagName||'').toUpperCase();")
        append("if(tag==='IMG'){")
        append("if(!el.complete||!el.naturalWidth||!el.naturalHeight)continue;")
        append("var src=el.currentSrc||el.src||'';")
        append("if(src.indexOf('data:image/')===0)return '").append(PROBE_READY).append("'+src;")
        append("try{")
        append("var c=document.createElement('canvas');")
        append("c.width=el.naturalWidth;c.height=el.naturalHeight;")
        append("c.getContext('2d').drawImage(el,0,0);")
        append("return '").append(PROBE_READY).append("'+c.toDataURL('image/png');")
        append("}catch(e){continue;}")
        append("}")
        append("if(tag==='CANVAS'){")
        append("try{return '").append(PROBE_READY).append("'+el.toDataURL('image/png');}catch(e){continue;}")
        append("}")
        append("var bg=window.getComputedStyle?getComputedStyle(el).backgroundImage:'';")
        append("var m=bg&&bg.match(/url\\(\"?((?:data:image\\/)[^\"\\)]+)\"?\\)/);")
        append("if(m&&m[1])return '").append(PROBE_READY).append("'+m[1];")
        append("}}")
        append("if(hit([").append(CHALLENGE_MARKERS.joinToString(",") { jsString(it) }).append("]))return '")
        append(PROBE_CHALLENGE).append("';")
        append("if(hit([").append(LOGIN_MARKERS.joinToString(",") { jsString(it) }).append("]))return '")
        append(PROBE_LOGIN).append("';")
        append("return '").append(PROBE_PENDING).append("';")
        append("}catch(e){return '").append(PROBE_ERROR).append("'+((e&&e.name)?e.name:'unknown');}")
        append("})()")
    }

    // ------------------------------------------------------------------ #14 待取页

    /**
     * 淘宝校园待取页（来自同系列 last-mile-fe）。
     *
     * 与身份码页共用同一个已登录的淘宝 WebView 会话；这里只做**手动同步**时的一次加载，
     * 不在后台轮询。真机实测可显示待取统计，但「有真实待取件」时的提取稳定性仍需
     * 真机门禁确认（见 ADR 0017）。
     */
    const val TAOBAO_WAITING_PICKUP_URL =
        "https://pages-fast.m.taobao.com/wow/z/uniapp/1100333/last-mile-fe/m-end-school-tab/home"

    /** 待取包裹卡片的候选选择器；真机门禁未过前按常见类名保守列出。 */
    val WAITING_PARCEL_SELECTORS: List<String> = listOf(
        "[class*='parcel']",
        "[class*='package']",
        "[class*='pickup']",
        "[class*='mail']",
        "[class*='express']",
        "[class*='ship']",
        "[class*='item']",
        "[class*='card']",
    )

    /**
     * 官方页面里次要营销 / 弹窗请求的超时标记。
     *
     * 2026-12-10 真机日志：`query.user.growth` 与 `getNextPickUpPopup` 两个 MTOP JSONP
     * 请求在页内抛出 `mtopjsonp4/5 is not defined`，随后触发官方 `TIMEOUT::接口超时`
     * 提示，但核心查包裹请求本身有效。这些标记只用于给用户一条非致命提示，
     * **不得**把它们当成整次同步失败。
     */
    val SECONDARY_NOISE_MARKERS: List<String> = listOf(
        "query.user.growth",
        "getNextPickUpPopup",
        "mtopjsonp4",
        "mtopjsonp5",
        "TIMEOUT::接口超时",
    )

    /** 快照探测脚本的返回前缀；`SNAPSHOT|` 后面跟 `{cards:[],body:""}` 的 JSON。 */
    const val PROBE_SNAPSHOT = "SNAPSHOT|"

    /** 页面正文短于这个长度时视为还没渲染好，继续轮询。 */
    const val WAITING_BODY_MIN_CHARS = 16

    /**
     * 注入待取页的提取脚本。
     *
     * 只收集页面**已经渲染出来**的文本：候选卡片元素的 `innerText` 与整页正文，
     * 不读 Cookie、不回传登录态，也不在脚本里做取码判断——取码规则留在纯 Kotlin 的
     * [parseWaitingSnapshot]，才能在 JVM 单测里钉住改版与去重。
     */
    val waitingExtractionProbeScript: String = buildString {
        append("(function(){")
        append("try{")
        append("var body=(document.body&&document.body.innerText)||'';")
        append("var href=(window.location&&window.location.href)||'';")
        append("function hit(m){for(var i=0;i<m.length;i++){if(body.indexOf(m[i])>=0)return true;}return false;}")
        append("if(href.indexOf('login')>=0)return '").append(PROBE_LOGIN).append("';")
        append("if(hit([")
        append(CHALLENGE_MARKERS.joinToString(",") { jsString(it) })
        append("]))return '").append(PROBE_CHALLENGE).append("';")
        append("if(hit([")
        append(LOGIN_MARKERS.joinToString(",") { jsString(it) })
        append("]))return '").append(PROBE_LOGIN).append("';")
        append("if(body.replace(/\\s/g,'').length<").append(WAITING_BODY_MIN_CHARS)
        append(")return '").append(PROBE_PENDING).append("';")
        append("var selectors=[")
        append(WAITING_PARCEL_SELECTORS.joinToString(",") { jsString(it) })
        append("];")
        append("var seen={};var cards=[];")
        append("for(var s=0;s<selectors.length&&cards.length<40;s++){")
        append("var nodes=document.querySelectorAll(selectors[s]);")
        append("for(var n=0;n<nodes.length&&cards.length<40;n++){")
        append("var t=(nodes[n].innerText||nodes[n].textContent||'').replace(/\\s+/g,' ').trim();")
        append("if(t.length<2||t.length>400)continue;")
        append("if(seen[t])continue;seen[t]=1;cards.push(t);")
        append("}}")
        append("return '").append(PROBE_SNAPSHOT)
        append("'+JSON.stringify({cards:cards,body:body.slice(0,40000)});")
        append("}catch(e){return '").append(PROBE_ERROR).append("'+((e&&e.name)?e.name:'unknown');}")
        append("})()")
    }

    /** 页面显示「没有待取件」时的常见文案；命中即视为有效空列表。 */
    private val EMPTY_MARKERS = listOf(
        "暂无待取",
        "没有待取",
        "暂无包裹",
        "没有包裹",
        "暂无快递",
        "无待取",
        "未查到包裹",
        "还没有包裹",
        "待取 0",
        "待取0",
        "待取(0)",
        "待取（0）",
        "0 件待取",
        "已全部取完",
        "都取完",
    )

    /** 待取页正常渲染时会出现的文案；用来区分「空列表」与「页面没加载出来」。 */
    private val WAITING_PAGE_SIGNALS = listOf(
        "待取",
        "包裹",
        "快递",
        "取件",
        "驿站",
        "已签收",
    )

    private const val WAITING_CODE_BODY = "\\d{1,4}(?:\\s*-\\s*\\d{1,4}){0,3}"
    private const val WAITING_CODE_SEPARATOR = "\\s*(?:、|，|,|；|;|和|及|与)\\s*"

    /** 只从「取件码 / 取货码 / 提货码」标签后面取码，不从自由文本里猜数字。 */
    private val WAITING_CODE_PATTERN = Regex(
        "(?:取件码|取货码|提货码)\\s*(?:为|是|[:：])?\\s*" +
            "(?<!\\d)$WAITING_CODE_BODY(?!\\d)" +
            "(?:$WAITING_CODE_SEPARATOR$WAITING_CODE_BODY(?!\\d))*",
    )
    private val WAITING_CODE_ONLY = Regex(WAITING_CODE_BODY)
    private val CODE_LABEL = Regex("(?:取件码|取货码|提货码)")

    private val WAITING_STATION = Regex(
        "([\\u4e00-\\u9fa5A-Za-z0-9·（）()\\-]{2,24}?" +
            "(?:快递驿站|驿站|快递柜|服务站|网点|站点|寄存点|代收点))",
    )

    private val COURIERS = listOf(
        "顺丰", "圆通", "中通", "申通", "韵达", "极兔", "邮政", "EMS", "京东", "丹鸟",
        "德邦", "百世", "天天", "宅急送", "丰网",
    )

    @Serializable
    private data class WaitingSnapshotWire(
        val cards: List<String> = emptyList(),
        val body: String = "",
    )

    private val snapshotJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * 这段文本里是否出现了官方次要营销 / 弹窗请求的超时标记。
     *
     * 命中只代表「有非致命噪声」，不代表主列表失败；调用方应把结果作为提示，
     * 而不是把整次同步判为失败。
     */
    fun containsSecondaryNoise(text: String): Boolean =
        SECONDARY_NOISE_MARKERS.any { text.contains(it) }

    /**
     * 解析待取页快照（`{cards:[...], body:"..."}` 的 JSON）。
     *
     * 规则（与 ADR 0017 的真机门禁一致）：
     *  - 只认「取件码 / 取货码 / 提货码」标签后的 4–12 位数字码，长订单号不猜；
     *  - 同平台同码只保留一条，卡片命中的站点 / 快递公司优先于整页正文；
     *  - 命中「暂无待取」等文案或页面正常渲染却无码时，给出**有效空列表**，
     *    不因空列表本身判失败；
     *  - 页面只剩标签、码却提取不到时给出 `waiting-page-markup-mismatch`，
     *    让界面诚实降级到官方全屏网页或粘贴兜底。
     */
    fun parseWaitingSnapshot(rawPayload: String): WaitingPickupSnapshot {
        val wire = try {
            snapshotJson.decodeFromString(WaitingSnapshotWire.serializer(), rawPayload)
        } catch (_: Exception) {
            return WaitingPickupSnapshot.Failed("waiting-snapshot-decode-failed")
        }
        val cards = wire.cards.map { it.trim() }.filter { it.isNotEmpty() }
        val body = wire.body
        val noise = containsSecondaryNoise(body) || cards.any { containsSecondaryNoise(it) }

        if (body.isBlank() && cards.isEmpty()) {
            return WaitingPickupSnapshot.Failed("waiting-page-empty")
        }

        val parcels = extractParcels(cards, body)
        if (parcels.isNotEmpty()) {
            return WaitingPickupSnapshot.Parsed(parcels, noise)
        }
        if (EMPTY_MARKERS.any { body.contains(it) }) {
            return WaitingPickupSnapshot.Empty(noise)
        }
        // 页面明确出现「取件码」字样却一个码都认不出：多半是改版 / 文案结构变了。
        if (CODE_LABEL.containsMatchIn(body)) {
            return WaitingPickupSnapshot.Failed("waiting-page-markup-mismatch")
        }
        // 页面正常渲染但确实没有待取件：给出有效空列表，不误报失败。
        if (WAITING_PAGE_SIGNALS.any { body.contains(it) }) {
            return WaitingPickupSnapshot.Empty(noise)
        }
        return WaitingPickupSnapshot.Failed("waiting-page-markup-mismatch")
    }

    private fun extractParcels(cards: List<String>, body: String): List<ParsedParcel> {
        val seen = linkedSetOf<String>()
        val parcels = mutableListOf<ParsedParcel>()

        fun add(text: String) {
            if (text.isBlank()) return
            val station = stationOf(text)
            val courier = courierOf(text)
            for (code in codesOf(text)) {
                val key = ParcelRecord.key(ParcelPlatform.TAOBAO, code)
                if (!seen.add(key)) continue
                parcels += ParsedParcel(
                    platform = ParcelPlatform.TAOBAO,
                    pickupCode = code,
                    station = station,
                    courier = courier,
                )
            }
        }

        cards.forEach { add(it) }
        // 卡片选择器可能命中不到全部包裹；整页正文只补没见过的码，先命中的卡片信息优先。
        add(body)
        return parcels
    }

    private fun codesOf(text: String): List<String> {
        val codes = mutableListOf<String>()
        for (match in WAITING_CODE_PATTERN.findAll(text)) {
            for (candidate in WAITING_CODE_ONLY.findAll(match.value)) {
                validCode(candidate.value)?.let { codes += it }
            }
        }
        return codes
    }

    private fun validCode(raw: String): String? {
        val normalized = ParcelCodes.normalize(raw)
        if (normalized.any { !(it.isDigit() || it == '-') }) return null
        val digits = normalized.count { it.isDigit() }
        return if (digits in 4..12) normalized else null
    }

    private fun stationOf(text: String): String? =
        WAITING_STATION.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

    private fun courierOf(text: String): String? =
        COURIERS.firstOrNull { text.contains(it, ignoreCase = true) }

    private fun jsString(value: String): String =
        "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"
}

/**
 * 待取页快照的纯 Kotlin 解析结果。
 *
 * [Parsed] 与 [Empty] 都是「页面确实读到了」的有效结果；[Failed] 才需要界面提示
 * 改版或加载失败并给出官方网页 / 粘贴兜底。
 */
sealed interface WaitingPickupSnapshot {
    data class Parsed(
        val parcels: List<ParsedParcel>,
        val noiseIgnored: Boolean,
    ) : WaitingPickupSnapshot

    /** 页面正常加载，只是当前没有待取件。 */
    data class Empty(val noiseIgnored: Boolean) : WaitingPickupSnapshot

    data class Failed(val reason: String) : WaitingPickupSnapshot
}
