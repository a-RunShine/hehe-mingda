package edu.swun.aci.app.ui.app

import androidx.compose.ui.graphics.Color

/**
 * 课表课程到协调暖色槽的确定性映射。
 *
 * 教务给的课名带课程号后缀（`高等数学Ⅰ（上）(13)`），同名的别名/序号变体必须落到
 * 同一个色槽，保证同一门课跨周、跨打开次序颜色稳定。这里只做纯字符串归一与散列，
 * 不含任何颜色值；具体色槽来自 [AppPalette.courseTones] 的深浅两套语义色板。
 */

private val TRAILING_COURSE_CODE = Regex("""\(\d+[A-Za-z]?\)$""")
private val ROMAN_NUMERAL = Regex("""[ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩ]""")

/** 课名归一：削掉尾部课程号与罗马数字序号，再去首尾空白。 */
internal fun normalizeCourseName(name: String): String = name
    .replace(TRAILING_COURSE_CODE, "")
    .replace(ROMAN_NUMERAL, "")
    .trim()

/** 课名到色槽下标的稳定映射；[toneCount] 必须大于 0。 */
internal fun courseToneSlot(name: String, toneCount: Int): Int {
    if (toneCount <= 0) return 0
    val clean = normalizeCourseName(name)
    return (clean.hashCode() and Int.MAX_VALUE) % toneCount
}

/** 这门课在色板里的色槽。 */
fun CourseTonalPalette.toneFor(name: String): CourseTone = tones[courseToneSlot(name, tones.size)]

/**
 * 非本周淡化课块的预混色：把色槽按 [alpha] 与格子底色 [base] 融合，得到不透明结果。
 *
 * 以前淡化靠整块 `graphicsLayer { alpha = 0.45f }`：每块多一层离屏图层，一格 20 个
 * 淡化块的课表页会多出 20 个 layer。整块以 alpha 叠在均匀格子底上，最终颜色就是
 * `色槽 × alpha + 格子底 × (1 - alpha)`；直接预混成不透明颜色，视觉等价而不再需要
 * 离屏图层。文字、底栏条与描边都按同一底色预混，层内叠放关系保持不变。
 */
fun fadeCourseTone(tone: CourseTone, base: Color, alpha: Float): CourseTone {
    fun blend(color: Color): Color {
        val a = alpha.coerceIn(0f, 1f)
        return Color(
            red = color.red * a + base.red * (1f - a),
            green = color.green * a + base.green * (1f - a),
            blue = color.blue * a + base.blue * (1f - a),
            alpha = 1f,
        )
    }
    return CourseTone(
        background = blend(tone.background),
        ink = blend(tone.ink),
        footer = blend(tone.footer),
        border = blend(tone.border),
        swatch = blend(tone.swatch),
    )
}
