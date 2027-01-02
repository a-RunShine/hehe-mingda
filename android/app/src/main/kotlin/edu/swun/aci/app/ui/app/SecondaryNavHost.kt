package edu.swun.aci.app.ui.app

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.seat.LocalSeatFinderNavigation
import edu.swun.aci.app.ui.seat.SeatFinderNavigation
import edu.swun.aci.app.ui.seat.SeatNestedBack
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
    private data class SeatVisit(val navigation: SeatFinderNavigation, val fromHome: Boolean)
    private val seatVisits = mutableStateMapOf<SecondaryFrame, SeatVisit>()
    private var rootTab: MainTab? = null
    private var routeGeneration by mutableLongStateOf(0L)
    private var activeBack: SecondaryBackSession? = null

    /** 当前要绘制的场景；宿主每次动作 / 每帧推进后刷新。 */
    var scene by mutableStateOf(model.scene())
        private set

    /** Subscribe the app shell to the logical route, not the render clock. */
    val target by derivedStateOf(structuralEqualityPolicy()) { scene.target }

    /** A visual frame may be reused while exiting; a newer navigation never reuses its authority. */
    internal val activeLease by derivedStateOf(structuralEqualityPolicy()) {
        scene.target?.let { SecondaryRouteLease(it, routeGeneration) }
    }

    internal var reducedMotion: Boolean
        get() = model.reducedMotion
        set(value) {
            if (value == model.reducedMotion) return
            model.reducedMotion = value
            if (value) activeBack?.animateProgress = false
            publish()
        }

    /** 从列表 / 外部入口打开「我的」子页 [sub]：栈收成单页，固定前进进入。 */
    fun open(sub: MeSub) = navigate(opening = true) { model.open(sub) }

    /** 首页快捷入口打开图书馆座位：返回标签为「首页」，返回落回首页标签。 */
    fun openSeat(fromHome: Boolean, showReservations: Boolean = false) =
        navigate(opening = true, fromHome = fromHome) {
            model.open(if (showReservations) MeSub.SEAT_RECEIPTS else MeSub.SEAT)
        }

    /** 打开任意二级页（含首页图标坞 / 课表胶囊触发的校园只读页）：同样只前进进入。 */
    fun open(page: SecondaryPage) = navigate(opening = true) { model.open(page) }

    /** 栈内再深入一层（课表配置 → 洞察配置）：固定前进进入。 */
    fun push(sub: MeSub) = navigate(opening = true) { model.push(sub) }

    /** 返回一层：按钮返回与系统返回共用的唯一出口。 */
    fun pop() = navigate { model.pop() }

    /** 立刻清空栈与转场（切离「我的」/ 退出登录 / 打开独立全屏页）。 */
    fun clear() = navigate { model.clear() }

    /**
     * Change the shell and consume a notification route atomically. Clearing the old root
     * must happen before opening the pending destination, including HOME → ME.
     */
    internal fun reconcileRoot(tab: MainTab, pending: MeSub?, forceReplace: Boolean = false): Boolean {
        val previous = rootTab
        rootTab = tab
        if (forceReplace || (previous != null && previous != tab)) clear()
        if (pending == null) return false
        navigate(opening = true, restartSeatVisit = true) { model.open(pending) }
        return true
    }

    internal fun drag(progress: Float) {
        model.drag(progress)
        publish()
    }

    internal fun cancelDrag() {
        model.cancelDrag()
        publish()
    }

    internal fun owns(lease: SecondaryRouteLease?): Boolean =
        lease != null && activeLease == lease

    internal fun beginBack(): SecondaryBackSession? {
        val lease = activeLease ?: return null
        activeBack?.let(::cancelBack)
        val seatNavigation = seatNavigationFor(lease.frame)
        val nested = seatNavigation?.takeIf { it.handlesNestedBack }
        return SecondaryBackSession(lease, nested, animateProgress = !reducedMotion)
            .also { activeBack = it }
    }

    private fun ownsBack(session: SecondaryBackSession): Boolean =
        activeBack === session && owns(session.lease)

    private fun sameBackDestination(session: SecondaryBackSession): Boolean {
        val currentNested = seatNavigationFor(session.lease.frame)?.takeIf { it.handlesNestedBack }
        return currentNested === session.nested && currentNested?.nestedBackTarget == session.nestedTarget
    }

    internal fun progressBack(session: SecondaryBackSession, progress: Float) {
        if (!ownsBack(session)) return
        if (!sameBackDestination(session)) {
            cancelBack(session)
            return
        }
        if (session.nested == null && session.animateProgress && !reducedMotion) drag(progress)
    }

    internal fun commitBack(session: SecondaryBackSession): Boolean {
        if (!ownsBack(session)) return false
        if (!sameBackDestination(session)) {
            cancelBack(session)
            return false
        }
        activeBack = null
        val nested = session.nested
        if (nested != null) return nested.backFromNested()
        pop()
        return true
    }

    internal fun cancelBack(session: SecondaryBackSession) {
        if (!ownsBack(session)) return
        activeBack = null
        if (session.nested == null) cancelDrag()
    }

    internal fun advance(deltaMs: Float): Boolean {
        val running = model.advance(deltaMs)
        if (running) scene = model.scene() else publish()
        return running
    }

    internal fun backLabelFor(frame: SecondaryFrame): String = when {
        seatVisits[frame]?.fromHome == true -> "首页"
        frame.depth == 1 && frame.page is SecondaryPage.Campus -> rootTab?.label ?: model.backLabelFor(frame)
        else -> model.backLabelFor(frame)
    }

    internal fun seatNavigationFor(frame: SecondaryFrame): SeatFinderNavigation? = seatVisits[frame]?.navigation

    /** Only committed page identifiers and their root entrance survive Activity recreation. */
    internal fun saveRoute(): List<String> = listOf(rootTab?.name.orEmpty()) +
        model.stackSnapshot.mapIndexed { index, page ->
            val frame = SecondaryFrame(page, index + 1)
            when (page) {
                is SecondaryPage.Me -> "me:${page.sub.name}:${if (seatVisits[frame]?.fromHome == true) "home" else "me"}"
                is SecondaryPage.Campus -> "campus:${page.name}"
            }
        }

    internal fun matchesRoot(tab: MainTab?): Boolean = tab == null || rootTab == null || tab == rootTab

    internal fun restoreRoute(saved: List<String>): Boolean {
        if (saved.isEmpty() || saved.size > 33) return false
        val rootName = saved.first()
        val tab = MainTab.entries.firstOrNull { it.name == rootName }
        if (tab == null && rootName.isNotEmpty()) return false
        val decoded = saved.drop(1).map { token ->
            val parts = token.split(':')
            when {
                parts.size == 3 && parts[0] == "me" && parts[2] in setOf("home", "me") -> {
                    val sub = MeSub.entries.firstOrNull { it.name == parts[1] } ?: return false
                    SecondaryPage.Me(sub) to (parts[2] == "home")
                }
                parts.size == 2 && parts[0] == "campus" ->
                    (SecondaryPage.Campus.entries.firstOrNull { it.name == parts[1] } ?: return false) to false
                else -> return false
            }
        }
        activeBack = null
        routeGeneration++
        rootTab = tab
        seatVisits.clear()
        // Never replay the old entrance or resume a half-completed back swipe.
        val wasReduced = model.reducedMotion
        model.reducedMotion = true
        model.clear()
        decoded.forEachIndexed { index, (page, fromHome) ->
            model.push(page)
            val frame = SecondaryFrame(page, index + 1)
            if (frame.sub == MeSub.SEAT || frame.sub == MeSub.SEAT_RECEIPTS) {
                seatVisits[frame] = SeatVisit(
                    SeatFinderNavigation(initialReservations = frame.sub == MeSub.SEAT_RECEIPTS),
                    fromHome,
                )
            }
        }
        model.reducedMotion = wasReduced
        publish()
        return true
    }

    private inline fun navigate(
        opening: Boolean = false,
        fromHome: Boolean = false,
        restartSeatVisit: Boolean = false,
        block: () -> Unit,
    ) {
        val previous = model.target
        activeBack = null
        routeGeneration++
        block()
        publish(newVisit = opening && (model.target != previous || restartSeatVisit), fromHome = fromHome)
    }

    private fun publish(newVisit: Boolean = false, fromHome: Boolean = false) {
        val next = model.scene()
        val retained = model.stackSnapshot.mapIndexed { index, page -> SecondaryFrame(page, index + 1) } +
            next.pages.map { it.frame }
        for (frame in retained.distinct()) {
            if (frame.sub != MeSub.SEAT && frame.sub != MeSub.SEAT_RECEIPTS) continue
            // A new explicit visit can reuse a still-visible frame, but not its old route state.
            // A cancelled back gesture, conversely, must leave the exact visit intact.
            if ((newVisit && frame == next.target) || frame !in seatVisits) {
                seatVisits[frame] = SeatVisit(
                    navigation = SeatFinderNavigation(initialReservations = frame.sub == MeSub.SEAT_RECEIPTS),
                    fromHome = newVisit && frame == next.target && fromHome,
                )
            }
        }
        seatVisits.keys.retainAll(retained.toSet())
        scene = next
    }
}

