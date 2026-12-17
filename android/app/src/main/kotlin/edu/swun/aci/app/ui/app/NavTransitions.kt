package edu.swun.aci.app.ui.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 顶层三页的统一转场宿主（Spec #41）。
 *
 * 选型与时长全部来自 [NavMotionPolicy]：顶层 Fade Through（约 200ms），
 * 减弱动画时直接切换。二级页的导航栈、手势与转场统一收在 [SecondaryNavModel] /
 * [SecondaryPageHost]，这里只保留三页壳的切页转场。
 *
 * 访问过的页签保持组合（首次进入时才组合），切走只淡出、不销毁：课表页的
 * 周网格 / Pager 状态不再每次切回都重建，再次切回只做一次绘制。
 * 首页首屏稳定后会在后台先把课表页组合出来（仍是隐藏页、不绘制），
 * 让「首次点课表」也走常驻页的快速路径。
 */
@Composable
internal fun TopTabHost(
    tab: MainTab,
    reducedMotion: Boolean,
    content: @Composable (MainTab) -> Unit,
) {
    // 已经进入过的页签：保留组合，切走只隐藏。
    val visited = remember { mutableSetOf<MainTab>() }
    visited.add(tab)
    // 首页稳定空闲后，在后台先把课表页组合出来（仍是隐藏页、不绘制），
    // 首次点课表就不用再付一次整页首次组合。
    var prewarmedSchedule by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        delay(ScheduleFirstEntryPreWarmDelayMs)
        if (shouldPreWarmSchedule(TabVisibility.current, ScheduleFirstEntryPreWarmDelayMs)) {
            prewarmedSchedule = true
        }
    }
    if (prewarmedSchedule) visited.add(MainTab.SCHEDULE)
    // 给常驻组合的隐藏页一个「当前页签」事实（普通 volatile，不触发重组），用来暂停后台 ticker。
    TabVisibility.current = tab
    Box(Modifier.fillMaxSize()) {
        MainTab.entries.forEach { entry ->
            if (entry in visited) {
                key(entry) {
                    TabLayer(
                        entry = entry,
                        active = entry == tab,
                        reducedMotion = reducedMotion,
                    ) { content(entry) }
                }
            }
        }
    }
}

@Composable
private fun TabLayer(
    entry: MainTab,
    active: Boolean,
    reducedMotion: Boolean,
    content: @Composable () -> Unit,
) {
    val spec = NavMotionPolicy.topTab(reducedMotion)
    val alpha = remember { Animatable(if (active) 1f else 0f) }
    val scale = remember { Animatable(1f) }
    // 首次进入当前页不播入场动画（首次组合就已经可见）；之后切回才按 Fade Through 淡入。
    var firstRun by remember { mutableStateOf(true) }

    LaunchedEffect(active, reducedMotion) {
        if (firstRun) {
            firstRun = false
            if (active) {
                alpha.snapTo(1f)
                scale.snapTo(1f)
                return@LaunchedEffect
            }
        }
        if (spec.kind == NavMotionKind.INSTANT) {
            alpha.snapTo(if (active) 1f else 0f)
            scale.snapTo(1f)
            return@LaunchedEffect
        }
        if (active) {
            // 进入页：首帧就从 0 开始淡入，不再等退出页先淡完；旧页同时淡出。
            alpha.snapTo(0f)
            scale.snapTo(spec.enterScale)
            launch {
                alpha.animateTo(1f, tween(spec.enterMs, easing = NavEasing))
            }
            scale.animateTo(1f, tween(spec.enterMs, easing = NavEasing))
        } else {
            if (alpha.value > 0f) {
                alpha.animateTo(0f, tween(spec.exitMs, easing = NavEasing))
            }
            scale.snapTo(1f)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .zIndex(if (active) 1f else 0f)
            .graphicsLayer {
                this.alpha = alpha.value
                scaleX = scale.value
                scaleY = scale.value
                clip = true
            }
            // 隐藏后不再绘制内容，避免三页同时绘制。
            .drawWithContent { if (alpha.value > 0.0001f) drawContent() }
            .semantics { if (!active) hideFromAccessibility() },
    ) {
        content()
        // 非当前页盖一层同尺寸的触摸拦截：命中停在这一层，不会漏到底下的课表 / 首页。
        if (!active) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            }
                        }
                    },
            )
        }
    }
}

/**
 * 首页稳定空闲多久后才在后台预热课表页的组合（毫秒）。
 *
 * 太早会跟冷启动首屏抢主线程；1.2 秒后首页已落位，预热只在后台组合、
 * 不参与绘制（隐藏页被绘制门控拦住）。
 */
internal const val ScheduleFirstEntryPreWarmDelayMs: Long = 1_200L

/**
 * 是否该在这一刻（已经等满 [ScheduleFirstEntryPreWarmDelayMs]）预热课表页：
 * 首屏落定后仍停留在首页 / 我的（即不在课表）时在后台把课表页组合出来；
 * 已经停在课表说明它已组合，还没落定页签（null）则不抢主线程。
 */
internal fun shouldPreWarmSchedule(currentTab: MainTab?, elapsedMs: Long): Boolean =
    currentTab != null &&
        currentTab != MainTab.SCHEDULE &&
        elapsedMs >= ScheduleFirstEntryPreWarmDelayMs

/**
 * 当前页签（非 Compose 状态）：隐藏页仍保持组合，但每秒 ticker 据此暂停，
 * 只读它不会订阅重组。
 */
internal object TabVisibility {
    @Volatile var current: MainTab? = null

    fun isVisible(tab: MainTab): Boolean = current == tab
}

/** 统一缓动：cubic-bezier(0.2, 0, 0, 1)，克制轻快（Spec #41）。 */
internal val NavEasing = CubicBezierEasing(
    NavMotionTokens.EasingX1,
    NavMotionTokens.EasingY1,
    NavMotionTokens.EasingX2,
    NavMotionTokens.EasingY2,
)
