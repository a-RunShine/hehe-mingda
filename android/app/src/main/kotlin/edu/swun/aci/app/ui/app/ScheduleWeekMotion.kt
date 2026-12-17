package edu.swun.aci.app.ui.app

import kotlin.math.abs
import kotlin.math.floor

/**
 * 课表切周动效令牌（景深翻页 + 周次滚轮 + 课程卡片轻错峰）。
 *
 * 只放数值与纯逻辑，不依赖 Android / Compose，JVM 单测直接断言方向、边界、
 * 手势阈值、错峰偏移与减弱动画降级。所有时长落在 180–260ms，错峰总时长
 * = 6 列 × 14ms + 单列浮现 150ms = 234ms，落在 220–260ms 内。
 */
object ScheduleWeekMotionTokens {

    /** 整页切周时长（旧周退出 / 新周进入共用一条连续进度）。 */
    const val TurnDurationMs: Int = 240

    /** 旧周向左轻退的最大位移（相对视口宽度）。 */
    const val OutgoingSlideFraction: Float = 0.24f

    /** 新周从右侧滑入的起始位移（相对视口宽度）。 */
    const val IncomingSlideFraction: Float = 0.24f

    /** 旧周轻退时的收束缩放（景深感，不缩到发虚）。 */
    const val OutgoingScale: Float = 0.96f

    /** 新周滑入时的起始缩放，落位回到 1。 */
    const val IncomingScaleStart: Float = 0.985f

    /** 周次标题上下滚轮的位移比例（相对标题行高）。 */
    const val TitleRollFraction: Float = 0.45f

    /** 课程卡片按列错峰：每列 14ms（要求 12–16ms），极轻不拖沓。 */
    const val CardStaggerPerColumnMs: Int = 14

    /** 单列课程卡片浮现时长。 */
    const val CardRevealDurationMs: Int = 150

    /** 单列卡片浮现时的轻微上浮距离。 */
    const val CardLiftDp: Float = 4f

    /** 触发切周的最小水平拖动距离。 */
    const val SwipeThresholdDp: Float = 40f

    /** 拖动跟手阻尼：手指移动按该比例映射到页面位移。 */
    const val DragFollowFactor: Float = 0.78f

    /** 横向拖过视口宽度的这一比例，约等于翻完一周。 */
    const val DragWeekSpanFraction: Float = 0.36f

    /** 边界周（第 1 周 / 末周）最多允许的橡皮筋位移。 */
    const val BoundaryBounceDp: Float = 10f

    /** 边界周拖动时的阻力比例。 */
    const val BoundaryResistance: Float = 0.16f

    /** 周一到周日共 7 列。 */
    const val MaxColumns: Int = 7

    /** 错峰总时长：最后一天开始延迟 + 单列浮现时长。 */
    const val CardStaggerTotalMs: Int =
        (MaxColumns - 1) * CardStaggerPerColumnMs + CardRevealDurationMs
}

/** 周次切换方向：+1 下一周（新周从右进），-1 上一周（镜像）。 */
enum class WeekTurnDirection(val step: Int) {
    PREVIOUS(-1),
    NONE(0),
    NEXT(1),
}

/** 比较前后周次得到方向。 */
fun weekTurnDirection(fromWeek: Int, toWeek: Int): WeekTurnDirection = when {
    toWeek > fromWeek -> WeekTurnDirection.NEXT
    toWeek < fromWeek -> WeekTurnDirection.PREVIOUS
    else -> WeekTurnDirection.NONE
}

/** 一次周次切换的执行计划；跨多周跳转（点「今天」等）与减弱动画直接落位。 */
data class WeekTurnPlan(
    val direction: WeekTurnDirection,
    val durationMs: Int,
    val animated: Boolean,
)

/**
 * 决定周次变化怎么播：只有相邻周步进且未开启减弱动画时播放翻页；
 * 其余（原地、跨多周跳转、减弱动画）瞬间直切，时长 0。
 */
fun weekTurnPlan(fromWeek: Int, toWeek: Int, reducedMotion: Boolean): WeekTurnPlan {
    val direction = weekTurnDirection(fromWeek, toWeek)
    val adjacent = abs(toWeek - fromWeek) == 1
    if (reducedMotion || !adjacent) {
        return WeekTurnPlan(direction = WeekTurnDirection.NONE, durationMs = 0, animated = false)
    }
    return WeekTurnPlan(
        direction = direction,
        durationMs = ScheduleWeekMotionTokens.TurnDurationMs,
        animated = true,
    )
}

/** 周次步进结果；[targetWeek] 为空表示被边界拦截或未达到阈值。 */
data class WeekStepResult(
    val targetWeek: Int?,
    val blockedAtBoundary: Boolean,
)

/**
 * 在 [minWeek, maxWeek] 内走 [delta] 周。
 *
 * 第 1 周再往前、末周再往后时返回空目标并标记 [WeekStepResult.blockedAtBoundary]，
 * 由界面做轻微回弹而不是越界到第 0 周或末周之后。
 */
