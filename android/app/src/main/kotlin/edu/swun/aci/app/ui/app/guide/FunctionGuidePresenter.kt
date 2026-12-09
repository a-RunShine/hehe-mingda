package edu.swun.aci.app.ui.app.guide

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import edu.swun.aci.app.data.AcceptanceLog
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.SpotlightGuideRequest

/**
 * 把 [FunctionGuideSession] 的计划接到弹窗系统上。
 *
 * 这是引导模块里唯一懂 Compose 与弹窗请求的一层：读 [LocalPopupController] 展示
 * 聚光灯，读 [LocalGuideAnchorRegistry] 交锚点；页面与存储都不在这里出现。
 * 请求只能在本模块内构造——弹窗契约守门盯着这一点，页面只挂锚点修饰符。
 *
 * 步骤变化用同一个 [GUIDE_OBJECT_ID] 就地更新，不关掉重开：整屏遮罩闪一下、
 * 目标洞消失一帧都会让引导看起来像出了故障。
 *
 * 导航只在这里发生：计划步骤一变就交给 [GuideNavigator]，从残留小字续上时同样
 * 生效。页面不知道自己被哪一步带到了哪里。值守步由用户亲手打开开关后自动收尾，
 * 那时再回一次首页（见 [render] 的 `returnHomeOnClose`）。
 *
 * 日志名与聚光灯宿主分工，不重复造同名事件：
 * - `guide_show` / `guide_exit` 由宿主在层显示与退出时记录（第 0 票）；
 * - 这里只补 `guide_step`（进入步骤）、`guide_skip`（跳过这步）、
 *   `guide_done`（真正完成）与 `guide_closed`（跳过或重播收尾的收起）。
 *
 * 重播（#306）只从「我的 → 关于」发起：重播与首次播放一样逐页切到目标控件，
 * 走完 DUTY 或中途退出后由 [GuideNavigator.openReplayOrigin] 回到关于页；
 * 首页残留小字与完成记录都不变。
 *
 * @param onPlan 每次计划变化后回报给宿主（`AppRoot` 用它把残留小字交给首页）。
 * @param resumeRequest 首页小字每点一次加一，用来触发 [FunctionGuideSession.resume]；
 *   不能直接传回调，因为会话实例只属于这一层。
 * @param replayRequest 「关于 → 重新看功能引导」每点一次加一，用来触发
 *   [FunctionGuideSession.onReplay]。
 */
