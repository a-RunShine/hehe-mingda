package edu.swun.aci.app.ui.app.guide

/**
 * 功能引导的纯判断：该不该开始、哪一步算完成、接下来播哪一步、首页留什么小字。
 *
 * 不碰 Compose、不碰 Android、不碰存储格式，JVM 单测可以直接驱动。会话负责把
 * 存储与动作接进来，页面与弹窗只消费 [GuidePlan]。
 *
 * 新增一个步骤要同时改这几处，不是只改这里：`GuideStep` 枚举、本对象的
 * [isSatisfied]（完成条件）、`GuideCatalog` 的 `copyOf` 与 `playableSteps`（文案 /
 * 可播放列表）、`MainActivity` 里 `GuideNavigator.open` 的落点，以及目标页上的
 * `Modifier.guideAnchor`。
 */
object FunctionGuidePlanner {

    /**
     * 是否应该自动播放。
     *
     * 三个条件同时成立才播：已验证登录、有登录提交时写下的待播放标记、从未播放过。
     * 老用户升级后没有待播放标记，因此不会被打断；`seen` 一旦为真，任何冷启动都不再播。
     */
    fun shouldStart(facts: GuideFacts): Boolean =
        facts.loggedIn && facts.pending && !facts.seen

    /**
     * 这一步是否已经由外部事实满足。
     *
     * [GuideStep.INTRO] 没有外部可补的动作，只能靠用户点按钮完成；
     * [GuideStep.LOCATION] 要求扫描已知且未匹配清零——`null`（扫描未知）与 `>0`
     * 都不算完成，课表没同步时不能假装已经绑好；
     * [GuideStep.PERMISSIONS] 要求三项系统授权全开（`permGranted >= 3`）。「应用自启动」
     * 没有可读事实，不算在完成条件里；
     * [GuideStep.DUTY] 要求自动值守总开关已经真实落盘（`dutyEnabled == true`）。引导
     * 只读这个事实，不替用户打开开关。
     */
    fun isSatisfied(step: GuideStep, facts: GuideFacts): Boolean = when (step) {
        GuideStep.LOCATION -> facts.locationUnmatched == 0
        GuideStep.PERMISSIONS -> facts.permGranted >= 3
        GuideStep.DUTY -> facts.dutyEnabled
        GuideStep.INTRO -> false
    }

    /**
     * 「继续」在这条步骤上是否可用。
     *
     * 没有外部完成条件的 [GuideStep.INTRO] 随时可继续；其余步骤要等事实满足。
     * 未完成时按钮禁用，但「跳过这步」始终可用。
     */
    fun canContinue(step: GuideStep, facts: GuideFacts): Boolean =
        step == GuideStep.INTRO || isSatisfied(step, facts)

    /**
     * 还需要补完的可播放步骤，按播放顺序排列。
     *
     * 判断口径是「存储里没记完成，且事实也没满足」。扫描未知（`locationUnmatched
     * == null`）会留在这里，因此不会被误算成已完成。
     */
    fun missingSteps(facts: GuideFacts, completed: Set<GuideStep>): List<GuideStep> =
        GuideCatalog.playableSteps.filter { step ->
            step !in completed && !isSatisfied(step, facts)
        }

    /** 从 [after] 之后找第一个还需要播放的步骤；[after] 为 null 时从头找。 */
    fun nextStep(after: GuideStep?, facts: GuideFacts, completed: Set<GuideStep>): GuideStep? {
        val steps = GuideCatalog.playableSteps
        val start = if (after == null) 0 else steps.indexOf(after) + 1
        if (start !in steps.indices) return null
        return steps.drop(start).firstOrNull { step ->
            step !in completed && !isSatisfied(step, facts)
        }
    }

    /**
     * 当前计划。
     *
     * 播放中只暴露当前步骤、不留小字；收起后才按 [missingSteps] 决定残留小字的
     * 三种形态：没有、点名单步、只报数量。未登录或已有外部完成事实的引导一律
     * 按「不可见」处理。
     */
    fun plan(
        facts: GuideFacts,
        step: GuideStep?,
        completed: Set<GuideStep>,
    ): GuidePlan {
        if (!facts.loggedIn) return GuidePlan.Hidden
        if (step != null) {
            return GuidePlan(visible = true, step = step, residual = GuideResidual.None)
        }
        if (!facts.seen) return GuidePlan.Hidden
        val missing = missingSteps(facts, completed)
        val residual = when (missing.size) {
            0 -> GuideResidual.None
            1 -> GuideResidual.SingleStep(missing.first())
            else -> GuideResidual.MultipleSteps(missing.size)
        }
        return GuidePlan(visible = false, step = null, residual = residual)
    }

    /**
     * 「跳过这步」是否也算完成。
     *
     * [GuideStep.INTRO] 没有外部可补的动作（它就是一句话），跳过不能永久留一条
     * 未完成；其余步骤跳过后保持未完成，由首页残留小字把它们领回来。
     */
    fun skipCompletes(step: GuideStep): Boolean = step == GuideStep.INTRO
}
