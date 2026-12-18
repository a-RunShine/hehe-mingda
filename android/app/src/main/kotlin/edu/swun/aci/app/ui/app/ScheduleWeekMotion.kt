package edu.swun.aci.app.ui.app

import kotlin.math.abs
import kotlin.math.floor

/**
 * 课表翻周动效令牌（`HorizontalPager` 跟手翻页 + 滚轮周次标题 + 非本周淡隐）。
 *
 * 只放数值与纯逻辑，不依赖 Android / Compose，JVM 单测直接断言方向、边界、
 * 页码换算、景深缩放、滚轮标题与减弱动画降级。
 */
object ScheduleWeekMotionTokens {

    /** 相邻周步进时 pager 滚动的时长。 */
    const val TurnDurationMs: Int = 240

    /** 离落位一页的相邻页景深缩放（约 0.97）。 */
    const val AdjacentPageDepthScale: Float = 0.97f

    /**
     * 周次标题上下滚轮的位移比例（相对标题行高）。
     *
     * 取满一整行高度：旧标题滚出上边界时新标题才从下边界进来，两层在裁剪容器里
     * 首尾相接、不重叠（小于 1 时两层中间会同时露出一截，造成叠字看起来像重影）。
     */
    const val TitleRollFraction: Float = 1f

    /** 周次标题固定裁剪容器的高度（dp）。 */
    const val TitleHeightDp: Float = 24f

    /** 顶栏「隐藏非本周课程」图标切换的 Crossfade 时长。 */
    const val QuickToggleCrossfadeMs: Int = 180

    /** 非本周课程块柔和淡隐的时长。 */
    const val HideNonCurrentWeekFadeMs: Int = 180

    /** 非本周淡化课程块的透明度。 */
    const val NonCurrentWeekCardAlpha: Float = 0.45f

    /** 课表最多显示 7 列（周一至周日）。 */
    const val MaxColumns: Int = 7

    /**
     * 翻周 pager 的位置阈值：拖动超过页面宽度 22% 就落下一周。
     *
     * Compose 默认是 0.5（要拖过半屏才翻页），轻快短扫会弹回原周；
     * 0.22 让约四分之一屏宽的短扫也能稳稳翻到相邻一周。
     */
    const val PagerSnapPositionalThreshold: Float = 0.22f

    /** 一次快扫最多翻过的周数（配合 [PagerSnapPositionalThreshold] 防止一甩跨多周）。 */
    const val PagerSnapDistanceAtMost: Int = 1

    /** 翻周落位弹簧的阻尼比：略欠阻尼但接近临界，收得干脆、几乎不回弹。 */
    const val PagerSnapDampingRatio: Float = 0.85f

    /** 翻周落位弹簧的刚度：比 Compose 默认 400 更硬，短扫后快速贴到相邻周。 */
    const val PagerSnapStiffness: Float = 700f

    /**
     * 切到课表后多久才打开相邻周的预渲染（毫秒）。
     *
     * 进入那一帧只组合当前周，首屏落位后再补相邻周，避免切页那一帧把三周网格一起组合。
     */
    const val AdjacentWarmDelayMs: Long = 250L
}

/**
 * 切到课表首帧的 pager 预渲染页数：先 0 只组合当前周，等 [ScheduleWeekMotionTokens.AdjacentWarmDelayMs]
 * 后再回到 1 预渲染相邻周（跟手翻周仍立即有下一周可露）。
 */
fun pagerBeyondViewportCount(warmed: Boolean): Int = if (warmed) 1 else 0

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
 * 决定周次变化怎么播：只有相邻周步进且未开启减弱动画时播放 pager 滚动；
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

/** pager 页数：1..maxWeek 每周一页，至少 1 页。 */
fun pagerPageCount(maxWeek: Int): Int = maxOf(1, maxWeek)

/** 周次（1..maxWeek）到 0 基 pager 页码，越界夹到范围内。 */
fun pagerPageForWeek(week: Int, maxWeek: Int): Int {
    val count = pagerPageCount(maxWeek)
    return (week.coerceIn(1, maxOf(1, maxWeek)) - 1).coerceIn(0, count - 1)
}

/** 0 基 pager 页码到展示周次（1..maxWeek）。 */
fun pagerWeekForPage(page: Int, maxWeek: Int): Int {
    val count = pagerPageCount(maxWeek)
    return page.coerceIn(0, count - 1) + 1
}

/**
 * pager 的连续周位置：整数落在某一周，「第几页 + 偏移」在同一线性轴上插值。
 *
 * 页码从 0 起、周次从 1 起，因此加 `minWeek` 偏移。用于顶部滚轮标题和翻页方向的
 * 连续断言；不夹到边界之外，手指在首末页回弹时仍能如实反映偏移。
 */
fun pagerWeekPosition(
    currentPage: Int,
    pageOffsetFraction: Float,
    minWeek: Int = 1,
): Float {
    val offset = if (pageOffsetFraction.isNaN()) 0f else pageOffsetFraction
    return minWeek + currentPage + offset
}

/**
 * 某一页相对当前落位页的页距：落位页 0，相邻页 ±1，随手指连续变化。
 *
 * 仅供 pager 页的 `graphicsLayer` 在绘制阶段读取 `pagerState` 后计算景深，
 * 不参与 Composition；`NaN` 偏移按 0 处理。
 */
