package edu.swun.aci.app.web

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import edu.swun.aci.signer.UserAgentPolicy

/**
 * 前台全屏登录页与离屏探针的**唯一** WebSettings 配置来源。
 *
 * 为什么必须抽成一处（而不是各写一份）：两份配置的实际形态是「今天一致、三个月后
 * 分叉」——有人修了前台页的 `useWideViewPort`，后台离屏那边没跟着改，于是「前台能看见
 * 数据、后台探不通」。而真机反馈的那一轮排查里，前台与后台的 UA 还必须是**同一份**
 * （见 [UserAgentPolicy]）：A/B 结论只有在两条路径配置完全一致时才能归因到 UA 上。
 *
 * 分层：决策全部落在 [Manifest]（纯数据，JVM 单测直接断言），[apply] 只做
 * 「把 manifest 抄进 WebSettings」这一件无判断的事。这样「配置对不对」不需要真机，
 * 只有「抄没抄」才需要。
 */
object WebViewProfile {

    /**
     * 一份完整配置。
     *
     * @param mixedContentMode 用 `MIXED_CONTENT_COMPATIBILITY_MODE`（不是 ALWAYS_ALLOW）：
     *   教务页的图片/静态资源走 http 的情况确实存在，但放开成 ALWAYS_ALLOW 会连带允许
     *   主动内容混合，那是给中间人开门；兼容模式是「阻止主动内容、放行被动内容」。
     * @param userAgent 最终要写进 `settings.userAgentString` 的值；空串 = **不写**。
     *   写一个空 UA 会让部分 WAF 直接 400，比不改更糟，所以空值必须被区分出来。
     */
    data class Manifest(
        val javaScriptEnabled: Boolean,
        val domStorageEnabled: Boolean,
        val databaseEnabled: Boolean,
        val useWideViewPort: Boolean,
        val loadWithOverviewMode: Boolean,
        val mixedContentMode: Int,
        val allowFileAccess: Boolean,
        val allowContentAccess: Boolean,
        val supportMultipleWindows: Boolean,
        val acceptCookie: Boolean,
        val acceptThirdPartyCookies: Boolean,
        val removeWvMarker: Boolean,
        val userAgent: String,
    )

    /**
     * 生产配置。`removeWvMarker` 由界面上的开关决定（默认开启，见 [UaMarkerPreference]）。
     *
     * 为什么要 `databaseEnabled`：教务前端在部分机型上会把登录中间态写进
     * WebSQL / IndexedDB；只开 domStorage 时这类页面会停在「加载中」，而控制台什么都不说。
     * 为什么要 `useWideViewPort` + `loadWithOverviewMode`：不开的话移动端页面按
     * 桌面宽度排版，手机会显示成一块缩小的桌面版，两个蓝点就在屏幕中央打转。
     * 为什么要 `setAcceptThirdPartyCookies`：CAS 在 authserver 域下发 cookie、业务在
     * ktkq 域读取，跨站跳转不接收第三方 cookie 时，登录「成功」但业务首页立刻退回登录。
     */
    fun manifest(defaultUserAgent: String?, removeWvMarker: Boolean): Manifest = Manifest(
        javaScriptEnabled = true,
        domStorageEnabled = true,
        databaseEnabled = true,
        useWideViewPort = true,
        loadWithOverviewMode = true,
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE,
        allowFileAccess = false,
        allowContentAccess = false,
        supportMultipleWindows = false,
        acceptCookie = true,
        acceptThirdPartyCookies = true,
        removeWvMarker = removeWvMarker,
        userAgent = UserAgentPolicy.effectiveUserAgent(defaultUserAgent, removeWvMarker),
    )

    /**
     * 每个 WebView 的**原始** UA（第一次 apply 之前的值）。
     *
     * 为什么必须记住：开关的用途是真机 A/B 对照，切回「保留 `; wv)`」时 UA 必须与
     * WebView 的默认值**逐字相同**。如果每次都读 `settings.userAgentString`，第二次
     * apply 读到的是上一次已经去掉标记的值 —— 于是「切回原 UA」静默失效，A/B 实验变成
     * 两次都跑的是去掉标记的 UA，而结论照样被采信。这类错误在界面上完全看不出来。
     *
     * 用 WeakHashMap 而不是字段：WebView 的生命周期由系统与 Activity 管，这里只是
     * 旁挂一份只读快照；弱键保证销毁后不留引用。所有访问都在主线程（UI 与 factory）。
     */
    private val pristineUserAgents = java.util.WeakHashMap<WebView, String>()

    private fun pristineUserAgent(view: WebView): String {
        val pristine = UserAgentPolicy.pristineOf(
            current = view.settings.userAgentString,
            cached = pristineUserAgents[view],
        )
        pristineUserAgents[view] = pristine
        return pristine
    }

    /**
     * 把配置落到真实的 [WebView] 上。
     *
     * **必须在第一次 loadUrl 之前调用**：UA 与 `useWideViewPort` 都参与首帧的布局决策，
     * 加载后再改只能靠重载才生效，而重载会把瑞数握手丢掉。
     *
     * 幂等：重复调用（UA 开关来回切）永远基于**原始** UA 重算，不会层层剥掉字符。
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun apply(view: WebView) {
        val manifest = manifest(
            defaultUserAgent = pristineUserAgent(view),
            removeWvMarker = UaMarkerPreference.isRemoveMarkerEnabled(view.context),
        )
        view.settings.apply {
            javaScriptEnabled = manifest.javaScriptEnabled
            domStorageEnabled = manifest.domStorageEnabled
            databaseEnabled = manifest.databaseEnabled
            useWideViewPort = manifest.useWideViewPort
            loadWithOverviewMode = manifest.loadWithOverviewMode
            mixedContentMode = manifest.mixedContentMode
            allowFileAccess = manifest.allowFileAccess
            allowContentAccess = manifest.allowContentAccess
            setSupportMultipleWindows(manifest.supportMultipleWindows)
            if (manifest.userAgent.isNotEmpty()) {
                userAgentString = manifest.userAgent
            }
        }
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(manifest.acceptCookie)
        cookieManager.setAcceptThirdPartyCookies(view, manifest.acceptThirdPartyCookies)
    }
}
