package edu.swun.aci.app.ui.app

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
