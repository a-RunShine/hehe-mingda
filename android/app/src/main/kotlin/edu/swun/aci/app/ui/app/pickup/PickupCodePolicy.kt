package edu.swun.aci.app.ui.app.pickup

import java.net.URI

/**
 * 取件码调试页的全部纯判断：导航边界、回前台重载、驿收发拉起、入口可见性、Cookie 清理范围。
 *
 * 这一份刻意不 import `android.*`：WebView 本身的加载、CookieManager 的读写与
 * PackageManager 的查询留在 [PickupCodeScreen]；能不能做、该不该做由这里决定，
 * 于是这些边界不需要真机也能在 JVM 单测里钉住。
 *
 * 该功能只用于原型验证，地址与白名单都可能随官方页面改版而失效；改版时只改这里一处。
 */
object PickupCodePolicy {

    /** 菜鸟官方身份码页；真机实测在系统 WebView 内直接登录不出码，保留为可切换入口。 */
    const val CAINIAO_IDENTITY_URL =
        "https://page.cainiao.com/cn-app-web/identity-code/index.html#/"

    /** 淘宝身份码 H5。真机实测先到这里登录淘宝才会出码，因此作为默认页。 */
    const val TAOBAO_IDENTITY_URL =
        "https://pages-fast.m.taobao.com/wow/z/uniapp/1011717/last-mile-fe/end-collect-platform/identity-code"

    /**
     * 淘宝校园待取实验页（来自同系列 last-mile-fe）。
     * 用于真机验证在已登录淘宝的 WebView 内能否直接显示待取包裹与取件码。
     */
    const val TAOBAO_WAITING_PICKUP_URL =
        "https://pages-fast.m.taobao.com/wow/z/uniapp/1100333/last-mile-fe/m-end-school-tab/home"

    /** 首次进入默认加载淘宝页；菜鸟页仍由底部按钮切换过去。 */
    val DEFAULT_IDENTITY_PAGE: PickupIdentityPage = PickupIdentityPage.TAOBAO

    fun identityUrl(page: PickupIdentityPage): String = when (page) {
        PickupIdentityPage.TAOBAO -> TAOBAO_IDENTITY_URL
        PickupIdentityPage.CAINIAO -> CAINIAO_IDENTITY_URL
    }

    /**
     * 菜鸟「组合取件码」页的固定部分。站点码只能来自用户现场扫码后的运行时输入，
     * 不写死任何真实站点码，也不落库、不写日志。
     */
    const val COMBINED_PICKUP_URL_BASE =
        "https://page.cainiao.com/xiniao-web/xn-h5-earningsTab/#/combined-pickup-code-relink" +
            "?_ariver_appid=3000000091151181&from=XY"

    /**
     * 拼组合取件码页地址。
     *
     * - 空串（含只有空格）允许：不携带 `stationCode`，用于验证无参数时的页面行为；
     * - 只接受 ASCII 数字；带字母、符号或全角数字都拒绝，由界面提示重填；
     * - 正常数字追加 `&stationCode=<数字>`。
     */
    fun combinedPickupUrl(stationCode: String): CombinedPickupUrlResult {
        val trimmed = stationCode.trim()
        if (trimmed.isEmpty()) return CombinedPickupUrlResult.Ready(COMBINED_PICKUP_URL_BASE)
        if (trimmed.any { it !in '0'..'9' }) return CombinedPickupUrlResult.RejectedNonNumeric
        return CombinedPickupUrlResult.Ready("$COMBINED_PICKUP_URL_BASE&stationCode=$trimmed")
    }

    /** 系统分享过来的纯文本上限；超过直接拒绝，不解析、不落盘。 */
    const val MAX_SHARED_TEXT_CHARS = ParcelNotificationParser.MAX_TEXT_LENGTH

    /**
     * 系统 `ACTION_SEND` 的纯文本能不能进「快递驿站」。
     *
     * 三道门都必须同时成立：入口可见（debug / debuggable）、动作是分享、类型是
     * `text/plain`。release 正式包即使被外部显式指定组件拉起，也会在这里被忽略；
     * 超过上限或空内容同样不进入解析，避免恶意 / 误分享的内容拖垮界面。
     * 判定只读 intent 的字段，不碰 Android 类，纯 JVM 单测可直接钉住。
     */
    fun sharedTextDecision(
        isSendAction: Boolean,
        mimeType: String?,
        text: String?,
        entryVisible: Boolean,
    ): SharedTextDecision {
        if (!entryVisible) return SharedTextDecision.Ignore
        // 动作判定由平台侧传入（Intent.ACTION_SEND）；纯核心不引用 Android 常量。
        if (!isSendAction) return SharedTextDecision.Ignore
        if (mimeType?.trim()?.lowercase() != "text/plain") return SharedTextDecision.Ignore
        if (text == null || text.isBlank()) return SharedTextDecision.Ignore
        if (text.length > MAX_SHARED_TEXT_CHARS) return SharedTextDecision.RejectedTooLong
        return SharedTextDecision.Accept(text)
    }

    /** 驿收发 Android 包名；未安装时只提示去应用商店或微信小程序，不做 WebView。 */
    const val YISHOUFA_PACKAGE = "com.yshoufa.ant"

    /** 离开前台达到这个时长后，回前台重载页面，避免继续展示过期码。 */
    const val RELOAD_AFTER_MILLIS = 60_000L

