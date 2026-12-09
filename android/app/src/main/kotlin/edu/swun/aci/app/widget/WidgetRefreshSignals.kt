package edu.swun.aci.app.widget

/**
 * 哪些事发生后，桌面必须马上重画，不能等 15 分钟心跳。
 *
 * 签到成功、自动值守开关、课表同步、退出登录都在这里。
 * 心跳自己会来，不走这条。
 */
object WidgetRefreshSignals {

    const val SIGN_COMPLETED: String = "sign_completed"
    const val DUTY_TOGGLED: String = "duty_toggled"
    const val SCHEDULE_SYNCED: String = "schedule_synced"
    const val SESSION_CLEARED: String = "session_cleared"

    fun requiresImmediateRefresh(reason: String): Boolean = reason == SIGN_COMPLETED ||
        reason == DUTY_TOGGLED ||
        reason == SCHEDULE_SYNCED ||
        reason == SESSION_CLEARED

    /**
     * 本轮自己提交成功，或服务端已签刚写入本地，桌面都要马上重画。
     * 只是跳过或空转则继续等下一次闹钟。
     */
    fun refreshReasonAfterWindowStep(locallySigned: Boolean, serverSignedGrew: Boolean): String? =
        if (locallySigned || serverSignedGrew) SIGN_COMPLETED else null
}

/** 只有 [WidgetRefreshSignals.requiresImmediateRefresh] 为真才调用 [refresh]。 */
fun dispatchWidgetRefresh(reason: String, refresh: (String) -> Unit) {
    if (WidgetRefreshSignals.requiresImmediateRefresh(reason)) refresh(reason)
}
