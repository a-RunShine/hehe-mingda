package edu.swun.aci.app.ui.app

import edu.swun.aci.app.ui.app.motion.ReflowSlot
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.popup.LocalPopupContentScroll
import edu.swun.aci.app.ui.app.popup.PopupContentScroll
import edu.swun.aci.app.ui.app.popup.PopupListMotion
import edu.swun.aci.app.ui.app.popup.PopupListMotionPolicy
import edu.swun.aci.app.ui.app.popup.PopupTokens
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.app.ui.app.popup.toComposeEasing
import kotlinx.coroutines.delay

/**
 * 「签到失败」浮动卡片的正文（#222）。
 *
 * 只渲染 [SignFailureDialogState] 里已经由投影选好的文案：课程、时间、教室、
 * 白话原因，以及可展开的技术「详情」。这一层不判断原因、不拼句子，
 * 也不接触签到提交路径。
 */
@Composable
internal fun SignFailureCardBody(state: SignFailureDialogState) {
    var detailExpanded by remember(state.activityId) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 10.dp),
    ) {
        SignFailureInfoRow("课程", state.courseName)
        SignFailureInfoRow("时间", state.courseTime)
        SignFailureInfoRow("教室", state.roomName)

        Spacer(Modifier.height(10.dp))
        Text(
            state.reasonText,
            color = AppColors.BadInk,
            fontSize = 13.5.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(AppColors.BadBg)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )

        if (state.detail.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            // 视觉尺寸不变，触控区补到 48dp（#231 §11）。
            Box(
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { detailExpanded = !detailExpanded },
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    if (detailExpanded) "收起详情" else "详情",
                    color = AppColors.Ink3,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                )
            }
            ReflowSlot(visible = detailExpanded, modifier = Modifier.fillMaxWidth()) {
                Text(
                    state.detail,
                    color = AppColors.Ink4,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp),
                )
            }
        }
    }
}

/**
 * 多条失败的列表正文（#223），带插入动画（#240）。
 *
 * 每行只渲染投影已经选好的课程、时间、教室、原因与主动作；按钮点击把整行交给
 * 调用方分发，界面层不按文案猜动作、也不自己拼原因。列表行的顺序由投影按
 * 上课时间排好，这里不再排序。
 *
 * 动画只依据 [diff]：新行展开 + 淡入 + 从上方滑入，落定后浅红脉冲；同一活动
 * 变了的原行只脉冲、不改布局；减弱动态效果时直接出现。插入落定后向读屏播报
 * 「新增 N 条签到失败，共 M 条」，内容超过最大高度时把新行滚进可见区域。
 * 滚动状态由弹窗宿主提供（[LocalPopupContentScroll]），本层不自己造滚动容器。
 */
@Composable
internal fun SignFailureListBody(
    state: SignFailureListState,
    diff: SignFailureListDiff,
    onRowAction: (SignFailureRow) -> Unit,
) {
    val reducedMotion = rememberReducedMotion()
    val motion = remember(reducedMotion) { PopupListMotionPolicy.resolve(reducedMotion) }
    val contentScroll = LocalPopupContentScroll.current
    val metrics = remember { SignFailureListMetrics() }
    var announcement by remember { mutableStateOf("") }

    // 插入落定后再滚动 / 播报：先让新行把高度展开完，读屏听到的是最终条数。
    LaunchedEffect(diff, state.count) {
        if (diff.insertedCount == 0) return@LaunchedEffect
        if (motion.animate) delay(motion.insertDurationMs.toLong())
        val targetId = diff.scrollTargetIndex?.let { state.rows.getOrNull(it)?.activityId }
        if (contentScroll != null && targetId != null) {
            scrollInsertedRowIntoView(contentScroll, metrics, targetId, motion)
        }
        announcement = "新增 " + diff.insertedCount + " 条签到失败，共 " + state.count + " 条"
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 8.dp)
            .onGloballyPositioned { metrics.bodyTopPx = it.positionInRoot().y.toInt() },
    ) {
        // 读屏的 polite live region：内容变化时播报新增条数，不抢焦点。
        // 1dp 只是为了让节点确实参与布局，正常视觉上看不见。
        Box(
            Modifier
                .size(1.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announcement
                },
        )
        state.rows.forEachIndexed { index, row ->
            if (index > 0) Spacer(Modifier.height(8.dp))
            key(row.activityId) {
                SignFailureAnimatedRow(
                    row = row,
                    change = diff.changeOf(row.activityId),
                    motion = motion,
                    metrics = metrics,
                    onRowAction = onRowAction,
                )
            }
        }
    }
}

