package edu.swun.aci.app.ui.app

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.seat.LocalSeatFinderNavigation
import edu.swun.aci.app.ui.seat.SeatFinderNavigation
import kotlinx.coroutines.CancellationException

/**
 * 二级页导航：AppRoot 只需要记住这一个句柄，调用方只给「打开哪一页」。
 *
 * 对外只有 `open` / `push` / `pop` / `clear` 四个动作；导航栈、预测性返回手势、
 * 按钮返回、转场推进与退场清理全部藏在 [SecondaryNavModel] 与 [SecondaryPageHost]
 * 里。调用方不再持有 `meSubStack`，也不需要同步目标帧或定时清理退场进度。
 *
 * 「我的」子页（[MeSub]）与首页 / 课表打开的校园只读页（[SecondaryPage.Campus]）
 * 共用同一条路径，入口侧不写任何方向或动画判断。
 */
@Stable
class SecondaryNavigator internal constructor() {

    private val model = SecondaryNavModel()

    /** 当前要绘制的场景；宿主每次动作 / 每帧推进后刷新。 */
    var scene by mutableStateOf(model.scene())
        private set

    /** 座位页是否由首页快捷入口打开：根返回标签显示「首页」，返回仍回到首页标签。 */
    private var seatOpenedFromHome: Boolean = false

    internal var reducedMotion: Boolean = false

    /** 从列表 / 外部入口打开「我的」子页 [sub]：栈收成单页，固定前进进入。 */
    fun open(sub: MeSub) {
        seatOpenedFromHome = false
        mutate { model.open(sub) }
    }

    /** 首页快捷入口打开图书馆座位：返回标签为「首页」，返回落回首页标签。 */
    fun openSeat(fromHome: Boolean, showReservations: Boolean = false) {
        seatOpenedFromHome = fromHome
        mutate { model.open(if (showReservations) MeSub.SEAT_RECEIPTS else MeSub.SEAT) }
    }

    /** 打开任意二级页（含首页图标坞 / 课表胶囊触发的校园只读页）：同样只前进进入。 */
    fun open(page: SecondaryPage) = mutate { model.open(page) }

    /** 栈内再深入一层（课表配置 → 洞察配置）：固定前进进入。 */
    fun push(sub: MeSub) = mutate { model.push(sub) }

    /** 返回一层：按钮返回与系统返回共用的唯一出口。 */
    fun pop() = mutate { model.pop() }

    /** 立刻清空栈与转场（切离「我的」/ 退出登录 / 打开独立全屏页）。 */
    fun clear() = mutate { model.clear() }

    internal fun drag(progress: Float) = mutate { model.drag(progress) }

    internal fun cancelDrag() = mutate { model.cancelDrag() }

    internal fun advance(deltaMs: Float): Boolean {
        model.reducedMotion = reducedMotion
        val running = model.advance(deltaMs)
        scene = model.scene()
        return running
    }

    internal fun backLabelFor(frame: SecondaryFrame): String =
        if (seatOpenedFromHome && (frame.page == SecondaryPage.Me(MeSub.SEAT) ||
                frame.page == SecondaryPage.Me(MeSub.SEAT_RECEIPTS))) "首页"
        else model.backLabelFor(frame)

    private inline fun mutate(block: () -> Unit) {
        model.reducedMotion = reducedMotion
        block()
        scene = model.scene()
    }
}

@Composable
fun rememberSecondaryNavigator(): SecondaryNavigator = remember { SecondaryNavigator() }

/**
 * 二级页的唯一渲染宿主：按 [SecondaryNavigator.scene] 画当前页与转场 / 手势中的页面。
 *
 * 每个页面只做横向位移（`graphicsLayer`，保持不透明），没有 `AnimatedContent` 的隐式默认
 * 转场，不存在落回 `scaleIn(0.92f)` 或叠加两套动画的路径。预测性返回手势、返回按钮、
 * 转场帧循环与退场清理都在这里和状态机内部完成。
 */
@Composable
fun SecondaryPageHost(
    navigator: SecondaryNavigator,
    modifier: Modifier = Modifier,
    content: @Composable (page: SecondaryPage, backLabel: String, onBack: () -> Unit) -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    SideEffect { navigator.reducedMotion = reducedMotion }

    val scene = navigator.scene
    val popups = LocalPopupController.current
    val seatNavigation = remember(scene.target) {
        val sub = (scene.target?.page as? SecondaryPage.Me)?.sub
        if (sub == MeSub.SEAT || sub == MeSub.SEAT_RECEIPTS) {
            SeatFinderNavigation(initialReservations = sub == MeSub.SEAT_RECEIPTS)
        } else null
    }
    val density = LocalDensity.current
    // graphicsLayer.translationX 以像素为单位；偏移 1 正好移出整屏宽度。
    val screenWidthPx = with(density) { LocalConfiguration.current.screenWidthDp.dp.toPx() }

    // 转场按帧推进：目标帧变化后从当前画面继续，到终点由状态机当场清场。
    LaunchedEffect(navigator, scene.animating, scene.gestureActive) {
        if (!scene.animating || scene.gestureActive) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000f).coerceAtMost(64f)
            last = now
            if (!navigator.advance(dt)) break
        }
    }

    // 预测性返回：手势进度直接驱动页面；取消平滑回弹，松手沿用进度提交退场。
    PredictiveBackHandler(enabled = scene.target != null && popups.current == null) { flow ->
        // One platform callback chooses the nested destination before the parent. Mixed BackHandler
        // priorities can route the actual edge gesture to the parent even if key Back works.
        val nested = seatNavigation?.takeIf { it.handlesMapBack }
        if (nested != null) {
            flow.collect { }
            nested.backFromMap()
            return@PredictiveBackHandler
        }
        if (navigator.reducedMotion) {
            flow.collect { }
            navigator.pop()
            return@PredictiveBackHandler
        }
        var committed = false
        try {
            flow.collect { event -> navigator.drag(event.progress) }
            committed = true
            // Button Back and a completed gesture without progress events must both pop once.
            // pop() preserves the current progress when a gesture was started.
            navigator.pop()
        } catch (cancelled: CancellationException) {
            if (!committed) navigator.cancelDrag()
            throw cancelled
        }
    }

    Box(modifier.fillMaxSize().clipToBounds()) {
        scene.pages.forEach { page ->
            key(page.frame) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = page.offsetFraction * screenWidthPx
                            alpha = page.alpha.coerceIn(0f, 1f)
                        },
                ) {
                    CompositionLocalProvider(LocalSeatFinderNavigation provides
                        seatNavigation.takeIf { page.frame == scene.target }) {
                        content(
                            page.frame.page,
                            navigator.backLabelFor(page.frame),
                            { navigator.pop() },
                        )
                    }
                }
            }
        }
    }
}
