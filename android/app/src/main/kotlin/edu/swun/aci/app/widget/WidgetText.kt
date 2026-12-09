package edu.swun.aci.app.widget

import android.graphics.Paint

/**
 * 文案处理：课名清洗 / 教室缩写 / 测量驱动的字号阶梯。
 *
 * 与 youwu `WidgetText` 同逻辑，唯一差异是**教室缩写补回 `-`**（BX202 → BX-202），
 * 按陛下要求覆盖源码行为。
 */
object WidgetText {

    private val BRACKETS = Regex("[（(【\\[][^（）()【】\\[\\]]*[）)】\\]]")

    /** 去掉课名尾部的教学班编号："高等数学Ⅰ（上）(14)" → "高等数学Ⅰ（上）"。 */
    fun cleanName(raw: String): String {
        val s = raw.replace(BRACKETS, "").trim()
        return s.ifBlank { raw.trim() }
    }

    /** 教室缩写：与源码同规则，末尾补字母-数字横杠。 */
    fun abbrRoom(raw: String): String {
        var s = raw.replace('（', '(').replace('）', ')').replace('　', ' ')
        s = s.replace(Regex("[（(][^()（）]*[)）]"), "")
        s = s.replace(Regex("[\\s\\-—–]"), "")
        s = s.replace(Regex("第?(\\d+)号?教学楼"), "$1教")
        s = s.replace(Regex("楼(?=[A-Za-z0-9])"), "")
        s = s.replace(Regex("栋(?=[A-Za-z0-9])"), "")
        s = s.replace(Regex("风雨球馆(\\d+)楼"), "球馆$1F")
        s = s.replace("体育馆主馆", "体育馆")
        s = s.replace(Regex("实训室$"), "实训")
        s = s.replace(Regex("^(运动场|室外田径场|田径场)"), "操场")
        // 陛下要求：缩写字母与数字之间保留 '-'（BX202 → BX-202）
        s = s.replace(Regex("([A-Za-z])(?=\\d)"), "$1-")
        return s.trim().ifBlank { raw.trim() }
    }

    /** 够宽就用原文，否则逐档降字号，最后才省略。 */
    fun fit(paint: Paint, text: String, maxWidth: Float, sizes: List<Float>): Pair<String, Float> {
        for (sp in sizes) {
            paint.textSize = sp
            if (paint.measureText(text) <= maxWidth) return text to sp
        }
        paint.textSize = sizes.last()
        return Kit.ellipsize(text, paint, maxWidth) to sizes.last()
    }

    /** 单行省略（保留最小字数，避免只剩一个省略号）。 */
    fun clamp(paint: Paint, text: String, maxWidth: Float, minChars: Int = 4): String {
        if (paint.measureText(text) <= maxWidth) return text
        var n = text.length
        while (n > minChars && paint.measureText(text.substring(0, n) + "…") > maxWidth) n--
        return text.substring(0, n.coerceAtLeast(1)) + "…"
    }
}
