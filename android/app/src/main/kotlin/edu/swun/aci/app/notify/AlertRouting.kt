package edu.swun.aci.app.notify

import edu.swun.aci.signer.AlertKind

/**
 * `AlertKind` → 目录 id。只映射语义对得上的几条。
 * 对不上的保持 null，调用点退回原来的标题和正文，不硬套一条会说错的文案。
 *
 * [AlertKind.SIGN_SUCCESS] 只知道提交返回成功，还没有回查信号，不能套「回查通过」。
 * [AlertKind.SESSION_EXPIRED] 与 [AlertKind.CRED_REJECTED] 的正文由会话恢复按原因分开写
 * （ADR-0004，2026-11-30），不能收成「别处登录」或「密码不对」。
 * [AlertKind.COORD_WARNING] 是「这一轮仍然提交」的坐标提醒，不能套
 * 「已拒绝自动签」。真正没提交的未确认教室才走 [AlertKind.UNCONFIGURED_ROOM]。
 */
object AlertRouting {

    fun catalogIdFor(kind: AlertKind): String? = when (kind) {
        AlertKind.RUSHI_BLOCKED -> "block_rushi_blocked"
        AlertKind.WEAK_NETWORK -> "result_offline"
        AlertKind.UNCONFIGURED_ROOM -> "block_room_unconfirmed"
        AlertKind.UNSUPPORTED_SIGN_TYPE -> "advice_method_not_allowed"
        AlertKind.SIGN_SUCCESS,
        AlertKind.SESSION_EXPIRED,
        AlertKind.CRED_REJECTED,
        AlertKind.COORD_WARNING,
        AlertKind.DEDUP_UNKNOWN,
        AlertKind.PERSIST_FAILED,
        AlertKind.DATA_DEFECT,
        AlertKind.SYNC_FAILED,
        AlertKind.DETAIL_UNAVAILABLE,
        -> null
    }

    /**
     * 目录接不住时怎么投。成功提交走静音的签到结果渠道；
     * 会话、凭据和其余高优告警仍走会响的告警渠道。
     */
    fun fallbackPost(kind: AlertKind): AlertFallback = when (kind) {
        AlertKind.SIGN_SUCCESS -> AlertFallback(
            channelId = NotificationHelper.CHANNEL_SIGN_RESULT,
            silent = true,
        )
        else -> AlertFallback(
            channelId = NotificationHelper.CHANNEL_SIGN_RESULT_ALERT,
            silent = false,
        )
    }

    /**
     * 目录渲染得出来才换文案。警告类没有目录 id，原话原样留下。
     */
    fun chooseCopy(
        kind: AlertKind,
        title: String,
        body: String,
        vars: Map<String, String?>,
    ): ChosenCopy {
        val id = catalogIdFor(kind) ?: return ChosenCopy(title, body, null)
        val spec = NotificationCatalog.byId(id) ?: return ChosenCopy(title, body, null)
        val rendered = NotificationCatalog.render(spec, vars) ?: return ChosenCopy(title, body, null)
        return ChosenCopy(rendered.title, rendered.body, id)
    }
}

data class ChosenCopy(val title: String, val body: String, val catalogId: String?)

data class AlertFallback(val channelId: String, val silent: Boolean)
