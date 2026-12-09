package edu.swun.aci.app.ui.app.popup

/** 动效动作：宿主据此选择动画实现（已实现 [FADE] / [FADE_SCALE] 与 [FADE_RISE]）。 */
enum class PopupMotionAction {
    /** 神奇动画：从可见触发点的矩形长成卡片。 */
    MORPH,

    /** 纯淡入：不位移也不缩放（同窗口整屏层，例如聚光灯引导）。 */
    FADE,

    /** 对话框：淡入 + 0.96→1 缩放，不位移。 */
    FADE_SCALE,

    /** 淡入 + 轻微上移（无触发点的浮动卡片 / 全屏页）。 */
    FADE_RISE,

    /** 底部弹层：从底部滑入。 */
    SLIDE_UP,

    /** 减弱动态效果：直接切换。 */
    INSTANT,
}

/** 与 CSS cubic-bezier(x1, y1, x2, y2) 同口径的缓动数据，避免纯逻辑依赖 Compose。 */
data class PopupEasing(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
)

/**
 * 一次弹窗的动效决策。
 *
 * [contentDelayMs] 只在神奇动画里非零：卡片外壳先动，内容延迟淡入。
 */
data class PopupMotion(
    val action: PopupMotionAction,
    val enterDurationMs: Int,
    val exitDurationMs: Int,
    val contentDelayMs: Int,
    val easing: PopupEasing?,
)

/** 动效策略的输入：变体 + 入口类型 + 是否减弱动态 + 触发点是否可见。 */
data class PopupMotionInput(
    val variant: PopupVariant,
    val entry: PopupEntry,
    val reducedMotion: Boolean = false,
    val triggerVisible: Boolean = true,
)

/**
 * 纯动效策略：输入变体与入口，输出动作 / 时长 / 内容延迟。
 *
 * 「神奇动画只对带可见触发点的浮动卡片生效」这条规则锁在这里：
 * 通知入口、触发点已滚出屏幕 / 尺寸为零、或系统开了减弱动态效果，都退化为普通淡入。
 */
object PopupMotionPolicy {

    fun resolve(input: PopupMotionInput): PopupMotion {
        if (input.reducedMotion) {
            return PopupMotion(
                action = PopupMotionAction.INSTANT,
                enterDurationMs = 0,
                exitDurationMs = 0,
                contentDelayMs = 0,
                easing = null,
            )
        }

        val enter = PopupTokens.EnterMs
        val exit = PopupTokens.ExitMs
        val easing = PopupTokens.Easing
        return when (input.variant) {
            PopupVariant.DIALOG -> PopupMotion(
                action = PopupMotionAction.FADE_SCALE,
                enterDurationMs = enter,
                exitDurationMs = exit,
                contentDelayMs = 0,
                easing = easing,
            )

            PopupVariant.FLOATING_CARD -> {
                val canMorph = input.entry == PopupEntry.VISIBLE_TRIGGER && input.triggerVisible
                PopupMotion(
                    action = if (canMorph) PopupMotionAction.MORPH else PopupMotionAction.FADE_RISE,
                    enterDurationMs = enter,
                    exitDurationMs = exit,
                    contentDelayMs = if (canMorph) PopupTokens.MorphContentDelayMs else 0,
                    easing = easing,
                )
            }

            PopupVariant.BOTTOM_SHEET -> PopupMotion(
                action = PopupMotionAction.SLIDE_UP,
                enterDurationMs = enter,
                exitDurationMs = exit,
                contentDelayMs = 0,
                easing = easing,
            )

            PopupVariant.FULL_SCREEN -> PopupMotion(
                action = PopupMotionAction.FADE_RISE,
                enterDurationMs = enter,
                exitDurationMs = exit,
                contentDelayMs = 0,
                easing = easing,
            )

            // 聚光灯引导画在宿主同一窗口里：遮罩与气泡一起淡入，不做位移也不缩放，
            // 免得整屏压暗层在进场时露出页面边缘。
            PopupVariant.SPOTLIGHT_GUIDE -> PopupMotion(
                action = PopupMotionAction.FADE,
                enterDurationMs = enter,
                exitDurationMs = exit,
                contentDelayMs = 0,
                easing = easing,
            )
        }
    }
}
