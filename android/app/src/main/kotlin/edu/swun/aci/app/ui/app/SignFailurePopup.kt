package edu.swun.aci.app.ui.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.popup.FloatingCardRequest
import edu.swun.aci.app.ui.app.popup.PopupEntry
import edu.swun.aci.app.ui.app.popup.PopupTrigger

/**
 * 签到失败浮窗的唯一对象标识（#222 / #223）。
 *
 * 单条与多条共用同一张卡片：失败集合变化时宿主按同一 objectId 就地换内容，
 * 不叠第二层窗，也不会因为「从单条变成列表」重新播一次进场动画。
 */
internal const val SIGN_FAILURE_CARD_ID = "home.signFailure"

/**
 * 这次失败浮窗是谁打开的（#264 评审 P1-1）。
 *
 * 验收脚本必须能区分「自动弹窗 / 通知深链」与「open_popup 指令」；
 * 只看一条通用的 `popup_opened`，自动弹窗会把指令缺失伪装成通过。
 */
enum class SignFailurePopupSource(val wire: String) {
    /** 用户点首页红卡或课表入口。 */
    USER("user"),

    /** 新失败的自动弹窗。 */
    AUTO("auto"),

    /** 点签到失败通知的深链。 */
    NOTIFICATION("notification"),

    /** debug 的 `open_popup` 指令。 */
    DEBUG("debug"),
}

/**
 * 由投影结果组装失败浮窗（#223）。
 *
 * - 一条：保持 #222 的单条卡片；
 * - 多条：同一个浮动卡片里放「今天 N 节课没签上」列表，每行一个原因 + 主动作；
 * - 没有未解决失败时返回 null，调用方不应该凭空打开一张空卡。
 *
 * 文案、按钮标签与动作全部来自 [SignFailureProjection]；这里只把点击转发给
 * [onAction]（动作 + 该行教室名），界面层不按文案猜动作。
 *
 * [listDiff] 是这张卡片上次展示的列表与当前投影的差异（#240）：新行据此播插入动画，
 * 原行据此脉冲。卡片刚打开时传 [SignFailureListDiff.baseline]（全部算「本来就在」），
 * 避免打开一张已经有多条的列表时自己一行行展开。
 */
internal fun signFailureRequest(
    projection: SignFailureProjection,
    trigger: PopupTrigger?,
    entry: PopupEntry,
    onAction: (SignFailureAction, String?) -> Unit,
    listDiff: SignFailureListDiff = SignFailureListDiff.baseline(projection.list.rows),
    onReportIssue: (() -> Unit)? = null,
): FloatingCardRequest? {
    val list = projection.list
    if (list.rows.size > 1) {
        return FloatingCardRequest(
            objectId = SIGN_FAILURE_CARD_ID,
            kicker = list.kicker,
            title = list.title,
            body = {
                Column {
                    SignFailureListBody(list, listDiff) { row ->
                        row.primaryAction?.let { onAction(it, row.roomName) }
                    }
                    if (onReportIssue != null) {
                        Box(
                            Modifier
                                .padding(horizontal = 22.dp)
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onReportIssue() },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                "上报问题",
                                color = AppColors.PrimaryInk,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            },
            dismissLabel = list.dismissLabel,
            // 列表增删时顶边固定向下长、角标与标题交叉淡入（#240）。
            growDownward = true,
            crossfadeHeader = true,
            entry = entry,
            trigger = trigger,
        )
    }

    // 阻塞时首页投影不出单条详情，但课表行仍是一个可用入口：从同一行事实补出详情。
    val dialog = projection.dialog
        ?: projection.list.rows.singleOrNull()?.let(SignFailureProjector::dialogOf)
        ?: return null
    val secondary = dialog.secondaryAction
    return FloatingCardRequest(
        objectId = SIGN_FAILURE_CARD_ID,
        kicker = dialog.title,
        title = dialog.courseName.ifBlank { dialog.title },
        subtitle = listOf(dialog.courseTime, dialog.roomName)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
            .takeIf { it.isNotBlank() },
        body = {
            Column {
                SignFailureCardBody(dialog)
                if (onReportIssue != null) {
                    Box(
                        Modifier
                            .padding(horizontal = 22.dp)
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onReportIssue() },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            "上报问题",
                            color = AppColors.PrimaryInk,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        },
        confirmLabel = dialog.primaryLabel,
        dismissLabel = dialog.secondaryLabel,
        // 单条卡片本身不插行；保留「向下长」与标题交叉淡入，
        // 第二条失败把卡片换成列表时顶边不跳（#240）。
        growDownward = true,
        crossfadeHeader = true,
        entry = entry,
        trigger = trigger,
        onConfirm = { dialog.primaryAction?.let { onAction(it, dialog.roomName) } },
        // 次按钮若是真动作（去签到 / 立即重试值守），走 onSecondary；× / 遮罩 / 返回键仍只关闭。
        onSecondary = secondary?.takeIf { it != SignFailureAction.DISMISS }?.let { action ->
            { onAction(action, dialog.roomName) }
        },
    )
}