@Composable
fun FunctionGuidePresenter(
    facts: GuideFacts,
    store: FunctionGuideStore,
    navigator: GuideNavigator = GuideNavigator.None,
    resumeRequest: Int = 0,
    replayRequest: Int = 0,
    onPlan: (GuidePlan) -> Unit = {},
) {
    val popups = LocalPopupController.current
    val anchors = LocalGuideAnchorRegistry.current
    val session = remember(store) { FunctionGuideSession(store) }
    var loggedStep by remember { mutableStateOf<GuideStep?>(null) }
    var navigatedStep by remember { mutableStateOf<GuideStep?>(null) }

    fun hide() {
        popups.dismiss(GUIDE_OBJECT_ID)
        loggedStep = null
        navigatedStep = null
    }

    fun render(plan: GuidePlan, returnHomeOnClose: Boolean = false) {
        onPlan(plan)
        val step = plan.step
        if (!plan.visible || step == null) {
            val wasDuty = loggedStep == GuideStep.DUTY
            hide()
            // 值守步是「真的把开关打开」才算走完：打开后事实变真、会话自动前进并收起，
            // 此时把用户带回首页，让他马上看到值守卡状态变了。跳过 / 退出不算，
            // 不强制换页。回首页复用 INTRO 的落点（它就是首页），不另开导航接口。
            if (wasDuty && returnHomeOnClose) navigator.open(GuideStep.INTRO)
            return
        }
        val copy = GuideCatalog.copyOf(step)
        if (loggedStep != step) {
            AcceptanceLog.event("guide_step", "step=" + step.id)
            loggedStep = step
        }
        // 计划进入新步骤（继续、跳过、自动前进、从小字续上、重播）时切到该步骤的页面。
        // 重播与首次播放一样逐页走：聚光灯要照着目标控件，不能停在关于页居中显示。
        if (navigatedStep != step) {
            navigator.open(step)
            navigatedStep = step
        }
        val request = SpotlightGuideRequest(
            objectId = GUIDE_OBJECT_ID,
            stepLabel = copy.stepLabel,
            // 验收日志按稳定标识（INTRO / LOCATION / …）断言，显示文案不参与机器判断。
            stepId = step.id,
            title = copy.title,
            body = copy.body,
            anchor = { anchors.bounds(step.id) },
            // 未完成时主按钮不可用；「跳过这步」始终可用。
            primaryEnabled = FunctionGuidePlanner.canContinue(step, facts),
            onContinue = {
                val wasReplay = session.replaying
                val next = session.onContinue()
                // 首次播放：「继续」只在事实满足时可用，从这里收起（值守步）回首页看结果。
                // 重播收尾不回首页，而是回到「我的 → 关于」。
                finishStep(
                    step,
                    next,
                    close = if (wasReplay) GuideEvents.Close.REPLAY else GuideEvents.Close.CONTINUE,
                    wasReplay = wasReplay,
                    session = session,
                    navigator = navigator,
                    render = { plan, home -> render(plan, home) },
                )
            },
            onSkip = {
                AcceptanceLog.event("guide_skip", "step=" + step.id)
                val wasReplay = session.replaying
                val next = session.onSkip()
                finishStep(
                    step,
                    next,
                    close = if (wasReplay) GuideEvents.Close.REPLAY else GuideEvents.Close.SKIP,
                    wasReplay = wasReplay,
                    session = session,
                    navigator = navigator,
                    render = { plan, home -> render(plan, home) },
                )
            },
            onExit = {
                val wasReplay = session.replaying
                render(session.onExit())
                if (wasReplay) navigator.openReplayOrigin()
            },
        )
        // 播放中只有「步骤变了」才需要改内容；对象不在队列里时才真正打开。
        if (!popups.updateSameObject(request)) popups.show(request)
    }

    LaunchedEffect(facts) {
        // 外部事实把最后一步补齐时（例如用户亲手打开值守总开关），会话会自动收起；
        // 这条路不走 onContinue / onSkip，要在这里补一条 `guide_done`，否则验收只能
        // 从界面上猜「完成了」，日志里没有对应事件。
        val wasStep = loggedStep
        val plan = session.onFacts(facts)
        if (wasStep != null && !plan.visible && facts.loggedIn && !session.replaying) {
            AcceptanceLog.event("guide_done", "step=" + wasStep.id)
        }
        render(plan, returnHomeOnClose = facts.loggedIn)
    }

    // 首页残留小字点击：从第一个未完成步骤续上，不从头播。
    LaunchedEffect(resumeRequest) {
        if (resumeRequest > 0) render(session.resume())
    }

    // 「关于 → 重新看功能引导」：从第一步重播四步。清掉上一次的日志与导航记忆，
    // 让第一步重新记一次 guide_step 并重新切页；重播不写存储。
    LaunchedEffect(replayRequest) {
        if (replayRequest > 0) {
            loggedStep = null
            navigatedStep = null
            render(session.onReplay())
        }
    }
}

/**
 * 「继续 / 跳过」推进后统一的收尾：收起时记事件 → 重绘 → 重播结束回到关于页。
 *
 * 事件名由 [GuideEvents.closeEvent] 决定，避免两个回调各写一份「完成 / 收起」判断。
 */
private fun finishStep(
    step: GuideStep,
    next: GuidePlan,
    close: GuideEvents.Close,
    wasReplay: Boolean,
    session: FunctionGuideSession,
    navigator: GuideNavigator,
    render: (GuidePlan, Boolean) -> Unit,
) {
    if (!next.visible) {
        AcceptanceLog.event(GuideEvents.closeEvent(close), "step=" + step.id)
    }
    render(next, close == GuideEvents.Close.CONTINUE)
    if (wasReplay && !session.replaying) navigator.openReplayOrigin()
}

private const val GUIDE_OBJECT_ID = "function.guide"
