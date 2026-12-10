package edu.swun.aci.app.ui.app.pickup

/**
 * 淘宝官方身份码页的投影配置：候选选择器、页面状态标记与探测脚本。
 *
 * 为什么单独一处：上游页面改版时，要改的只有这里的类名 / 文案标记；协调器、卡片与
 * 大码页都不需要动。生成脚本也用固定模板，不拼接任何用户输入。
 *
 * 边界（ADR 0017）：
 *  - 只读取官方页面**已经画出来**的条码 `<img>` / `<canvas>` 像素，原样交给卡片；
 *  - 不解析条码数字、不做 OCR、不按数字重画条码；
 *  - 探测结果只回传状态与图片字节，不回传页面正文、登录态或码值文本。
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

    private fun jsString(value: String): String =
        "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"
}
