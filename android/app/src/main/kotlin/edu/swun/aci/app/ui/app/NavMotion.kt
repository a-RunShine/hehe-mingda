package edu.swun.aci.app.ui.app

import kotlin.math.abs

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
    const val TopTabEnterScale: Float = 0.92f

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

/** 二级页转场的帧标识：加载的是哪一页、深度是多少。深度用于判断前进 / 返回方向。 */
data class SecondaryFrame(val sub: MeSub, val depth: Int)

/** 预测性返回 / 返回按钮共用的二级页退出阶段。 */
enum class SecondaryBackPhase {
    IDLE,
    GESTURING,
    CANCELLING,
}

/**
 * 二级页当前可观察的退出进度。
 *
 * - [progress] / [frame]：手势拖拽或取消回弹中的页面进度；
 * - [exitingFrame] / [exitingProgress]：已松手提交、正在交给转场退出的页面进度。
 *
 * 提交时进度从手势进度原样交接给 [exitingProgress]，不再归零；否则退出页面会在
 * 转场第一帧闪回原位和全不透明。每个页面按 [progressFor] 取自己的值，父页面进入
 * 时不受子页面退出进度影响。
 */
data class SecondaryBackSnapshot(
    val phase: SecondaryBackPhase = SecondaryBackPhase.IDLE,
    val frame: SecondaryFrame? = null,
    val progress: Float = 0f,
    val exitingFrame: SecondaryFrame? = null,
    val exitingProgress: Float = 0f,
) {
    /** 指定页面当前的退出进度（0..1）；不在退出中的页面为 0。 */
    fun progressFor(frame: SecondaryFrame?): Float {
        if (frame == null) return 0f
        val gesture = if (phase != SecondaryBackPhase.IDLE && frame == this.frame) progress else 0f
        val exiting = if (frame == exitingFrame) exitingProgress else 0f
        return maxOf(gesture, exiting).coerceIn(0f, 1f)
    }

    /** 横向位移比例（乘以屏宽）：与手指移动同向向右让出页面。 */
    fun offsetFractionFor(frame: SecondaryFrame?): Float = progressFor(frame)

    /** 透明度：随退出进度从 1 单调降到 0。 */
    fun opacityFor(frame: SecondaryFrame?): Float = 1f - progressFor(frame)
}

/**
 * 二级页返回手势的纯状态机（无 Android / Compose 依赖，JVM 单测直接断言）。
 *
 * 手势过程只改 [progress]；松手提交时把当前进度原样写入 [exitingProgress]，
 * 由 [SecondaryPageHost] 的退出转场从该进度继续播放；取消时平滑回到 0。
 * 顶部返回按钮和系统预测性返回走同一个 [commit] 入口。
 */
class SecondaryBackMotion(private val exitMs: Int = NavMotionTokens.SubPageExitMs) {

    private var phase = SecondaryBackPhase.IDLE
    private var frame: SecondaryFrame? = null
    private var progress = 0f
    private var exitingFrame: SecondaryFrame? = null
    private var exitingProgress = 0f
    private var cancelFrom = 0f
    private var cancelElapsedMs = 0f
    private var cancelDurationMs = 0f

    val snapshot: SecondaryBackSnapshot
        get() = SecondaryBackSnapshot(
            phase = phase,
            frame = frame,
            progress = progress,
            exitingFrame = exitingFrame,
            exitingProgress = exitingProgress,
        )

    /** 系统预测性返回事件：开始或继续拖拽 [frame]。 */
    fun updateDrag(frame: SecondaryFrame, value: Float) {
        if (this.frame != frame || phase == SecondaryBackPhase.IDLE) {
            this.frame = frame
            progress = 0f
            phase = SecondaryBackPhase.GESTURING
        } else if (phase == SecondaryBackPhase.CANCELLING) {
            phase = SecondaryBackPhase.GESTURING
        }
        if (phase == SecondaryBackPhase.GESTURING) {
            progress = value.coerceIn(0f, 1f)
        }
    }

    /**
     * 提交退出 [frame]（手势松手或顶部返回按钮）。
     *
     * 从该页面当前的视觉进度起步（按钮 / 无手势为 0）；提交后不再修改这一进度，
     * 转场按现有 Shared Axis 退出动画从当前位移与透明度继续，不会闪回原点。
     */
    fun commit(frame: SecondaryFrame) {
        val start = when {
            exitingFrame == frame -> exitingProgress
            this.frame == frame && phase != SecondaryBackPhase.IDLE -> progress
            else -> 0f
        }
        exitingFrame = frame
        exitingProgress = start.coerceIn(0f, 1f)
        phase = SecondaryBackPhase.IDLE
        this.frame = null
        progress = 0f
        cancelElapsedMs = 0f
        cancelDurationMs = 0f
    }

    /** 手势被系统取消：保持当前进度并平滑回到 0。 */
    fun cancelDrag(frame: SecondaryFrame): Boolean {
        if (this.frame != frame || phase != SecondaryBackPhase.GESTURING) return false
        if (progress <= 0f) {
            phase = SecondaryBackPhase.IDLE
            this.frame = null
            progress = 0f
            return true
        }
        phase = SecondaryBackPhase.CANCELLING
        cancelFrom = progress
        cancelElapsedMs = 0f
        cancelDurationMs = exitMs * progress
        return true
    }

    /** 取消回弹按帧推进（毫秒）；提交后的退场由转场动画驱动，这里只处理取消。 */
    fun advance(deltaMs: Float) {
        if (phase != SecondaryBackPhase.CANCELLING) return
        cancelElapsedMs = (cancelElapsedMs + deltaMs.coerceAtLeast(0f)).coerceAtMost(cancelDurationMs)
        val fraction = if (cancelDurationMs <= 0f) 1f else cancelElapsedMs / cancelDurationMs
        progress = cancelFrom * (1f - NavMotionEasing.transform(fraction))
        if (fraction >= 1f) {
            progress = 0f
            phase = SecondaryBackPhase.IDLE
            frame = null
        }
    }

    /** 转场完全结束后清掉已退场页面，避免下次进入同页时带着旧进度。 */
    fun retireExiting(frame: SecondaryFrame? = exitingFrame) {
        if (frame != null && exitingFrame == frame) {
            exitingFrame = null
            exitingProgress = 0f
        }
    }

    /**
     * 当前二级页目标帧变化时同步状态：外部切走页面时丢掉旧手势；同一帧重新进入时
     * 丢掉过期退场进度。提交产生的目标变化（回父页 / 回主壳）保留退场进度。
     */
    fun onTargetFrame(target: SecondaryFrame?) {
        if (exitingFrame != null && target == exitingFrame) {
            exitingFrame = null
            exitingProgress = 0f
        }
        if ((phase == SecondaryBackPhase.GESTURING || phase == SecondaryBackPhase.CANCELLING) &&
            target != frame
        ) {
            phase = SecondaryBackPhase.IDLE
            frame = null
            progress = 0f
        }
    }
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
        if (dragging) return
        // 固定小步长积分：半隐式欧拉在帧间隔偏大（掉帧 / 慢设备）时会发散成 NaN，
        // 把胶囊偏移直接打崩；弹簧参数不变，只把一帧拆成若干稳定子步。
        var remaining = dt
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
