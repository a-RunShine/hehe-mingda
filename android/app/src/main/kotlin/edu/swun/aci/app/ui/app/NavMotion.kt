package edu.swun.aci.app.ui.app

import kotlin.math.abs

/** Root tabs are ordinary UI state; unknown or absent saved names mean a fresh Home. */
internal fun restoreSavedMainTab(savedName: String?): MainTab =
    MainTab.entries.firstOrNull { it.name == savedName } ?: MainTab.HOME

/**
 * 导航动效令牌与策略（Spec #41）：往返时长 180–260ms、低回弹，唯一参数来源。
 *
 * 顶层三页切换走 Fade Through；进出二级页走水平 Shared Axis（X 轴），返回镜像；
 * 底部胶囊选中底块走低过冲弹簧物理；系统开了「移除 / 减弱动画」时统一降级为直接切换。
 * 这个文件不依赖 Android，JVM 单测直接断言选型、时长与物理收敛。
 */
object NavMotionTokens {

    /** 顶层三页 Fade Through 进入时长。 */
    const val TopTabEnterMs: Int = 200

    /** 顶层三页 Fade Through 退出时长（先退后进，所以比进入略短，仍落在 180–260ms）。 */
    const val TopTabExitMs: Int = 180

    /** 顶层三页进入时的起始缩放（Fade Through 的轻微放大感，不过冲）。 */
    const val TopTabEnterScale: Float = 0.985f

    /** 二级页水平 Shared Axis 进入时长。 */
    const val SubPageEnterMs: Int = 240

    /** 二级页水平 Shared Axis 退出时长（与进入对称，返回镜像）。 */
    const val SubPageExitMs: Int = 240

    /** 二级页切换时旧页面的轻微位移比例，避免整屏硬滑。 */
    const val SharedAxisOutgoingShiftFraction: Float = 0.18f

    /** 通用减速缓动（cubic-bezier(0.2, 0, 0, 1)），克制轻快。 */
    const val EasingX1: Float = 0.2f
    const val EasingY1: Float = 0f
    const val EasingX2: Float = 0f
    const val EasingY2: Float = 1f

    /** 胶囊底块弹簧刚度。 */
    const val PillStiffness: Float = 480f

    /** 胶囊底块弹簧阻尼：ζ≈0.87，低回弹、不过冲太多。 */
    const val PillDamping: Float = 38f

    /** 胶囊底块收敛判定：位置误差（档）。 */
    const val PillSettlePosition: Float = 5e-4f

    /** 胶囊底块收敛判定：速度（档/秒）。 */
    const val PillSettleVelocity: Float = 5e-4f
}

/** 页面转场选型。 */
enum class NavMotionKind {
    /** 顶层三页：淡出淡入。 */
    FADE_THROUGH,

    /** 二级页：水平 Shared Axis（X 轴）。 */
    SHARED_AXIS_X,

    /** 减弱 / 移除动画：直接切换。 */
    INSTANT,
}

/**
 * 一次页面转场决策。
 *
 * [direction] 只在 [NavMotionKind.SHARED_AXIS_X] 有意义：+1 = 前进（新页从右侧滑入、
 * 旧页向左退），-1 = 返回（镜像回退）。
 */
data class NavMotionSpec(
    val kind: NavMotionKind,
    val enterMs: Int,
    val exitMs: Int,
    val enterScale: Float,
    val direction: Int,
)

object NavMotionPolicy {

    /** 顶层三页切换：Fade Through；减弱动画时直接切换。 */
    fun topTab(reducedMotion: Boolean): NavMotionSpec = if (reducedMotion) {
        NavMotionSpec(
            kind = NavMotionKind.INSTANT,
            enterMs = 0,
            exitMs = 0,
            enterScale = 1f,
            direction = 0,
        )
    } else {
        NavMotionSpec(
            kind = NavMotionKind.FADE_THROUGH,
            enterMs = NavMotionTokens.TopTabEnterMs,
            exitMs = NavMotionTokens.TopTabExitMs,
            enterScale = NavMotionTokens.TopTabEnterScale,
            direction = 0,
        )
    }

    /**
     * 二级页转场：水平 Shared Axis；[forward] 为真＝进入下一级，为假＝返回上一级（镜像）。
     */
    fun secondaryPage(reducedMotion: Boolean, forward: Boolean): NavMotionSpec = if (reducedMotion) {
        NavMotionSpec(
            kind = NavMotionKind.INSTANT,
            enterMs = 0,
            exitMs = 0,
            enterScale = 1f,
            direction = 0,
        )
    } else {
        NavMotionSpec(
            kind = NavMotionKind.SHARED_AXIS_X,
            enterMs = NavMotionTokens.SubPageEnterMs,
            exitMs = NavMotionTokens.SubPageExitMs,
            enterScale = 1f,
            direction = if (forward) 1 else -1,
        )
    }
}

/**
 * The active tab owns input immediately, even when it is still fading in. Switching which
 * surface is on top must not change its *visible contribution*. For source-over compositing
 * the alpha of this layer is its weight divided by the total weight at or below it.
 */
internal inline fun tabCompositeAlpha(
    layer: MainTab,
    selected: MainTab,
    weight: (MainTab) -> Float,
): Float {
    val own = weight(layer).coerceIn(0f, 1f)
    if (own <= 0f) return 0f
    var under = 0f
    for (other in MainTab.entries) {
        if (other != layer && other != selected && (layer == selected || other.ordinal < layer.ordinal)) {
            under += weight(other).coerceIn(0f, 1f)
        }
    }
    return own / (own + under)
}