fun weekStepTarget(
    currentWeek: Int,
    delta: Int,
    maxWeek: Int,
    minWeek: Int = 1,
): WeekStepResult {
    val safeMax = maxOf(minWeek, maxWeek)
    val current = currentWeek.coerceIn(minWeek, safeMax)
    if (delta == 0) return WeekStepResult(targetWeek = null, blockedAtBoundary = false)
    val desired = current + delta
    return when {
        desired < minWeek -> if (current <= minWeek) {
            WeekStepResult(targetWeek = null, blockedAtBoundary = true)
        } else {
            WeekStepResult(targetWeek = minWeek, blockedAtBoundary = false)
        }
        desired > safeMax -> if (current >= safeMax) {
            WeekStepResult(targetWeek = null, blockedAtBoundary = true)
        } else {
            WeekStepResult(targetWeek = safeMax, blockedAtBoundary = false)
        }
        else -> WeekStepResult(targetWeek = desired, blockedAtBoundary = false)
    }
}

/**
 * 横向拖动方向：左滑（负值）看下一周返回 +1，右滑（正值）看上一周返回 -1，
 * 未超过阈值返回 0。阈值按 dp 乘 density 换算，清晰不误触。
 */
fun weekSwipeDirection(
    totalDragPx: Float,
    density: Float,
    thresholdDp: Float = ScheduleWeekMotionTokens.SwipeThresholdDp,
): Int {
    if (density <= 0f || thresholdDp <= 0f) return 0
    val thresholdPx = thresholdDp * density
    return when {
        totalDragPx <= -thresholdPx -> 1
        totalDragPx >= thresholdPx -> -1
        else -> 0
    }
}

/** 手势松手后的目标周：未过阈值返回空目标且不算撞边界；过阈值但撞边界返回拦截。 */
fun weekSwipeTarget(
    currentWeek: Int,
    totalDragPx: Float,
    density: Float,
    maxWeek: Int,
    minWeek: Int = 1,
    thresholdDp: Float = ScheduleWeekMotionTokens.SwipeThresholdDp,
): WeekStepResult {
    val direction = weekSwipeDirection(totalDragPx, density, thresholdDp)
    if (direction == 0) return WeekStepResult(targetWeek = null, blockedAtBoundary = false)
    return weekStepTarget(currentWeek, direction, maxWeek, minWeek)
}

/** 边界周的橡皮筋位移：带阻力并限制最大偏移，松手后归零。 */
fun boundaryBouncePx(
    rawDragPx: Float,
    density: Float,
    maxBounceDp: Float = ScheduleWeekMotionTokens.BoundaryBounceDp,
    resistance: Float = ScheduleWeekMotionTokens.BoundaryResistance,
): Float {
    if (density <= 0f || maxBounceDp <= 0f) return 0f
    val limit = maxBounceDp * density
    return (rawDragPx * resistance).coerceIn(-limit, limit)
}

/** 拖动中的连续位置预览；[position] 以「周」为单位，整数正好落在一周。 */
data class WeekDragPreview(
    val position: Float,
    val edgeBouncePx: Float,
)

/**
 * 把累计横向拖动映射为连续周位置：左滑增加周位置，右滑减少；
 * 跟手带轻微阻力，边界周不越界，只给橡皮筋小位移。
 */
fun weekDragPreview(
    anchorPosition: Float,
    rawDragPx: Float,
    density: Float,
    viewportWidthPx: Float,
    maxWeek: Int,
    minWeek: Int = 1,
): WeekDragPreview {
    val safeMax = maxOf(minWeek, maxWeek)
    val anchor = anchorPosition.coerceIn(minWeek.toFloat(), safeMax.toFloat())
    if (density <= 0f || viewportWidthPx <= 0f || rawDragPx == 0f || rawDragPx.isNaN()) {
        return WeekDragPreview(position = anchor, edgeBouncePx = 0f)
    }
    val wantsNext = rawDragPx < 0f
    val atBoundary = (wantsNext && anchor >= safeMax) || (!wantsNext && anchor <= minWeek)
    if (atBoundary) {
        return WeekDragPreview(position = anchor, edgeBouncePx = boundaryBouncePx(rawDragPx, density))
    }
    val spanPx = viewportWidthPx * ScheduleWeekMotionTokens.DragWeekSpanFraction
    val deltaWeeks = -rawDragPx * ScheduleWeekMotionTokens.DragFollowFactor / spanPx
    // 一次手势只预览相邻一周，拖得再远也不跨过多周后反向闪回。
    val minPreview = maxOf(minWeek.toFloat(), anchor - 1f)
    val maxPreview = minOf(safeMax.toFloat(), anchor + 1f)
    return WeekDragPreview(
        position = (anchor + deltaWeeks).coerceIn(minPreview, maxPreview),
        edgeBouncePx = 0f,
    )
}

/** 连续周位置拆成相邻两周与 0..1 的切换进度。 */
data class WeekTurnFrame(
    val lowerWeek: Int,
    val upperWeek: Int,
    val fraction: Float,
) {
    /** 进度落入 0 时表示已整周落位，不再需要画 [upperWeek]。 */
    val settled: Boolean get() = fraction <= 0.0001f
}

