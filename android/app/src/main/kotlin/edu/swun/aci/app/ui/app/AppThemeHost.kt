package edu.swun.aci.app.ui.app

import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext

/**
 * 外观的唯一接缝（#314）。
 *
 * 页面只读 [AppColors] 的语义名；这个模块负责把「浅色 / 深色 / 跟随系统」解析成
 * 实际深浅，并在**组合之前**把 [Palettes.current] 切好。深浅判断只发生在这里
 * （`isSystemInDarkTheme` 的源码守门允许本文件）。
 *
 * 为什么不用 `Activity.recreate()` 做立即生效：
 *  - 重建会丢掉「我的」二级页栈、正在看的标签页和弹窗队列，切一次外观像被踢回首页；
 *  - [Palettes.current] 是 Compose 快照状态，页面读它会被自动标脏，重组后就是新色板；
 *  - 窗口底色与系统栏图标在 [SideEffect] 里同步刷新，不依赖重建。
 *
 * 首次冷启动不靠这里：`MainActivity.onCreate` 在 `setContent` 之前已经用同一份
 * 解析结果写好色板与窗口底色，所以第一帧就是当前外观。
 */
@Composable
fun AppThemeHost(
    appearance: Appearance,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val resolved = resolveAppearance(appearance, systemDark)
    val palette = Palettes.of(resolved)
    val activity = LocalContext.current.findComponentActivity()
    // 副作用在组合完成后跑：写色板会标脏所有读 AppColors 的页面，下一帧换色；
    // 系统栏图标与窗口底色一起刷新，避免深底上留着深色图标。
    SideEffect {
        Palettes.current = palette
        activity?.let { applyWindowAppearance(it, resolved) }
    }
    content()
}

/**
 * 把当前显隐落到窗口层：窗口底色 + 系统栏图标样式。
 *
 * 浅色底用深色图标（[SystemBarStyle.light]），深色底用浅色图标（[SystemBarStyle.dark]）。
 * `MainActivity.onCreate` 在 `super.onCreate` 之前也调用一次，保证冷启动首帧与
 * 后续重组用的是同一套规则。
 */
fun applyWindowAppearance(activity: ComponentActivity, resolved: ResolvedAppearance) {
    val palette = Palettes.of(resolved)
    Palettes.current = palette
    activity.window.setBackgroundDrawable(ColorDrawable(palette.surface.page.toArgb()))
    val dark = resolved == ResolvedAppearance.DARK
    val statusBar = if (dark) {
        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
    } else {
        SystemBarStyle.light(
            android.graphics.Color.TRANSPARENT,
            android.graphics.Color.TRANSPARENT,
        )
    }
    val navigationBar = if (dark) {
        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
    } else {
        SystemBarStyle.light(
            android.graphics.Color.TRANSPARENT,
            android.graphics.Color.TRANSPARENT,
        )
    }
    activity.enableEdgeToEdge(
        statusBarStyle = statusBar,
        navigationBarStyle = navigationBar,
    )
}

/** Compose 的 `LocalContext` 可能被主题包了一层，顺着 `ContextWrapper` 找 Activity。 */
private fun Context.findComponentActivity(): ComponentActivity? {
    var context: Context? = this
    while (context is ContextWrapper) {
        if (context is ComponentActivity) return context
        context = context.baseContext
    }
    return null
}
