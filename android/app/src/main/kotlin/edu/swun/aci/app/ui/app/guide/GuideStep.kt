package edu.swun.aci.app.ui.app.guide

/**
 * 功能引导的四步固定标识（#299）。
 *
 * 四步全部参与播放（见 [GuideCatalog.playableSteps]），完成条件在
 * [FunctionGuidePlanner.isSatisfied]，导航落点在 `GuideNavigator` 的正式实现里。
 * 标识同时是锚点注册表的键：页面挂
 * `Modifier.guideAnchor(GuideStep.LOCATION.id)`，引导按同一个 id 取坐标。
 */
enum class GuideStep {
    /** 首页值守卡：说明它会在可签时段自动签到。 */
    INTRO,

    /** 我的 → 教学楼位置。 */
    LOCATION,

    /** 我的 → 权限检查（通知 / 精确闹钟 / 电池白名单）。 */
    PERMISSIONS,

    /** 我的 → 自动值守总开关。 */
    DUTY,
    ;

    /** 锚点、存储与验收日志共用的稳定标识；不随显示文案变化。 */
    val id: String get() = name
}