/**
 * 一行失败：新行按 [motion] 展开 / 淡入 / 上滑，落定后脉冲；
 * 原行更新只脉冲；减弱动态效果时直接落位、不脉冲。
 */
@Composable
private fun SignFailureAnimatedRow(
    row: SignFailureRow,
    change: SignFailureRowChange,
    motion: PopupListMotion,
    metrics: SignFailureListMetrics,
    onRowAction: (SignFailureRow) -> Unit,
) {
    val entersAnimated = change == SignFailureRowChange.INSERTED && motion.animate
    val visibleState = remember(row.activityId) { MutableTransitionState(!entersAnimated) }
    LaunchedEffect(Unit) { visibleState.targetState = true }

    val pulse = remember(row.activityId) { Animatable(0f) }
    // occurredAt 也进 key：同一活动再次失败、文字完全没变时，也要重新脉冲一次。
    LaunchedEffect(
        row.activityId,
        change,
        row.occurredAtEpochMillis,
        motion.animate,
        motion.pulseDurationMs,
    ) {
        // 上一轮脉冲可能被新的请求取消在半路：先清掉残留的叠色，避免永久留一层红。
        if (!motion.animate || change == SignFailureRowChange.UNCHANGED) {
            if (pulse.value != 0f) pulse.snapTo(0f)
            return@LaunchedEffect
        }
        when (change) {
            SignFailureRowChange.INSERTED -> {
                // 等展开动画落定再脉冲，脉冲不会和高度变化混在一起。
                delay(motion.insertDurationMs.toLong())
                pulseRow(pulse, motion.pulseDurationMs)
            }
            SignFailureRowChange.UPDATED -> pulseRow(pulse, motion.pulseDurationMs)
            SignFailureRowChange.UNCHANGED -> Unit
        }
    }

    val risePx = with(LocalDensity.current) { motion.insertRise.roundToPx() }
    val easing = remember { PopupTokens.Easing.toComposeEasing() }
    AnimatedVisibility(
        visibleState = visibleState,
        enter = if (motion.animate) {
            fadeIn(tween(motion.insertDurationMs, easing = easing)) +
                expandVertically(
                    animationSpec = tween(motion.insertDurationMs, easing = easing),
                    expandFrom = Alignment.Top,
                ) +
                slideInVertically(
                    animationSpec = tween(motion.insertDurationMs, easing = easing),
                ) { -risePx }
        } else {
            EnterTransition.None
        },
        // 被移除的行由数据直接拿掉，本票不为移除播动画。
        exit = ExitTransition.None,
        modifier = Modifier.onGloballyPositioned { coordinates ->
            metrics.rows[row.activityId] = RowMetrics(
                topPx = coordinates.positionInRoot().y.toInt(),
                heightPx = coordinates.size.height,
            )
        },
    ) {
        SignFailureRowCard(row = row, pulse = pulse.value, onRowAction = onRowAction)
    }
}

