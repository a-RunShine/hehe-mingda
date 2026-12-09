package edu.swun.aci.signer

/**
 * User-Agent 的**纯函数**处理 —— 前台全屏登录页与离屏探针共用同一份口径。
 *
 * 为什么要动 UA：真机上「卡在 /jwmobile/index 的两个蓝点」既可能是缺 Cookie，也可能是
 * 移动端 WAF（瑞数）把 WebView 默认 UA 里的 `; wv)` 标记当成了「非浏览器」。后者在
 * 前台手动登录与后台离屏探活上都会出现，而两者的 UA 必须**完全一致**才有 A/B 的意义：
 * 一个去掉了 `; wv)`、另一个没去掉的话，前台登得上、后台探不通，结论就归因错了。
 *
 * 所以这段逻辑下沉到 :core-signer（零 Android Framework 依赖，JVM 毫秒级可测），
 * :app 侧的 `SharedWebViewConfig` 只负责把结果写进 `WebSettings`。
 */
object UserAgentPolicy {

    /**
     * WebView 默认 UA 里的标记段。
     *
     * 形态是 `Mozilla/5.0 (Linux; Android 15; Pixel 8 Build/...; wv) AppleWebKit/...`——
     * 注意它前面是 `; `、后面紧跟 `)`。所以替换目标就是 `"; wv)"`，不是孤立的 `"wv"`。
     */
    const val WEBVIEW_MARKER: String = "; wv)"

    /** 去掉标记后剩下的收尾括号（保留右括号，避免吃掉后面的 UA 段）。 */
    const val MARKER_REPLACEMENT: String = ")"

    /**
     * 从默认 UA 里移除 `; wv)` 标记。
     *
     * 为什么用 `replace` 而不是正则、也不是 `split`：这是**字面量**标记，
     * 正则只会多一个转义错误的机会；而 `split` 在标记出现两次时会静默只改第一处。
     * 没有任何标记时原样返回 —— 这必须是幂等的，`apply` 可能被调用多次
     * （WebView 复用、页面重建）。
     */
    fun stripWebViewMarker(ua: String?): String {
        if (ua.isNullOrEmpty()) return ""
        return ua.replace(WEBVIEW_MARKER, MARKER_REPLACEMENT)
    }

    /**
     * 按开关返回最终 UA；`removeMarker=false` 时原样返回（用于真机 A/B 对照）。
     *
     * 空 UA 返回空串，调用方据此决定「不写 settings.userAgentString」，而不是写一个空值
     * —— 把 UA 清空会让部分 WAF 直接 400，这比不改更糟。
     */
    fun effectiveUserAgent(defaultUserAgent: String?, removeMarker: Boolean): String {
        if (defaultUserAgent.isNullOrEmpty()) return ""
        return if (removeMarker) stripWebViewMarker(defaultUserAgent) else defaultUserAgent
    }

    /**
     * 决定「这一次要以哪个 UA 作为基准」。
     *
     * 使用场景：设置栏那个开关要能**反复来回切**（真机 A/B 对照）。若每次都拿
     * `WebSettings.userAgentString`（当前值）当基准，第二次切回「保留 `; wv)`」时基准
     * 已经是去掉标记的那份 —— 于是「切回原 UA」静默失效，两次实验跑的是同一个 UA，
     * 而结论照样被采信。这类错误在界面上完全看不出来，只能靠记住**第一份**原始值。
     *
     * @param current 当前 `settings.userAgentString`
     * @param cached  上一次记下的原始 UA（没有则 null）
     * @return 应当作为基准的原始 UA；永远非空（除非两者都空）
     */
    fun pristineOf(current: String?, cached: String?): String =
        if (!cached.isNullOrEmpty()) cached else current.orEmpty()

    /** 这段 UA 是否已经不含 `; wv)`（界面展示「当前是否移除」用它）。 */
    fun hasStrippedMarker(ua: String?): Boolean =
        !ua.isNullOrEmpty() && !ua.contains(WEBVIEW_MARKER)
}
