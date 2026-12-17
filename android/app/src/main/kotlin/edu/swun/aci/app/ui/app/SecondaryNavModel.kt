package edu.swun.aci.app.ui.app

import kotlin.math.max

/** 二级页逻辑方向：前进从右侧进入，返回从左侧进入、当前页向右退出（镜像）。 */
enum class SecondaryNavDirection { FORWARD, BACKWARD }

/**
 * 单张二级页在某一帧的画面：横向偏移以屏宽为单位（正 = 向右），透明度固定 1。
 *
 * 转场与手势中的页面**保持不透明**：两页在屏幕上无缝衔接（父页从左侧让位、
 * 当前页向右滑出），不会因为两层同时半透明把下面的主壳文字透出来形成重影/闪屏。
 * 宿主只按偏移画 `graphicsLayer`，不再叠第二套 `AnimatedContent` 转场，
 * 因此不会落回默认的 `scaleIn` / 缩放效果。
 */
data class SecondaryPageVisual(
    val frame: SecondaryFrame,
    val offsetFraction: Float,
    val alpha: Float,
)

/**
 * 二级页宿主某一帧要画的内容（从底到顶）。
 *
 * [target] 是栈顶逻辑页（`null` = 主壳）；[animating] 表示还有转场待按帧推进；
 * [gestureActive] 表示当前画面正被预测性返回手势直接驱动。
 */
data class SecondaryScene(
    val target: SecondaryFrame?,
    val pages: List<SecondaryPageVisual>,
    val animating: Boolean,
    val gestureActive: Boolean,
)

/**
 * 「我的」二级页导航与转场的唯一状态机（深模块的实现层，纯 JVM 可测）。
 *
 * 对外只暴露极小的动作集合：`open`（从列表进入某页）、`push`（栈内再进一层）、
 * `pop`（按钮 / 系统返回）、`clear`（离开「我的」）；预测性返回手势走
 * `drag` / `cancelDrag` / `commitDrag`，宿主按帧调用 `advance`。
 *
 * 内部把四件容易互相打架的事收在一起：
 * 1. 导航栈与目标帧（`SecondaryFrame(sub, depth)`），不存在外部临时栈；
 * 2. 一条连续转场轨道：重开、连点、中途返回都从**当前画面**重定目标，
 *    不会先跳回起点或残留上一页的退场进度；
 * 3. 预测性返回手势（拖动、取消回弹、松手提交）与按钮返回共用同一套视觉公式；
 * 4. 退场清理：转场结束时轨道自动丢弃，不靠外部定时 `retireExiting`。
 *
 * 所有切换路径只有「前进 / 返回 / 瞬时」三种，方向由动作本身决定，不靠比较深度猜。
 */
