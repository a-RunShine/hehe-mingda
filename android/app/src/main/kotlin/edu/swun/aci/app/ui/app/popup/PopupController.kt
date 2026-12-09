package edu.swun.aci.app.ui.app.popup

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 唯一的模态弹窗入口。
 *
 * 跨页面的「一次只开一张」只能由它保证：所有页面都通过 [LocalPopupController]
 * 拿同一个实例，不在自己的组合里另开弹窗。排队规则全部交给纯逻辑 [PopupQueue]。
 */
class PopupController {

    /** 当前队列状态。宿主只读；页面不应直接读写它。 */
    var queueState by mutableStateOf(PopupQueueState<PopupRequest>())
        private set

    val current: PopupRequest? get() = queueState.current

    /** 展示请求：同一对象就地更新，不同对象排队，阻塞请求优先。 */
    fun show(request: PopupRequest) {
        queueState = PopupQueue.show(queueState, request)
    }

    /**
     * 只更新已经在队列里的同一对象。
     *
     * 返回 false 表示对象不在当前队列里 —— 调用方多半是拿着一个已经关闭的请求在刷新，
     * 这时不应该凭空再弹一张。
     */
    fun updateSameObject(request: PopupRequest): Boolean {
        val next = PopupQueue.update(queueState, request) ?: return false
        queueState = next
        return true
    }

    /** 关闭当前弹窗（[objectId] 为空）或某个排队中的对象，并推进下一条。 */
    fun dismiss(objectId: String? = null) {
        queueState = PopupQueue.dismiss(queueState, objectId)
    }

    /**
     * 宿主专用：把一次按钮 / 返回键动作落到「仍是当前」的请求上。
     *
     * 退场动画的 180ms 里旧窗口还能被点到，但队列可能已经推进；这里再确认一次
     * 这次展示仍是当前对象，否则动作丢弃（返回 false）。同一对象在退场中被重新
     * show 时它仍是当前对象，执行的是**最新**请求的回调——新请求保持可操作，
     * 旧内容里的旧回调不会被调用。
     */
    fun dispatchAction(request: DialogRequest, confirm: Boolean): Boolean {
        val current = current as? DialogRequest ?: return false
        if (!request.acceptsActionFrom(current)) return false
        dismiss(request.objectId)
        if (confirm) current.onConfirm() else current.onCancel()
        return true
    }

    /**
     * 宿主专用：浮动卡片的主按钮（确认）动作。
     *
     * 与 [dispatchAction] 同一道闸门：只有这次展示仍是当前对象时才执行，
     * 退场期间重复点击会被丢弃；同一对象在退场中被重新 show 时执行最新回调。
     */
    fun confirmFloatingCard(request: FloatingCardRequest): Boolean =
        dispatchFloatingCard(request, FloatingCardAction.CONFIRM)

    /** 宿主专用：浮动卡片的 × / 遮罩 / 返回键（关闭）动作，闸门同 [confirmFloatingCard]。 */
    fun dismissFloatingCard(request: FloatingCardRequest): Boolean =
        dispatchFloatingCard(request, FloatingCardAction.DISMISS)

    /** 宿主专用：浮动卡片的次按钮；没有 [FloatingCardRequest.onSecondary] 时等同关闭。 */
    fun secondaryFloatingCard(request: FloatingCardRequest): Boolean =
        dispatchFloatingCard(request, FloatingCardAction.SECONDARY)

    private enum class FloatingCardAction { CONFIRM, DISMISS, SECONDARY }

    private fun dispatchFloatingCard(request: FloatingCardRequest, action: FloatingCardAction): Boolean {
        val current = current as? FloatingCardRequest ?: return false
        if (!request.acceptsActionFrom(current)) return false
        dismiss(request.objectId)
        when (action) {
            FloatingCardAction.CONFIRM -> current.onConfirm()
            FloatingCardAction.DISMISS -> current.onDismiss()
            FloatingCardAction.SECONDARY -> (current.onSecondary ?: current.onDismiss).invoke()
        }
        return true
    }

