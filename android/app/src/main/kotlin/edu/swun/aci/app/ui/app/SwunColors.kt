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

    val Bg: Color get() = p.login.loginBg
    val Surface: Color get() = p.login.loginSurface
    val Ink: Color get() = p.login.loginInk
    val Sub: Color get() = p.login.loginSub
    val Placeholder: Color get() = p.login.loginPlaceholder
    val Line: Color get() = p.login.loginLine
    val Accent: Color get() = p.login.loginAccent
    val AccentDeep: Color get() = p.login.loginAccentDeep
    val AccentSoft: Color get() = p.login.accentSoft
    val PrimaryStart: Color get() = p.login.loginPrimaryStart
    val PrimaryEnd: Color get() = p.login.loginPrimaryEnd
    val Page: Color get() = p.login.loginPage
    val OnAccent: Color get() = p.login.loginOnAccent
    val FieldBg: Color get() = p.login.loginFieldBg
    val FieldFocusBg: Color get() = p.login.loginFieldFocusBg
    val FieldGlyph: Color get() = p.login.loginFieldGlyph
    val Error: Color get() = p.login.loginError
    val ErrorBg: Color get() = p.login.loginErrorBg
    val EyePressedBg: Color get() = p.login.loginEyePressedBg
    val BackInk: Color get() = p.login.loginBackInk
    val DisabledBg: Color get() = p.login.loginDisabledBg
    val DisabledInk: Color get() = p.login.loginDisabledInk
    val CardMuted: Color get() = p.login.loginCardMuted
    val NoticeBg: Color get() = p.login.loginNoticeBg
    val MascotBg: Color get() = p.brand.mascotBg
    val MascotGlyph: Color get() = p.brand.mascotGlyph
}
