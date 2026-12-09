package edu.swun.aci.app.ui.app

import edu.swun.aci.app.data.SyncFailure
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.LoginFailure
import edu.swun.aci.signer.LoginFailureMapper
import edu.swun.aci.signer.LoginPolicy
import edu.swun.aci.signer.MorningSyncOutcome
import edu.swun.aci.signer.SessionLossReason
import edu.swun.aci.signer.SubmitMode
import edu.swun.aci.signer.SyncFailureRoute

/**
 * 三页壳准入的 App 侧入口。
 *
 * 纯策略已全部移到 `:core-signer` 的 [LoginPolicy]，调用点直接用它；
 * 这里只保留依赖首页失败模型（`SyncFailure`）的 [ledgerHomeFailure]，
 * 因为 `SyncFailure` 是界面层类型，不能下沉到 core。
 */
object VerifiedLoginGate {

    /**
     * 后台账本里的非密码失败，转成首页失败卡片能直接用的那一份。
     * 没有失败，或这一类需要回登录页重填时，返回 null。
     */
    fun ledgerHomeFailure(failure: SyncFailure?): LoginFailure? {
        if (failure == null) return null
        val state = HealthState.entries.firstOrNull { it.wire == failure.healthState }
            ?: return null
        val mapped = LoginFailureMapper.of(
            MorningSyncOutcome.Failed(
                state = state,
                detail = failure.detail,
                sessionLossReason = SessionLossReason.fromWire(failure.sessionLossReason),
            ),
        )
        if (LoginPolicy.routeAfterFailure(SubmitMode.SAME_ACCOUNT_REAUTH, mapped.kind) !=
            SyncFailureRoute.STAY_ON_HOME_WITH_CARD
        ) {
            return null
        }
        return mapped
    }
}
