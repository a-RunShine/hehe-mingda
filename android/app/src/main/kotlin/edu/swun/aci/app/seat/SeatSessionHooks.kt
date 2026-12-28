package edu.swun.aci.app.seat

import android.content.Context
import edu.swun.aci.app.ui.app.MeSeatFact
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.seat.ChaoxingClearOutcome
import edu.swun.aci.seat.SeatSessionState
import edu.swun.aci.signer.SessionHygiene

/**
 * MainActivity 与图书馆座位会话之间的薄钩子：把「状态映射」与「退出 / 换号只清超星」
 * 收在页面装配之外，避免把业务判断写进已经很长的 Activity。
 */
object SeatSessionHooks {

    fun onSessionState(state: SeatSessionState): MeSeatFact = when (state) {
        SeatSessionState.CONNECTED -> MeSeatFact.CONNECTED
        SeatSessionState.EXPIRED -> MeSeatFact.EXPIRED
        SeatSessionState.NOT_LOGGED_IN -> MeSeatFact.NOT_LOGGED_IN
        SeatSessionState.CHECK_FAILED -> MeSeatFact.UNKNOWN
    }

    /** 退出登录 / 换号时调用：只清超星白名单 Cookie，并返回入口行应显示的状态。 */
    fun clearOnAccountChange(context: Context): MeSeatFact {
        when (val cleared = SeatRuntime.clearChaoxingSession()) {
            is ChaoxingClearOutcome.Residual -> RecentRunLogStore.append(
                context.applicationContext,
                "退出时超星会话 Cookie 仍有残留：" + cleared.names.joinToString("、"),
            )
            else -> Unit
        }
        return MeSeatFact.NOT_LOGGED_IN
    }

    /** 只在退出登录 / 换号两种原因下清超星；其它原因返回 null，不改入口行状态。 */
    fun clearIfAccountWide(context: Context, reason: SessionHygiene.Reason): MeSeatFact? {
        if (reason != SessionHygiene.Reason.LOGOUT && reason != SessionHygiene.Reason.SWITCH_ACCOUNT) return null
        return clearOnAccountChange(context)
    }
}
