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

    // ---------------------------------------------------------------- 上游唯一来源
    //
    // 官方地址、白名单域名、Cookie 探测入口与驿收发包名只在这里写一遍；
    // [PickupCodePolicy] 只做薄别名转发（纯判断逻辑仍在 Policy），调用方与
    // 单测继续引用 Policy 常量即可编译，改版时只改这一处。

    /** 淘宝身份码 H5。真机实测先到这里登录淘宝才会出码，因此作为默认页。 */
    const val TAOBAO_IDENTITY_URL =
        "https://pages-fast.m.taobao.com/wow/z/uniapp/1011717/last-mile-fe/end-collect-platform/identity-code"

    /** 菜鸟官方身份码页；真机实测在系统 WebView 内直接登录不出码，保留为可切换入口。 */
    const val CAINIAO_IDENTITY_URL =
        "https://page.cainiao.com/cn-app-web/identity-code/index.html#/"

    /**
     * 菜鸟「组合取件码」页的固定部分。站点码只能来自用户现场扫码后的运行时输入，
     * 不写死任何真实站点码，也不落库、不写日志。
     */
    const val COMBINED_PICKUP_URL_BASE =
        "https://page.cainiao.com/xiniao-web/xn-h5-earningsTab/#/combined-pickup-code-relink" +
            "?_ariver_appid=3000000091151181&from=XY"

    /**
     * 导航与 Cookie 清理共用的白名单注册域。
     *
     * 只认 HTTPS + 固定域名；上线前复核：官方登录链路如果新增域名，在这里显式补，
     * 而不是放开成「任意 HTTPS」。
     */
    val UPSTREAM_HOSTS: List<String> = listOf(
        "cainiao.com",
        "taobao.com",
        "tmall.com",
        "alipay.com",
        "alibaba.com",
        "alicdn.com",
    )

    /**
     * 清理登录时探测 Cookie 的入口。
     *
     * 覆盖菜鸟、淘宝、支付宝登录链路会落 Cookie 的主机；清理逻辑只清这些域名下的
     * 名字，绝不清整个 CookieManager。上线前要按真机登录后的实际域名清单再核对一次。
     */
    val COOKIE_PROBE_URLS: List<String> = listOf(
        "https://page.cainiao.com/",
        "https://cnlogin.cainiao.com/",
        "https://cainiao.com/",
        "https://www.taobao.com/",
        "https://login.taobao.com/",
        "https://pages-fast.m.taobao.com/",
        "https://taobao.com/",
        "https://www.tmall.com/",
        "https://tmall.com/",
        "https://www.alipay.com/",
        "https://passport.alipay.com/",
        "https://alipay.com/",
        "https://www.alibaba.com/",
        "https://alibaba.com/",
    )

    /** 驿收发 Android 包名；未安装时只提示去应用商店或微信小程序，不做 WebView。 */
    const val YISHOUFA_PACKAGE = "com.yshoufa.ant"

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

    /**
     * 跨域条码的裁剪回退前缀；`RECT|` 后面跟 `left,top,width,height,dpr`。
     *
     * 官方 `<img>` 跨域时 `<canvas>.toDataURL()` 会抛 `SecurityError`，此时不重画、
     * 不做 OCR，而是把元素滚进可视区、回传它在视口里的矩形，由桥梁直接从
     * WebView 已渲染的像素里裁同一块（见 [parseBarcodeRect]）。
     */
    const val PROBE_RECT = "RECT|"

    /** 页面加载完成后轮询条码的间隔；沿用官方页面自身刷新，不额外触发刷新。 */
    const val PROBE_INTERVAL_MILLIS = 2_000L

    /** 页面已加载但一直找不到条码时，多久后如实报投影失败。 */
    const val READY_TIMEOUT_MILLIS = 30_000L

    /**
     * 注入官方页面的探测脚本。
     *
     * 返回：
     *  - `READY|<data-url>`：找到官方画出的条码；
     *  - `RECT|left,top,width,height,dpr`：跨域图片读不出像素时的裁剪回退
     *    （元素已滚进可视区，桥梁从 WebView 像素里裁同一块，不额外发请求）；
     *  - `CHALLENGE` / `LOGIN`：命中风控或登录提示；
     *  - `PENDING`：页面还没准备好；
     *  - `ERROR|<name>`：脚本自身异常。
     */
    val projectionProbeScript: String = buildString {
        append("(function(){")
        append("try{")
        append("var body=(document.body&&document.body.innerText)||'';")
        append("function hit(m){for(var i=0;i<m.length;i++){if(body.indexOf(m[i])>=0)return true;}return false;}")
        append("var hosts=[")
        append(UPSTREAM_HOSTS.joinToString(",") { jsString(it) })
        append("];")
        append("function realDomain(u){try{var h=new URL(u,location.href).hostname||'';h=h.toLowerCase();")
        append("for(var i=0;i<hosts.length;i++){var s=hosts[i];")
        append("if(h===s||h.slice(-s.length-1)==='.'+s)return true;}")
        append("return false;}catch(e){return false;}}")
        append("function rectOf(el){try{el.scrollIntoView({block:'center',inline:'center'});")
        append("var r=el.getBoundingClientRect();if(r.width>0&&r.height>0)")
        append("return '").append(PROBE_RECT).append("'+r.left+','+r.top+','+r.width+','+r.height+','+(window.devicePixelRatio||1);}")
        append("catch(e){}return '';}")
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
        append("}catch(e){if(realDomain(src)){var rt=rectOf(el);if(rt)return rt;}continue;}")
        append("}")
        append("if(tag==='CANVAS'){")
        append("try{return '").append(PROBE_READY).append("'+el.toDataURL('image/png');}")
        append("catch(e){var rc=rectOf(el);if(rc)return rc;continue;}")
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

    /**
     * 历史分区的标题关键词：已取走的包裹列在这里，绝不能计入待取。
     *
     * 注意「已签收5」这种计数角标不是分区标题：关键词后面紧跟数字时不算边界，
     * 后面的待取码照常提取（见 [scopedBody]）。
     */
    private val HISTORY_BOUNDARIES = listOf(
        "已签收",
        "已取",
        "历史记录",
        "追踪中",
    )

    /**
     * 推断空列表的稳定性门槛：连续这么多次探针都无码，且从同步开始算起
     * 经过 [WAITING_MIN_EMPTY_WINDOW_MILLIS]，才敢下「没有待取」结论。
     *
     * 首个 1.2s 探针经常只读到页面骨架（待取/包裹/快递/驿站），骨架里出现
     * 通用关键词不等于空列表；攒够稳定性之前一律继续轮询。
     */
    const val WAITING_MIN_STABLE_EMPTY_PROBES = 2
    const val WAITING_MIN_EMPTY_WINDOW_MILLIS = 6_000L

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
     *  - 历史分区（已签收 / 已取 / 历史记录 / 追踪中）里的码不计入待取，
     *    正文在第一个历史分区标题前截断，「已签收5」这类计数角标不算分区；
     *  - 命中「暂无待取」等文案时给出明确空列表；只看到通用页面关键词时
     *    给出推断空，由调用方攒稳定性，不因骨架页误报「没有待取」；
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
            return WaitingPickupSnapshot.Empty(noise, explicit = true)
        }
        // 页面明确出现「取件码」字样却一个码都认不出：多半是改版 / 文案结构变了。
        if (CODE_LABEL.containsMatchIn(body)) {
            return WaitingPickupSnapshot.Failed("waiting-page-markup-mismatch")
        }
        // 页面正常渲染但一个码都没有：只标记「推断空」，由桥梁攒够连续稳定性
        // 才下结论；首个探针的页面骨架同样走这里，绝不立即判空。
        if (WAITING_PAGE_SIGNALS.any { body.contains(it) }) {
            return WaitingPickupSnapshot.Empty(noise, explicit = false)
        }
        return WaitingPickupSnapshot.Failed("waiting-page-markup-mismatch")
    }

    /**
     * 攒够稳定性才能下「没有待取」结论。
     *
     * 连续 [probes] 次探针都是推断空，且从同步开始已经过了 [elapsedMillis]，
     * 才算页面真的没有待取件；否则继续轮询，等包裹出现或超时。
     */
    fun shouldConcludeEmpty(probes: Int, elapsedMillis: Long): Boolean =
        probes >= WAITING_MIN_STABLE_EMPTY_PROBES && elapsedMillis >= WAITING_MIN_EMPTY_WINDOW_MILLIS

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

        // 结构化卡片优先；命中历史分区的卡片整块跳过，绝不把已签收翻成待取。
        cards.forEach { if (!isHistorySection(it)) add(it) }
        // 卡片选择器可能命中不到全部包裹；整页正文在历史分区标题之前截断，
        // 只补没见过的码，先命中的卡片信息优先。
        add(scopedBody(body))
        return parcels
    }

    /** 这段文本是不是历史分区（已签收 / 已取 / 历史记录 / 追踪中）。 */
    private fun isHistorySection(text: String): Boolean =
        HISTORY_BOUNDARIES.any { marker ->
            historyMarkerPattern(marker).containsMatchIn(text)
        }

    /**
     * 正文在第一个历史分区标题之前截断。
     *
     * 关键词后面紧跟数字的是计数角标（如「已签收5」），不是分区标题，不截断，
     * 后面的待取码照常提取。
     */
    private fun scopedBody(body: String): String {
        var cut = body.length
        for (marker in HISTORY_BOUNDARIES) {
            var from = 0
            while (true) {
                val found = body.indexOf(marker, from)
                if (found < 0) break
                val after = found + marker.length
                if (after >= body.length || body[after] !in '0'..'9') {
                    cut = minOf(cut, found)
                    break
                }
                from = after
            }
        }
        return body.substring(0, cut)
    }

    private fun historyMarkerPattern(marker: String): Regex =
        Regex(Regex.escape(marker) + "(?![0-9])")

    private fun codesOf(text: String): List<String> {
        val codes = mutableListOf<String>()
        for (match in WAITING_CODE_PATTERN.findAll(text)) {
            for (candidate in WAITING_CODE_ONLY.findAll(match.value)) {
                ParcelTextRules.validPickupCode(candidate.value)?.let { codes += it }
            }
        }
        return codes
    }

    private fun stationOf(text: String): String? = ParcelTextRules.stationOf(text)

    private fun courierOf(text: String): String? = ParcelTextRules.courierOf(text)

    /**
     * 解析跨域裁剪回退的矩形载荷（`left,top,width,height,dpr`）。
     *
     * 非法数字、非正宽高 / dpr、离谱坐标一律返回 null，调用方回落到
     * 「官方条码跨域且当前不可裁剪」的诚实失败。
     */
    fun parseBarcodeRect(payload: String): BarcodeRect? {
        val parts = payload.split(',')
        if (parts.size != 5) return null
        val numbers = parts.map { it.toDoubleOrNull() ?: return null }
        val (left, top, width, height, dpr) = numbers
        if (!left.isFinite() || !top.isFinite() || !width.isFinite() ||
            !height.isFinite() || !dpr.isFinite()
        ) {
            return null
        }
        if (width <= 0 || height <= 0 || dpr <= 0 || dpr > 8) return null
        if (kotlin.math.abs(left) > 20_000 || kotlin.math.abs(top) > 20_000 ||
            width > 20_000 || height > 20_000
        ) {
            return null
        }
        return BarcodeRect(left, top, width, height, dpr)
    }

    /**
     * 同步失败原因 → 用户能看懂的一句话。
     *
     * 原因串都是本机写死的英文代号（非 PII），直接附在括号里，方便对照日志；
     * 中文原因（如渲染进程退出）原样返回，不套娃。
     */
    fun waitingFailureHint(reason: String): String {
        val phrase = when (reason) {
            "waiting-page-timeout" -> "官方待取页加载超时"
            "waiting-page-load-failed" -> "官方待取页没有加载出来"
            "waiting-page-http-error" -> "官方待取页返回异常"
            "waiting-page-empty" -> "官方待取页正文是空的"
            "waiting-page-markup-mismatch" -> "官方待取页可能改版了"
            "waiting-script-error" -> "官方待取页脚本执行失败"
            "waiting-probe-unknown" -> "官方待取页返回了未知状态"
            "waiting-page-create-failed" -> "同步用的临时页面创建失败"
            "waiting-renderer-gone" -> "官方网页渲染进程意外退出"
            "官方网页渲染进程意外退出" -> "官方网页渲染进程意外退出"
            "sync-already-running" -> "上一次同步还没结束"
            "bridge-released" -> "同步桥梁已释放"
            else -> "官方待取页提取失败"
        }
        return if (phrase == reason) phrase else "$phrase（$reason）"
    }

    private fun jsString(value: String): String =
        "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"
}

/**
 * 跨域条码在官方视口里的矩形（CSS 像素 + 设备像素比）。
 *
 * 桥梁按它从 WebView 已渲染的像素里裁同一块：不额外发请求、不做 OCR、
 * 不按数字重画条码。
 */
data class BarcodeRect(
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
    val dpr: Double,
)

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

    /**
     * 页面正常加载，只是当前没有待取件。
     *
     * [explicit] 为真表示命中了「暂无待取」这类明确空态文案，可立即下结论；
     * 为假表示只看到通用页面关键词（待取/包裹/快递/驿站），首个探针的页面骨架
     * 也长这样，调用方必须攒够连续稳定性（见 [PickupOfficialConfig.shouldConcludeEmpty]）
     * 才下结论，否则继续轮询。
     */
    data class Empty(
        val noiseIgnored: Boolean,
        val explicit: Boolean,
    ) : WaitingPickupSnapshot

    data class Failed(val reason: String) : WaitingPickupSnapshot
}
