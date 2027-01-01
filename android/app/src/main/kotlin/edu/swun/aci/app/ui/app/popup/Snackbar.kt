package edu.swun.aci.app.ui.app.popup

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.motion.reflowSize
import edu.swun.aci.app.ui.app.AppColors
import kotlinx.coroutines.delay

/**
 * 一条**轻提示**消息。
 *
 * [id] 是每条消息的身份：新的提示会换一个新 id，宿主据此重启自动消失计时；
 * 旧计时器只允许关闭它自己那条，不能把后来居上的新提示一起关掉。
 * [actionLabel] 与 [onAction] 成对出现：没有动作的普通提示两者都为空。
 */
data class SnackbarMessage(
    val id: Long,
    val text: String,
    val actionLabel: String? = null,
    val durationMs: Int = SnackbarPolicy.DefaultDurationMs,
    val onAction: (() -> Unit)? = null,
)

/**
 * 轻提示的纯规则。
 *
 * 轻提示**不是弹窗**：它不排队、不抢模态、不阻塞操作，只是短暂地浮在底栏上方。
 * 这里只留下能在 JVM 单测里直接断言的规则，不碰 Compose。
 */
object SnackbarPolicy {

    /** 自动消失时长：约 3 秒（父规格 #231「轻提示：几秒后自动消失」）。 */
    const val DefaultDurationMs: Int = 3000

    /**
     * 实际展示时长。调用方传 0 或负数时退回默认值：
     * 那多半是想「不自动消失」却没设一个有限值，直接消失比常驻更难解释。
     */
    fun durationMs(message: SnackbarMessage): Int =
        if (message.durationMs > 0) message.durationMs else DefaultDurationMs
}

/**
 * 轻提示的唯一入口。
 *
 * 与 [PopupController] 分开：轻提示不进模态队列，也从不与弹窗争「当前是谁」。
 * Activity 在组合之外调用 [show]（按钮反馈不在 Composable 里），宿主在
 * [SnackbarHost] 里读 [current]，所以 Activity 字段只需要持有这一个实例。
 */
class SnackbarController {

    /** 当前这条；为空表示没有提示在显示。宿主只读。 */
    var current by mutableStateOf<SnackbarMessage?>(null)
        private set

    private var nextId = 0L

    /**
     * 展示一条轻提示；已有提示时直接替换（不排队，也不叠层）。
     *
     * 返回刚创建的消息，调用方一般不需要它；测试与需要提前关闭的调用方可以用。
     */
    fun show(
        text: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        durationMs: Int = SnackbarPolicy.DefaultDurationMs,
    ): SnackbarMessage {
        val message = SnackbarMessage(
            id = ++nextId,
            text = text,
            actionLabel = actionLabel,
            durationMs = durationMs,
            onAction = onAction,
        )
        current = message
        return message
    }

    /**
     * 关闭当前提示。[messageId] 为空时无条件关闭；指定 id 时只关闭仍是当前的那条。
     *
     * 后一种形态给自动消失计时器用：旧提示的计时器可能在它被替换后才到期，
     * 这时它必须什么都不做，否则新提示会被提前 3 秒关掉。
     */
    fun dismiss(messageId: Long? = null) {
        val message = current ?: return
        if (messageId != null && message.id != messageId) return
        current = null
    }

    /**
     * 点动作按钮：仍是当前这条才执行并关闭，返回是否执行。
     *
     * 与弹窗的动作闸门同口径：已经被替换或关闭的旧提示，动作不再生效。
     */
    fun performAction(messageId: Long): Boolean {
        val message = current ?: return false
        if (message.id != messageId) return false
        current = null
        message.onAction?.invoke()
        return true
    }
}

/**
 * 轻提示的布局令牌。
 *
 * 颜色、圆角、动画时长全部复用 [PopupTokens] 与现有主界面配色；这里只补
 * 「浮在底栏上方」这一个与弹窗无关的位置常量。调用方不能逐个覆盖。
 */
internal object SnackbarTokens {

    /** 底栏高 64dp + 底栏距屏幕底 10dp + 与底栏之间留 10dp。 */
    val BottomOffset = 84.dp

    /** 与对话框共用圆角，轻提示不另起一套浮层形状。 */
    val Corner = PopupTokens.DialogCorner

    /** 与弹窗共用左右边距。 */
    val SideMargin = PopupTokens.SideMargin

    /** 与弹窗共用平板最大宽度。 */
    val MaxWidth = PopupTokens.MaxContentWidth
}

/**
 * 轻提示宿主：挂在 App 根部一次，浮在整个页面之上。
 *
 * 为什么不用 `Dialog`：轻提示必须**不挡操作**。Dialog 会拿走焦点、挡住背后页面，
 * 而这里只是一个画在根部 Box 里的浮层，空出来的区域仍然把触摸透传给页面。
 * 它也不在 [PopupController] 的队列里：弹窗打开时轻提示照样可以出现 / 消失，
 * 只是被弹窗窗口盖在下面，不会抢走模态。
 */
@Composable
fun SnackbarHost(controller: SnackbarController) {
    val current = controller.current

    // 退场动画期间 current 已经是 null，但旧的文字还要继续画 180ms。
    var rendered by remember { mutableStateOf(current) }
    LaunchedEffect(current) {
        if (current != null) rendered = current
    }

    // 每条消息一个计时器；同一条不会重复计时，新消息会取消旧计时器重新开始。
    LaunchedEffect(current?.id) {
        val message = current ?: return@LaunchedEffect
        delay(SnackbarPolicy.durationMs(message).toLong())
        controller.dismiss(message.id)
    }

    val reducedMotion = rememberReducedMotion()
    val easing = PopupTokens.Easing.toComposeEasing()
    val enterMs = PopupTokens.EnterMs
    val exitMs = PopupTokens.ExitMs

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visible = current != null,
            modifier = Modifier
                .navigationBarsPadding()
                .padding(horizontal = SnackbarTokens.SideMargin)
                .padding(bottom = SnackbarTokens.BottomOffset),
            enter = if (reducedMotion) {
                EnterTransition.None
            } else {
                fadeIn(tween(enterMs, easing = easing)) +
                    slideInVertically(tween(enterMs, easing = easing)) { it / 3 }
            },
            exit = if (reducedMotion) {
                ExitTransition.None
            } else {
                fadeOut(tween(exitMs, easing = easing)) +
                    slideOutVertically(tween(exitMs, easing = easing)) { it / 3 }
            },
        ) {
            (current ?: rendered)?.let { message ->
                SnackbarCard(
                    message = message,
                    actionEnabled = current?.id == message.id,
                    onAction = { controller.performAction(message.id) },
                )
            }
        }
    }
}

@Composable
private fun SnackbarCard(message: SnackbarMessage, actionEnabled: Boolean, onAction: () -> Unit) {
    val corner = RoundedCornerShape(SnackbarTokens.Corner)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = SnackbarTokens.MaxWidth)
            .shadow(
                elevation = 16.dp,
                shape = corner,
                ambientColor = AppColors.Shadow,
                spotColor = AppColors.Shadow,
            )
            .clip(corner)
            .background(AppColors.SnackbarSurface)
            .reflowSize()
            // 读屏用 polite 播报：只在用户空闲时念，不打断当前朗读；不抢焦点。
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(start = 16.dp, end = if (message.actionLabel == null) 16.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message.text,
            color = AppColors.SnackbarInk,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 14.dp),
        )
        message.actionLabel?.let { label ->
            TextButton(
                onClick = onAction,
                enabled = actionEnabled,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = AppColors.SnackbarAction),
            ) {
                Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
