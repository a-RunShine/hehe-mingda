package edu.swun.aci.app.ui.app.guide

/** 一个步骤展示给用户的全部文案。 */
data class GuideCopy(
    /** 气泡顶部的步骤标签，例如「第 2 / 4 步 · 教学楼位置」。 */
    val stepLabel: String,
    /** 只写步骤名的短标签，用于首页残留小字的点名单步。 */
    val shortLabel: String,
    val title: String,
    val body: String,
)

/**
 * 功能引导的文案与步骤标签的唯一来源。
 *
 * 页面与 planner 都不硬编码文案；改一句话只改这里。按钮文案（继续 / 跳过这步 /
 * 退出）由聚光灯弹窗变体固定渲染，请求模型不携带。
 *
 * 四步文案都在这里，[copyOf] 对所有 [GuideStep] 都有返回值，不再有「未接入」的
 * 占位分支。
 */
object GuideCatalog {

    private val intro = GuideCopy(
        stepLabel = "第 1 / 4 步 · 首页值守卡",
        shortLabel = "首页值守卡",
        title = "值守卡会替你在签到时间内签到",
        // 文案基线是原型 A；「可签时段」按 GLOSSARY 的术语写，第二句避开术语
        // 守门的禁用说法（守门扫全部 Kotlin 文本，包括注释与字符串）。
        body = "每节课的签到时间一到，应用就在后台替你签到。" +
            "它得知道你已经登录、上什么课，也要常驻权限，才能在时段内醒来。",
    )

    private val location = GuideCopy(
        stepLabel = "第 2 / 4 步 · 教学楼位置",
        shortLabel = "教学楼位置",
        title = "绑定教学楼位置",
        body = "签到地址按教学楼判定，每栋楼绑一次。",
    )

    private val permissions = GuideCopy(
        stepLabel = "第 3 / 4 步 · 权限检查",
        shortLabel = "权限检查",
        title = "三项系统权限，缺一项都可能漏签",
        // 三项名称与权限页的三行一一对应；「应用自启动」是页面上第四条引导行，
        // 系统不给读，必须写明可稍后手动设置，不能看起来像漏掉的第四项。
        body = "通知、精确闹钟、电池优化白名单——逐项点开允许。三项齐了自动继续；应用自启动可以稍后手动设置。",
    )

    private val duty = GuideCopy(
        stepLabel = "第 4 / 4 步 · 自动值守",
        shortLabel = "自动值守",
        title = "打开自动值守",
        // 正文只说打开之后会看到什么，不重复界面上的开关文案；引导不代点、不代存。
        body = "打开后，首页值守卡会显示今天的运行状态。",
    )

    /**
     * 当前真正参与播放的步骤，按顺序排列。
     *
     * 四步都已接入：残留小字的「还差 N 步」按这个列表数，四步全完成才会消失。
     */
    val playableSteps: List<GuideStep> = listOf(
        GuideStep.INTRO,
        GuideStep.LOCATION,
        GuideStep.PERMISSIONS,
        GuideStep.DUTY,
    )

    fun copyOf(step: GuideStep): GuideCopy = when (step) {
        GuideStep.INTRO -> intro
        GuideStep.LOCATION -> location
        GuideStep.PERMISSIONS -> permissions
        GuideStep.DUTY -> duty
    }

    /**
     * 首页值守卡上的残留小字文案；[GuideResidual.None] 返回 null，整行不渲染。
     *
     * 只剩一步时点名是哪一步，多步时只报数量，避免小字被撑成两三行。
     */
    fun residualText(residual: GuideResidual): String? = when (residual) {
        GuideResidual.None -> null
        is GuideResidual.SingleStep ->
            "功能引导未完成 · 还差「" + copyOf(residual.step).shortLabel + "」›"
        is GuideResidual.MultipleSteps ->
            "功能引导未完成 · 还差 " + residual.count + " 步 ›"
    }
}
