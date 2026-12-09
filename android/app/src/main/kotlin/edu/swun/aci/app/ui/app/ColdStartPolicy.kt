package edu.swun.aci.app.ui.app

/**
 * 冷启动要不要播、落到哪一页。
 *
 * 界面层只负责把「是不是这次进程第一次创建、Intent 上有没有那两个 extra、
 * 系统动画缩放」交进来。分流与跳过条件都在这里，JVM 单测能直接断言。
 *
 * 播放条件四个同时成立：进程首次创建（savedInstanceState == null）、
 * 不是通知深链、不是桌面组件、系统动画缩放大于 0。
 * 缺任何一个就直接进目标页，不盖冷启动层。
 * 目标页只看引导有没有走过、以及是否已满足首页准入（已验证登录；本机凭据只决定自动重登）。
 */
object ColdStartPolicy {

    fun decide(
        isFreshProcessLaunch: Boolean,
        hasNotificationDeepLink: Boolean,
        isFromWidget: Boolean,
        animatorDurationScale: Float,
        onboarded: Boolean,
        admitsHome: Boolean,
    ): ColdStartDecision {
        val play = isFreshProcessLaunch &&
            !hasNotificationDeepLink &&
            !isFromWidget &&
            animatorDurationScale > 0f
        return ColdStartDecision(
            route = route(onboarded, admitsHome),
            playColdStartAnimation = play,
        )
    }

    internal fun route(onboarded: Boolean, admitsHome: Boolean): ColdStartRoute = when {
        !onboarded -> ColdStartRoute.ONBOARD
        admitsHome -> ColdStartRoute.HOME
        else -> ColdStartRoute.LOGIN
    }
}

enum class ColdStartRoute {
    ONBOARD,
    LOGIN,
    HOME,
}

data class ColdStartDecision(
    val route: ColdStartRoute,
    val playColdStartAnimation: Boolean,
)