class SecondaryNavModel(
    /** 系统开启「移除 / 减弱动画」时为真：所有切换直接落位，不跑轨道。 */
    var reducedMotion: Boolean = false,
) {

    private val stack = mutableListOf<SecondaryPage>()
    private var transition: Transition? = null
    private var gesture: Gesture? = null

    /** 当前导航栈的只读快照（从底到顶）。 */
    val stackSnapshot: List<SecondaryPage>
        get() = stack.toList()

    /** 逻辑目标帧：栈顶页面；栈空为主壳。 */
    val target: SecondaryFrame?
        get() = stack.lastOrNull()?.let { SecondaryFrame(it, stack.size) }

    private data class Track(
        val frame: SecondaryFrame,
        val from: SecondaryPageVisual,
        val to: SecondaryPageVisual,
    )

    private data class Transition(
        val tracks: List<Track>,
        val durationMs: Float,
        var elapsedMs: Float = 0f,
    )

    /**
     * 手势进度：把系统事件的 progress 映射到页面位移。进场途中接手时以当前页面
     * 位移为起点，避免从 0 重新起步造成跳变。
     */
    private data class Gesture(
        val progress: Float,
        val eventOrigin: Float = 0f,
        val progressOrigin: Float = 0f,
    )

    /**
     * 从「我的」一级列表（或外部入口 / 深链）直接打开 [sub]：栈收成单页，方向固定前进。
     *
     * - 已经稳定停在这一页：不重播动画；
     * - 正在退场中重新点同一项：从当前位移平滑回位；
     * - 正在退场中改点另一项：旧页继续退场、新页从右侧进入，最终只留新页。
     */
    fun open(sub: MeSub) = open(SecondaryPage.Me(sub))

    /** 打开任意二级页（「我的」子页或首页 / 课表触发的校园只读页）：栈收成单页，方向固定前进。 */
    fun open(page: SecondaryPage) {
        if (reducedMotion) {
            stack.clear()
            stack.add(page)
            transition = null
            gesture = null
            return
        }
        if (stack.size == 1 && stack[0] == page && transition == null && gesture == null) return
        val previous = currentPages()
        gesture = null
        stack.clear()
        stack.add(page)
        retarget(previous, SecondaryNavDirection.FORWARD)
    }

    /** 栈内继续深入一层（例如 课表配置 → 洞察配置），方向固定前进。 */
    fun push(sub: MeSub) = push(SecondaryPage.Me(sub))

    /** 栈内更深入一层，不关心是哪类页面。 */
    fun push(page: SecondaryPage) {
        if (reducedMotion) {
            stack.add(page)
            transition = null
            gesture = null
            return
        }
        val previous = currentPages()
        gesture = null
        stack.add(page)
        retarget(previous, SecondaryNavDirection.FORWARD)
    }

    /**
     * 返回一层（页面左上角返回按钮 / 系统返回）。栈空时无动作。
     *
     * 手势正被拖动时按「松手提交」处理，沿用当前进度继续退场，不会先弹回全屏。
     */
    fun pop() {
        if (stack.isEmpty()) return
        if (reducedMotion) {
            stack.removeAt(stack.lastIndex)
            transition = null
            gesture = null
            return
        }
        if (gesture != null) {
            commitDrag()
            return
        }
        val previous = currentPages()
        stack.removeAt(stack.lastIndex)
        retarget(previous, SecondaryNavDirection.BACKWARD)
    }

    /** 离开「我的」/ 退出登录 / 切到独立全屏页：立刻清空，不播放退出动画、不留残影。 */
    fun clear() {
        stack.clear()
        transition = null
        gesture = null
    }

    /** 预测性返回手势进行中：进度 0..1 直接驱动当前页与下方父页的联动画面。 */
    fun drag(progress: Float) {
        if (stack.isEmpty() || reducedMotion) return
        val event = progress.coerceIn(0f, 1f)
        val active = gesture
        if (active != null) {
            val mapped = (active.progressOrigin + (event - active.eventOrigin)).coerceIn(0f, 1f)
            gesture = active.copy(progress = mapped)
            return
        }
        val disrupted = transition
        val top = target
        val currentTop = if (disrupted != null && top != null) {
            scene().pages.firstOrNull { it.frame == top }
        } else {
            null
        }
        transition = null
        gesture = if (currentTop != null && currentTop.offsetFraction > 0f) {
            val base = currentTop.offsetFraction.coerceIn(0f, 1f)
            Gesture(progress = base, eventOrigin = event, progressOrigin = base)
        } else {
            Gesture(progress = event)
        }
    }

    /** 手势被系统取消：从当前进度按与退场同源的比例时长平滑回到全屏。 */
    fun cancelDrag() {
        val active = gesture ?: return
        gesture = null
        if (reducedMotion) return
        val top = target ?: return
        val parent = parentFrame()
        val p = active.progress
        if (p <= 0f) {
            transition = null
            return
        }
        val tracks = mutableListOf<Track>()
        if (parent != null) {
            tracks += Track(
                frame = parent,
                from = SecondaryPageVisual(parent, -(1f - p), 1f),
                to = SecondaryPageVisual(parent, -1f, 1f),
            )
        }
        tracks += Track(
            frame = top,
            from = SecondaryPageVisual(top, p, 1f),
            to = SecondaryPageVisual(top, 0f, 1f),
        )
        startTransition(tracks, max(1f, exitMs * p))
    }

    /**
     * 手势松手提交：弹掉栈顶，当前页从手势进度继续向右退出；
     * 下方父页若存在，从手势期间已经露出的位置继续回到正中（不跳回起点）。
     */
    fun commitDrag() {
        val active = gesture ?: return
        gesture = null
        if (stack.isEmpty()) return
        val top = target ?: return
        val parent = parentFrame()
        val p = active.progress
        if (reducedMotion) {
            stack.removeAt(stack.lastIndex)
            transition = null
            return
        }
        stack.removeAt(stack.lastIndex)
        if (p >= 1f) {
            transition = null
            return
        }
        val tracks = mutableListOf<Track>()
        val newTarget = target
        if (newTarget != null) {
            val start = if (parent != null && newTarget == parent) {
                SecondaryPageVisual(newTarget, -(1f - p), 1f)
            } else {
                SecondaryPageVisual(newTarget, -1f, 1f)
            }
            tracks += Track(
                frame = newTarget,
                from = start,
                to = SecondaryPageVisual(newTarget, 0f, 1f),
            )
        }
        tracks += Track(
            frame = top,
            from = SecondaryPageVisual(top, p, 1f),
            to = SecondaryPageVisual(top, 1f, 1f),
        )
        startTransition(tracks, exitMs.toFloat())
    }

    /**
     * 宿主按帧推进转场；返回 `true` 表示还要继续要帧。
     * 推进到终点后轨道当场清空，目标页自然落位。
     */
    fun advance(deltaMs: Float): Boolean {
        val active = transition ?: return false
        if (reducedMotion) {
            transition = null
            return false
        }
        // 非有限 / 非正帧增量不推进轨道：NaN / Infinity 会污染 elapsedMs，让转场永远收不了尾。
        if (!deltaMs.isFinite() || deltaMs <= 0f) return true
        active.elapsedMs += deltaMs
        if (active.elapsedMs >= active.durationMs) {
            transition = null
            return false
        }
        return true
    }

    /** 某帧深度对应的父页标题，用于二级页左上角返回标签。 */
    fun parentTitleAt(depth: Int): String? =
        if (depth <= 1) null else stack.getOrNull(depth - 2)?.title

    /** 某帧的返回按钮标签：栈内更深层用父页标题，栈底用页面自己的根返回标签。 */
    fun backLabelFor(frame: SecondaryFrame): String =
        parentTitleAt(frame.depth) ?: frame.page.rootBackLabel

    /** 当前该画什么：手势 > 转场插值 > 稳定单页。 */
    fun scene(): SecondaryScene {
        val active = gesture
        if (active != null) {
            val top = target
            if (top != null) {
                val pages = mutableListOf<SecondaryPageVisual>()
                val parent = parentFrame()
                if (parent != null) {
                    pages += SecondaryPageVisual(parent, -(1f - active.progress), 1f)
                }
                pages += SecondaryPageVisual(top, active.progress, 1f)
                return SecondaryScene(
                    target = top,
                    pages = pages,
                    animating = true,
                    gestureActive = true,
                )
            }
        }
        val running = transition
        if (running != null) {
            val fraction = (running.elapsedMs / running.durationMs).coerceIn(0f, 1f)
            val eased = NavMotionEasing.transform(fraction)
            val pages = running.tracks.map { track ->
                SecondaryPageVisual(
                    frame = track.frame,
                    offsetFraction = lerp(track.from.offsetFraction, track.to.offsetFraction, eased),
                    alpha = lerp(track.from.alpha, track.to.alpha, eased),
                )
            }
            return SecondaryScene(
                target = target,
                pages = pages,
                animating = true,
                gestureActive = false,
            )
        }
        val top = target
        val idle = if (top == null) emptyList() else listOf(SecondaryPageVisual(top, 0f, 1f))
        return SecondaryScene(
            target = top,
            pages = idle,
            animating = false,
            gestureActive = false,
        )
    }

    private fun currentPages(): List<SecondaryPageVisual> = scene().pages

    private fun parentFrame(): SecondaryFrame? =
        if (stack.size >= 2) SecondaryFrame(stack[stack.size - 2], stack.size - 1) else null

    private fun startTransition(tracks: List<Track>, durationMs: Float) {
        if (tracks.isEmpty() || durationMs <= 0f || reducedMotion) {
            transition = null
            return
        }
        transition = Transition(tracks = tracks, durationMs = durationMs)
    }

    /**
     * 从现有画面重定目标：已在画面里的页从当前偏移继续，不重播；
     * 不存在的目标页按方向从屏外进入；脱离目标的页按方向退场。
     */
    private fun retarget(previous: List<SecondaryPageVisual>, direction: SecondaryNavDirection) {
        val newTarget = target
        val previousByFrame = previous.associateBy { it.frame }
        val outgoing = mutableListOf<Track>()
        for (visual in previous) {
            if (visual.frame == newTarget) continue
            // 已经偏向右侧（退场中 / 从右进入中途）的页继续向右离开，不在屏幕中间掉头；
            // 已经偏向左侧的页沿原侧退出，避免返回途中再次返回时整页横穿屏幕。
            val exitOffset = when {
                visual.offsetFraction > 0.02f -> 1f
                visual.offsetFraction < -0.02f -> -1f
                direction == SecondaryNavDirection.BACKWARD -> 1f
                else -> FORWARD_OUTGOING_OFFSET
            }
            outgoing += Track(
                frame = visual.frame,
                from = visual,
                to = SecondaryPageVisual(visual.frame, exitOffset, 1f),
            )
        }
        val targetTrack = newTarget?.let { frame ->
            val start = previousByFrame[frame] ?: SecondaryPageVisual(
                frame = frame,
                offsetFraction = if (direction == SecondaryNavDirection.FORWARD) 1f else -1f,
                alpha = 1f,
            )
            Track(
                frame = frame,
                from = start,
                to = SecondaryPageVisual(frame, 0f, 1f),
            )
        }
        val tracks = mutableListOf<Track>()
        if (direction == SecondaryNavDirection.BACKWARD) {
            if (targetTrack != null) tracks += targetTrack
            tracks += outgoing
        } else {
            tracks += outgoing
            if (targetTrack != null) tracks += targetTrack
        }
        startTransition(
            tracks,
            when (direction) {
                SecondaryNavDirection.FORWARD -> enterMs.toFloat()
                SecondaryNavDirection.BACKWARD -> exitMs.toFloat()
            },
        )
    }

    private val enterMs: Int get() = NavMotionTokens.SubPageEnterMs
    private val exitMs: Int get() = NavMotionTokens.SubPageExitMs

    private companion object {
        /** 前进时旧页向左让位的目标位移：退到 18% 屏宽处（保留 Shared Axis 的轻微位移）。 */
        val FORWARD_OUTGOING_OFFSET: Float =
            -(1f - NavMotionTokens.SharedAxisOutgoingShiftFraction)

        fun lerp(from: Float, to: Float, fraction: Float): Float =
            from + (to - from) * fraction
    }
}
