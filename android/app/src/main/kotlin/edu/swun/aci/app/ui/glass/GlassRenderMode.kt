package edu.swun.aci.app.ui.glass

/**
 * 底栏玻璃怎么画。调用方传入 `Build.VERSION.SDK_INT`。
 *
 * API 33 起才有 AGSL RuntimeShader，底栏可以做实时模糊和折射。
 * 更低版本（本应用 minSdk 26）没有这套着色器，退回静态白玻璃，保证还能点、还能读。
 */
enum class GlassRenderMode {
    /** API 33+：backdrop 实时模糊 + 折射。 */
    LIQUID,

    /** API 26–32：静态半透明白玻璃。 */
    STATIC_WHITE,
}

/** 33 起走折射，其余走静态白玻璃。 */
fun glassRenderMode(sdkInt: Int): GlassRenderMode =
    if (sdkInt >= 33) GlassRenderMode.LIQUID else GlassRenderMode.STATIC_WHITE
