package edu.swun.aci.app.ui.app

/**
 * 设置页输入框的编辑态缓冲规则。
 *
 * 「年学费」允许输入过程中暂空（删掉最后一位时不能因为 toIntOrNull() 为 null 就把旧值弹回来），
 * 只有合法非负整数才落盘；「学期名称」允许输入空格与清空重输，只在提交时 trim。
 */
object AnnualFeeInput {
    const val MAX = 100000
    const val MAX_DIGITS = 6

    fun accepts(text: String): Boolean = text.length <= MAX_DIGITS && text.all { it.isDigit() }

    fun parsed(text: String): Int? = text.toIntOrNull()?.takeIf { it in 0..MAX }
}

object TermAliasInput {
    /** 编辑中显示草稿原文（含空格 / 空串）；未编辑时回落到已保存别名或教务学期名。 */
    fun display(draft: String?, savedAlias: String, termName: String): String =
        draft ?: savedAlias.ifBlank { termName }

    /** 提交时再 trim；与教务原名相同等价于不使用别名。 */
    fun normalized(text: String, termName: String): String {
        val trimmed = text.trim()
        return if (trimmed == termName.trim()) "" else trimmed
    }
}
