package edu.swun.aci.app.ui.app.guide

/**
 * 引导把用户带到某一步对应位置的方式。
 *
 * 只有这一个口子：切到哪个标签、推到哪个二级页，全部藏在实现里。页面与弹窗都不
 * 知道「这一步在哪个页」，引导也不直接操作三页壳的状态。默认实现什么也不做，
 * 预览与截图夹具不提供导航也能照常播放。
 */
fun interface GuideNavigator {

    /** 打开 [step] 对应的位置；已经在该位置时实现方自行决定是否重复切页。 */
    fun open(step: GuideStep)

    /**
     * 回到重播的起点「我的 → 关于」。
     *
     * 重播逐页走完或中途退出后调用；首次播放不用它（值守收尾仍回首页）。默认什么
     * 也不做，预览 / 截图夹具不需要提供。
     */
    fun openReplayOrigin() {}

    companion object {
        /** 不导航：只画气泡，用于预览 / 截图 / 单测。 */
        val None: GuideNavigator = GuideNavigator { }
    }
}