    /**
     * 宿主专用：底部弹层的一次关闭（遮罩 / 返回键 / × / 下滑）。
     *
     * 与 [dispatchAction] 同一口径：队列已经推进或换成别的对象时，退场中旧窗口的
     * 关闭动作直接丢弃，避免同一次关闭把 [BottomSheetRequest.onDismiss] 执行两次；
     * 同一对象在退场中被重新 show 时仍是当前对象，执行的是最新请求的回调。
     */
    fun dispatchDismiss(request: BottomSheetRequest): Boolean {
        val current = current as? BottomSheetRequest ?: return false
        if (!request.acceptsActionFrom(current)) return false
        dismiss(request.objectId)
        current.onDismiss()
        return true
    }

    /**
     * 宿主专用：全屏页的返回键动作。
     *
     * 与对话框同一条闸门：退场窗口里的旧页面可能还能被按到，只有这次展示仍是
     * 当前对象、且返回键策略允许时才关闭。流程正忙（登录同步中）时 [PopupPriority]
     * 不影响判断，由 [FullScreenRequest.backAction] 决定吞掉。
     */
    fun dispatchFullScreenClose(request: FullScreenRequest): Boolean {
        val current = current as? FullScreenRequest ?: return false
        if (!request.acceptsActionFrom(current)) return false
        if (current.backAction != FullScreenBack.CLOSE) return false
        dismiss(request.objectId)
        current.onClose?.invoke()
        return true
    }

    /**
     * 宿主专用：聚光灯的「继续」。
     *
     * 与其它变体不同，这里**不关闭**这一层：引导会推进到下一步，并用同一
     * [SpotlightGuideRequest.objectId] 调 [updateSameObject] 就地换内容。
     * 每一步都先关闭再重开会让整屏遮罩闪一下，目标洞也跟着消失一帧。
     *
     * 主按钮不可用时直接丢弃（返回 false）：界面上它是禁用的，控制器不信任
     * 「调用方自己记得别点」。
     */
    fun continueSpotlight(request: SpotlightGuideRequest): Boolean =
        dispatchSpotlight(request, SpotlightAction.CONTINUE)

    /** 宿主专用：聚光灯的「跳过这步」；同样不关闭，由引导决定下一步。 */
    fun skipSpotlight(request: SpotlightGuideRequest): Boolean =
        dispatchSpotlight(request, SpotlightAction.SKIP)

    /**
     * 宿主专用：聚光灯的「退出」与返回键。
     *
     * 先推进队列再执行 [SpotlightGuideRequest.onExit]，与对话框 / 浮动卡片一致；
     * 退场窗口里的旧层再点一次会被 [PopupRequest.acceptsActionFrom] 丢弃。
     */
    fun exitSpotlight(request: SpotlightGuideRequest): Boolean =
        dispatchSpotlight(request, SpotlightAction.EXIT)

    private enum class SpotlightAction { CONTINUE, SKIP, EXIT }

    private fun dispatchSpotlight(
        request: SpotlightGuideRequest,
        action: SpotlightAction,
    ): Boolean {
        val current = current as? SpotlightGuideRequest ?: return false
        if (!request.acceptsActionFrom(current)) return false
        if (action == SpotlightAction.CONTINUE && !current.primaryEnabled) return false
        if (action == SpotlightAction.EXIT) dismiss(request.objectId)
        when (action) {
            SpotlightAction.CONTINUE -> current.onContinue()
            SpotlightAction.SKIP -> current.onSkip()
            SpotlightAction.EXIT -> current.onExit()
        }
        return true
    }
}

/**
 * 宿主在 AppRoot 根部提供；页面通过它描述「弹什么」。
 *
 * 用 composition local 而不是逐层传参：弹窗是跨页面的系统能力，任何页面（包括
 * 由 MainActivity 拼出来的「我的」二级页）都应该能直接请求，不必把控制器穿过
 * 每一层 composable 签名。
 */
val LocalPopupController = compositionLocalOf<PopupController> {
    error("LocalPopupController 未提供：PopupHost 必须挂在 AppRoot 根部")
}