    /**
     * 导航白名单。
     *
     * 只在调试包里用，仍然按 ADR 0016 收紧到 HTTPS + 固定域名。
     * 上线前必须复核：官方登录链路如果新增域名，要在这里显式补，而不是放开成「任意 HTTPS」。
     */
    private val ALLOWED_HOSTS = listOf(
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
    private val COOKIE_PROBE_URLS = listOf(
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

    /**
     * 入口可见性：debug 构建或应用被标记为 debuggable 时可见。
     *
     * 两个信号取或：`BuildConfig.DEBUG` 由构建类型决定；`FLAG_DEBUGGABLE` 覆盖
     * 「release 变体但被手动开了 debuggable」这类本地测试包。release 正式包两者都不成立。
     */
    fun entryVisible(debugBuild: Boolean, applicationDebuggable: Boolean): Boolean =
        debugBuild || applicationDebuggable

    fun navigationDecision(rawUrl: String?): PickupNavigationDecision {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) return PickupNavigationDecision.BLOCK_INVALID

        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return PickupNavigationDecision.BLOCK_INVALID
        }

        val scheme = uri.scheme?.lowercase()
        if (scheme != "https") {
            return if (scheme == "http") {
                PickupNavigationDecision.BLOCK_INSECURE
            } else {
                // intent://、taobao://、alipays://、javascript:、file://、content:// 等
                // 一律不交给系统，避免把登录态或页面内容带出当前 WebView。
                PickupNavigationDecision.BLOCK_EXTERNAL_SCHEME
            }
        }

        val host = uri.host?.lowercase()?.trimEnd('.') ?: return PickupNavigationDecision.BLOCK_INVALID
        return if (isAllowedHost(host)) {
            PickupNavigationDecision.ALLOW
        } else {
            PickupNavigationDecision.BLOCK_HOST_NOT_ALLOWED
        }
    }

    /**
     * 点击身份码卡片时该去哪：官方条码已就绪就进全屏大码页，其余状态一律回官方网页。
     *
     * 未登录、滑块风控、投影失败与仍在加载都不能硬闯大码页——那会展示空白或过期码。
     */
    fun identityTapDecision(state: OfficialIdentityCodeState): PickupIdentityTap =
        if (state is OfficialIdentityCodeState.Ready) {
            PickupIdentityTap.ZOOM_PROJECTED_BARCODE
        } else {
            PickupIdentityTap.OPEN_OFFICIAL_WEB
        }

    /**
     * 回前台是否要重载。`pausedAtMillis == null` 表示这一次没有经历过暂停
     * （例如首次进入），不重载；时钟回退（差值为负）也不重载。
     */
    fun shouldReloadOnResume(pausedAtMillis: Long?, resumedAtMillis: Long): Boolean {
        if (pausedAtMillis == null) return false
        val awayMillis = resumedAtMillis - pausedAtMillis
        return awayMillis >= RELOAD_AFTER_MILLIS
    }

    /** 驿收发已安装才拉起；未安装不是错误态，走「去应用商店 / 微信小程序」的提示。 */
    fun yishoufaLaunch(installed: Boolean): YishoufaLaunch =
        if (installed) YishoufaLaunch.OPEN_APP else YishoufaLaunch.NEED_INSTALL

    /** 这个主机是否属于取件登录会落 Cookie 的菜鸟/淘宝/阿里域名。 */
    fun isPickupCookieHost(host: String?): Boolean {
        val normalized = host?.lowercase()?.trimEnd('.') ?: return false
        return registrableDomain(normalized) != null
    }

    /** 取 `page.cainiao.com` → `cainiao.com`；不在白名单内返回 null。 */
    fun registrableDomain(host: String?): String? {
        val normalized = host?.lowercase()?.trimEnd('.') ?: return null
        return ALLOWED_HOSTS.firstOrNull { allowed ->
            normalized == allowed || normalized.endsWith(".$allowed")
        }
    }

    fun cookieProbeUrls(): List<String> = COOKIE_PROBE_URLS

    /**
     * 过期 Cookie 串。只写名字与过期时间，不携带原值；调用方仍先 `getCookie`
     * 拿到名字，再 `setCookie` 这份串。
     */
    fun expiredCookie(name: String, domain: String? = null): String {
        val safeName = name.trim()
        return buildString {
            append(safeName)
            append("=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
            if (!domain.isNullOrBlank()) {
                append("; Domain=")
                append(domain.trim())
            }
        }
    }

    private fun isAllowedHost(host: String): Boolean = registrableDomain(host) != null
}

/** 官方身份码页的两种来源；默认淘宝，菜鸟只作为次要切换项。 */
enum class PickupIdentityPage {
    TAOBAO,
    CAINIAO,
}

/** 组合取件码地址的拼接结果；非数字必须让界面停在输入框提示，而不是拼一个坏地址。 */
sealed interface CombinedPickupUrlResult {
    data class Ready(val url: String) : CombinedPickupUrlResult
    data object RejectedNonNumeric : CombinedPickupUrlResult
}

/** 外部分享文本的准入结果：接收、忽略（非目标 / release），或明确拒绝超长内容。 */
sealed interface SharedTextDecision {
    data class Accept(val text: String) : SharedTextDecision

    data object Ignore : SharedTextDecision

    data object RejectedTooLong : SharedTextDecision
}

enum class PickupNavigationDecision {
    ALLOW,
    BLOCK_INSECURE,
    BLOCK_EXTERNAL_SCHEME,
    BLOCK_HOST_NOT_ALLOWED,
    BLOCK_INVALID,
}

/** 点击身份码卡片后的去向；见 [PickupCodePolicy.identityTapDecision]。 */
enum class PickupIdentityTap {
    /** 官方条码已投影就绪：进入原生全屏纯白高亮大码页。 */
    ZOOM_PROJECTED_BARCODE,

    /** 未登录、风控或投影失败：打开全屏官方网页，由用户完成登录或兜底出示。 */
    OPEN_OFFICIAL_WEB,
}

enum class YishoufaLaunch {
    OPEN_APP,
    NEED_INSTALL,
}
