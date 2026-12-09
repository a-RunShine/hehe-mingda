package edu.swun.aci.signer

/**
 * 签到方式的展示名。通知占位符 `{method}` / `{allowed}` 只用这里的词，
 * 调用点不再各写一套，避免「扫码」和「SCAN」混在同一条通知里。
 */
object SignMethodText {

    fun label(signType: String?): String = when (signType?.trim()?.uppercase()) {
        "NUMBER" -> "数字"
        "SCAN" -> "扫码"
        "GENERAL" -> "普通"
        "PHOTO" -> "拍照"
        "GESTURE" -> "手势"
        null, "" -> ""
        else -> signType.trim()
    }

    /** 用户勾选的方式。一项都没有时说「没有勾选」，不编一个默认白名单。 */
    fun allowed(types: Collection<String>): String {
        val labels = types.map { label(it) }.filter { it.isNotBlank() }.distinct().sorted()
        return if (labels.isEmpty()) "没有勾选" else labels.joinToString("、")
    }
}