internal data class SecondaryRouteLease(val frame: SecondaryFrame, val generation: Long)

internal class SecondaryBackSession(
    val lease: SecondaryRouteLease,
    val nested: SeatFinderNavigation?,
    var animateProgress: Boolean,
    val nestedTarget: SeatNestedBack? = nested?.nestedBackTarget,
)

/** Callbacks composed for an outgoing page never navigate on behalf of the next visit. */
internal class SecondaryRouteActions(
    private val navigator: SecondaryNavigator,
    private val owner: SecondaryRouteLease?,
) {
    fun back() {
        if (navigator.owns(owner)) navigator.pop()
    }

    fun push(sub: MeSub) {
        if (navigator.owns(owner)) navigator.push(sub)
    }

    fun closeAllThen(action: () -> Unit) {
        if (!navigator.owns(owner)) return
        navigator.clear()
        action()
    }

    fun backThen(action: () -> Unit) {
        if (!navigator.owns(owner)) return
        navigator.pop()
        action()
    }
}

private data class SecondaryHostStructure(
    val target: SecondaryFrame?,
    val frames: List<SecondaryFrame>,
    val animating: Boolean,
    val gestureActive: Boolean,
)

@Composable
fun rememberSecondaryNavigator(
    root: MainTab? = null,
    pending: MeSub? = null,
    replaceRestoredRoot: Boolean = false,
): SecondaryNavigator {
    val saver = listSaver<SecondaryNavigator, String>(
        save = { it.saveRoute() },
        restore = { saved ->
            SecondaryNavigator().let {
                // A newer root/deep-link intent wins even before the first restored frame.
                if (!replaceRestoredRoot && pending == null && it.restoreRoute(saved) && it.matchesRoot(root)) it else null
            }
        },
    )
    return rememberSaveable(saver = saver) { SecondaryNavigator() }
}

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
    OwnedSecondaryPageHost(navigator, modifier) { page, backLabel, routes ->
        content(page, backLabel, routes::back)
    }
}

