package edu.swun.aci.app.ui.app

/**
 * 「我的 → 外观」的三档设置（#311 / #312 / #314）。
 *
 * [wire] 是持久化的稳定字符串，**不要**改成枚举名：改了等于把老用户的设置清空。
 * [label] 只用于界面显示，改文案不影响已存的偏好。
 */
enum class Appearance(val wire: String, val label: String) {
    LIGHT("light", "浅色"),
    DARK("dark", "深色"),
    SYSTEM("system", "跟随系统"),
    ;

    companion object {
        /** 缺失或非法值一律回退「跟随系统」。纯函数，JVM 单测直接跑。 */
        fun fromWire(value: String?): Appearance =
            entries.firstOrNull { it.wire == value } ?: SYSTEM
    }
}

/** 解析后的实际外观：页面拿到的永远是这两者之一。 */
enum class ResolvedAppearance { LIGHT, DARK }

/**
 * 外观 × 系统是否深色 → 实际生效的浅色 / 深色。纯函数，不依赖 Android。
 *
 * 手动选择优先于系统：选浅色时系统是深色也保持浅色，反之亦然。
 */
fun resolveAppearance(appearance: Appearance, systemDark: Boolean): ResolvedAppearance =
    when (appearance) {
        Appearance.LIGHT -> ResolvedAppearance.LIGHT
        Appearance.DARK -> ResolvedAppearance.DARK
        Appearance.SYSTEM ->
            if (systemDark) ResolvedAppearance.DARK else ResolvedAppearance.LIGHT
    }

/** `Configuration.UI_MODE_NIGHT_MASK` 的值。写成常量，纯 JVM 单测不需要 Android 运行时。 */
private const val UI_MODE_NIGHT_MASK = 0x30

/** `Configuration.UI_MODE_NIGHT_YES` 的值。 */
private const val UI_MODE_NIGHT_YES = 0x20

/**
 * 系统当前是不是深色（`Configuration.uiMode` 的夜间位）。纯函数，JVM 单测直接跑。
 *
 * 只做位判断，不读 `isSystemInDarkTheme`：后者是 Compose 层的可观察封装，
 * Activity 在 `setContent` 之前就要用它决定窗口底色与系统栏图标。
 */
fun resolveSystemDark(uiMode: Int): Boolean =
    (uiMode and UI_MODE_NIGHT_MASK) == UI_MODE_NIGHT_YES