/** Tabs per second, derived from input event timestamps, not an assumed display refresh rate. */
internal fun pillDragVelocity(deltaSlots: Float, elapsedMs: Long): Float =
    if (elapsedMs <= 0 || !deltaSlots.isFinite()) 0f
    else (deltaSlots * 1_000f / elapsedMs).coerceIn(-8f, 8f)

/**
 * 二级页面的逻辑身份。
 *
 * 二级导航栈不只服务「我的」：首页图标坞 / 课表胶囊打开的校园只读页
 * （空教室 / 成绩 / 校历）也走同一条转场、手势与返回路径。调用方只交出
 * 「打开哪一页」，方向、手势、帧循环与栈都留在 [SecondaryNavModel] 里。
 */
sealed interface SecondaryPage {
    /** 页面标题，也作为栈内更深一层时的父页返回标签。 */
    val title: String

    /** 栈底（depth = 1）时返回按钮上显示的父页名称。 */
    val rootBackLabel: String

    /** 「我的」下一级 / 二级页面，身份仍是 [MeSub]。 */
    data class Me(val sub: MeSub) : SecondaryPage {
        override val title: String get() = sub.title
        override val rootBackLabel: String get() = if (sub == MeSub.BUS) "首页" else "我的"
    }

    /** 从首页图标坞或课表胶囊打开的校园只读页。 */
    enum class Campus(override val title: String) : SecondaryPage {
        EMPTY_ROOMS("空闲教室"),
        SCORES("成绩查询"),
        CALENDAR("校历"),
        ECARD("一卡通"),
        EXAMS("期末考试"),
        ;

        override val rootBackLabel: String
            get() = "首页"
    }
}

/** 二级页的帧标识：加载的是哪一页、在栈里的深度（用于页面身份与父页标题，不拿来猜方向）。 */
data class SecondaryFrame(val page: SecondaryPage, val depth: Int) {
    /** 「我的」二级页的便捷构造：保留 `SecondaryFrame(MeSub.X, depth)` 的调用口径。 */
    constructor(sub: MeSub, depth: Int) : this(SecondaryPage.Me(sub), depth)

    /** 该帧对应的「我的」子页；校园只读页为 null。 */
    val sub: MeSub? get() = (page as? SecondaryPage.Me)?.sub
}

/** 与 Compose `CubicBezierEasing` 同口径的纯函数缓动，供无 Android 环境的状态机使用。 */
internal object NavMotionEasing {

    fun transform(fraction: Float): Float {
        val x = fraction.coerceIn(0f, 1f)
        if (x <= 0f || x >= 1f) return x
        var low = 0f
        var high = 1f
        repeat(24) {
            val mid = (low + high) / 2f
            if (bezierX(mid) < x) low = mid else high = mid
        }
        return bezierY((low + high) / 2f).coerceIn(0f, 1f)
    }

    private fun bezierX(t: Float): Float {
        val u = 1f - t
        return 3f * u * u * t * NavMotionTokens.EasingX1 +
            3f * u * t * t * NavMotionTokens.EasingX2 +
            t * t * t
    }

    private fun bezierY(t: Float): Float {
        val u = 1f - t
        return 3f * u * u * t * NavMotionTokens.EasingY1 +
            3f * u * t * t * NavMotionTokens.EasingY2 +
            t * t * t
    }
}

/**
 * 胶囊底块的单一段物理状态：低过冲弹簧，目标可随时改写并保留当前速度，
 * 快速连续点击时位置连续、不抖回（无缝打断）。
 */
class PillSpring(initial: Float = 0f) {

    var position: Float = initial
        private set

    var velocity: Float = 0f
        private set

    var target: Float = initial
        private set

    /** 拖拽时位置由手势直接驱动，弹簧不参与。 */
    var dragging: Boolean = false
        private set

    /** 改写目标：保留当前位置与速度，动画从脚下继续。 */
    fun retarget(value: Float) {
        target = value
    }

    fun grab(position: Float) {
        dragging = true
        this.position = position
        velocity = 0f
        target = position
    }

    fun dragTo(position: Float, velocityPerSecond: Float) {
        this.position = position
        this.velocity = velocityPerSecond
        target = position
    }

    fun release(target: Float) {
        dragging = false
        this.target = target
    }

    fun step(dt: Float) {
        if (dragging || !dt.isFinite() || dt <= 0f) return
        // 固定小步长积分：半隐式欧拉在帧间隔偏大（掉帧 / 慢设备）时会发散成 NaN，
        // 把胶囊偏移直接打崩；弹簧参数不变，只把一帧拆成若干稳定子步。
        // 超大有限帧间隔（直接调用方 / 异常时钟）先钳到一帧上限，避免子步循环长时间占住主线程。
        var remaining = dt.coerceAtMost(MAX_FRAME_DT)
        while (remaining > 0f) {
            val h = minOf(remaining, MAX_STEP)
            val accel = NavMotionTokens.PillStiffness * (target - position) -
                NavMotionTokens.PillDamping * velocity
            velocity += accel * h
            position += velocity * h
            remaining -= h
        }
    }

    private companion object {
        /** 单次 step 最多推进的时长（秒）：吸收掉帧尖峰，避免异常大 dt 把子步循环拖成 ANR。 */
        const val MAX_FRAME_DT: Float = 0.25f

        /** 子步上限：c/k 与稳定性条件都在这以内（1/240 秒远小于临界值）。 */
        const val MAX_STEP: Float = 1f / 240f
    }

    fun settled(): Boolean =
        !dragging &&
            abs(target - position) < NavMotionTokens.PillSettlePosition &&
            abs(velocity) < NavMotionTokens.PillSettleVelocity

    fun snap() {
        position = target
        velocity = 0f
    }
}
