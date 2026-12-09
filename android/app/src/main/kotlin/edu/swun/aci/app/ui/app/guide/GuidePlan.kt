package edu.swun.aci.app.ui.app.guide

/**
 * 首页值守卡上的残留小字。
 *
 * 它回答的是「还有哪几步没做完」，不是「刚才跳过了哪一步」：中途退出留下的未完成
 * 步骤与跳过一样会出现在这里。只有可播放步骤（见 [GuideCatalog.playableSteps]）参与
 * 计数；四步都已接入，四项全完成才会消失。
 */
sealed interface GuideResidual {
    /** 没有残留小字。 */
    data object None : GuideResidual

    /** 只剩一步：点名单步，例如「还差「教学楼位置」」。 */
    data class SingleStep(val step: GuideStep) : GuideResidual

    /** 还剩多步：只报数量，例如「还差 2 步」。 */
    data class MultipleSteps(val count: Int) : GuideResidual
}

/**
 * 会话交给 UI 的全部结果，只有三件事：要不要显示、显示哪一步、首页留什么小字。
 *
 * 推进规则、完成条件、存储读写都留在会话与 planner 内部，页面与弹窗只消费这个值。
 * [step] 在 [visible] 为 false 时恒为 null；反过来，播放中 [residual] 恒为
 * [GuideResidual.None]，小字只在引导收起后出现。
 */
data class GuidePlan(
    val visible: Boolean,
    val step: GuideStep?,
    val residual: GuideResidual,
) {
    companion object {
        /** 不显示、也不留残留小字。 */
        val Hidden = GuidePlan(visible = false, step = null, residual = GuideResidual.None)
    }
}
