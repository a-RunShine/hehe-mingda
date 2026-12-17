package edu.swun.aci.app.data

import edu.swun.aci.signer.SignFailureReason

/**
 * debug 构建可以从 adb 直接触发的六个动作（#264）。
 *
 * 动作与 #261 一致：注入失败、模拟补签成功、模拟活动过期、清除注入、打开失败浮窗；
 * 另有 verify-mingda 演示只读夹具 [SeedDemo]（写入合成已登录课表，不代表真实登录）。
 * 这里是不可变指令本身，副作用统一在 MainActivity 里转交给现有接缝。
 */
sealed interface DebugIntentCommand {

    /** 注入一条指定原因的失败事实。 */
    data class Inject(val reason: SignFailureReason) : DebugIntentCommand

    /** 模拟补签成功收口。 */
    data object Resolve : DebugIntentCommand

    /** 模拟活动过期收口。 */
    data object Expire : DebugIntentCommand

    /** 清除注入的失败事实。 */
    data object Clear : DebugIntentCommand

    /** 打开签到失败浮窗（复用通知深链同一条打开路径）。 */
    data object OpenPopup : DebugIntentCommand

    /** 写入合成演示课表与已登录偏好，解锁已登录壳层做 UI / 动效验证（仅 debug）。 */
    data object SeedDemo : DebugIntentCommand
}

/**
 * adb intent extras → [DebugIntentCommand] 的纯解析（#264）。
 *
 * 用法：
 * ```
 * adb shell am start -n com.hehe.mingda.debug/edu.swun.aci.app.MainActivity \
 *   --es edu.swun.aci.app.extra.DEBUG_ACTION inject \
 *   --es edu.swun.aci.app.extra.DEBUG_REASON OUT_OF_SCOPE
 * ```
 *
 * 调试包 applicationId 带 `.debug` 后缀（与正式包同机共存），所以组件名前缀是
 * `com.hehe.mingda.debug`；Kotlin 包名仍是 `edu.swun.aci.app`。
 *
 * 解析不碰 Android、不读写状态，因此未知动作、缺原因与非 debug 构建都能在 JVM
 * 单测里断言。[debugBuild] 由调用方传 `BuildConfig.DEBUG`；纯函数本身不认识
 * BuildConfig，release 分支才测得出来。release 传入 false 时任何动作都返回 null。
 */
object DebugIntentCommands {

    const val EXTRA_ACTION = "edu.swun.aci.app.extra.DEBUG_ACTION"
    const val EXTRA_REASON = "edu.swun.aci.app.extra.DEBUG_REASON"

    const val ACTION_INJECT = "inject"
    const val ACTION_RESOLVE = "resolve"
    const val ACTION_EXPIRE = "expire"
    const val ACTION_CLEAR = "clear"
    const val ACTION_OPEN_POPUP = "open_popup"
    const val ACTION_SEED_DEMO = "seed_demo"

    /** 只认注入模块开放的两个原因；大小写与首尾空白放宽，方便 adb 手敲。 */
    fun parse(action: String?, reason: String?, debugBuild: Boolean): DebugIntentCommand? {
        if (!debugBuild) return null
        return when (action?.trim()?.lowercase()) {
            ACTION_INJECT -> DebugSignFailureInjection.REASONS
                .firstOrNull { it.wire.equals(reason?.trim(), ignoreCase = true) }
                ?.let { DebugIntentCommand.Inject(it) }
            ACTION_RESOLVE -> DebugIntentCommand.Resolve
            ACTION_EXPIRE -> DebugIntentCommand.Expire
            ACTION_CLEAR -> DebugIntentCommand.Clear
            ACTION_OPEN_POPUP -> DebugIntentCommand.OpenPopup
            ACTION_SEED_DEMO -> DebugIntentCommand.SeedDemo
            else -> null
        }
    }
}
