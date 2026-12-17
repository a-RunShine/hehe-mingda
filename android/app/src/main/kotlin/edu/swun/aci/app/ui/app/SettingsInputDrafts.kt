package edu.swun.aci.app.ui.app

/**
 * 设置页输入框的编辑态缓冲规则。
 *
 * 「年学费」允许输入过程中暂空（删掉最后一位时不能因为 toIntOrNull() 为 null 就把旧值弹回来），
 * 只有合法非负整数才落盘；「年学费」删空最后一位时不能把旧值弹回来。
 */
object AnnualFeeInput {
    const val MAX = 100000
    const val MAX_DIGITS = 6

    fun accepts(text: String): Boolean = text.length <= MAX_DIGITS && text.all { it.isDigit() }

    fun parsed(text: String): Int? = text.toIntOrNull()?.takeIf { it in 0..MAX }
}
