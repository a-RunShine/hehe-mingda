package edu.swun.aci.app.ui.app

import androidx.compose.ui.graphics.Color

/**
 * 登录页 / 首登引导的语义色名门面（#312）。
 *
 * 暖红族是**独立语义**：`#D84B47` / `#C63E3B` / `#DF5852` 保留在 [AppPalette] 的
 * `login*` 一族，不与主界面的 `#CD4843` 共用值。这里只做转名，不写十六进制。
 */
object SwunColors {
    private val p: AppPalette get() = Palettes.current

    val Bg: Color get() = p.loginBg
    val Surface: Color get() = p.loginSurface
    val Ink: Color get() = p.loginInk
    val Sub: Color get() = p.loginSub
    val Placeholder: Color get() = p.loginPlaceholder
    val Line: Color get() = p.loginLine
    val Accent: Color get() = p.loginAccent
    val AccentDeep: Color get() = p.loginAccentDeep
    val AccentSoft: Color get() = p.accentSoft
    val PrimaryStart: Color get() = p.loginPrimaryStart
    val PrimaryEnd: Color get() = p.loginPrimaryEnd
    val Page: Color get() = p.loginPage
    val OnAccent: Color get() = p.loginOnAccent
    val FieldBg: Color get() = p.loginFieldBg
    val FieldFocusBg: Color get() = p.loginFieldFocusBg
    val FieldGlyph: Color get() = p.loginFieldGlyph
    val Error: Color get() = p.loginError
    val ErrorBg: Color get() = p.loginErrorBg
    val EyePressedBg: Color get() = p.loginEyePressedBg
    val BackInk: Color get() = p.loginBackInk
    val DisabledBg: Color get() = p.loginDisabledBg
    val DisabledInk: Color get() = p.loginDisabledInk
    val CardMuted: Color get() = p.loginCardMuted
    val NoticeBg: Color get() = p.loginNoticeBg
    val MascotBg: Color get() = p.mascotBg
    val MascotGlyph: Color get() = p.mascotGlyph
}