fun pagerPageOffset(
    currentPage: Int,
    pageOffsetFraction: Float,
    page: Int,
): Float {
    val fraction = if (pageOffsetFraction.isNaN()) 0f else pageOffsetFraction
    return (currentPage - page) + fraction
}

/**
 * 单页相对落位中心的景深缩放：落位页 1.0，相邻页 0.97，离得更远仍按 0.97 下限夹住。
 *
 * `pageOffsetFraction` 是「该页与当前落位页的页距」（0 = 落位页，±1 = 相邻页）。
 * 减弱动画时不做缩放，恒为 1。
 */
fun pagerPageDepthScale(
    pageOffsetFraction: Float,
    reducedMotion: Boolean,
    adjacentScale: Float = ScheduleWeekMotionTokens.AdjacentPageDepthScale,
): Float {
    if (reducedMotion) return 1f
    val safeScale = adjacentScale.coerceIn(0.9f, 1f)
    val distance = if (pageOffsetFraction.isNaN()) 1f else abs(pageOffsetFraction).coerceIn(0f, 1f)
    return 1f - (1f - safeScale) * distance
}

/** 预览其他学期时隐藏「今天」高亮与实时失败徽标。 */
fun liveBadgesVisible(isPreviewingOtherTerm: Boolean): Boolean = !isPreviewingOtherTerm

/** 非本周淡化课程块是否可见：默认显示，仅当打开隐藏开关且本块不是本周时收起。 */
fun courseBlockVisible(
    activeThisWeek: Boolean,
    hideNonCurrentWeek: Boolean,
): Boolean = activeThisWeek || !hideNonCurrentWeek

/**
 * 是否显示「回到本周」快捷入口。
 *
 * 只在读学期里、当前查看周不是本周时显示；已经在本周时不占位置，
 * 预览其他学期时「本周」不适用（currentWeek 由宿主传 -1），同样隐藏。
 */
fun returnToCurrentWeekVisible(
    isPreviewingOtherTerm: Boolean,
    week: Int,
    currentWeek: Int,
): Boolean = !isPreviewingOtherTerm && currentWeek >= 1 && week != currentWeek

/** 周次索引里的一周：用于「第 N 周」选择弹层的徽标与选中态。 */
data class WeekPickerEntry(
    val week: Int,
    /** 是否是该学期真正的本周；预览其他学期时恒为 false。 */
    val isCurrentWeek: Boolean,
    /** 是否是当前正在查看的周（高亮选中态）。 */
    val isViewing: Boolean,
)

/**
 * 周次索引列表：1..maxWeek 每周一条，查看周越界时夹到范围内。
 *
 * 「本周」徽标只在读学期出现；预览其他学期时 currentWeek 无意义，不标本周。
 */
fun weekPickerEntries(
    maxWeek: Int,
    viewingWeek: Int,
    currentWeek: Int,
    isPreviewingOtherTerm: Boolean,
): List<WeekPickerEntry> {
    val count = pagerPageCount(maxWeek)
    val viewing = viewingWeek.coerceIn(1, count)
    return (1..count).map { week ->
        WeekPickerEntry(
            week = week,
            isCurrentWeek = !isPreviewingOtherTerm && week == currentWeek,
            isViewing = week == viewing,
        )
    }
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

/**
 * 标题滚轮在组合阶段只关心的整数边界：低周 / 高周 / 是否正在滚动中。
 *
 * 与 [weekTurnFrame] 的区别是刻意不携带连续 `fraction`：把它放进 `derivedStateOf` 后，
 * 拖动期间只有跨过整周或进出滚动状态时才触发标题重组，逐帧位移交给 `graphicsLayer`。
 */
data class WeekTurnBoundary(
    val lowerWeek: Int,
    val upperWeek: Int,
    val rolling: Boolean,
)

/** 连续周位置 -> 标题滚轮需要的整数边界与滚动状态。 */
fun weekTurnBoundary(
    position: Float,
    minWeek: Int = 1,
    maxWeek: Int? = null,
): WeekTurnBoundary {
    val frame = weekTurnFrame(position, minWeek, maxWeek)
    val rolling = !frame.settled && frame.upperWeek != frame.lowerWeek
    return WeekTurnBoundary(
        lowerWeek = frame.lowerWeek,
        upperWeek = frame.upperWeek,
        rolling = rolling,
    )
}

/** 连续周位置里当前相邻两周的切换进度（0..1），供 `graphicsLayer` 逐帧读取。 */
fun weekTurnFraction(
    position: Float,
    minWeek: Int = 1,
    maxWeek: Int? = null,
): Float = weekTurnFrame(position, minWeek, maxWeek).fraction

/** 周次标题滚轮的位移与透明度（位移相对标题高度）。 */
data class WeekTitleVisual(
    val verticalFraction: Float,
    val alpha: Float,
)

/**
 * 连续位置增加时旧标题向上滚出、新标题从下滚入；位置减少时同一公式自然镜像。
 * 两层标题都被固定高度容器裁剪，滚出部分不可见，不会与另一层叠字。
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