/** 一行失败的静态内容；[pulse] 为 0 时不画脉冲层，布局高度不变。 */
@Composable
private fun SignFailureRowCard(
    row: SignFailureRow,
    pulse: Float,
    onRowAction: (SignFailureRow) -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.BadBg),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                row.courseName.ifBlank { row.courseTime },
                color = AppColors.Ink,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
            )
            val meta = listOf(row.courseTime, row.roomName)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    color = AppColors.Ink3,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Text(
                row.reasonText,
                color = AppColors.BadInk,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 6.dp),
            )
            val label = row.primaryLabel
            val action = row.primaryAction
            if (label != null && action != null) {
                // 视觉尺寸不变，触控区补到 48dp（#231 §11）。
                Box(
                    Modifier
                        .padding(top = 6.dp)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(AppColors.Page)
                        .clickable { onRowAction(row) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        color = AppColors.BadInk,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }
        if (pulse > 0f) {
            // 只画一层颜色、不接管手势，行内按钮仍然可点（#240「浅红底脉冲」）。
            Box(
                Modifier
                    .matchParentSize()
                    .background(AppColors.Bad.copy(alpha = PULSE_PEAK_ALPHA * pulse)),
            )
        }
    }
}

/** 600ms 脉冲：快速升到峰值、短暂保持，再淡出。总时长就是 [durationMs]。 */
private suspend fun pulseRow(pulse: Animatable<Float, AnimationVector1D>, durationMs: Int) {
    val riseMs = (durationMs * 12 / 100).coerceAtLeast(1)
    val holdMs = (durationMs * 43 / 100).coerceAtLeast(1)
    val fallMs = (durationMs - riseMs - holdMs).coerceAtLeast(1)
    pulse.snapTo(0f)
    pulse.animateTo(1f, tween(riseMs, easing = LinearEasing))
    delay(holdMs.toLong())
    pulse.animateTo(0f, tween(fallMs, easing = LinearEasing))
}

/**
 * 到最大高度后把新行滚进可见区域（约 240ms）。
 *
 * 行和正文的位置都用根坐标记录，两者相减就是行在滚动内容里的偏移；可见底边
 * 扣掉被固定动作区盖住的高度。内容没超过视口（[androidx.compose.foundation.ScrollState.maxValue]
 * 为 0）时什么也不做。
 */
private suspend fun scrollInsertedRowIntoView(
    contentScroll: PopupContentScroll,
    metrics: SignFailureListMetrics,
    activityId: String,
    motion: PopupListMotion,
) {
    val row = metrics.rows[activityId] ?: return
    val scrollState = contentScroll.state
    if (scrollState.maxValue <= 0) return
    val contentTop = row.topPx - metrics.bodyTopPx
    val contentBottom = contentTop + row.heightPx
    val visibleHeight = (scrollState.viewportSize - contentScroll.bottomInsetPx()).coerceAtLeast(0)
    val visibleStart = scrollState.value
    val visibleEnd = visibleStart + visibleHeight
    val target = when {
        contentTop < visibleStart -> contentTop
        contentBottom > visibleEnd -> contentBottom - visibleHeight
        else -> return
    }.coerceIn(0, scrollState.maxValue)
    if (target == scrollState.value) return
    if (motion.animate) {
        scrollState.animateScrollTo(
            target,
            tween(
                motion.scrollDurationMs.coerceAtLeast(1),
                easing = PopupTokens.Easing.toComposeEasing(),
            ),
        )
    } else {
        scrollState.scrollTo(target)
    }
}

/** 列表正文与每一行的位置记录；用普通对象，避免每帧滚动都触发重组。 */
private class SignFailureListMetrics {
    var bodyTopPx: Int = 0
    val rows = HashMap<String, RowMetrics>()
}

private data class RowMetrics(val topPx: Int, val heightPx: Int)

/** 脉冲叠色的峰值透明度：在 BadBg 上叠一层 Bad，看得出变深但不刺眼。 */
private const val PULSE_PEAK_ALPHA = 0.14f

@Composable
private fun SignFailureInfoRow(label: String, value: String) {
    if (value.isBlank()) return
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            label,
            color = AppColors.Ink4,
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            modifier = Modifier.padding(end = 10.dp),
        )
        Text(
            value,
            color = AppColors.Ink,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