@Composable
internal fun OwnedSecondaryPageHost(
    navigator: SecondaryNavigator,
    modifier: Modifier = Modifier,
    content: @Composable (page: SecondaryPage, backLabel: String, routes: SecondaryRouteActions) -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    SideEffect { navigator.reducedMotion = reducedMotion }

    // Hold composition stable across offset-only frames. Dispatch pixels to graphicsLayer,
    // not to the large school/seat/schedule composables (or the root's remote-data effects).
    val scene by remember(navigator) {
        derivedStateOf(structuralEqualityPolicy()) {
            val current = navigator.scene
            SecondaryHostStructure(current.target, current.pages.map { it.frame }, current.animating, current.gestureActive)
        }
    }
    val popups = LocalPopupController.current
    val currentLease = navigator.activeLease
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
        val session = if (popups.current == null) navigator.beginBack() else null
        if (session == null) {
            // Android may deliver a callback from the frame before enabled changed.
            flow.collect { }
            return@PredictiveBackHandler
        }
        var interrupted = false
        try {
            flow.collect { event ->
                if (popups.current != null) {
                    interrupted = true
                    navigator.cancelBack(session)
                } else if (!interrupted) {
                    navigator.progressBack(session, event.progress)
                }
            }
            // A popup or a newer route may have taken ownership while the gesture was in flight.
            if (interrupted || popups.current != null) navigator.cancelBack(session)
            else navigator.commitBack(session)
        } catch (cancelled: CancellationException) {
            navigator.cancelBack(session)
            throw cancelled
        }
    }

    Box(modifier.fillMaxSize().clipToBounds()) {
        scene.frames.forEach { frame ->
            key(frame) {
                val active = frame == scene.target
                val owner = currentLease?.takeIf { it.frame == frame }
                val routes = remember(navigator, owner) { SecondaryRouteActions(navigator, owner) }
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val page = navigator.scene.pages.firstOrNull { it.frame == frame }
                            translationX = (page?.offsetFraction ?: 0f) * size.width
                            alpha = page?.alpha ?: 0f
                        }
                        .then(if (active) Modifier else Modifier.clearAndSetSemantics {}),
                ) {
                    CompositionLocalProvider(LocalSeatFinderNavigation provides
                        navigator.seatNavigationFor(frame)) {
                        content(
                            frame.page,
                            navigator.backLabelFor(frame),
                            routes,
                        )
                    }
                    // An outgoing page is a visual remnant, not a place to submit a second action.
                    if (!active) {
                        Box(Modifier.fillMaxSize().pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        })
                    }
                }
            }
        }
    }
}