/**
 * 把连续周位置拆成低周 / 高周两页。位置夹在 [minWeek, maxWeek] 内；
 * 落在末周整数上时上页也指向末周，避免画出不存在的下一周。
 */
fun weekTurnFrame(
    position: Float,
    minWeek: Int = 1,
    maxWeek: Int? = null,
): WeekTurnFrame {
    val safeMax = maxWeek?.coerceAtLeast(minWeek)
    val clamped = when {
        position.isNaN() -> minWeek.toFloat()
        safeMax != null -> position.coerceIn(minWeek.toFloat(), safeMax.toFloat())
        else -> maxOf(position, minWeek.toFloat())
    }
    val lower = floor(clamped).toInt()
    var fraction = clamped - lower
    if (fraction < 0.0001f) fraction = 0f
    val upper = if (safeMax != null && lower >= safeMax) safeMax else lower + 1
    return WeekTurnFrame(
        lowerWeek = if (safeMax != null) lower.coerceAtMost(safeMax) else lower,
        upperWeek = upper,
        fraction = fraction,
    )
}

/** 一页课表在翻页过程中的变换（位移相对视口宽度、缩放、透明度）。 */
data class WeekPageVisual(
    val translationFraction: Float,
    val scale: Float,
    val alpha: Float,
)

/**
 * 旧周（低周页）向左轻退 + 0.96 微缩 + 淡出；新周（高周页）从右侧滑入。
 * 进度由 0 到 1 连续变化，反向拖动/动画反走时同一公式自然镜像回退。
 * 减弱动画时退化为：低周页直接完整显示、上页不可见。
 */
fun weekPageVisual(
    isLowerPage: Boolean,
    fraction: Float,
    reducedMotion: Boolean,
): WeekPageVisual {
    if (reducedMotion) {
        return WeekPageVisual(
            translationFraction = 0f,
            scale = 1f,
            alpha = if (isLowerPage) 1f else 0f,
        )
    }
    val f = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
    return if (isLowerPage) {
        WeekPageVisual(
            translationFraction = -ScheduleWeekMotionTokens.OutgoingSlideFraction * f,
            scale = 1f - (1f - ScheduleWeekMotionTokens.OutgoingScale) * f,
            alpha = 1f - f,
        )
    } else {
        WeekPageVisual(
            translationFraction = ScheduleWeekMotionTokens.IncomingSlideFraction * (1f - f),
            scale = ScheduleWeekMotionTokens.IncomingScaleStart +
                (1f - ScheduleWeekMotionTokens.IncomingScaleStart) * f,
            alpha = (f * 1.5f).coerceIn(0f, 1f),
        )
    }
}

/** 周次标题滚轮的位移与透明度（位移相对标题高度）。 */
data class WeekTitleVisual(
    val verticalFraction: Float,
    val alpha: Float,
)

/**
 * 下一周：旧标题向上滚出、新标题从下滚入；上一周反向拖动时公式自然镜像。
 * 减弱动画时低周页标题直接完整显示、上页标题不可见。
 */
fun weekTitleVisual(
    isLowerTitle: Boolean,
    fraction: Float,
    reducedMotion: Boolean,
): WeekTitleVisual {
    if (reducedMotion) {
        return WeekTitleVisual(
            verticalFraction = 0f,
            alpha = if (isLowerTitle) 1f else 0f,
        )
    }
    val f = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
    val roll = ScheduleWeekMotionTokens.TitleRollFraction
    return if (isLowerTitle) {
        WeekTitleVisual(verticalFraction = -roll * f, alpha = 1f - f)
    } else {
        WeekTitleVisual(verticalFraction = roll * (1f - f), alpha = f)
    }
}

/** 某天的课程卡片错峰延迟（毫秒）；列为 1..7，越界夹到首尾列，减弱动画为 0。 */
fun weekCardStaggerDelayMs(
    dayColumn: Int,
    reducedMotion: Boolean,
): Int {
    if (reducedMotion) return 0
    val index = (dayColumn - 1).coerceIn(0, ScheduleWeekMotionTokens.MaxColumns - 1)
    return index * ScheduleWeekMotionTokens.CardStaggerPerColumnMs
}

/**
 * 新周课程卡片在当前可视进度 [visibility]（0..1）下的浮现进度：
 * 每列先等自己的错峰延迟，再用 [ScheduleWeekMotionTokens.CardRevealDurationMs] 浮现；
 * 进度到 1 时所有列都完整显示（最晚一列 234ms 完成，早于整页 240ms 落位）。
 * 减弱动画直接返回 1（瞬间显示，不再错峰）。
 */
fun weekCardRevealProgress(
    visibility: Float,
    dayColumn: Int,
    reducedMotion: Boolean,
): Float {
    if (reducedMotion) return 1f
    val v = if (visibility.isNaN()) 0f else visibility.coerceIn(0f, 1f)
    val elapsedMs = v * ScheduleWeekMotionTokens.TurnDurationMs
    val delayMs = weekCardStaggerDelayMs(dayColumn, reducedMotion = false)
    val progress =
        (elapsedMs - delayMs) / ScheduleWeekMotionTokens.CardRevealDurationMs.toFloat()
    return progress.coerceIn(0f, 1f)
}
